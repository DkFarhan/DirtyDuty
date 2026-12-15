package com.dirtyduty.app.progress;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads one household month as the monthly walls see it, with the same {@link CreditRules} and
 * occurrences ({@link OccurrenceCredits}) as the week reader, so week and month always agree.
 *
 * <p>Counted for a member: occurrences due in the month where {@link CreditRules#outcomes} counts
 * them, completions before the month's close. Credited people did it (on time unless an assignee
 * after the deadline); an uncredited assignee is missed when it was done late and neutral when it
 * was done in time; unfinished counts against every assignee not away on its due date.
 *
 * <p>Only members still in the house at the close are read: someone who left can't win.
 */
@Component
public class MonthSnapshotReader {
  private final JdbcTemplate jdbc;
  private final OccurrenceCredits occurrenceCredits;

  public MonthSnapshotReader(JdbcTemplate jdbc, OccurrenceCredits occurrenceCredits) {
    this.jdbc = jdbc;
    this.occurrenceCredits = occurrenceCredits;
  }

  public List<MonthRules.MemberMonth> read(UUID householdId, ZoneId zone, LocalDate month) {
    Instant opens = MonthRules.opensAt(month, zone);
    Instant nextOpens = MonthRules.opensAt(month.plusMonths(1), zone);
    Instant closes = MonthRules.closesAt(month, zone);
    LocalDate lastDay = month.plusMonths(1).minusDays(1);

    Set<UUID> present = presentMembers(householdId, opens, closes);
    Map<UUID, List<LocalDate[]>> away = awayPeriods(householdId, month, lastDay);

    Map<UUID, Tally> tallies = new HashMap<>();
    for (OccurrenceCredits.Occurrence occurrence :
        occurrenceCredits.loadMonth(householdId, opens, nextOpens, month, lastDay, closes)) {
      LocalDate dueDate =
          ProgressWeeks.dueDate(occurrence.dueAt(), occurrence.scheduledFor(), zone);
      CreditRules.outcomes(
              occurrence.assignees(),
              occurrence.dueAt(),
              occurrence.doneAt(),
              occurrence.credited(),
              user -> isAway(away.get(user), dueDate))
          .forEach(
              (user, outcome) -> {
                if (outcome.counted() && present.contains(user)) {
                  tallies
                      .computeIfAbsent(user, id -> new Tally())
                      .add(outcome.done(), outcome.onTime(), occurrence.doneAt());
                }
              });
    }

    Map<UUID, Long> points = points(householdId, opens, nextOpens);
    Map<UUID, Integer> helps = helps(householdId, opens, nextOpens);
    List<MonthRules.MemberMonth> members = new ArrayList<>();
    for (UUID userId : present) {
      Tally tally = tallies.getOrDefault(userId, new Tally());
      members.add(
          new MonthRules.MemberMonth(
              userId,
              tally.counted,
              tally.done,
              tally.onTime,
              points.getOrDefault(userId, 0L),
              helps.getOrDefault(userId, 0),
              tally.lastDoneAt == null ? null : tally.lastDoneAt.toInstant()));
    }
    return members;
  }

  /**
   * Members in the house for some of the month and still in it at the close: joined before the
   * close, not left before it. Invitations never accepted don't count.
   */
  private Set<UUID> presentMembers(UUID householdId, Instant opens, Instant closes) {
    return new LinkedHashSet<>(
        jdbc.queryForList(
            """
                SELECT m.user_id FROM household_memberships m
                WHERE m.household_id=? AND m.status <> 'INVITED'
                  AND COALESCE(m.joined_at, m.created_at) < ?
                  AND (m.left_at IS NULL OR m.left_at >= ?)
                ORDER BY m.user_id
                """,
            UUID.class,
            householdId,
            utc(closes),
            utc(closes)));
  }

  private Map<UUID, List<LocalDate[]>> awayPeriods(
      UUID householdId, LocalDate first, LocalDate last) {
    Map<UUID, List<LocalDate[]>> away = new HashMap<>();
    jdbc.query(
        """
            SELECT user_id, starts_on, ends_on FROM member_away_periods
            WHERE household_id=? AND starts_on <= ? AND ends_on >= ?
            """,
        rs -> {
          away.computeIfAbsent(rs.getObject("user_id", UUID.class), id -> new ArrayList<>())
              .add(
                  new LocalDate[] {
                    rs.getObject("starts_on", LocalDate.class),
                    rs.getObject("ends_on", LocalDate.class)
                  });
        },
        householdId,
        last,
        first);
    return away;
  }

  /** MVP points: chore and Clutch Save points earned in the month (not weekly bonuses). */
  private Map<UUID, Long> points(UUID householdId, Instant opens, Instant nextOpens) {
    Map<UUID, Long> points = new HashMap<>();
    jdbc.query(
        """
            SELECT user_id, SUM(points) AS points FROM progress_events
            WHERE household_id=? AND occurred_at >= ? AND occurred_at < ?
              AND event_type IN ('CHORE_COMPLETED', 'CLUTCH_SAVE')
            GROUP BY user_id
            """,
        rs -> {
          points.put(rs.getObject("user_id", UUID.class), rs.getLong("points"));
        },
        householdId,
        utc(opens),
        utc(nextOpens));
    return points;
  }

  /**
   * Best Teammate: takeovers (a chore finished by someone who wasn't on it, when somebody else was;
   * the takeovers medal's rule) plus Clutch Saves plus thanks received here, in the month (thanks
   * by when they were sent). Closed months are stored, so this only ever reads the month being
   * closed.
   */
  private Map<UUID, Integer> helps(UUID householdId, Instant opens, Instant nextOpens) {
    Map<UUID, Integer> helps = new HashMap<>();
    jdbc.query(
        """
            SELECT user_id, COUNT(*) AS helps FROM (
                SELECT e.user_id FROM progress_events e
                WHERE e.household_id=? AND e.occurred_at >= ? AND e.occurred_at < ?
                  AND (e.event_type='CLUTCH_SAVE'
                       OR (e.event_type='CHORE_COMPLETED'
                           AND (e.details->>'wasAssigned')::boolean IS FALSE
                           AND jsonb_array_length(COALESCE(e.details->'assigneeIds', '[]'::jsonb))
                               > 0))
                UNION ALL
                SELECT t.recipient_user_id FROM thanks t
                WHERE t.household_id=? AND t.created_at >= ? AND t.created_at < ?) help
            GROUP BY user_id
            """,
        rs -> {
          helps.put(rs.getObject("user_id", UUID.class), rs.getInt("helps"));
        },
        householdId,
        utc(opens),
        utc(nextOpens),
        householdId,
        utc(opens),
        utc(nextOpens));
    return helps;
  }

  private static boolean isAway(List<LocalDate[]> periods, LocalDate day) {
    if (periods == null) {
      return false;
    }
    for (LocalDate[] period : periods) {
      if (!day.isBefore(period[0]) && !day.isAfter(period[1])) {
        return true;
      }
    }
    return false;
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }

  private static final class Tally {
    int counted;
    int done;
    int onTime;
    OffsetDateTime lastDoneAt;

    void add(boolean isDone, boolean isOnTime, OffsetDateTime doneAt) {
      counted++;
      if (isDone) {
        done++;
        if (isOnTime) {
          onTime++;
        }
        if (lastDoneAt == null || doneAt.isAfter(lastDoneAt)) {
          lastDoneAt = doneAt;
        }
      }
    }
  }
}
