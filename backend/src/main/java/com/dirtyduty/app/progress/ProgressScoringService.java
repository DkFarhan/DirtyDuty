package com.dirtyduty.app.progress;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Savepoint;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Turns completions into rows of the {@code progress_events} ledger. Scoring is idempotent: the
 * ledger's unique key makes a second call for the same completion a no-op, so the completion
 * listener and {@link ProgressReconciler} can both call it safely.
 */
@Service
public class ProgressScoringService {
  private static final Logger log = LoggerFactory.getLogger(ProgressScoringService.class);
  static final String CHORE_COMPLETED = "CHORE_COMPLETED";
  static final String CLUTCH_SAVE = "CLUTCH_SAVE";
  static final String CHORE_COMPLETION = "CHORE_COMPLETION";
  static final int ON_TIME_POINTS_PER_EFFORT = 10;
  static final int LATE_POINTS_PER_EFFORT = 5;

  /**
   * What a Clutch Save completion is worth to each helper in all, base and bonus together: double
   * the on-time award (a help is never late for the helper). The bonus is whatever the helper's
   * stored base CHORE_COMPLETED points leave of it, so a base scored under older rules still totals
   * effort × 20.
   */
  static final int CLUTCH_SAVE_TOTAL_POINTS_PER_EFFORT = 2 * ON_TIME_POINTS_PER_EFFORT;

  static final int HANDOFF_LOOKBACK_HOURS = 48;

  /**
   * SQL condition, on a completion aliased {@code c}: some credited person has no CHORE_COMPLETED
   * row for it yet. Everything that looks for unscored completions (the reconciler, the weekly and
   * monthly closes) uses this.
   */
  public static final String UNSCORED =
      " "
          + """
      EXISTS (SELECT 1 FROM completion_credits cr
              WHERE cr.completion_id=c.id
                AND NOT EXISTS (SELECT 1 FROM progress_events e
                                WHERE e.source_type='CHORE_COMPLETION' AND e.source_id=c.id
                                  AND e.event_type='CHORE_COMPLETED' AND e.user_id=cr.user_id))
      """;

  /**
   * SQL condition, on a completion aliased {@code c} of an occurrence aliased {@code a}: someone
   * credited with it wasn't one of its assignees (a help, so a possible Clutch Save).
   */
  public static final String CREDITS_A_HELPER =
      " "
          + """
      EXISTS (SELECT 1 FROM completion_credits cr
              WHERE cr.completion_id=c.id
                AND NOT EXISTS (SELECT 1 FROM chore_assignment_assignees aa
                                WHERE aa.assignment_id=a.id AND aa.user_id=cr.user_id))
      """;

  private final JdbcTemplate jdbc;
  private final WeekSnapshotReader weekSnapshots;
  private final Clock clock;

  public ProgressScoringService(JdbcTemplate jdbc, WeekSnapshotReader weekSnapshots, Clock clock) {
    this.jdbc = jdbc;
    this.weekSnapshots = weekSnapshots;
    this.clock = clock;
  }

  /**
   * Scores one completion: one CHORE_COMPLETED row for each person credited with it (full points
   * each, never split; on time unless they were an assignee and it was after the deadline), plus a
   * CLUTCH_SAVE row when it qualifies. Returns whether any CHORE_COMPLETED row was inserted (false
   * when it was already scored or the completion no longer exists). When a retried scoring lands in
   * a week that has already closed, that week's stored points and ranking are brought up to date.
   * Joins the caller's transaction.
   */
  @Transactional
  public boolean scoreCompletion(UUID completionId) {
    Completion completion = lockAndLoad(completionId);
    if (completion == null) {
      return false;
    }
    ZoneId zone = zone(completion.timezone());
    Instant completedAt = completion.completedAt().toInstant();
    LocalDate weekStart = completion.week(zone);
    OffsetDateTime lateFrom =
        ProgressWeeks.lateFrom(
            completion.dueAt(), completion.scheduledFor(), completion.kind(), zone);
    // Done after its own week closed: there it stays unfinished, and the recap of this week says
    // where these points come from.
    LocalDate closedChoreWeek = ProgressWeeks.mondayOf(dueDate(completion, zone));
    String choreWeek =
        "AS_NEEDED".equals(completion.kind()) || !closedChoreWeek.isBefore(weekStart)
            ? null
            : closedChoreWeek.toString();
    String dueAt =
        completion.dueAt() == null
            ? null
            : completion.dueAt().withOffsetSameInstant(ZoneOffset.UTC).toString();
    // A closed week's row is locked before any event goes in: every scorer takes household (FOR
    // KEY SHARE), then this row, then the quest locks, then the ledger, so a batch scoring several
    // completions into
    // one closed week can't deadlock with a single scoring of another.
    boolean closedWeek = lockClosedWeek(completion.householdId(), weekStart);
    lockOutQuestGeneration(completion, weekStart);
    int inserted = 0;
    for (Credit credit : completion.credits()) {
      boolean onTime = CreditRules.onTime(credit.wasAssigned(), completion.completedAt(), lateFrom);
      int points =
          completion.effort() * (onTime ? ON_TIME_POINTS_PER_EFFORT : LATE_POINTS_PER_EFFORT);
      inserted +=
          jdbc.update(
              """
                  INSERT INTO progress_events
                      (household_id, user_id, event_type, points, source_type, source_id,
                       occurred_at, week_start, details)
                  VALUES (?, ?, ?, ?, ?, ?, ?, ?, jsonb_build_object(
                      'assignmentId', ?::text,
                      'choreId', ?::text,
                      'effort', ?::int,
                      'onTime', ?::boolean,
                      'dueAt', ?::text,
                      'kind', ?::text,
                      'wasAssigned', ?::boolean,
                      'assigneeIds', (SELECT COALESCE(jsonb_agg(aa.user_id ORDER BY aa.user_id),
                                                      '[]'::jsonb)
                                      FROM chore_assignment_assignees aa
                                      WHERE aa.assignment_id=?))
                      || CASE WHEN ?::text IS NULL THEN '{}'::jsonb
                              ELSE jsonb_build_object('choreWeek', ?::text) END)
                  ON CONFLICT (source_type, source_id, event_type, user_id) DO NOTHING
                  """,
              completion.householdId(),
              credit.userId(),
              CHORE_COMPLETED,
              points,
              CHORE_COMPLETION,
              completionId,
              completion.completedAt(),
              weekStart,
              completion.assignmentId().toString(),
              completion.choreId().toString(),
              completion.effort(),
              onTime,
              dueAt,
              completion.kind(),
              credit.wasAssigned(),
              completion.assignmentId(),
              choreWeek,
              choreWeek);
    }
    if (inserted > 0 && closedWeek) {
      refreshClosedWeek(completion.householdId(), weekStart);
    }
    // Clutch Save in a savepoint: if evaluating it fails, only the savepoint rolls back and the
    // base points stay. The reconciler's Clutch backfill tries again while the week is open.
    // Postgres frees the savepoint at commit, so there is no explicit release (one that failed
    // after a successful insert would only roll the base row back with it).
    Savepoint savepoint = jdbc.execute((ConnectionCallback<Savepoint>) Connection::setSavepoint);
    try {
      scoreClutchSave(completionId, completion, zone);
    } catch (RuntimeException exception) {
      // Back to the savepoint, so the transaction (and the base points) can still commit. If even
      // that fails the connection is unusable: the whole scoring fails, keeping the first error.
      try {
        jdbc.execute(
            (ConnectionCallback<Void>)
                connection -> {
                  connection.rollback(savepoint);
                  return null;
                });
      } catch (RuntimeException rollbackFailure) {
        rollbackFailure.addSuppressed(exception);
        throw rollbackFailure;
      }
      log.warn(
          "Clutch Save evaluation failed for completion {}: {}",
          completionId,
          exception.getClass().getSimpleName());
      log.debug("Clutch Save evaluation failure for completion {}", completionId, exception);
    }
    return inserted > 0;
  }

  /**
   * A retried scoring can land in a week the weekly close has already stored (its first attempt
   * failed and the close went ahead without those points). Brings that week's stored points, points
   * per chore and ranking in line with the ledger; its done counts and streaks read the completions
   * themselves, so they were already right. The caller holds the household_weeks row ({@link
   * #lockClosedWeek}), so two such refreshes of one week run one after the other and the last sees
   * every point.
   */
  private void refreshClosedWeek(UUID householdId, LocalDate weekStart) {
    record Stored(UUID id, UUID userId, int counted, long points, BigDecimal onTimeRate) {}
    List<Stored> rows =
        jdbc.query(
            """
                SELECT r.id, r.user_id, r.counted, r.on_time_rate,
                       COALESCE((SELECT SUM(e.points) FROM progress_events e
                                 WHERE e.household_id=r.household_id AND e.user_id=r.user_id
                                   AND e.week_start=r.week_start
                                   AND e.event_type IN ('CHORE_COMPLETED', 'CLUTCH_SAVE')), 0)
                           AS points
                FROM weekly_results r
                WHERE r.household_id=? AND r.week_start=?
                ORDER BY r.user_id
                """,
            (rs, row) ->
                new Stored(
                    rs.getObject("id", UUID.class),
                    rs.getObject("user_id", UUID.class),
                    rs.getInt("counted"),
                    rs.getLong("points"),
                    rs.getBigDecimal("on_time_rate")),
            householdId,
            weekStart);
    List<WeekRules.RankEntry> ranking =
        WeekRules.rank(
            rows.stream()
                .map(row -> new WeekRules.RankEntry(row.userId(), row.points(), row.onTimeRate()))
                .toList());
    for (Stored row : rows) {
      int rank = 1;
      while (!ranking.get(rank - 1).userId().equals(row.userId())) {
        rank++;
      }
      jdbc.update(
          """
              UPDATE weekly_results SET points=?, rank=?, points_per_due=?
              WHERE id=? AND (points<>? OR rank<>?)
              """,
          Math.toIntExact(row.points()),
          rank,
          row.counted() == 0
              ? null
              : BigDecimal.valueOf(row.points())
                  .divide(BigDecimal.valueOf(row.counted()), 2, RoundingMode.HALF_UP),
          row.id(),
          Math.toIntExact(row.points()),
          rank);
    }
  }

  /**
   * The lock a member's quests for a week are made under (a transaction advisory lock). Generation
   * takes it alone, scoring shares it: points never appear between the moment generation last reads
   * them and the moment it stores a quest, so no quest is stored already reached, and scorings
   * never wait for each other. Thanks are sent under the sender's shared lock for the same reason.
   */
  static String questLock(UUID householdId, UUID userId, LocalDate week) {
    return "quests:" + householdId + ":" + userId + ":" + week;
  }

  /**
   * In the order of the credits (by person), so two scorings take them in the same order. A batch
   * that scores several completions keeps them until it commits; generation only waits for it.
   */
  private void lockOutQuestGeneration(Completion completion, LocalDate week) {
    for (Credit credit : completion.credits()) {
      jdbc.query(
          "SELECT pg_advisory_xact_lock_shared(hashtextextended(?, 0))",
          rs -> {},
          questLock(completion.householdId(), credit.userId(), week));
    }
  }

  /** Locks the week's household_weeks row (FOR UPDATE); false when the week isn't closed. */
  private boolean lockClosedWeek(UUID householdId, LocalDate weekStart) {
    return !jdbc.queryForList(
            "SELECT week_start FROM household_weeks WHERE household_id=? AND week_start=? "
                + "FOR UPDATE",
            LocalDate.class,
            householdId,
            weekStart)
        .isEmpty();
  }

  /**
   * Evaluates Clutch Save for an already-scored completion (the reconciler's backfill). Returns
   * whether a CLUTCH_SAVE row was inserted. Deterministic and idempotent, so safe to repeat.
   */
  @Transactional
  public boolean scoreClutchSave(UUID completionId) {
    Completion completion = lockAndLoad(completionId);
    if (completion == null) {
      return false;
    }
    return scoreClutchSave(completionId, completion, zone(completion.timezone()));
  }

  /**
   * Clutch Save: someone who wasn't on the chore finishes it late, in the last stretch of its week
   * (Sunday 18:00 to the Monday-noon close), while the house is below its 90% goal, and it wasn't
   * handed over in an accepted request in the 48 hours before. Each credited helper (credited, not
   * an assignee) gets a bonus on top of their base points so the chore earns them double the
   * on-time points in all ({@link #CLUTCH_SAVE_TOTAL_POINTS_PER_EFFORT}); the base event is never
   * changed.
   */
  private boolean scoreClutchSave(UUID completionId, Completion completion, ZoneId zone) {
    if (completion.helpers().isEmpty() || completion.dueAt() == null) {
      return false;
    }
    Instant completedAt = completion.completedAt().toInstant();
    if (!completedAt.isAfter(completion.dueAt().toInstant())) {
      return false;
    }
    // A candidate (late, by someone not on the chore): claim it, then evaluate it, so it is
    // evaluated once and the backfill and the weekly close never select it again. The claim comes
    // first: a concurrent evaluation of the same completion waits on it and then skips, so only
    // one outcome can commit. It is in the same transaction or savepoint as the evaluation, so if
    // the evaluation throws no marker is left and it is retried.
    int claimed =
        jdbc.update(
            """
                INSERT INTO progress_clutch_evaluations (completion_id, awarded) VALUES (?, FALSE)
                ON CONFLICT (completion_id) DO NOTHING
                """,
            completionId);
    if (claimed == 0) {
      return false;
    }
    boolean awarded = clutchSaveQualifiesAndIsRecorded(completionId, completion, zone, completedAt);
    if (awarded) {
      jdbc.update(
          "UPDATE progress_clutch_evaluations SET awarded=TRUE WHERE completion_id=?",
          completionId);
    }
    return awarded;
  }

  /**
   * The Clutch Save rules for a candidate; inserts the CLUTCH_SAVE row when they hold. Returns
   * whether a row was inserted.
   */
  private boolean clutchSaveQualifiesAndIsRecorded(
      UUID completionId, Completion completion, ZoneId zone, Instant completedAt) {
    LocalDate dueWeek = ProgressWeeks.mondayOf(dueDate(completion, zone));
    if (completedAt.isBefore(ProgressWeeks.clutchOpensAt(dueWeek, zone))
        || !completedAt.isBefore(ProgressWeeks.closesAt(dueWeek, zone))) {
      return false;
    }
    if (weekClosed(completion.householdId(), completion.completedAt())) {
      // A closed week is final: its results and ranking were stored without this bonus.
      return false;
    }
    WeekSnapshotReader.Snapshot house =
        weekSnapshots.read(completion.householdId(), zone, dueWeek, completedAt);
    if (house.houseDue() == 0 || WeekRules.meetsGoal(house.houseDone(), house.houseDue())) {
      return false;
    }
    Boolean handedOver =
        jdbc.queryForObject(
            """
                SELECT EXISTS (SELECT 1 FROM occurrence_give_aways
                               WHERE occurrence_id=?
                                 AND given_at >= ? AND given_at <= ?)
                    -- Give-aways keep only the first given_at, so a repeat hand-off of the same
                    -- turn is found through its accepted request. Either one denies the bonus.
                    OR EXISTS (SELECT 1 FROM chore_requests
                               WHERE status='ACCEPTED'
                                 AND (occurrence_id=? OR swap_occurrence_id=?)
                                 AND resolved_at >= ? AND resolved_at <= ?)
                """,
            Boolean.class,
            completion.assignmentId(),
            completion.completedAt().minusHours(HANDOFF_LOOKBACK_HOURS),
            completion.completedAt(),
            completion.assignmentId(),
            completion.assignmentId(),
            completion.completedAt().minusHours(HANDOFF_LOOKBACK_HOURS),
            completion.completedAt());
    if (Boolean.TRUE.equals(handedOver)) {
      return false;
    }
    int inserted = 0;
    for (UUID helper : completion.helpers()) {
      inserted += insertClutchSave(completionId, completion, helper, completion.week(zone), house);
    }
    return inserted > 0;
  }

  private int insertClutchSave(
      UUID completionId,
      Completion completion,
      UUID helper,
      LocalDate week,
      WeekSnapshotReader.Snapshot house) {
    // The base award as stored, which a retry may have scored before the current rules (a helper
    // at the late rate); without one, the on-time award it would get now.
    List<Integer> stored =
        jdbc.queryForList(
            """
                SELECT points FROM progress_events
                WHERE source_type=? AND source_id=? AND event_type=? AND user_id=?
                """,
            Integer.class,
            CHORE_COMPLETION,
            completionId,
            CHORE_COMPLETED,
            helper);
    int base =
        stored.isEmpty() ? completion.effort() * ON_TIME_POINTS_PER_EFFORT : stored.getFirst();
    int bonus = completion.effort() * CLUTCH_SAVE_TOTAL_POINTS_PER_EFFORT - base;
    if (bonus <= 0) {
      return 0;
    }
    return jdbc.update(
        """
                INSERT INTO progress_events
                    (household_id, user_id, event_type, points, source_type, source_id,
                     occurred_at, week_start, details)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, jsonb_build_object(
                    'assignmentId', ?::text,
                    'effort', ?::int,
                    'houseDue', ?::int,
                    'houseDoneBefore', ?::int))
                ON CONFLICT (source_type, source_id, event_type, user_id) DO NOTHING
                """,
        completion.householdId(),
        helper,
        CLUTCH_SAVE,
        bonus,
        CHORE_COMPLETION,
        completionId,
        completion.completedAt(),
        week,
        completion.assignmentId().toString(),
        completion.effort(),
        house.houseDue(),
        house.houseDone());
  }

  /**
   * Locks the completion's household (FOR KEY SHARE) and loads the completion, or null when either
   * is gone. Household row first, like every household write: FOR KEY SHARE queues behind the FOR
   * UPDATE that completion, the weekly close and household deletion take, so the membership
   * key-share lock our inserts need can never be taken in the opposite order to a household delete.
   */
  private Completion lockAndLoad(UUID completionId) {
    List<UUID> householdIds =
        jdbc.queryForList(
            "SELECT household_id FROM chore_completions WHERE id=?", UUID.class, completionId);
    if (householdIds.isEmpty()
        || jdbc.queryForList(
                "SELECT id FROM households WHERE id=? FOR KEY SHARE",
                UUID.class,
                householdIds.getFirst())
            .isEmpty()) {
      return null;
    }
    List<Completion> found =
        jdbc.query(
            """
                SELECT c.household_id, c.completed_at, c.effort_points,
                       a.id AS assignment_id, a.chore_id, %s AS due_at, a.scheduled_for,
                       a.kind_snapshot, h.timezone
                FROM chore_completions c
                JOIN chore_assignments a ON a.id=c.assignment_id AND a.household_id=c.household_id
                JOIN households h ON h.id=c.household_id
                WHERE c.id=?
                """
                .formatted(OccurrenceCredits.DUE_AT),
            (rs, row) ->
                new Completion(
                    rs.getObject("household_id", UUID.class),
                    rs.getObject("completed_at", OffsetDateTime.class),
                    rs.getInt("effort_points"),
                    rs.getObject("assignment_id", UUID.class),
                    rs.getObject("chore_id", UUID.class),
                    rs.getObject("due_at", OffsetDateTime.class),
                    rs.getObject("scheduled_for", LocalDate.class),
                    rs.getString("kind_snapshot"),
                    rs.getString("timezone"),
                    List.of()),
            completionId);
    if (found.isEmpty()) {
      return null;
    }
    List<Credit> credits =
        jdbc.query(
            """
                SELECT cr.user_id,
                       EXISTS (SELECT 1 FROM chore_assignment_assignees aa
                               WHERE aa.assignment_id=c.assignment_id
                                 AND aa.user_id=cr.user_id) AS was_assigned
                FROM completion_credits cr
                JOIN chore_completions c ON c.id=cr.completion_id
                WHERE cr.completion_id=?
                ORDER BY cr.user_id
                """,
            (rs, row) ->
                new Credit(rs.getObject("user_id", UUID.class), rs.getBoolean("was_assigned")),
            completionId);
    return found.getFirst().withCredits(credits);
  }

  /**
   * Whether the week this in-window completion belongs to is already closed. Weeks close in order,
   * so it is closed exactly when some closed week of the household closes after the completion
   * (every week before the chore's own week closed by its Monday noon, before Sunday 18:00).
   */
  private boolean weekClosed(UUID householdId, OffsetDateTime completedAt) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM household_weeks WHERE household_id=? AND closes_at > ?)",
            Boolean.class,
            householdId,
            completedAt));
  }

  private static LocalDate dueDate(Completion completion, ZoneId zone) {
    return ProgressWeeks.dueDate(completion.dueAt(), completion.scheduledFor(), zone);
  }

  /** The household's zone, falling back to UTC for a value Java doesn't recognise. */
  static ZoneId zone(String timezone) {
    try {
      return ZoneId.of(timezone);
    } catch (DateTimeException | NullPointerException exception) {
      return ZoneOffset.UTC;
    }
  }

  /** One person credited with the completion, and whether they were one of its assignees. */
  private record Credit(UUID userId, boolean wasAssigned) {}

  private record Completion(
      UUID householdId,
      OffsetDateTime completedAt,
      int effort,
      UUID assignmentId,
      UUID choreId,
      OffsetDateTime dueAt,
      LocalDate scheduledFor,
      String kind,
      String timezone,
      List<Credit> credits) {
    Completion withCredits(List<Credit> all) {
      return new Completion(
          householdId,
          completedAt,
          effort,
          assignmentId,
          choreId,
          dueAt,
          scheduledFor,
          kind,
          timezone,
          List.copyOf(all));
    }

    /** The week its points count in: its chore's ({@link ProgressWeeks#scoringWeek}). */
    LocalDate week(ZoneId zone) {
      return ProgressWeeks.scoringWeek(completedAt.toInstant(), dueAt, scheduledFor, kind, zone);
    }

    /** Credited people who weren't assignees: the ones a Clutch Save can go to. */
    List<UUID> helpers() {
      return credits.stream().filter(credit -> !credit.wasAssigned()).map(Credit::userId).toList();
    }
  }
}
