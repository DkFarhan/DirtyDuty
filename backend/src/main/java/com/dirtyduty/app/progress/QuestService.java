package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ProgressMomentsResponse;
import com.dirtyduty.app.dto.progress.ProgressQuestsResponse;
import com.dirtyduty.app.dto.progress.ProgressRecapResponse;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Weekly personal quests: generation (at the weekly close for the new week, and lazily on first
 * read), live progress, the one-time payout, expiry, and the reads behind the Quests card, the
 * quest-done toast and the recap.
 *
 * <p>Progress is never stored: it is derived from the ledger (chores, by the week each one counts
 * for), the member's counted chores and the thanks they sent, so it always matches the data. A
 * quest whose progress reaches its target becomes DONE once and pays one QUEST_COMPLETED ledger row
 * (the ledger's unique key on the quest id keeps it to one); undoing a completion can take it back
 * ({@link #revertUnearned}) while its week is open. Quest points count toward the total and the
 * level only; every weekly ranking and "this week" query leaves them out.
 *
 * <p>Every write runs in its own transaction ({@code ...Quietly}), failures only logged, so a quest
 * can never fail a completion, a thanks or a read. Lock order: the household row (FOR KEY SHARE,
 * like scoring, so a household delete can't deadlock with us), then the member's generation lock
 * ({@link ProgressScoringService#questLock}, which scoring shares), then quest rows, then the
 * ledger. Medals are synced afterwards in their own transaction.
 */
@Service
public class QuestService {
  private static final Logger log = LoggerFactory.getLogger(QuestService.class);

  /** How often the quests are made again because a chore was finished at that very moment. */
  private static final int GENERATION_ATTEMPTS = 3;

  static final String QUEST_COMPLETED = "QUEST_COMPLETED";
  static final String QUEST_SOURCE = "QUEST";
  static final String ACTIVE = "ACTIVE";
  static final String DONE = "DONE";
  static final String EXPIRED = "EXPIRED";
  public static final String MEDAL = "quests";

  /** The most quest-done toasts at once. */
  static final int MAX_TOASTS = 3;

  private static final String COLUMNS =
      """
      id, household_id, user_id, week_start, quest_type, params->>'speciality' AS speciality,
      ARRAY(SELECT jsonb_array_elements_text(params->'occurrences')::uuid) AS occurrences,
      target, reward, title, rule, reason, status, completed_at
      """;

  private final JdbcTemplate jdbc;
  private final ProgressService progressService;
  private final ProgressScoringService scoringService;
  private final WeekSnapshotReader weekSnapshots;
  private final OccurrenceCredits occurrenceCredits;
  private final TitleService titleService;
  private final BadgeService badgeService;
  private final TransactionTemplate newTransaction;
  private final TransactionTemplate readOnly;
  private final Clock clock;

  public QuestService(
      JdbcTemplate jdbc,
      ProgressService progressService,
      ProgressScoringService scoringService,
      WeekSnapshotReader weekSnapshots,
      OccurrenceCredits occurrenceCredits,
      TitleService titleService,
      BadgeService badgeService,
      PlatformTransactionManager transactionManager,
      Clock clock) {
    this.jdbc = jdbc;
    this.progressService = progressService;
    this.scoringService = scoringService;
    this.weekSnapshots = weekSnapshots;
    this.occurrenceCredits = occurrenceCredits;
    this.titleService = titleService;
    this.badgeService = badgeService;
    this.newTransaction = new TransactionTemplate(transactionManager);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.readOnly = new TransactionTemplate(transactionManager);
    this.readOnly.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.readOnly.setReadOnly(true);
    this.clock = clock;
  }

  /**
   * A stored quest.
   *
   * @param occurrences a CLEAN_SWEEP's chores as generated; empty for other types (and for a clean
   *     sweep stored before the set was kept)
   */
  record Quest(
      UUID id,
      UUID householdId,
      UUID userId,
      LocalDate weekStart,
      QuestRules.Type type,
      String speciality,
      List<UUID> occurrences,
      int target,
      int reward,
      String title,
      String rule,
      String reason,
      String status,
      OffsetDateTime completedAt) {

    Map<String, String> params() {
      return speciality == null ? Map.of() : Map.of("speciality", speciality);
    }
  }

  // ---- Endpoint ------------------------------------------------------------------------------

  /** The Quests card: generates the week's quests if missing and settles them first. */
  public ProgressQuestsResponse quests(UUID householdId, Authentication authentication) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    ensureQuietly(householdId, userId);
    settleQuietly(householdId, userId);
    return readOnly.execute(status -> view(householdId, userId, zone));
  }

  private ProgressQuestsResponse view(UUID householdId, UUID userId, ZoneId zone) {
    Instant now = clock.instant();
    LocalDate week = ProgressWeeks.openWeek(now, zone);
    List<Quest> stored = questsOf(householdId, userId, week);
    Progress progress = new Progress(householdId, userId, zone, week);
    List<ProgressQuestsResponse.Quest> quests = new ArrayList<>();
    int done = 0;
    int earned = 0;
    int available = 0;
    ProgressQuestsResponse.Quest nudge = null;
    for (Quest quest : stored) {
      // A finished quest keeps the target it was finished at; otherwise the live one (a clean
      // sweep's drops with each of its chores skipped), unless nothing is left of it.
      int live = DONE.equals(quest.status()) ? 0 : progress.target(quest);
      int target = live > 0 ? live : quest.target();
      int value = DONE.equals(quest.status()) ? target : Math.min(target, progress.of(quest));
      ProgressQuestsResponse.Quest item =
          new ProgressQuestsResponse.Quest(
              quest.id(),
              quest.type().name(),
              quest.title(),
              quest.rule(),
              quest.reason(),
              target,
              value,
              quest.reward(),
              quest.status(),
              quest.completedAt(),
              QuestRules.icon(quest.type(), quest.params()));
      quests.add(item);
      available += quest.reward();
      if (DONE.equals(quest.status())) {
        done++;
        earned += quest.reward();
      } else if (ACTIVE.equals(quest.status())
          && live > 0
          && (nudge == null || remaining(item) < remaining(nudge))) {
        nudge = item;
      }
    }
    return new ProgressQuestsResponse(
        week,
        quests,
        new ProgressQuestsResponse.Summary(done, quests.size(), earned, available),
        nudge,
        medal(userId));
  }

  private static int remaining(ProgressQuestsResponse.Quest quest) {
    return quest.target() - quest.progress();
  }

  private ProgressQuestsResponse.Medal medal(UUID userId) {
    BadgeService.FamilyState state = badgeService.state(MEDAL, userId);
    BadgeCatalog.Family family = state.family();
    BadgeCatalog.Tier next = family.next(state.tier());
    BadgeCatalog.Tier shown = next != null ? next : family.tier(family.maxTier());
    return new ProgressQuestsResponse.Medal(
        shown.name(), state.count(), shown.threshold(), state.tier(), family.maxTier());
  }

  // ---- Generation ----------------------------------------------------------------------------

  /**
   * {@link #ensure} in its own transaction, once the member's finished chores have their points, so
   * that no quest starts already reached; a failure is logged and the caller goes on.
   */
  public void ensureQuietly(UUID householdId, UUID userId) {
    try {
      for (int attempt = 1; attempt <= GENERATION_ATTEMPTS; attempt++) {
        scoreFinished(householdId, userId);
        boolean last = attempt == GENERATION_ATTEMPTS;
        if (Boolean.TRUE.equals(
            newTransaction.execute(status -> ensure(householdId, userId, last)))) {
          return;
        }
      }
    } catch (RuntimeException exception) {
      log.warn("Quest generation failed: {}", exception.getClass().getSimpleName());
      log.debug("Quest generation failure for user {}", userId, exception);
    }
  }

  /**
   * Generates the member's quests for the week now open, unless they already have some. The inputs
   * are read without locks; only the re-check and the inserts run under the household row (FOR KEY
   * SHARE) and the member's generation lock, so a second caller waits briefly and then finds them
   * (the unique key backs it up), and the weekly close's FOR UPDATE never waits on the reads. Only
   * when a quest was reached in between are they read once more, under the locks. When the week
   * closed while this waited, it starts over for the new one. Nothing while Progress is off, for a
   * member who isn't active, or with no counted chores (a later read tries again, so chores added
   * mid-week still bring quests).
   *
   * @param evenUnscored store them although a finished chore still has no points (one that can't be
   *     scored must not hold the quests back)
   * @return false when nothing was stored and it should be tried again: such a chore turned up
   *     (score it first), or another week is open now
   */
  private boolean ensure(UUID householdId, UUID userId, boolean evenUnscored) {
    List<Map<String, Object>> households =
        jdbc.queryForList(
            "SELECT timezone, progress_enabled FROM households WHERE id=?", householdId);
    if (households.isEmpty()
        || !Boolean.TRUE.equals(households.getFirst().get("progress_enabled"))) {
      return true;
    }
    ZoneId zone = ProgressScoringService.zone((String) households.getFirst().get("timezone"));
    Instant now = clock.instant();
    LocalDate week = ProgressWeeks.openWeek(now, zone);
    if (hasQuests(householdId, userId, week)) {
      return true;
    }
    List<QuestRules.Candidate> picked = pick(householdId, userId, zone, week, now);
    if (picked.isEmpty()) {
      return true;
    }
    // Now the locks: the household row first (as every household write), then the member's.
    if (jdbc.queryForList(
            "SELECT id FROM households WHERE id=? FOR KEY SHARE", UUID.class, householdId)
        .isEmpty()) {
      return true;
    }
    jdbc.query(
        "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
        rs -> {},
        ProgressScoringService.questLock(householdId, userId, week));
    // The wait may have been long. From here on the week can't be closed until these are stored.
    if (!ProgressWeeks.openWeek(clock.instant(), zone).equals(week)) {
      return false;
    }
    if (hasQuests(householdId, userId, week)) {
      return true;
    }
    // Finished while this waited, and its points still on their way: they would reach a quest right
    // after it is stored. No chore can be finished any more until this is over.
    if (!evenUnscored && !unscored(householdId, userId, zone, week).isEmpty()) {
      return false;
    }
    // Something may have been scored since the read above, but nothing more until these quests are
    // stored: a quest it reaches gets a higher target or gives way to another one.
    if (!allOpen(picked, householdId, userId, zone, week)) {
      picked = pick(householdId, userId, zone, week, now);
    }
    for (QuestRules.Candidate quest : picked) {
      jdbc.update(
          """
              INSERT INTO quests
                  (household_id, user_id, week_start, quest_type, params, target, reward, title,
                   rule, reason)
              VALUES (?, ?, ?, ?,
                      jsonb_strip_nulls(jsonb_build_object(
                          'speciality', ?::text,
                          'occurrences', to_jsonb(CAST(? AS uuid[])))),
                      ?, ?, ?, ?, ?)
              ON CONFLICT (household_id, user_id, week_start, quest_type) DO NOTHING
              """,
          householdId,
          userId,
          week,
          quest.type().name(),
          quest.params().get("speciality"),
          quest.occurrences().isEmpty() ? null : ThanksService.uuidArray(quest.occurrences()),
          quest.target(),
          quest.reward(),
          quest.title(),
          quest.rule(),
          quest.reason());
    }
    return true;
  }

  /**
   * The member's finished chores of the open week that have no points yet get them now, if the
   * week's quests are still to come. One transaction each: a chore that can't be scored holds back
   * neither the others nor the quests.
   */
  private void scoreFinished(UUID householdId, UUID userId) {
    List<String> zones =
        jdbc.queryForList(
            "SELECT timezone FROM households WHERE id=? AND progress_enabled",
            String.class,
            householdId);
    if (zones.isEmpty()) {
      return;
    }
    ZoneId zone = ProgressScoringService.zone(zones.getFirst());
    LocalDate week = ProgressWeeks.openWeek(clock.instant(), zone);
    if (hasQuests(householdId, userId, week)) {
      return;
    }
    unscored(householdId, userId, zone, week).forEach(this::scoreQuietly);
  }

  /** The member's finished chores of this week that have no points yet, the oldest first. */
  private List<UUID> unscored(UUID householdId, UUID userId, ZoneId zone, LocalDate week) {
    return jdbc.queryForList(
        """
                SELECT c.id FROM chore_completions c
                JOIN completion_credits mine ON mine.completion_id=c.id AND mine.user_id=?
                WHERE c.household_id=? AND c.completed_at>=? AND c.completed_at<? AND
                """
            + ProgressScoringService.UNSCORED
            + " ORDER BY c.completed_at, c.id",
        UUID.class,
        userId,
        householdId,
        utc(ProgressWeeks.opensAt(week, zone)),
        utc(ProgressWeeks.closesAt(week, zone)));
  }

  private void scoreQuietly(UUID completionId) {
    try {
      newTransaction.executeWithoutResult(status -> scoringService.scoreCompletion(completionId));
    } catch (RuntimeException exception) {
      log.warn("Scoring before quests failed: {}", exception.getClass().getSimpleName());
      log.debug("Scoring failure for completion {}", completionId, exception);
    }
  }

  /** Whether there is still something to do for each of these quests. */
  private boolean allOpen(
      List<QuestRules.Candidate> quests,
      UUID householdId,
      UUID userId,
      ZoneId zone,
      LocalDate week) {
    Progress progress = new Progress(householdId, userId, zone, week);
    return quests.stream()
        .noneMatch(
            quest ->
                QuestRules.met(quest, progress.credits(), progress.thanked(), zone)
                    || nothingLeft(quest));
  }

  /** The quests for the member's week as it is now; none for a member who isn't active. */
  private List<QuestRules.Candidate> pick(
      UUID householdId, UUID userId, ZoneId zone, LocalDate week, Instant now) {
    List<OffsetDateTime> joined =
        jdbc.queryForList(
            """
                SELECT COALESCE(joined_at, created_at) FROM household_memberships
                WHERE household_id=? AND user_id=? AND status='ACTIVE'
                """,
            OffsetDateTime.class,
            householdId,
            userId);
    if (joined.isEmpty()) {
      return List.of();
    }
    // Credits first, then the chores, both up to the week's close (not this server's "now": a
    // completion is stamped by its own clock): anything the credit read saw is committed and done
    // in the chores too, never open and credited at once; one finished in between is done but
    // not yet credited (a lower, still reachable target). Never counted twice.
    Instant closes = ProgressWeeks.closesAt(week, zone);
    List<QuestRules.Credit> credits = credits(householdId, userId, week, closes);
    List<WeekSnapshotReader.CountedChore> counted =
        weekSnapshots.memberChores(householdId, userId, zone, week, closes);
    // Joined mid-week: only what is still planned from the day they joined.
    Instant joinedAt = joined.getFirst() == null ? null : joined.getFirst().toInstant();
    if (joinedAt != null && joinedAt.isAfter(ProgressWeeks.opensAt(week, zone))) {
      LocalDate joinDay = joinedAt.atZone(zone).toLocalDate();
      counted = counted.stream().filter(c -> c.open() && !c.dueDate().isBefore(joinDay)).toList();
    }
    if (counted.isEmpty()) {
      return List.of();
    }

    List<QuestRules.Chore> chores =
        counted.stream()
            .map(
                c ->
                    new QuestRules.Chore(
                        c.assignmentId(),
                        SpecialityCatalog.match(c.title(), c.category()),
                        c.dueAt() == null ? null : c.dueAt().toInstant(),
                        c.dueDate(),
                        c.open()))
            .toList();
    int housemates =
        jdbc.queryForObject(
            """
                SELECT COUNT(*) FROM household_memberships
                WHERE household_id=? AND status='ACTIVE' AND user_id<>?
                """,
            Integer.class,
            householdId,
            userId);
    boolean housematesHaveChores = false;
    int thankable = 0;
    if (housemates > 0) {
      housematesHaveChores =
          weekSnapshots.read(householdId, zone, week, now).members().stream()
                  .anyMatch(m -> !m.userId().equals(userId) && m.unfinished() > 0)
              && someoneElseHasAnOpenTurn(householdId, userId, week);
      thankable = thankableHousemates(householdId, userId, zone, week, now);
    }
    int thanked = new Progress(householdId, userId, zone, week).thanked();
    Map<String, Long> totals = new HashMap<>();
    titleService
        .state(userId)
        .specialities()
        .forEach(count -> totals.put(count.speciality().key(), count.total()));
    Set<QuestRules.Type> lastWeek = EnumSet.noneOf(QuestRules.Type.class);
    jdbc.queryForList(
            "SELECT quest_type FROM quests WHERE household_id=? AND user_id=? AND week_start=?",
            String.class,
            householdId,
            userId,
            week.minusWeeks(1))
        .forEach(type -> lastWeek.add(QuestRules.Type.valueOf(type)));

    return QuestRules.generate(
        new QuestRules.Inputs(
            userId,
            week,
            now,
            zone,
            chores,
            credits,
            housemates,
            housematesHaveChores,
            thankable,
            thanked,
            daysSinceRoomDone(householdId, now),
            totals,
            lastWeek));
  }

  /** Whether all the chores a clean sweep is about were finished (or went) in the meantime. */
  private boolean nothingLeft(QuestRules.Candidate quest) {
    return quest.type() == QuestRules.Type.CLEAN_SWEEP
        && !Boolean.TRUE.equals(
            jdbc.queryForObject(
                "SELECT EXISTS (SELECT 1 FROM chore_assignments"
                    + " WHERE id = ANY(CAST(? AS uuid[])) AND status='PENDING')",
                Boolean.class,
                ThanksService.uuidArray(quest.occurrences())));
  }

  private boolean hasQuests(UUID householdId, UUID userId, LocalDate week) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS (SELECT 1 FROM quests
                               WHERE household_id=? AND user_id=? AND week_start=?)
                """,
            Boolean.class,
            householdId,
            userId,
            week));
  }

  /** Missed turns count as unfinished too, but nobody can take those over any more. */
  private boolean someoneElseHasAnOpenTurn(UUID householdId, UUID userId, LocalDate week) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS(
                    SELECT 1 FROM chore_assignments a
                    WHERE a.household_id=? AND a.status='PENDING' AND a.scheduled_for<?
                      AND EXISTS(SELECT 1 FROM chore_assignment_assignees x
                                 WHERE x.assignment_id=a.id)
                      AND NOT EXISTS(SELECT 1 FROM chore_assignment_assignees x
                                     WHERE x.assignment_id=a.id AND x.user_id=?))
                """,
            Boolean.class,
            householdId,
            week.plusWeeks(1),
            userId));
  }

  /**
   * Housemates the member could thank right now, by the Thanks rules (an active member other than
   * them, with a current completion or a fixed Board problem from the Thanks window they haven't
   * thanked yet), plus those they already thanked in the quest week: exactly who THANKS progress
   * can count. Only sources from the quest week count, and only those still in the Thanks window
   * (until the end of the day after they were done).
   */
  private int thankableHousemates(
      UUID householdId, UUID userId, ZoneId zone, LocalDate week, Instant now) {
    Instant opens = ProgressWeeks.opensAt(week, zone);
    Instant windowStart = ThanksService.windowStart(now, zone);
    OffsetDateTime since = utc(windowStart.isAfter(opens) ? windowStart : opens);
    return jdbc.queryForObject(
        """
            SELECT COUNT(DISTINCT recipient) FROM (
                SELECT cr.user_id AS recipient
                FROM chore_completions c
                JOIN completion_credits cr ON cr.completion_id=c.id
                JOIN chore_assignments a ON a.id=c.assignment_id AND a.status='COMPLETED'
                JOIN chores ch ON ch.id=a.chore_id
                JOIN household_memberships m ON m.household_id=c.household_id
                    AND m.user_id=cr.user_id AND m.status='ACTIVE'
                WHERE c.household_id=? AND cr.user_id<>? AND c.completed_at >= ?
                  AND NOT EXISTS (SELECT 1 FROM chore_completions later
                                  WHERE later.assignment_id=c.assignment_id
                                    AND later.attempt_number > c.attempt_number)
                  AND NOT EXISTS (SELECT 1 FROM thanks t
                                  WHERE t.source_type='COMPLETION' AND t.source_id=c.id
                                    AND t.sender_user_id=?)
                UNION
                SELECT p.fixed_by_user_id
                FROM board_posts p
                JOIN household_memberships m ON m.household_id=p.household_id
                    AND m.user_id=p.fixed_by_user_id AND m.status='ACTIVE'
                WHERE p.household_id=? AND p.type='PROBLEM' AND p.fixed_by_user_id<>?
                  AND p.fixed_at >= ?
                  AND NOT EXISTS (SELECT 1 FROM thanks t
                                  WHERE t.source_type='BOARD_FIX' AND t.source_id=p.id
                                    AND t.sender_user_id=?)
                UNION
                SELECT t.recipient_user_id
                FROM thanks t
                WHERE t.household_id=? AND t.sender_user_id=? AND t.created_at >= ?
                  AND t.created_at < ?
            ) recipients
            """,
        Integer.class,
        householdId,
        userId,
        since,
        userId,
        householdId,
        userId,
        since,
        userId,
        householdId,
        userId,
        utc(opens),
        utc(thanksCutoff(week, zone)));
  }

  /** Thanks count for the quest week from its Monday until its close or the next Monday. */
  private static Instant thanksCutoff(LocalDate week, ZoneId zone) {
    Instant closes = ProgressWeeks.closesAt(week, zone);
    Instant nextOpens = ProgressWeeks.opensAt(week.plusWeeks(1), zone);
    return closes.isBefore(nextOpens) ? closes : nextOpens;
  }

  /**
   * Whole days since anyone here last finished each speciality, over all history (so a room last
   * done 100 days ago is staler than one done 8 days ago); absent when never.
   */
  private Map<String, Long> daysSinceRoomDone(UUID householdId, Instant now) {
    Map<String, Instant> latest = new HashMap<>();
    jdbc.query(
        """
            SELECT a.title_snapshot, cat.name AS category, MAX(c.completed_at) AS last_done
            FROM chore_completions c
            JOIN chore_assignments a ON a.id=c.assignment_id
            LEFT JOIN chores ch ON ch.id=a.chore_id
            LEFT JOIN chore_categories cat ON cat.id=ch.category_id
            WHERE c.household_id=? AND c.completed_at <= ?
            GROUP BY a.title_snapshot, cat.name
            """,
        rs -> {
          String key =
              SpecialityCatalog.match(rs.getString("title_snapshot"), rs.getString("category"));
          Instant at = rs.getObject("last_done", OffsetDateTime.class).toInstant();
          latest.merge(key, at, (a, b) -> a.isAfter(b) ? a : b);
        },
        householdId,
        utc(now));
    Map<String, Long> days = new HashMap<>();
    latest.forEach((key, at) -> days.put(key, QuestRules.daysBetween(at, now)));
    return days;
  }

  // ---- Progress and payout -------------------------------------------------------------------

  /**
   * {@link #settle} in its own transaction, then the member's medals in another when a quest was
   * finished. Failures are logged; the next read, completion or close settles again.
   */
  public void settleQuietly(UUID householdId, UUID userId) {
    settleQuietly(householdId, userId, null);
  }

  /**
   * {@link #settleQuietly(UUID, UUID)}, also treating weeks up to {@code closedThrough} as closed
   * (the week the caller has just closed).
   */
  void settleQuietly(UUID householdId, UUID userId, LocalDate closedThrough) {
    Boolean finished;
    try {
      finished = newTransaction.execute(status -> settle(householdId, userId, closedThrough));
    } catch (RuntimeException exception) {
      log.warn("Quest progress failed: {}", exception.getClass().getSimpleName());
      log.debug("Quest progress failure for user {}", userId, exception);
      return;
    }
    if (Boolean.TRUE.equals(finished)) {
      badgeService.syncQuietly(userId);
    }
  }

  /**
   * Re-derives the member's ACTIVE quests here: one that reached its target becomes DONE and pays
   * its reward once; one whose week the household has closed without it becomes EXPIRED. A clean
   * sweep with none of its chores left to do (all skipped, cancelled or deleted) never completes:
   * it stays ACTIVE, as a skip can still be undone, and expires unearned at the close. Expiry
   * follows the stored close, not the clock: until the close job has scored a week, a completion it
   * still credits there can finish the quest. Returns whether any became DONE.
   */
  boolean settle(UUID householdId, UUID userId, LocalDate closedThrough) {
    List<String> zones =
        jdbc.queryForList(
            "SELECT timezone FROM households WHERE id=? FOR KEY SHARE", String.class, householdId);
    if (zones.isEmpty()) {
      return false;
    }
    List<Quest> active =
        jdbc.query(
            "SELECT "
                + COLUMNS
                + """
                FROM quests WHERE household_id=? AND user_id=? AND status='ACTIVE'
                ORDER BY week_start, id
                """,
            (rs, row) -> quest(rs),
            householdId,
            userId);
    if (active.isEmpty()) {
      return false;
    }
    ZoneId zone = ProgressScoringService.zone(zones.getFirst());
    Instant now = clock.instant();
    LocalDate lastClosed =
        jdbc
            .queryForList(
                "SELECT last_closed_week FROM household_progress WHERE household_id=?",
                LocalDate.class,
                householdId)
            .stream()
            .filter(java.util.Objects::nonNull)
            .findFirst()
            .orElse(null);
    if (closedThrough != null && (lastClosed == null || closedThrough.isAfter(lastClosed))) {
      lastClosed = closedThrough;
    }
    LocalDate closedWeek = lastClosed;
    Map<LocalDate, Progress> weeks = new HashMap<>();
    boolean finished = false;
    for (Quest quest : active) {
      Progress progress =
          weeks.computeIfAbsent(
              quest.weekStart(), week -> new Progress(householdId, userId, zone, week));
      Instant closes = ProgressWeeks.closesAt(quest.weekStart(), zone);
      int target = progress.target(quest);
      if (target > 0 && progress.of(quest) >= target) {
        finished |= finish(quest, target, now.isBefore(closes) ? now : closes);
      } else if (closedWeek != null && !quest.weekStart().isAfter(closedWeek)) {
        jdbc.update(
            "UPDATE quests SET status='EXPIRED' WHERE id=? AND status='ACTIVE'", quest.id());
      }
    }
    return finished;
  }

  /**
   * Marks the quest DONE at the target it reached (kept, so the card shows it) and pays it, once.
   * Returns whether this call finished it.
   */
  private boolean finish(Quest quest, int target, Instant at) {
    int updated =
        jdbc.update(
            """
                UPDATE quests SET status='DONE', completed_at=?, target=?
                WHERE id=? AND status='ACTIVE'
                """,
            utc(at),
            target,
            quest.id());
    if (updated == 0) {
      return false;
    }
    jdbc.update(
        """
            INSERT INTO progress_events
                (household_id, user_id, event_type, points, source_type, source_id, occurred_at,
                 week_start, details)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?,
                    jsonb_build_object('questType', ?::text, 'title', ?::text))
            ON CONFLICT (source_type, source_id, event_type, user_id) DO NOTHING
            """,
        quest.householdId(),
        quest.userId(),
        QUEST_COMPLETED,
        quest.reward(),
        QUEST_SOURCE,
        quest.id(),
        utc(at),
        quest.weekStart(),
        quest.type().name(),
        quest.title());
    return true;
  }

  /**
   * After a completion is undone: each of the member's DONE quests in a week the household hasn't
   * closed is derived again, and one whose progress no longer reaches its target goes back to
   * ACTIVE (its toast unseen again) and loses its QUEST_COMPLETED ledger row. Quests of closed
   * weeks are final. Joins the caller's transaction, which must already hold the household row.
   * Returns whether any quest went back.
   */
  @Transactional
  public boolean revertUnearned(UUID householdId, UUID userId) {
    List<String> zones =
        jdbc.queryForList(
            "SELECT timezone FROM households WHERE id=? FOR KEY SHARE", String.class, householdId);
    if (zones.isEmpty()) {
      return false;
    }
    LocalDate lastClosed =
        jdbc
            .queryForList(
                "SELECT last_closed_week FROM household_progress WHERE household_id=?",
                LocalDate.class,
                householdId)
            .stream()
            .filter(java.util.Objects::nonNull)
            .findFirst()
            .orElse(null);
    List<Quest> done =
        jdbc.query(
            "SELECT "
                + COLUMNS
                + """
                FROM quests WHERE household_id=? AND user_id=? AND status='DONE'
                  AND (CAST(? AS date) IS NULL OR week_start > CAST(? AS date))
                ORDER BY week_start, id FOR UPDATE
                """,
            (rs, row) -> quest(rs),
            householdId,
            userId,
            lastClosed,
            lastClosed);
    ZoneId zone = ProgressScoringService.zone(zones.getFirst());
    Map<LocalDate, Progress> weeks = new HashMap<>();
    boolean reverted = false;
    for (Quest quest : done) {
      Progress progress =
          weeks.computeIfAbsent(
              quest.weekStart(), week -> new Progress(householdId, userId, zone, week));
      int target = progress.target(quest);
      if (target > 0 && progress.of(quest) >= target) {
        continue;
      }
      jdbc.update(
          """
              UPDATE quests SET status='ACTIVE', completed_at=NULL, seen_at=NULL
              WHERE id=? AND status='DONE'
              """,
          quest.id());
      jdbc.update(
          """
              DELETE FROM progress_events
              WHERE source_type=? AND source_id=? AND event_type=? AND user_id=?
              """,
          QUEST_SOURCE,
          quest.id(),
          QUEST_COMPLETED,
          userId);
      reverted = true;
    }
    return reverted;
  }

  /**
   * After a completion commits: settles the quests of the completer, everyone credited and the
   * chore's assignees (a late completion by someone else is missed for an assignee).
   */
  public void afterCompletion(UUID completionId) {
    // Its own read-only transaction: after commit the finished one's connection is still bound.
    List<Map<String, Object>> rows =
        readOnly.execute(
            status ->
                jdbc.queryForList(
                    """
                SELECT c.household_id, c.completed_by_user_id AS user_id FROM chore_completions c
                WHERE c.id=?
                UNION
                SELECT cr.household_id, cr.user_id FROM completion_credits cr
                WHERE cr.completion_id=?
                UNION
                SELECT c.household_id, aa.user_id FROM chore_completions c
                JOIN chore_assignment_assignees aa ON aa.assignment_id=c.assignment_id
                WHERE c.id=?
                """,
                    completionId,
                    completionId,
                    completionId));
    Set<UUID> users = new LinkedHashSet<>();
    UUID householdId = null;
    for (Map<String, Object> row : rows) {
      householdId = (UUID) row.get("household_id");
      users.add((UUID) row.get("user_id"));
    }
    for (UUID user : users.stream().sorted().toList()) {
      settleQuietly(householdId, user);
    }
  }

  /**
   * After a household week closes: settles every quest of that week or before (an unfinished one
   * expires), then, when the week now open is the next one, generates its quests for every active
   * member. Each member in their own transactions; failures are logged.
   */
  public void afterWeekClosed(UUID householdId, LocalDate weekStart) {
    for (UUID user :
        jdbc.queryForList(
            """
                SELECT DISTINCT user_id FROM quests
                WHERE household_id=? AND status='ACTIVE' AND week_start<=?
                ORDER BY user_id
                """,
            UUID.class,
            householdId,
            weekStart)) {
      settleQuietly(householdId, user, weekStart);
    }
    List<Map<String, Object>> households =
        jdbc.queryForList(
            "SELECT timezone, progress_enabled FROM households WHERE id=?", householdId);
    if (households.isEmpty()
        || !Boolean.TRUE.equals(households.getFirst().get("progress_enabled"))) {
      return;
    }
    ZoneId zone = ProgressScoringService.zone((String) households.getFirst().get("timezone"));
    if (!weekStart.plusWeeks(1).equals(ProgressWeeks.openWeek(clock.instant(), zone))) {
      return; // catching up on history: no quests for weeks long gone
    }
    for (UUID user :
        jdbc.queryForList(
            """
                SELECT user_id FROM household_memberships
                WHERE household_id=? AND status='ACTIVE' ORDER BY user_id
                """,
            UUID.class,
            householdId)) {
      ensureQuietly(householdId, user);
    }
  }

  // ---- Moments and recap ---------------------------------------------------------------------

  /** Unseen DONE quests of the week now open, newest first, at most {@link #MAX_TOASTS}. */
  public List<ProgressMomentsResponse.QuestDone> doneMoments(
      UUID householdId, UUID userId, ZoneId zone) {
    LocalDate week = ProgressWeeks.openWeek(clock.instant(), zone);
    return jdbc.query(
        "SELECT "
            + COLUMNS
            + """
            FROM quests
            WHERE household_id=? AND user_id=? AND week_start=? AND status='DONE'
              AND seen_at IS NULL
            ORDER BY completed_at DESC, id LIMIT ?
            """,
        (rs, row) -> {
          Quest quest = quest(rs);
          return new ProgressMomentsResponse.QuestDone(
              ProgressMomentsService.QUEST_DONE,
              "quest:" + quest.id(),
              quest.id(),
              quest.type().name(),
              quest.title(),
              quest.reward(),
              QuestRules.icon(quest.type(), quest.params()));
        },
        householdId,
        userId,
        week,
        MAX_TOASTS);
  }

  /** Marks the toasts of these DONE quests seen, in id order. Runs in the caller's transaction. */
  void markSeen(UUID householdId, UUID userId, List<UUID> questIds) {
    for (UUID id : questIds.stream().distinct().sorted().toList()) {
      jdbc.update(
          """
              UPDATE quests SET seen_at=NOW()
              WHERE id=? AND household_id=? AND user_id=? AND status='DONE' AND seen_at IS NULL
              """,
          id,
          householdId,
          userId);
    }
  }

  /**
   * The recap's quests panel for {@code week}, or null when the member had no quests that week.
   * {@code newQuests} counts the week after it (the caller generates them first).
   */
  public ProgressRecapResponse.Quests recap(UUID householdId, UUID userId, LocalDate week) {
    List<Quest> quests = questsOf(householdId, userId, week);
    if (quests.isEmpty()) {
      return null;
    }
    int done = 0;
    int points = 0;
    List<ProgressRecapResponse.QuestResult> results = new ArrayList<>();
    for (Quest quest : quests) {
      boolean isDone = DONE.equals(quest.status());
      if (isDone) {
        done++;
        points += quest.reward();
      }
      results.add(new ProgressRecapResponse.QuestResult(quest.title(), isDone));
    }
    int upcoming =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM quests WHERE household_id=? AND user_id=? AND week_start=?",
            Integer.class,
            householdId,
            userId,
            week.plusWeeks(1));
    return new ProgressRecapResponse.Quests(done, quests.size(), points, results, upcoming);
  }

  // ---- Reading -------------------------------------------------------------------------------

  /** The member's quests of one week, in display order (by type). */
  private List<Quest> questsOf(UUID householdId, UUID userId, LocalDate week) {
    List<Quest> quests =
        new ArrayList<>(
            jdbc.query(
                "SELECT "
                    + COLUMNS
                    + "FROM quests WHERE household_id=? AND user_id=? AND week_start=?",
                (rs, row) -> quest(rs),
                householdId,
                userId,
                week));
    quests.sort(Comparator.comparingInt(quest -> quest.type().ordinal()));
    return quests;
  }

  private static Quest quest(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new Quest(
        rs.getObject("id", UUID.class),
        rs.getObject("household_id", UUID.class),
        rs.getObject("user_id", UUID.class),
        rs.getObject("week_start", LocalDate.class),
        QuestRules.Type.valueOf(rs.getString("quest_type")),
        rs.getString("speciality"),
        List.of((UUID[]) rs.getArray("occurrences").getArray()),
        rs.getInt("target"),
        rs.getInt("reward"),
        rs.getString("title"),
        rs.getString("rule"),
        rs.getString("reason"),
        rs.getString("status"),
        rs.getObject("completed_at", OffsetDateTime.class));
  }

  /**
   * The member's CHORE_COMPLETED ledger rows credited to {@code week} (chores count for the week
   * the ledger credits them to) that happened before {@code cutoff}. Generation and progress both
   * read this, so a quest is only offered with what its progress can count.
   */
  private List<QuestRules.Credit> credits(
      UUID householdId, UUID userId, LocalDate week, Instant cutoff) {
    return jdbc.query(
        """
            SELECT e.occurred_at, (e.details->>'dueAt')::timestamptz AS due_at,
                   ((e.details->>'wasAssigned')::boolean IS FALSE
                    AND jsonb_array_length(COALESCE(e.details->'assigneeIds', '[]'::jsonb))
                        > 0) AS takeover,
                   a.title_snapshot, cat.name AS category
            FROM progress_events e
            LEFT JOIN chore_assignments a ON a.id=(e.details->>'assignmentId')::uuid
            LEFT JOIN chores ch ON ch.id=a.chore_id
            LEFT JOIN chore_categories cat ON cat.id=ch.category_id
            WHERE e.household_id=? AND e.user_id=? AND e.week_start=?
              AND e.event_type='CHORE_COMPLETED' AND e.occurred_at < ?
            """,
        (rs, row) -> {
          OffsetDateTime dueAt = rs.getObject("due_at", OffsetDateTime.class);
          return new QuestRules.Credit(
              rs.getObject("occurred_at", OffsetDateTime.class).toInstant(),
              dueAt == null ? null : dueAt.toInstant(),
              rs.getBoolean("takeover"),
              SpecialityCatalog.match(rs.getString("title_snapshot"), rs.getString("category")));
        },
        householdId,
        userId,
        week,
        utc(cutoff));
  }

  /**
   * One member's week as quests count it, each source read once and only when a quest needs it:
   * their ledger credits for the week ({@link #credits}), the chores a clean sweep covers, and the
   * housemates they thanked. Everything before the week's close (nothing later exists yet while it
   * is open).
   */
  private final class Progress {
    private final UUID householdId;
    private final UUID userId;
    private final ZoneId zone;
    private final LocalDate week;
    private final Instant cutoff;
    private List<QuestRules.Credit> credits;
    private Integer thanked;
    private final Map<UUID, Sweep> sweeps = new HashMap<>();

    Progress(UUID householdId, UUID userId, ZoneId zone, LocalDate week) {
      this.householdId = householdId;
      this.userId = userId;
      this.zone = zone;
      this.week = week;
      this.cutoff = ProgressWeeks.closesAt(week, zone);
    }

    /** Raw progress (may pass the target). */
    int of(Quest quest) {
      return switch (quest.type()) {
        case ROOM_DUTY -> QuestRules.roomProgress(credits(), quest.speciality());
        case AHEAD -> QuestRules.aheadProgress(credits());
        case LEND_A_HAND -> QuestRules.lendAHandProgress(credits());
        case STEADY -> QuestRules.steadyDays(credits(), zone).size();
        case THANKS -> thanked();
        case CLEAN_SWEEP -> quest.occurrences().isEmpty() ? choresDone() : sweep(quest).done();
      };
    }

    /**
     * The quest's live target: a clean sweep with its stored set is "finish every chore you have",
     * so each of its chores no longer there to do (skipped, cancelled or deleted, and not finished)
     * lowers it, down to 0 when none is left. Every other quest keeps its stored target.
     */
    int target(Quest quest) {
      if (quest.type() != QuestRules.Type.CLEAN_SWEEP || quest.occurrences().isEmpty()) {
        return quest.target();
      }
      return Math.min(quest.target(), sweep(quest).left());
    }

    private List<QuestRules.Credit> credits() {
      if (credits == null) {
        credits = QuestService.this.credits(householdId, userId, week, cutoff);
      }
      return credits;
    }

    /** A clean sweep stored without its set: the member's counted chores they're credited with. */
    private int choresDone() {
      return (int)
          weekSnapshots.memberChores(householdId, userId, zone, week, cutoff).stream()
              .filter(chore -> chore.outcome().done())
              .count();
    }

    /**
     * The quest's own chores: exactly the set it was generated with, so a chore finished before the
     * quest existed never pays it early. Each one's outcome for the member is {@link
     * CreditRules#outcomes}, as the week reader has it (current assignees, credits, away on its due
     * date). {@code done} counts those the member is credited with before the close; {@code left}
     * those done or still counted against them (unfinished, or done late by someone else while they
     * were a current assignee not away), leaving out skipped, cancelled and deleted ones and every
     * one that is neutral for them.
     *
     * <p>A chore the member gave away themselves before the close (an accepted hand-off they asked
     * for, or either side of an accepted swap) stays theirs for the sweep: unless they are credited
     * with it, it counts as unfinished, so the sweep can't be won by passing chores on. A chore
     * taken off them otherwise (an owner or admin reassigning it, or cover while they were away)
     * stays neutral, as does a given-away one due on a day they were away.
     */
    private Sweep sweep(Quest quest) {
      return sweeps.computeIfAbsent(
          quest.id(),
          id -> {
            List<LocalDate[]> away = awayPeriods(householdId, userId);
            Set<UUID> givenAway = givenAway(householdId, userId, quest.occurrences(), cutoff);
            int done = 0;
            int left = 0;
            for (OccurrenceCredits.Occurrence occurrence :
                occurrenceCredits.loadIds(householdId, quest.occurrences(), cutoff)) {
              LocalDate dueDate =
                  ProgressWeeks.dueDate(occurrence.dueAt(), occurrence.scheduledFor(), zone);
              CreditRules.Outcome outcome =
                  CreditRules.outcomes(
                          occurrence.assignees(),
                          occurrence.dueAt(),
                          occurrence.doneAt(),
                          occurrence.credited(),
                          user -> user.equals(userId) && isAway(away, dueDate))
                      .get(userId);
              // Not credited with a chore they passed on themselves: off it now (null), or handed
              // back to them and done by someone else (NEUTRAL), it still counts as unfinished.
              if ((outcome == null || outcome == CreditRules.Outcome.NEUTRAL)
                  && givenAway.contains(occurrence.id())
                  && !isAway(away, dueDate)) {
                outcome = CreditRules.Outcome.UNFINISHED; // they passed it on themselves
              }
              if (outcome == null || !outcome.counted()) {
                continue; // neither on it nor credited, or neutral for them
              }
              if (outcome.done()) {
                done++;
                left++;
              } else if (!SKIPPED_OR_CANCELLED.contains(occurrence.status())) {
                left++;
              }
            }
            return new Sweep(done, left);
          });
    }

    private int thanked() {
      if (thanked == null) {
        thanked =
            jdbc.queryForObject(
                """
                    SELECT COUNT(DISTINCT recipient_user_id) FROM thanks
                    WHERE household_id=? AND sender_user_id=? AND created_at >= ?
                      AND created_at < ?
                    """,
                Integer.class,
                householdId,
                userId,
                utc(ProgressWeeks.opensAt(week, zone)),
                utc(thanksCutoff(week, zone)));
      }
      return thanked;
    }
  }

  private static final Set<String> SKIPPED_OR_CANCELLED = Set.of("SKIPPED", "CANCELLED");

  /**
   * Which of these occurrences the member gave away themselves before the cutoff: the chore of an
   * accepted hand-off they asked for, their side of an accepted swap they asked for, or the side
   * they gave when they accepted someone's swap. Read from occurrence_give_aways, which keeps each
   * one with its own occurrence, so deleting the request or the other side of a swap doesn't erase
   * it. Admin reassigning and away cover record none, so they are never in here.
   */
  private Set<UUID> givenAway(
      UUID householdId, UUID userId, Collection<UUID> occurrences, Instant cutoff) {
    if (occurrences.isEmpty()) {
      return Set.of();
    }
    return new HashSet<>(
        jdbc.queryForList(
            """
                SELECT occurrence_id FROM occurrence_give_aways
                WHERE household_id=? AND user_id=? AND given_at < ?
                  AND occurrence_id = ANY(CAST(? AS uuid[]))
                """,
            UUID.class,
            householdId,
            userId,
            utc(cutoff),
            ThanksService.uuidArray(occurrences)));
  }

  /** The member's away periods in the household, as {starts_on, ends_on}. */
  private List<LocalDate[]> awayPeriods(UUID householdId, UUID userId) {
    return jdbc.query(
        "SELECT starts_on, ends_on FROM member_away_periods WHERE household_id=? AND user_id=?",
        (rs, row) ->
            new LocalDate[] {
              rs.getObject("starts_on", LocalDate.class), rs.getObject("ends_on", LocalDate.class)
            },
        householdId,
        userId);
  }

  private static boolean isAway(List<LocalDate[]> periods, LocalDate day) {
    for (LocalDate[] period : periods) {
      if (!day.isBefore(period[0]) && !day.isAfter(period[1])) {
        return true;
      }
    }
    return false;
  }

  /** A clean sweep's chores: how many are done, and how many are done or still to do. */
  private record Sweep(int done, int left) {}

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
