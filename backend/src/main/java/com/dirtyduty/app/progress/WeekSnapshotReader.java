package com.dirtyduty.app.progress;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads one household week as the rules see it: who was present, each member's counted chores and
 * how many were done (and on time) before a cutoff, the house totals, and each member's points. The
 * weekly close, Clutch Save and the live endpoints all use this, so they always agree.
 *
 * <p>Counted for a member: occurrences due in the week (see {@link ProgressWeeks#dueDate}), not
 * skipped or cancelled, with the member among its current assignees; except When-needed copies
 * without a deadline, and anything due on a day the member is away. Done means its first
 * completion, by anyone, is before the cutoff; on time means that completion is at or before the
 * deadline (always, without one). The house counts each occurrence once.
 */
@Component
public class WeekSnapshotReader {
  private final JdbcTemplate jdbc;

  public WeekSnapshotReader(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public record MemberWeek(
      UUID userId, String displayName, int counted, int done, int onTime, long points) {
    public int unfinished() {
      return counted - done;
    }
  }

  public record Snapshot(
      LocalDate weekStart,
      Instant closesAt,
      List<MemberWeek> members,
      int houseDue,
      int houseDone,
      int houseOnTime) {}

  /**
   * The week starting {@code weekStart}, counting completions strictly before {@code doneBefore}
   * (the close for a closed week; a completion's own time for Clutch Save).
   */
  public Snapshot read(UUID householdId, ZoneId zone, LocalDate weekStart, Instant doneBefore) {
    Instant opens = ProgressWeeks.opensAt(weekStart, zone);
    Instant nextOpens = ProgressWeeks.opensAt(weekStart.plusWeeks(1), zone);
    Instant closes = ProgressWeeks.closesAt(weekStart, zone);
    Instant cutoff = doneBefore.isBefore(closes) ? doneBefore : closes;
    LocalDate sunday = weekStart.plusDays(6);

    Map<UUID, String> present = presentMembers(householdId, weekStart, opens, closes);
    Map<UUID, List<LocalDate[]>> away = awayPeriods(householdId, weekStart, sunday);
    Map<UUID, Long> points = points(householdId, weekStart);

    List<Row> rows =
        jdbc.query(
            """
                SELECT a.id, aa.user_id, a.due_at, a.scheduled_for,
                       (SELECT MIN(c.completed_at) FROM chore_completions c
                        WHERE c.assignment_id=a.id AND c.completed_at < ?) AS first_done
                FROM chore_assignments a
                JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id
                WHERE a.household_id=?
                  AND a.status NOT IN ('SKIPPED', 'CANCELLED')
                  AND NOT (a.kind_snapshot='AS_NEEDED' AND a.due_at IS NULL)
                  AND ((a.due_at IS NOT NULL AND a.due_at >= ? AND a.due_at < ?)
                       OR (a.due_at IS NULL AND a.scheduled_for BETWEEN ? AND ?))
                """,
            (rs, row) ->
                new Row(
                    rs.getObject("id", UUID.class),
                    rs.getObject("user_id", UUID.class),
                    rs.getObject("due_at", OffsetDateTime.class),
                    rs.getObject("scheduled_for", LocalDate.class),
                    rs.getObject("first_done", OffsetDateTime.class)),
            utc(cutoff),
            householdId,
            utc(opens),
            utc(nextOpens),
            weekStart,
            sunday);

    Map<UUID, int[]> perMember = new HashMap<>();
    Set<UUID> houseDue = new HashSet<>();
    Set<UUID> houseDone = new HashSet<>();
    Set<UUID> houseOnTime = new HashSet<>();
    for (Row row : rows) {
      if (!present.containsKey(row.userId())) {
        continue;
      }
      LocalDate dueDate = ProgressWeeks.dueDate(row.dueAt(), row.scheduledFor(), zone);
      if (isAway(away.get(row.userId()), dueDate)) {
        continue;
      }
      int[] counts = perMember.computeIfAbsent(row.userId(), id -> new int[3]);
      counts[0]++;
      houseDue.add(row.assignmentId());
      if (row.firstDone() != null) {
        counts[1]++;
        houseDone.add(row.assignmentId());
        if (row.dueAt() == null || !row.firstDone().isAfter(row.dueAt())) {
          counts[2]++;
          houseOnTime.add(row.assignmentId());
        }
      }
    }

    List<MemberWeek> members = new ArrayList<>();
    present.forEach(
        (userId, name) -> {
          int[] counts = perMember.getOrDefault(userId, new int[3]);
          members.add(
              new MemberWeek(
                  userId, name, counts[0], counts[1], counts[2], points.getOrDefault(userId, 0L)));
        });
    return new Snapshot(
        weekStart, closes, members, houseDue.size(), houseDone.size(), houseOnTime.size());
  }

  /**
   * The open week as of {@code now}, counting completions up to and including {@code now}: what
   * Home's house card and Progress's house figure both show, so a chore completed in the same
   * instant as the read is never left out of one of them.
   */
  public Snapshot readLive(UUID householdId, ZoneId zone, LocalDate weekStart, Instant now) {
    return read(householdId, zone, weekStart, now.plusNanos(1_000));
  }

  /**
   * One of a member's counted chores in a week (the same rules as {@link #read}).
   *
   * @param dueDate the household-local due date
   * @param firstDoneAt the first completion, by anyone, before the cutoff; null while open
   * @param firstDoneBy who made that completion; null with it
   */
  public record CountedChore(
      UUID assignmentId,
      String title,
      String category,
      OffsetDateTime dueAt,
      LocalDate dueDate,
      OffsetDateTime firstDoneAt,
      UUID firstDoneBy) {}

  /**
   * The chores counted for one member in the week starting {@code weekStart}, with completions
   * strictly before {@code doneBefore} (capped at the close), due date first. Empty when the member
   * wasn't present that week.
   */
  public List<CountedChore> memberChores(
      UUID householdId, UUID userId, ZoneId zone, LocalDate weekStart, Instant doneBefore) {
    Instant opens = ProgressWeeks.opensAt(weekStart, zone);
    Instant nextOpens = ProgressWeeks.opensAt(weekStart.plusWeeks(1), zone);
    Instant closes = ProgressWeeks.closesAt(weekStart, zone);
    Instant cutoff = doneBefore.isBefore(closes) ? doneBefore : closes;
    LocalDate sunday = weekStart.plusDays(6);
    if (!presentMembers(householdId, weekStart, opens, closes).containsKey(userId)) {
      return List.of();
    }
    List<LocalDate[]> away = awayPeriods(householdId, weekStart, sunday).get(userId);
    List<CountedChore> chores = new ArrayList<>();
    jdbc.query(
        """
            SELECT a.id, a.title_snapshot, cat.name AS category, a.due_at, a.scheduled_for,
                   first.completed_at AS first_done_at, first.completed_by_user_id AS first_done_by
            FROM chore_assignments a
            JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id AND aa.user_id=?
            LEFT JOIN chores ch ON ch.id=a.chore_id
            LEFT JOIN chore_categories cat ON cat.id=ch.category_id
            LEFT JOIN LATERAL (SELECT c.completed_at, c.completed_by_user_id
                               FROM chore_completions c
                               WHERE c.assignment_id=a.id AND c.completed_at < ?
                               ORDER BY c.completed_at, c.id LIMIT 1) first ON TRUE
            WHERE a.household_id=?
              AND a.status NOT IN ('SKIPPED', 'CANCELLED')
              AND NOT (a.kind_snapshot='AS_NEEDED' AND a.due_at IS NULL)
              AND ((a.due_at IS NOT NULL AND a.due_at >= ? AND a.due_at < ?)
                   OR (a.due_at IS NULL AND a.scheduled_for BETWEEN ? AND ?))
            ORDER BY a.due_at NULLS LAST, a.scheduled_for, a.id
            """,
        rs -> {
          OffsetDateTime dueAt = rs.getObject("due_at", OffsetDateTime.class);
          LocalDate dueDate =
              ProgressWeeks.dueDate(dueAt, rs.getObject("scheduled_for", LocalDate.class), zone);
          if (!isAway(away, dueDate)) {
            chores.add(
                new CountedChore(
                    rs.getObject("id", UUID.class),
                    rs.getString("title_snapshot"),
                    rs.getString("category"),
                    dueAt,
                    dueDate,
                    rs.getObject("first_done_at", OffsetDateTime.class),
                    rs.getObject("first_done_by", UUID.class)));
          }
        },
        userId,
        utc(cutoff),
        householdId,
        utc(opens),
        utc(nextOpens),
        weekStart,
        sunday);
    return chores;
  }

  /**
   * Members present in the week: joined before its close and not left before its Monday 00:00.
   * Invitations that were never accepted don't count.
   */
  private Map<UUID, String> presentMembers(
      UUID householdId, LocalDate weekStart, Instant opens, Instant closes) {
    Map<UUID, String> present = new LinkedHashMap<>();
    jdbc.query(
        """
            SELECT m.user_id,
                   CASE WHEN m.status='ACTIVE' THEN u.display_name ELSE 'Former member' END
                       AS display_name
            FROM household_memberships m
            JOIN users u ON u.id=m.user_id
            WHERE m.household_id=? AND m.status <> 'INVITED'
              AND COALESCE(m.joined_at, m.created_at) < ?
              AND (m.left_at IS NULL OR m.left_at >= ?)
            ORDER BY m.user_id
            """,
        rs -> {
          present.put(rs.getObject("user_id", UUID.class), rs.getString("display_name"));
        },
        householdId,
        utc(closes),
        utc(opens));
    return present;
  }

  private Map<UUID, List<LocalDate[]>> awayPeriods(
      UUID householdId, LocalDate monday, LocalDate sunday) {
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
        sunday,
        monday);
    return away;
  }

  /** Weekly ranking points: chore and Clutch Save points (not weekly bonuses) for the week. */
  private Map<UUID, Long> points(UUID householdId, LocalDate weekStart) {
    Map<UUID, Long> points = new HashMap<>();
    jdbc.query(
        """
            SELECT user_id, SUM(points) AS points FROM progress_events
            WHERE household_id=? AND week_start=?
              AND event_type IN ('CHORE_COMPLETED', 'CLUTCH_SAVE')
            GROUP BY user_id
            """,
        rs -> {
          points.put(rs.getObject("user_id", UUID.class), rs.getLong("points"));
        },
        householdId,
        weekStart);
    return points;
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

  private record Row(
      UUID assignmentId,
      UUID userId,
      OffsetDateTime dueAt,
      LocalDate scheduledFor,
      OffsetDateTime firstDone) {}
}
