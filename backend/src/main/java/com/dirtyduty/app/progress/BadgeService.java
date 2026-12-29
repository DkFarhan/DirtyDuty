package com.dirtyduty.app.progress;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The medal engine. Counts each family's events for a user over every household they are in, and
 * awards every tier the count has reached. Everything is derived from the ledger and the closed
 * weeks, so {@link #sync} can run any number of times: the unique key on (user, badge, tier) makes
 * it insert each tier once, and a tier's earned_at is the time of the event that crossed its
 * threshold, so a recompute writes the same row. When an event scored late turns out to cross a
 * threshold earlier than the awarded one, the award moves back to it. Awards are only revoked by
 * {@link #reconcile}, when undoing a completion takes away the events that earned them.
 *
 * <p>Awards are inserted in catalog order and tier order, so two syncs of one user take the
 * unique-key locks in the same order and can't deadlock.
 */
@Service
public class BadgeService {
  static final String PROGRESS_EVENT = "PROGRESS_EVENT";
  static final String WEEKLY_RESULT = "WEEKLY_RESULT";

  /** A monthly wall win of one award key, timed at its month's close. */
  private static String monthlyWins(String awardKey) {
    return """
        SELECT m.closes_at AS occurred_at, 'MONTHLY_AWARD' AS source_type, a.id AS source_id,
               a.household_id
        FROM monthly_awards a
        JOIN household_months m ON m.household_id=a.household_id AND m.month=a.month
        WHERE a.user_id=? AND a.award_key='%s'
        """
        .formatted(awardKey);
  }

  /**
   * Each earning family's events, one row per counted event: occurred_at, source_type, source_id,
   * household_id. One {@code ?}: the user id.
   */
  private static final Map<String, String> SOURCES =
      Map.ofEntries(
          // A chore credited to someone who wasn't on it, when somebody else was (a help; being
          // credited on your own shared chore isn't one). Each credited person has their own row.
          Map.entry(
              "takeovers",
              """
          SELECT e.occurred_at, 'PROGRESS_EVENT' AS source_type, e.id AS source_id, e.household_id
          FROM progress_events e
          WHERE e.user_id=? AND e.event_type='CHORE_COMPLETED'
            AND (e.details->>'wasAssigned')::boolean IS FALSE
            AND jsonb_array_length(COALESCE(e.details->'assigneeIds', '[]'::jsonb)) > 0
          """),
          Map.entry(
              "clutch_saves",
              """
          SELECT e.occurred_at, 'PROGRESS_EVENT' AS source_type, e.id AS source_id, e.household_id
          FROM progress_events e
          WHERE e.user_id=? AND e.event_type='CLUTCH_SAVE'
          """),
          // Done at least 12 hours before the deadline (chores with no deadline never count).
          Map.entry(
              "early_bird",
              """
          SELECT e.occurred_at, 'PROGRESS_EVENT' AS source_type, e.id AS source_id, e.household_id
          FROM progress_events e
          WHERE e.user_id=? AND e.event_type='CHORE_COMPLETED'
            AND e.details->>'dueAt' IS NOT NULL
            AND e.occurred_at <= (e.details->>'dueAt')::timestamptz - INTERVAL '12 hours'
          """),
          // A personal perfect week: something counted, all of it done, nothing late.
          // Read through their memberships (every result has one): weekly_results has no index that
          // starts with the person, so by user_id alone every household's weeks are read.
          Map.entry(
              "flawless",
              """
          SELECT w.closes_at AS occurred_at, 'WEEKLY_RESULT' AS source_type, r.id AS source_id,
                 r.household_id
          FROM household_memberships m
          JOIN weekly_results r ON r.household_id=m.household_id AND r.user_id=m.user_id
          JOIN household_weeks w ON w.household_id=r.household_id AND w.week_start=r.week_start
          WHERE m.user_id=? AND r.outcome='CLEAN' AND r.counted > 0 AND r.on_time = r.counted
          """),
          // A clean week that brings the streak to 3 after an earlier week broke a running streak.
          Map.entry(
              "comeback_kid",
              """
          WITH results AS (
              SELECT r.id, r.household_id, r.week_start, r.outcome, r.streak_after,
                     LAG(r.streak_after) OVER (PARTITION BY r.household_id ORDER BY r.week_start)
                         AS previous_streak
              FROM household_memberships m
              JOIN weekly_results r ON r.household_id=m.household_id AND r.user_id=m.user_id
              WHERE m.user_id=?)
          SELECT w.closes_at AS occurred_at, 'WEEKLY_RESULT' AS source_type, r.id AS source_id,
                 r.household_id
          FROM results r
          JOIN household_weeks w ON w.household_id=r.household_id AND w.week_start=r.week_start
          WHERE r.outcome='CLEAN' AND r.streak_after=3
            AND EXISTS (SELECT 1 FROM results b
                        WHERE b.household_id=r.household_id AND b.week_start < r.week_start
                          AND b.outcome='MISSED' AND b.previous_streak > 0)
          """),
          // Thanks (phase 7): every sticker received, and every sticker sent (one per chore or fix
          // thanked, however many people it went to).
          Map.entry(
              "thanks_received",
              """
          SELECT t.created_at AS occurred_at, 'THANKS' AS source_type, t.id AS source_id,
                 t.household_id
          FROM thanks t WHERE t.recipient_user_id=?
          """),
          Map.entry(
              "thanks_given",
              """
          SELECT t.created_at AS occurred_at, 'THANKS' AS source_type, t.id AS source_id,
                 t.household_id
          FROM (SELECT DISTINCT ON (t.source_type, t.source_id) t.*
                FROM thanks t WHERE t.sender_user_id=?
                ORDER BY t.source_type, t.source_id, t.created_at, t.id) t
          """),
          // Monthly wall wins (MonthCloseService): one row per month won.
          Map.entry(MonthRules.MVP, monthlyWins(MonthRules.MVP)),
          Map.entry(MonthRules.MOST_RELIABLE, monthlyWins(MonthRules.MOST_RELIABLE)),
          Map.entry(MonthRules.BEST_TEAMMATE, monthlyWins(MonthRules.BEST_TEAMMATE)),
          // Quests: every quest finished (QuestService).
          Map.entry(
              QuestService.MEDAL,
              """
          SELECT q.completed_at AS occurred_at, 'QUEST' AS source_type, q.id AS source_id,
                 q.household_id
          FROM quests q WHERE q.user_id=? AND q.status='DONE'
          """));

  static {
    for (BadgeCatalog.Family family : BadgeCatalog.FAMILIES) {
      if (family.earnsNow() != SOURCES.containsKey(family.key())) {
        throw new IllegalStateException("Badge family without a source: " + family.key());
      }
    }
  }

  private static final Logger log = LoggerFactory.getLogger(BadgeService.class);

  private final JdbcTemplate jdbc;
  private final TransactionTemplate newTransaction;

  public BadgeService(JdbcTemplate jdbc, PlatformTransactionManager transactionManager) {
    this.jdbc = jdbc;
    this.newTransaction = new TransactionTemplate(transactionManager);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * {@link #sync} in its own transaction, committed before this returns, for a request that then
   * reads awards: a failure is logged and the request goes on with what is already awarded, and the
   * new award keys aren't held locked for the rest of the request. Call it before the caller's
   * transaction takes any lock, since the two transactions run side by side. Returns false when
   * awarding failed.
   */
  public boolean syncQuietly(UUID userId) {
    try {
      newTransaction.executeWithoutResult(status -> sync(userId));
      return true;
    } catch (RuntimeException exception) {
      log.warn("Medal awarding failed: {}", exception.getClass().getSimpleName());
      log.debug("Medal awarding failure for user {}", userId, exception);
      return false;
    }
  }

  /** One earned tier. */
  public record Award(String key, int tier, OffsetDateTime earnedAt) {}

  /**
   * A family's state for a user.
   *
   * @param count events counted so far (0 for a family that earns nothing yet)
   * @param tier the highest tier awarded (0 for none)
   */
  public record FamilyState(
      BadgeCatalog.Family family, long count, int tier, OffsetDateTime earnedAt) {}

  /**
   * Awards every tier the user has reached and not yet been awarded, and moves an award back to an
   * earlier crossing. Returns how many were added. Joins the caller's transaction.
   */
  @Transactional
  public int sync(UUID userId) {
    lockUser(userId);
    int inserted = 0;
    for (BadgeCatalog.Family family : BadgeCatalog.FAMILIES) {
      if (!family.earnsNow()) {
        continue;
      }
      Integer[] thresholds =
          family.tiers().stream().map(BadgeCatalog.Tier::threshold).toArray(Integer[]::new);
      List<Crossing> crossings = crossings(family.key(), userId, thresholds);
      for (BadgeCatalog.Tier tier : family.tiers()) {
        for (Crossing crossing : crossings) {
          if (crossing.n() == tier.threshold()) {
            // A late-scored event can turn out to be an earlier crossing than the one awarded:
            // move the award back to it (never forward, never revoked). xmax is 0 only on insert;
            // a row that is already awarded and no earlier returns nothing.
            List<Boolean> written =
                jdbc.queryForList(
                    """
                            INSERT INTO badge_awards
                                (user_id, badge_key, tier, earned_at, source_type, source_id,
                                 household_id)
                            VALUES (?, ?, ?, ?, ?, ?, ?)
                            ON CONFLICT (user_id, badge_key, tier) DO UPDATE
                                SET earned_at=EXCLUDED.earned_at,
                                    source_type=EXCLUDED.source_type,
                                    source_id=EXCLUDED.source_id,
                                    household_id=EXCLUDED.household_id
                                WHERE badge_awards.earned_at > EXCLUDED.earned_at
                            RETURNING xmax = 0
                            """,
                    Boolean.class,
                    userId,
                    family.key(),
                    tier.tier(),
                    crossing.occurredAt(),
                    crossing.sourceType(),
                    crossing.sourceId(),
                    crossing.householdId());
            if (written.contains(Boolean.TRUE)) {
              inserted++;
            }
          }
        }
      }
    }
    return inserted;
  }

  /**
   * Brings the user's awards from {@code householdId} back in line with their events after some
   * were taken away there (undoing a completion is the one path that does): such a tier whose
   * threshold the count no longer reaches is removed, and a kept one whose crossing is now another
   * event points at that one. Awards earned in other households are never touched (one may outlive
   * a deleted household's events). Then {@link #sync}. Catalog then tier order, like sync, so the
   * two can't deadlock. Joins the caller's transaction. Returns how many awards were removed.
   */
  @Transactional
  public int reconcile(UUID userId, UUID householdId) {
    lockUser(userId);
    int removed = 0;
    for (BadgeCatalog.Family family : BadgeCatalog.FAMILIES) {
      if (!family.earnsNow()) {
        continue;
      }
      Integer[] thresholds =
          family.tiers().stream().map(BadgeCatalog.Tier::threshold).toArray(Integer[]::new);
      Map<Integer, Crossing> byThreshold = new HashMap<>();
      for (Crossing crossing : crossings(family.key(), userId, thresholds)) {
        byThreshold.put(crossing.n(), crossing);
      }
      for (BadgeCatalog.Tier tier : family.tiers()) {
        Crossing crossing = byThreshold.get(tier.threshold());
        if (crossing == null) {
          removed +=
              jdbc.update(
                  """
                      DELETE FROM badge_awards
                      WHERE user_id=? AND badge_key=? AND tier=? AND household_id=?
                      """,
                  userId,
                  family.key(),
                  tier.tier(),
                  householdId);
          continue;
        }
        jdbc.update(
            """
                UPDATE badge_awards
                SET earned_at=?, source_type=?, source_id=?, household_id=?
                WHERE user_id=? AND badge_key=? AND tier=? AND household_id=?
                  AND (source_id IS DISTINCT FROM ? OR earned_at IS DISTINCT FROM ?)
                """,
            crossing.occurredAt(),
            crossing.sourceType(),
            crossing.sourceId(),
            crossing.householdId(),
            userId,
            family.key(),
            tier.tier(),
            householdId,
            crossing.sourceId(),
            crossing.occurredAt());
      }
    }
    sync(userId);
    return removed;
  }

  /**
   * Serialises {@link #sync} and {@link #reconcile} for one user until the transaction ends, taken
   * before either reads the crossings. A sync that read events an undo then took away commits
   * before the reconcile after that undo reads them, so the reconcile removes what it wrote; a sync
   * that starts after the undo commits never sees them. Each transaction locks one user (taking it
   * again in the same transaction is a no-op), and nothing waits on another lock while holding it
   * except the badge_awards rows, so it can't deadlock.
   */
  private void lockUser(UUID userId) {
    jdbc.query(
        "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))", rs -> {}, "badges:" + userId);
  }

  /**
   * {@link #reconcile} in its own transaction, committed before this returns; failures are logged.
   * Run only after an undo commits (an AFTER_COMMIT listener): with {@link #lockUser}, a {@link
   * #sync} that read the undone events just before has committed by the time this reads them.
   */
  public void reconcileQuietly(UUID userId, UUID householdId) {
    try {
      newTransaction.executeWithoutResult(status -> reconcile(userId, householdId));
    } catch (RuntimeException exception) {
      log.warn("Medal reconcile failed: {}", exception.getClass().getSimpleName());
      log.debug("Medal reconcile failure for user {}", userId, exception);
    }
  }

  /**
   * {@link #sync} for everyone credited with {@code completionId}, in user id order (the order
   * every sync takes its locks in); 0 when it is gone. Joins the caller's transaction.
   */
  @Transactional
  public int syncCredited(UUID completionId) {
    List<UUID> users =
        jdbc.queryForList(
            "SELECT user_id FROM completion_credits WHERE completion_id=? ORDER BY user_id",
            UUID.class,
            completionId);
    int awarded = 0;
    for (UUID user : users) {
      awarded += sync(user);
    }
    return awarded;
  }

  /** Every family's count and highest awarded tier for the user, in catalog order. */
  @Transactional(readOnly = true)
  public List<FamilyState> states(UUID userId) {
    Map<String, Award> best = new HashMap<>();
    for (Award award : awards(userId)) {
      best.merge(award.key(), award, (a, b) -> a.tier() >= b.tier() ? a : b);
    }
    List<FamilyState> states = new ArrayList<>();
    for (BadgeCatalog.Family family : BadgeCatalog.FAMILIES) {
      long count = family.earnsNow() ? count(family.key(), userId) : 0;
      Award award = best.get(family.key());
      states.add(
          new FamilyState(
              family,
              count,
              award == null ? 0 : award.tier(),
              award == null ? null : award.earnedAt()));
    }
    return states;
  }

  /** One family's count and highest awarded tier for the user. */
  @Transactional(readOnly = true)
  public FamilyState state(String key, UUID userId) {
    BadgeCatalog.Family family = BadgeCatalog.family(key);
    Integer tier =
        jdbc.queryForObject(
            "SELECT COALESCE(MAX(tier), 0) FROM badge_awards WHERE user_id=? AND badge_key=?",
            Integer.class,
            userId,
            key);
    OffsetDateTime earnedAt =
        jdbc.queryForObject(
            "SELECT MAX(earned_at) FROM badge_awards WHERE user_id=? AND badge_key=?",
            OffsetDateTime.class,
            userId,
            key);
    return new FamilyState(
        family, family.earnsNow() ? count(key, userId) : 0, tier == null ? 0 : tier, earnedAt);
  }

  /** Every tier the user has been awarded, oldest first. Unknown keys are skipped. */
  @Transactional(readOnly = true)
  public List<Award> awards(UUID userId) {
    return awards(List.of(userId)).getOrDefault(userId, List.of());
  }

  /** The same for several users at once; a user without any isn't in the map. */
  @Transactional(readOnly = true)
  public Map<UUID, List<Award>> awards(List<UUID> userIds) {
    Map<UUID, List<Award>> awards = new HashMap<>();
    jdbc.query(
        """
            SELECT user_id, badge_key, tier, earned_at FROM badge_awards
            WHERE user_id = ANY (?) ORDER BY earned_at, badge_key, tier
            """,
        rs -> {
          Award award =
              new Award(
                  rs.getString("badge_key"),
                  rs.getInt("tier"),
                  rs.getObject("earned_at", OffsetDateTime.class));
          BadgeCatalog.Family family = BadgeCatalog.family(award.key());
          if (family != null && award.tier() <= family.maxTier()) {
            awards
                .computeIfAbsent(rs.getObject("user_id", UUID.class), id -> new ArrayList<>())
                .add(award);
          }
        },
        (Object) userIds.toArray(UUID[]::new));
    return awards;
  }

  /**
   * How rare an earned tier is, higher being rarer: mostly how far up its family it is, then how
   * slowly the family can be earned (at most one a month for wall awards, one a week for weekly
   * medals, several a week for chore medals), then the threshold. So "Flawless ×5" outranks "Backup
   * Hero", and any top tier outranks any middle one.
   */
  public static double rarity(BadgeCatalog.Family family, int tier) {
    double pace = family.award() ? 8 : WEEKLY_FAMILIES.contains(family.key()) ? 5 : 0;
    return 100.0 * tier / family.maxTier() + pace + Math.log10(family.tier(tier).threshold());
  }

  private static final java.util.Set<String> WEEKLY_FAMILIES =
      java.util.Set.of("flawless", "comeback_kid");

  private long count(String key, UUID userId) {
    Long count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM (" + SOURCES.get(key) + ") source", Long.class, userId);
    return count == null ? 0 : count;
  }

  /** The events that are the n-th for each threshold n, oldest first. */
  private List<Crossing> crossings(String key, UUID userId, Integer[] thresholds) {
    return jdbc.query(
        con -> {
          var statement =
              con.prepareStatement(
                  "WITH source AS ("
                      + SOURCES.get(key)
                      + """
                      ), numbered AS (
                          SELECT occurred_at, source_type, source_id, household_id,
                                 ROW_NUMBER() OVER (ORDER BY occurred_at, source_id) AS n
                          FROM source)
                      SELECT n, occurred_at, source_type, source_id, household_id FROM numbered
                      WHERE n = ANY (?)
                      """);
          statement.setObject(1, userId);
          statement.setArray(2, con.createArrayOf("integer", thresholds));
          return statement;
        },
        (rs, row) ->
            new Crossing(
                rs.getInt("n"),
                rs.getObject("occurred_at", OffsetDateTime.class),
                rs.getString("source_type"),
                rs.getObject("source_id", UUID.class),
                rs.getObject("household_id", UUID.class)));
  }

  private record Crossing(
      int n, OffsetDateTime occurredAt, String sourceType, UUID sourceId, UUID householdId) {}
}
