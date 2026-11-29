package com.dirtyduty.app.progress;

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
  static final int CLUTCH_SAVE_POINTS_PER_EFFORT = 15;
  static final int HANDOFF_LOOKBACK_HOURS = 48;

  private final JdbcTemplate jdbc;
  private final WeekSnapshotReader weekSnapshots;
  private final Clock clock;

  public ProgressScoringService(JdbcTemplate jdbc, WeekSnapshotReader weekSnapshots, Clock clock) {
    this.jdbc = jdbc;
    this.weekSnapshots = weekSnapshots;
    this.clock = clock;
  }

  /**
   * Scores one completion: one CHORE_COMPLETED row for whoever completed it, plus a CLUTCH_SAVE row
   * when it qualifies. Returns whether the CHORE_COMPLETED row was inserted (false when it was
   * already scored or the completion no longer exists). Joins the caller's transaction.
   */
  @Transactional
  public boolean scoreCompletion(UUID completionId) {
    Completion completion = lockAndLoad(completionId);
    if (completion == null) {
      return false;
    }
    ZoneId zone = zone(completion.timezone());
    Instant completedAt = completion.completedAt().toInstant();
    boolean onTime =
        completion.dueAt() == null || !completedAt.isAfter(completion.dueAt().toInstant());
    int points =
        completion.effort() * (onTime ? ON_TIME_POINTS_PER_EFFORT : LATE_POINTS_PER_EFFORT);
    LocalDate weekStart = weekStartFor(completedAt, dueDate(completion, zone), zone);
    String dueAt =
        completion.dueAt() == null
            ? null
            : completion.dueAt().withOffsetSameInstant(ZoneOffset.UTC).toString();
    int inserted =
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
                                    WHERE aa.assignment_id=?)))
                ON CONFLICT (source_type, source_id, event_type, user_id) DO NOTHING
                """,
            completion.householdId(),
            completion.userId(),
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
            completion.wasAssigned(),
            completion.assignmentId());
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
   * handed over in an accepted request in the 48 hours before. Worth effort × 15 on top of the late
   * effort × 5, so the chore earns double the on-time points.
   */
  private boolean scoreClutchSave(UUID completionId, Completion completion, ZoneId zone) {
    if (completion.wasAssigned() || completion.dueAt() == null) {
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
                SELECT EXISTS (SELECT 1 FROM chore_requests
                               WHERE status='ACCEPTED'
                                 AND (occurrence_id=? OR swap_occurrence_id=?)
                                 AND resolved_at >= ? AND resolved_at <= ?)
                """,
            Boolean.class,
            completion.assignmentId(),
            completion.assignmentId(),
            completion.completedAt().minusHours(HANDOFF_LOOKBACK_HOURS),
            completion.completedAt());
    if (Boolean.TRUE.equals(handedOver)) {
      return false;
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
            completion.userId(),
            CLUTCH_SAVE,
            completion.effort() * CLUTCH_SAVE_POINTS_PER_EFFORT,
            CHORE_COMPLETION,
            completionId,
            completion.completedAt(),
            dueWeek,
            completion.assignmentId().toString(),
            completion.effort(),
            house.houseDue(),
            house.houseDone())
        > 0;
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
                SELECT c.household_id, c.completed_by_user_id, c.completed_at, c.effort_points,
                       a.id AS assignment_id, a.chore_id, a.due_at, a.scheduled_for,
                       a.kind_snapshot, h.timezone,
                       EXISTS (SELECT 1 FROM chore_assignment_assignees aa
                               WHERE aa.assignment_id=a.id
                                 AND aa.user_id=c.completed_by_user_id) AS was_assigned
                FROM chore_completions c
                JOIN chore_assignments a ON a.id=c.assignment_id AND a.household_id=c.household_id
                JOIN households h ON h.id=c.household_id
                WHERE c.id=?
                """,
            (rs, row) ->
                new Completion(
                    rs.getObject("household_id", UUID.class),
                    rs.getObject("completed_by_user_id", UUID.class),
                    rs.getObject("completed_at", OffsetDateTime.class),
                    rs.getInt("effort_points"),
                    rs.getObject("assignment_id", UUID.class),
                    rs.getObject("chore_id", UUID.class),
                    rs.getObject("due_at", OffsetDateTime.class),
                    rs.getObject("scheduled_for", LocalDate.class),
                    rs.getString("kind_snapshot"),
                    rs.getString("timezone"),
                    rs.getBoolean("was_assigned")),
            completionId);
    return found.isEmpty() ? null : found.getFirst();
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

  /**
   * The household-local Monday a completion's points count towards.
   *
   * <p>A chore counts for the week of its due date ({@link ProgressWeeks#dueDate}) if it was done
   * during that week or before the week's close at noon the following Monday (a grace period for
   * weekend chores). Done before its week started, or after that close, it counts for the week it
   * was actually done in.
   */
  public static LocalDate weekStartFor(Instant completedAt, LocalDate dueDate, ZoneId zone) {
    LocalDate dueWeek = ProgressWeeks.mondayOf(dueDate);
    if (completedAt.isBefore(ProgressWeeks.opensAt(dueWeek, zone))
        || !completedAt.isBefore(ProgressWeeks.closesAt(dueWeek, zone))) {
      return ProgressWeeks.mondayOf(completedAt.atZone(zone).toLocalDate());
    }
    return dueWeek;
  }

  /**
   * "This week": the household-local calendar week containing {@code now}, named by its Monday.
   *
   * <p>The Monday-noon close does not move this boundary. It only decides which week a late weekend
   * chore counts for ({@link #weekStartFor}); closing last week is the Phase 2 close job's work. So
   * from Monday 00:00 local, a chore done that morning already shows in this week.
   */
  public static LocalDate currentWeekStart(Instant now, ZoneId zone) {
    return ProgressWeeks.mondayOf(now.atZone(zone).toLocalDate());
  }

  /** {@link #currentWeekStart(Instant, ZoneId)} for the injected clock. */
  public LocalDate currentWeekStart(ZoneId zone) {
    return currentWeekStart(clock.instant(), zone);
  }

  /** The household's zone, falling back to UTC for a value Java doesn't recognise. */
  static ZoneId zone(String timezone) {
    try {
      return ZoneId.of(timezone);
    } catch (DateTimeException | NullPointerException exception) {
      return ZoneOffset.UTC;
    }
  }

  private record Completion(
      UUID householdId,
      UUID userId,
      OffsetDateTime completedAt,
      int effort,
      UUID assignmentId,
      UUID choreId,
      OffsetDateTime dueAt,
      LocalDate scheduledFor,
      String kind,
      String timezone,
      boolean wasAssigned) {}
}
