package com.dirtyduty.app.progress;

import java.time.Clock;
import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.TemporalAdjusters;
import java.util.List;
import java.util.UUID;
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
  static final String CHORE_COMPLETED = "CHORE_COMPLETED";
  static final String CHORE_COMPLETION = "CHORE_COMPLETION";
  static final int ON_TIME_POINTS_PER_EFFORT = 10;
  static final int LATE_POINTS_PER_EFFORT = 5;

  /** A week stays open for its chores until noon on the following Monday (local time). */
  static final LocalTime WEEK_CLOSE = LocalTime.NOON;

  private final JdbcTemplate jdbc;
  private final Clock clock;

  public ProgressScoringService(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /**
   * Scores one completion: one CHORE_COMPLETED row for whoever completed it. Returns whether a row
   * was inserted (false when it was already scored or the completion no longer exists). Joins the
   * caller's transaction.
   */
  @Transactional
  public boolean scoreCompletion(UUID completionId) {
    // Household row first, like every household write: FOR KEY SHARE queues behind the FOR UPDATE
    // that completion and household deletion take, so the membership key-share lock our insert
    // needs can never be taken in the opposite order to a household delete.
    List<UUID> householdIds =
        jdbc.queryForList(
            "SELECT household_id FROM chore_completions WHERE id=?", UUID.class, completionId);
    if (householdIds.isEmpty()
        || jdbc.queryForList(
                "SELECT id FROM households WHERE id=? FOR KEY SHARE",
                UUID.class,
                householdIds.getFirst())
            .isEmpty()) {
      return false;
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
    if (found.isEmpty()) {
      return false;
    }
    Completion completion = found.getFirst();
    Instant completedAt = completion.completedAt().toInstant();
    boolean onTime =
        completion.dueAt() == null || !completedAt.isAfter(completion.dueAt().toInstant());
    int points =
        completion.effort() * (onTime ? ON_TIME_POINTS_PER_EFFORT : LATE_POINTS_PER_EFFORT);
    LocalDate weekStart =
        weekStartFor(completedAt, completion.scheduledFor(), zone(completion.timezone()));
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
    return inserted > 0;
  }

  /**
   * The household-local Monday a completion counts towards.
   *
   * <p>A chore counts for the week it was due in (the Monday of {@code scheduledFor}) if it was
   * done during that week or before noon on the following Monday (a grace period for weekend
   * chores). Done before its week started, or after that close, it counts for the week it was
   * actually done in.
   */
  public static LocalDate weekStartFor(Instant completedAt, LocalDate scheduledFor, ZoneId zone) {
    LocalDate dueWeek = mondayOf(scheduledFor);
    Instant weekOpens = dueWeek.atStartOfDay(zone).toInstant();
    Instant weekCloses = dueWeek.plusDays(7).atTime(WEEK_CLOSE).atZone(zone).toInstant();
    if (completedAt.isBefore(weekOpens) || !completedAt.isBefore(weekCloses)) {
      return mondayOf(completedAt.atZone(zone).toLocalDate());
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
    return mondayOf(now.atZone(zone).toLocalDate());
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

  private static LocalDate mondayOf(LocalDate day) {
    return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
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
