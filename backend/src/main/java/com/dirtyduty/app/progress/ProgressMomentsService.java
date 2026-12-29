package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse.LevelUp;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse.MedalUnlocked;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse.NextMedal;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse.OrbUnlocked;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse.ProgressMoment;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Progress moments (quest-done toasts, streak orb unlocks, medal unlocks, level-ups, rank-ups),
 * derived from "seen" marks rather than stored events. A moment is whatever the member has now that
 * is past their seen mark; an ack moves the mark forward. Marks only increase (GREATEST), and the
 * first request sets them to the present so nobody gets a backlog when Progress is switched on.
 *
 * <p>Lock order, in both the request and the ack: new badge_awards keys (the request's award sync),
 * then progress_seen (the user's row), then progress_badge_seen (the user's rows, in badge key
 * order), then member_progress, then quests (the user's rows, in id order).
 */
@Service
public class ProgressMomentsService {
  static final String ORB_UNLOCKED = "ORB_UNLOCKED";
  static final String LEVEL_UP = "LEVEL_UP";
  static final String RANK_UP = "RANK_UP";
  static final String MEDAL_UNLOCKED = "MEDAL_UNLOCKED";
  static final String QUEST_DONE = "QUEST_DONE";

  /** More keys than any client sends in one ack; the rest are ignored. */
  static final int MAX_ACK_KEYS = 20;

  private static final Pattern LEVEL_KEY = Pattern.compile("level:(\\d{1,2})");
  private static final Pattern ORB_KEY = Pattern.compile("orb:(\\d{4}-\\d{2}-\\d{2})");
  private static final Pattern MEDAL_KEY = Pattern.compile("medal:([a-z][a-z_]{0,39}):([1-5])");
  private static final Pattern QUEST_KEY =
      Pattern.compile("quest:([0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12})");

  private final JdbcTemplate jdbc;
  private final ProgressService progressService;
  private final BadgeService badgeService;
  private final QuestService questService;
  private final TransactionTemplate transaction;
  private final Clock clock;

  public ProgressMomentsService(
      JdbcTemplate jdbc,
      ProgressService progressService,
      BadgeService badgeService,
      QuestService questService,
      PlatformTransactionManager transactionManager,
      Clock clock) {
    this.jdbc = jdbc;
    this.progressService = progressService;
    this.badgeService = badgeService;
    this.questService = questService;
    this.transaction = new TransactionTemplate(transactionManager);
    this.clock = clock;
  }

  public ProgressMomentsResponse moments(UUID householdId, Authentication authentication) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    LocalDate weekStart = ProgressWeeks.openWeek(clock.instant(), zone);

    // Settle quests and award whatever the user has reached first (each in its own transaction),
    // so a quest toast or a medal shows on the next refresh even if a listener failed. Only then
    // this request's own transaction, so it never holds one connection while it waits for another.
    questService.settleQuietly(householdId, userId);
    boolean synced = badgeService.syncQuietly(userId);
    return transaction.execute(
        status -> unseenMoments(householdId, userId, zone, weekStart, synced));
  }

  /** The moments past the member's seen marks, in the same lock order as ack. */
  private ProgressMomentsResponse unseenMoments(
      UUID householdId, UUID userId, ZoneId zone, LocalDate weekStart, boolean synced) {
    LevelUp level = levelMoment(householdId, userId, weekStart);
    List<MedalUnlocked> medals = medalMoments(userId, synced);
    OrbUnlocked orb = orbMoment(householdId, userId, weekStart);
    List<ProgressMoment> moments =
        new ArrayList<>(questService.doneMoments(householdId, userId, zone));
    if (orb != null) {
      moments.add(orb);
    }
    moments.addAll(medals);
    if (level != null) {
      moments.add(level);
    }
    return new ProgressMomentsResponse(moments);
  }

  /** Moves the seen marks forward for the keys given; unknown or malformed keys are ignored. */
  @Transactional
  public void ack(UUID householdId, Authentication authentication, List<String> keys) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    progressService.requireEnabled(householdId);
    applyKeys(householdId, userId, keys);
  }

  /**
   * Moves the marks for {@code keys} forward, in the lock order: progress_seen, progress_badge_seen
   * (in badge key order), member_progress. Runs in the caller's transaction.
   */
  private void applyKeys(UUID householdId, UUID userId, List<String> keys) {
    if (keys == null) {
      return;
    }
    Integer level = null;
    LocalDate orbWeek = null;
    // Sorted by badge key, so concurrent acks lock the seen rows in the same order.
    Map<String, Integer> medalTiers = new TreeMap<>();
    List<UUID> quests = new ArrayList<>();
    for (String key : keys.stream().limit(MAX_ACK_KEYS).toList()) {
      if (key == null) {
        continue;
      }
      Matcher levelKey = LEVEL_KEY.matcher(key);
      Matcher orbKey = ORB_KEY.matcher(key);
      Matcher medalKey = MEDAL_KEY.matcher(key);
      Matcher questKey = QUEST_KEY.matcher(key);
      if (questKey.matches()) {
        quests.add(UUID.fromString(questKey.group(1)));
      } else if (medalKey.matches()) {
        if (BadgeCatalog.family(medalKey.group(1)) != null) {
          medalTiers.merge(medalKey.group(1), Integer.parseInt(medalKey.group(2)), Math::max);
        }
      } else if (levelKey.matches()) {
        int n = Integer.parseInt(levelKey.group(1));
        if (n >= 1 && n <= ProgressLevels.MAX_LEVEL) {
          level = level == null ? n : Math.max(level, n);
        }
      } else if (orbKey.matches()) {
        try {
          LocalDate week = LocalDate.parse(orbKey.group(1));
          orbWeek = orbWeek == null || week.isAfter(orbWeek) ? week : orbWeek;
        } catch (DateTimeParseException ignored) {
          // Not a real date: ignored like any other malformed key.
        }
      }
    }
    if (level != null) {
      // Never past the level actually reached.
      int seen = Math.min(level, ProgressLevels.levelFor(totalPoints(userId)));
      jdbc.update(
          """
              INSERT INTO progress_seen (user_id, seen_level) VALUES (?, ?)
              ON CONFLICT (user_id) DO UPDATE
                  SET seen_level = GREATEST(progress_seen.seen_level, EXCLUDED.seen_level),
                      updated_at = NOW()
              """,
          userId,
          seen);
    }
    for (Map.Entry<String, Integer> medal : medalTiers.entrySet()) {
      // Never past the tier actually awarded; nothing for a medal not awarded at all.
      jdbc.update(
          """
              INSERT INTO progress_badge_seen (user_id, badge_key, seen_tier)
              SELECT ?, ?, LEAST(?, MAX(tier)) FROM badge_awards WHERE user_id=? AND badge_key=?
              HAVING MAX(tier) IS NOT NULL
              ON CONFLICT (user_id, badge_key) DO UPDATE
                  SET seen_tier = GREATEST(progress_badge_seen.seen_tier, EXCLUDED.seen_tier),
                      updated_at = NOW()
              """,
          userId,
          medal.getKey(),
          medal.getValue(),
          userId,
          medal.getKey());
    }
    if (orbWeek != null) {
      LocalDate latest = latestClosedWeek(householdId, userId);
      if (latest != null) {
        LocalDate seen = orbWeek.isAfter(latest) ? latest : orbWeek;
        // GREATEST ignores NULL, so an unset mark simply takes the acked week.
        jdbc.update(
            """
                UPDATE member_progress SET seen_orb_week = GREATEST(seen_orb_week, ?)
                WHERE household_id=? AND user_id=?
                """,
            seen,
            householdId,
            userId);
      }
    }
    if (!quests.isEmpty()) {
      questService.markSeen(householdId, userId, quests);
    }
  }

  /**
   * Marks the Welcome seen and, only in the request that first marks it, moves the moment marks up
   * to what the Welcome showed: {@code keys} are its level and medals, in the ack format
   * ("level:12", "medal:flawless:2"), so a medal or level reached after the Welcome loaded still
   * comes as a moment. The medal baseline is set too (the Welcome was the reveal). {@code week} is
   * the closed week the Welcome covered ({@link #welcomeWeek}): the orb and recap marks go to it,
   * so a week closed after the Welcome loaded still comes as an orb moment and a recap. Without it
   * (an older client) the orb mark takes the latest closed week and the recap mark the last week
   * whose close has passed, and with no keys a new seen row takes the current level. A repeated
   * acknowledgement changes nothing. Same lock order as {@link #ack}: progress_seen,
   * progress_badge_seen (in badge key order), member_progress.
   */
  @Transactional
  public void markWelcomeSeen(UUID householdId, UUID userId, List<String> keys, LocalDate week) {
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    LocalDate weekStart = ProgressWeeks.openWeek(clock.instant(), zone);
    int level = ProgressLevels.levelFor(totalPoints(userId));
    // Two statements rather than one upsert, so only the request that first sets welcome_seen_at
    // goes on to the baselines; a concurrent second request waits on the row and changes nothing.
    int first =
        jdbc.update(
            """
                INSERT INTO progress_seen
                    (user_id, seen_level, welcome_seen_at, badges_baselined_at)
                VALUES (?, ?, NOW(), NOW())
                ON CONFLICT (user_id) DO NOTHING
                """,
            userId,
            Math.min(level, shownLevel(keys, level)));
    if (first == 0) {
      first =
          jdbc.update(
              """
                  UPDATE progress_seen
                  SET welcome_seen_at = NOW(),
                      badges_baselined_at = COALESCE(badges_baselined_at, NOW()),
                      updated_at = NOW()
                  WHERE user_id=? AND welcome_seen_at IS NULL
                  """,
              userId);
    }
    if (first == 0) {
      return;
    }
    // Level and medal keys only, as the Welcome sends: a quest key would lock its quest row before
    // member_progress below, the reverse of an ack's order, and could deadlock with one.
    applyKeys(
        householdId,
        userId,
        keys == null
            ? null
            : keys.stream().filter(key -> key != null && !key.startsWith("quest:")).toList());
    LocalDate latest = latestClosedWeek(householdId, userId);
    LocalDate orbBaseline = latest != null ? latest : weekStart.minusWeeks(2);
    LocalDate recapBaseline = ProgressWeeks.latestClosedWeek(clock.instant(), zone);
    if (week != null) {
      // Never past what has closed: a later week stays a moment and a recap.
      LocalDate shown = ProgressWeeks.mondayOf(week);
      orbBaseline = shown.isBefore(orbBaseline) ? shown : orbBaseline;
      recapBaseline = shown.isBefore(recapBaseline) ? shown : recapBaseline;
    }
    // GREATEST ignores NULL: an unset mark takes the baseline.
    jdbc.update(
        """
            INSERT INTO member_progress (household_id, user_id, seen_orb_week, recap_seen_week)
            VALUES (?, ?, ?, ?)
            ON CONFLICT (household_id, user_id) DO UPDATE
                SET seen_orb_week = GREATEST(member_progress.seen_orb_week, EXCLUDED.seen_orb_week),
                    recap_seen_week =
                        GREATEST(member_progress.recap_seen_week, EXCLUDED.recap_seen_week)
            """,
        householdId,
        userId,
        orbBaseline,
        recapBaseline);
  }

  /**
   * The closed week a Welcome loaded now covers: the member's latest closed week here, or, before
   * they have one, the week before last (the orb baseline a first moments request would take).
   */
  @Transactional(readOnly = true)
  public LocalDate welcomeWeek(UUID householdId, UUID userId, ZoneId zone) {
    LocalDate latest = latestClosedWeek(householdId, userId);
    return latest != null ? latest : ProgressWeeks.openWeek(clock.instant(), zone).minusWeeks(2);
  }

  /** The highest "level:N" in {@code keys}, else {@code fallback}. */
  private static int shownLevel(List<String> keys, int fallback) {
    Integer shown = null;
    for (String key :
        keys == null ? List.<String>of() : keys.stream().limit(MAX_ACK_KEYS).toList()) {
      Matcher match = key == null ? null : LEVEL_KEY.matcher(key);
      if (match != null && match.matches()) {
        int n = Integer.parseInt(match.group(1));
        if (n >= 1 && n <= ProgressLevels.MAX_LEVEL) {
          shown = shown == null ? n : Math.max(shown, n);
        }
      }
    }
    return shown == null ? fallback : shown;
  }

  /**
   * The newest unseen ladder orb, or null. The first request only sets the mark: to the member's
   * latest closed week, or, before they have one, to the week before last (a week that has already
   * closed), so the first orb they earn after that is still shown.
   */
  private OrbUnlocked orbMoment(UUID householdId, UUID userId, LocalDate weekStart) {
    LocalDate latest = latestClosedWeek(householdId, userId);
    LocalDate baseline = latest != null ? latest : weekStart.minusWeeks(2);
    // Creates the member's row if the weekly close hasn't yet (its upsert leaves this column
    // alone), or sets an unset mark. Neither statement locks the row once the mark is set (an
    // ON CONFLICT DO UPDATE would, even with a false WHERE), so a steady-state read takes no lock.
    // Of two concurrent first requests one wins and the other changes nothing.
    int baselined =
        jdbc.update(
            """
                INSERT INTO member_progress (household_id, user_id, seen_orb_week)
                VALUES (?, ?, ?)
                ON CONFLICT (household_id, user_id) DO NOTHING
                """,
            householdId,
            userId,
            baseline);
    if (baselined == 0) {
      baselined =
          jdbc.update(
              """
                  UPDATE member_progress SET seen_orb_week = ?
                  WHERE household_id=? AND user_id=? AND seen_orb_week IS NULL
                  """,
              baseline,
              householdId,
              userId);
    }
    if (baselined > 0 || latest == null) {
      return null;
    }
    LocalDate seen =
        jdbc.queryForObject(
            "SELECT seen_orb_week FROM member_progress WHERE household_id=? AND user_id=?",
            LocalDate.class,
            householdId,
            userId);
    Integer[] ladder = OrbLadder.STEPS.stream().map(OrbLadder.Step::weeks).toArray(Integer[]::new);
    List<OrbUnlocked> found =
        jdbc.query(
            con -> {
              var statement =
                  con.prepareStatement(
                      """
                          SELECT week_start, streak_after, shields_after, previous_shields
                          FROM (SELECT week_start, outcome, streak_after, shields_after,
                                       LAG(shields_after) OVER (ORDER BY week_start)
                                           AS previous_shields
                                FROM weekly_results
                                WHERE household_id=? AND user_id=?) results
                          WHERE week_start > ? AND outcome='CLEAN'
                            AND streak_after = ANY (?)
                          ORDER BY week_start DESC LIMIT 1
                          """);
              statement.setObject(1, householdId);
              statement.setObject(2, userId);
              statement.setObject(3, seen);
              statement.setArray(4, con.createArrayOf("integer", ladder));
              return statement;
            },
            (rs, row) -> {
              LocalDate week = rs.getObject("week_start", LocalDate.class);
              int weeks = rs.getInt("streak_after");
              int shields = rs.getInt("shields_after");
              Integer previous = (Integer) rs.getObject("previous_shields");
              OrbLadder.Step step = OrbLadder.current(weeks);
              OrbLadder.Step next = OrbLadder.next(weeks);
              return new OrbUnlocked(
                  ORB_UNLOCKED,
                  "orb:" + week,
                  step.orb(),
                  weeks,
                  previous == null ? shields > 0 : shields > previous,
                  next == null ? null : next.orb(),
                  next == null ? null : next.weeks() - weeks);
            });
    return found.isEmpty() ? null : found.getFirst();
  }

  /**
   * One moment per medal family whose highest awarded tier is past its seen tier, oldest award
   * first, each showing that highest tier. The first request after this phase only records the
   * awarded tiers as seen (the baseline) and returns none. Runs after {@link #levelMoment}, which
   * has created the user's progress_seen row. While the award sync fails the baseline waits (a
   * baseline missing the awards it couldn't write would show them later as a backlog), and the
   * request returns no medal moments.
   */
  private List<MedalUnlocked> medalMoments(UUID userId, boolean synced) {
    if (!synced
        && Boolean.FALSE.equals(
            jdbc.queryForObject(
                "SELECT badges_baselined_at IS NOT NULL FROM progress_seen WHERE user_id=?",
                Boolean.class,
                userId))) {
      return List.of();
    }
    // Locks the user's progress_seen row only while the baseline is unset: a concurrent first
    // request waits here, then finds the mark set and the baseline rows committed.
    int baselined =
        jdbc.update(
            """
                UPDATE progress_seen SET badges_baselined_at = NOW()
                WHERE user_id=? AND badges_baselined_at IS NULL
                """,
            userId);
    if (baselined > 0) {
      jdbc.update(
          """
              INSERT INTO progress_badge_seen (user_id, badge_key, seen_tier)
              SELECT user_id, badge_key, MAX(tier) FROM badge_awards WHERE user_id=?
              GROUP BY user_id, badge_key ORDER BY badge_key
              ON CONFLICT (user_id, badge_key) DO UPDATE
                  SET seen_tier = GREATEST(progress_badge_seen.seen_tier, EXCLUDED.seen_tier),
                      updated_at = NOW()
              """,
          userId);
      return List.of();
    }
    List<String> unseen =
        jdbc.queryForList(
            """
                SELECT a.badge_key FROM badge_awards a
                LEFT JOIN progress_badge_seen s ON s.user_id=a.user_id AND s.badge_key=a.badge_key
                WHERE a.user_id=?
                GROUP BY a.badge_key, s.seen_tier
                HAVING MAX(a.tier) > COALESCE(s.seen_tier, 0)
                ORDER BY MAX(a.earned_at), a.badge_key
                """,
            String.class,
            userId);
    if (unseen.isEmpty()) {
      return List.of();
    }
    Map<String, BadgeService.FamilyState> states = new TreeMap<>();
    badgeService.states(userId).forEach(state -> states.put(state.family().key(), state));
    List<MedalUnlocked> moments = new ArrayList<>();
    for (String key : unseen) {
      BadgeService.FamilyState state = states.get(key);
      if (state == null || state.tier() == 0) {
        continue; // a key no longer in the catalog
      }
      BadgeCatalog.Family family = state.family();
      BadgeCatalog.Tier next = family.next(state.tier());
      long remaining = next == null ? 0 : Math.max(0, next.threshold() - state.count());
      moments.add(
          new MedalUnlocked(
              MEDAL_UNLOCKED,
              "medal:" + key + ":" + state.tier(),
              key,
              family.name(),
              family.tier(state.tier()).name(),
              family.reasonFor(state.tier()),
              state.tier(),
              family.maxTier(),
              state.count(),
              next == null
                  ? null
                  : new NextMedal(
                      next.name(),
                      remaining + " more " + family.unit(remaining),
                      state.count(),
                      next.threshold())));
    }
    return moments;
  }

  /**
   * A level-up or rank-up past the seen level, or null. The first request records the current level
   * and returns nothing.
   */
  private LevelUp levelMoment(UUID householdId, UUID userId, LocalDate weekStart) {
    long total = totalPoints(userId);
    int level = ProgressLevels.levelFor(total);
    int inserted =
        jdbc.update(
            "INSERT INTO progress_seen (user_id, seen_level) VALUES (?, ?) "
                + "ON CONFLICT (user_id) DO NOTHING",
            userId,
            level);
    if (inserted > 0) {
      return null;
    }
    int seen =
        jdbc.queryForObject(
            "SELECT seen_level FROM progress_seen WHERE user_id=?", Integer.class, userId);
    if (level <= seen) {
      return null;
    }
    ProgressLevels.Rank rank = ProgressLevels.rankFor(level);
    ProgressLevels.Rank previousRank = ProgressLevels.rankFor(seen);
    ProgressLevels.Rank next = ProgressLevels.nextRank(level);
    long pointsThisWeek =
        jdbc.queryForObject(
            """
                SELECT COALESCE(SUM(points), 0) FROM progress_events
                WHERE household_id=? AND user_id=? AND week_start=?
                  AND event_type <> 'QUEST_COMPLETED'
                """,
            Long.class,
            householdId,
            userId,
            weekStart);
    return new LevelUp(
        rank == previousRank ? LEVEL_UP : RANK_UP,
        "level:" + level,
        seen,
        level,
        rank.displayName(),
        previousRank.displayName(),
        next == null
            ? null
            : new ProgressMeResponse.NextRank(next.displayName(), next.firstLevel()),
        ProgressLevels.ringTier(level),
        ProgressLevels.ringTier(seen),
        pointsThisWeek,
        level < ProgressLevels.MAX_LEVEL ? ProgressLevels.pointsToReach(level + 1) - total : null);
  }

  private long totalPoints(UUID userId) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(points), 0) FROM progress_events WHERE user_id=?", Long.class, userId);
  }

  /** The member's latest closed week here (the Monday), or null before their first. */
  private LocalDate latestClosedWeek(UUID householdId, UUID userId) {
    return jdbc.queryForObject(
        "SELECT MAX(week_start) FROM weekly_results WHERE household_id=? AND user_id=?",
        LocalDate.class,
        householdId,
        userId);
  }
}
