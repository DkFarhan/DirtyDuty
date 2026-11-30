package com.dirtyduty.app.progress;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads one household month as the monthly walls see it, with the weekly close's credit rules (see
 * {@link WeekSnapshotReader}).
 *
 * <p>Counted for a member: occurrences due in the month (not skipped or cancelled, not a
 * deadline-free When-needed copy) with the member among its current assignees and not away on its
 * due date. A takeover (first completed, before the close, by someone who isn't a current assignee)
 * counts for whoever did it instead, so the assignees neither gain nor lose by it. Done means that
 * first completion is before the close; on time means it is at or before the deadline (always,
 * without one).
 *
 * <p>Only members still in the house at the close are read: someone who left can't win.
 */
@Component
public class MonthSnapshotReader {
  private final JdbcTemplate jdbc;

  public MonthSnapshotReader(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public List<MonthRules.MemberMonth> read(UUID householdId, ZoneId zone, LocalDate month) {
    Instant opens = MonthRules.opensAt(month, zone);
    Instant nextOpens = MonthRules.opensAt(month.plusMonths(1), zone);
    Instant closes = MonthRules.closesAt(month, zone);
    LocalDate lastDay = month.plusMonths(1).minusDays(1);

    Set<UUID> present = presentMembers(householdId, opens, closes);
    Map<UUID, List<LocalDate[]>> away = awayPeriods(householdId, month, lastDay);

    // One row per occurrence and current assignee (an occurrence with no assignee still comes
    // through once, for a takeover), with its first completion before the close and who did it.
    Map<UUID, Occurrence> occurrences = new LinkedHashMap<>();
    jdbc.query(
        """
            SELECT a.id, a.due_at, a.scheduled_for, aa.user_id AS assignee,
                   first.completed_at AS first_done, first.completed_by_user_id AS first_by
            FROM chore_assignments a
            LEFT JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id
            LEFT JOIN LATERAL (
                SELECT c.completed_at, c.completed_by_user_id FROM chore_completions c
                WHERE c.assignment_id=a.id AND c.completed_at < ?
                ORDER BY c.completed_at, c.id LIMIT 1) first ON TRUE
            WHERE a.household_id=?
              AND a.status NOT IN ('SKIPPED', 'CANCELLED')
              AND NOT (a.kind_snapshot='AS_NEEDED' AND a.due_at IS NULL)
              AND ((a.due_at IS NOT NULL AND a.due_at >= ? AND a.due_at < ?)
                   OR (a.due_at IS NULL AND a.scheduled_for BETWEEN ? AND ?))
            """,
        rs -> {
          UUID id = rs.getObject("id", UUID.class);
          Occurrence occurrence = occurrences.get(id);
          if (occurrence == null) {
            occurrence =
                new Occurrence(
                    rs.getObject("due_at", OffsetDateTime.class),
                    rs.getObject("scheduled_for", LocalDate.class),
                    rs.getObject("first_done", OffsetDateTime.class),
                    rs.getObject("first_by", UUID.class),
                    new LinkedHashSet<>());
            occurrences.put(id, occurrence);
          }
          UUID assignee = rs.getObject("assignee", UUID.class);
          if (assignee != null) {
            occurrence.assignees().add(assignee);
          }
        },
        utc(closes),
        householdId,
        utc(opens),
        utc(nextOpens),
        month,
        lastDay);

    Map<UUID, Tally> tallies = new HashMap<>();
    for (Occurrence occurrence : occurrences.values()) {
      LocalDate dueDate =
          ProgressWeeks.dueDate(occurrence.dueAt(), occurrence.scheduledFor(), zone);
      boolean done = occurrence.firstDone() != null;
      boolean onTime =
          done
              && (occurrence.dueAt() == null
                  || !occurrence.firstDone().isAfter(occurrence.dueAt()));
      boolean takeover =
          done
              && occurrence.firstBy() != null
              && !occurrence.assignees().contains(occurrence.firstBy());
      if (takeover) {
        if (present.contains(occurrence.firstBy())) {
          tallies
              .computeIfAbsent(occurrence.firstBy(), id -> new Tally())
              .add(true, onTime, occurrence.firstDone());
        }
        continue;
      }
      for (UUID assignee : occurrence.assignees()) {
        if (!present.contains(assignee) || isAway(away.get(assignee), dueDate)) {
          continue;
        }
        tallies
            .computeIfAbsent(assignee, id -> new Tally())
            .add(done, onTime, occurrence.firstDone());
      }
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

  private record Occurrence(
      OffsetDateTime dueAt,
      LocalDate scheduledFor,
      OffsetDateTime firstDone,
      UUID firstBy,
      Set<UUID> assignees) {}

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
