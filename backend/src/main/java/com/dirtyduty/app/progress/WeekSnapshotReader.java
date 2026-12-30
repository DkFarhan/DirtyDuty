package com.dirtyduty.app.progress;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads one household week as the rules see it: who was present, each member's counted chores and
 * how many were done (and on time) before a cutoff, the house totals, and each member's points. The
 * weekly close, Clutch Save and the live endpoints (Progress, Home, Household member stats) all use
 * this, so they always agree; the month reader applies the same {@link CreditRules}.
 *
 * <p>Occurrences come from {@link OccurrenceCredits}; each present member's outcome for each is
 * {@link CreditRules#outcomes}: credited people did it (on time unless an assignee after the
 * deadline), an uncredited assignee is missed when it was done late and neutral when it was done in
 * time, and an unfinished one counts against every assignee not away on its due date. The house
 * counts each occurrence once, when it is counted for anyone present: done when it was done before
 * the cutoff, on time when a credited person's completion was.
 */
@Component
public class WeekSnapshotReader {
  private final JdbcTemplate jdbc;
  private final OccurrenceCredits occurrenceCredits;

  public WeekSnapshotReader(JdbcTemplate jdbc, OccurrenceCredits occurrenceCredits) {
    this.jdbc = jdbc;
    this.occurrenceCredits = occurrenceCredits;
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
      int houseOnTime) {
    /** The member's week, or null when they weren't present. */
    public MemberWeek member(UUID userId) {
      return members.stream().filter(m -> m.userId().equals(userId)).findFirst().orElse(null);
    }
  }

  /** The week's occurrences with every present member's outcome. */
  private record Week(
      Instant closes,
      Map<UUID, String> present,
      List<OccurrenceCredits.Occurrence> occurrences,
      List<Map<UUID, CreditRules.Outcome>> outcomes) {}

  private Week week(UUID householdId, ZoneId zone, LocalDate weekStart, Instant doneBefore) {
    Instant opens = ProgressWeeks.opensAt(weekStart, zone);
    Instant closes = ProgressWeeks.closesAt(weekStart, zone);
    Instant cutoff = doneBefore.isBefore(closes) ? doneBefore : closes;

    Map<UUID, String> present = presentMembers(householdId, weekStart, opens, closes);
    List<OccurrenceCredits.Occurrence> occurrences =
        occurrenceCredits.loadWeek(householdId, zone, weekStart, cutoff);
    // A When-needed job done this week can have been due in another one.
    LocalDate firstDue = weekStart;
    LocalDate lastDue = weekStart.plusDays(6);
    for (OccurrenceCredits.Occurrence occurrence : occurrences) {
      LocalDate due = ProgressWeeks.dueDate(occurrence.dueAt(), occurrence.scheduledFor(), zone);
      firstDue = due.isBefore(firstDue) ? due : firstDue;
      lastDue = due.isAfter(lastDue) ? due : lastDue;
    }
    Map<UUID, List<LocalDate[]>> away = awayPeriods(householdId, firstDue, lastDue);
    List<Map<UUID, CreditRules.Outcome>> outcomes = new ArrayList<>();
    for (OccurrenceCredits.Occurrence occurrence : occurrences) {
      LocalDate dueDate =
          ProgressWeeks.dueDate(occurrence.dueAt(), occurrence.scheduledFor(), zone);
      Map<UUID, CreditRules.Outcome> all =
          CreditRules.outcomes(
              occurrence.assignees(),
              occurrence.dueAt(),
              occurrence.doneAt(),
              occurrence.credited(),
              user -> isAway(away.get(user), dueDate));
      all.keySet().retainAll(present.keySet());
      outcomes.add(all);
    }
    return new Week(closes, present, occurrences, outcomes);
  }

  /**
   * The week starting {@code weekStart}, counting completions strictly before {@code doneBefore}
   * (the close for a closed week; a completion's own time for Clutch Save).
   */
  public Snapshot read(UUID householdId, ZoneId zone, LocalDate weekStart, Instant doneBefore) {
    Week week = week(householdId, zone, weekStart, doneBefore);
    Map<UUID, int[]> perMember = new HashMap<>();
    int houseDue = 0;
    int houseDone = 0;
    int houseOnTime = 0;
    for (int i = 0; i < week.occurrences().size(); i++) {
      OccurrenceCredits.Occurrence occurrence = week.occurrences().get(i);
      boolean counted = false;
      for (Map.Entry<UUID, CreditRules.Outcome> entry : week.outcomes().get(i).entrySet()) {
        CreditRules.Outcome outcome = entry.getValue();
        if (!outcome.counted()) {
          continue;
        }
        counted = true;
        int[] counts = perMember.computeIfAbsent(entry.getKey(), id -> new int[3]);
        counts[0]++;
        if (outcome.done()) {
          counts[1]++;
          if (outcome.onTime()) {
            counts[2]++;
          }
        }
      }
      if (!counted) {
        continue;
      }
      houseDue++;
      if (occurrence.doneAt() != null) {
        houseDone++;
        if (occurrence.credited().stream()
            .anyMatch(
                person ->
                    CreditRules.onTime(
                        occurrence.assignees().contains(person),
                        occurrence.doneAt(),
                        occurrence.dueAt()))) {
          houseOnTime++;
        }
      }
    }

    Map<UUID, Long> points = points(householdId, weekStart);
    List<MemberWeek> members = new ArrayList<>();
    week.present()
        .forEach(
            (userId, name) -> {
              int[] counts = perMember.getOrDefault(userId, new int[3]);
              members.add(
                  new MemberWeek(
                      userId,
                      name,
                      counts[0],
                      counts[1],
                      counts[2],
                      points.getOrDefault(userId, 0L)));
            });
    return new Snapshot(weekStart, week.closes(), members, houseDue, houseDone, houseOnTime);
  }

  /**
   * The open week as of {@code now}, counting completions up to and including {@code now}: what
   * Home's house card, Home's "Your week", Household member stats and Progress all show, so a chore
   * completed in the same instant as the read is never left out of one of them.
   */
  public Snapshot readLive(UUID householdId, ZoneId zone, LocalDate weekStart, Instant now) {
    return read(householdId, zone, weekStart, now.plusNanos(1_000));
  }

  /**
   * One of a member's counted chores in a week (the same rules as {@link #read}).
   *
   * @param dueDate the household-local due date
   * @param doneAt its first completion before the cutoff, by anyone; null while open
   * @param outcome what it is for this member (never {@link CreditRules.Outcome#NEUTRAL})
   */
  public record CountedChore(
      UUID assignmentId,
      String title,
      String category,
      OffsetDateTime dueAt,
      LocalDate dueDate,
      OffsetDateTime doneAt,
      CreditRules.Outcome outcome) {
    /** Still to do: not done by anyone yet. */
    public boolean open() {
      return outcome == CreditRules.Outcome.UNFINISHED;
    }
  }

  /**
   * The chores counted for one member in the week starting {@code weekStart}, with completions
   * strictly before {@code doneBefore} (capped at the close), due date first. Empty when the member
   * wasn't present that week.
   */
  public List<CountedChore> memberChores(
      UUID householdId, UUID userId, ZoneId zone, LocalDate weekStart, Instant doneBefore) {
    Week week = week(householdId, zone, weekStart, doneBefore);
    List<CountedChore> chores = new ArrayList<>();
    for (int i = 0; i < week.occurrences().size(); i++) {
      CreditRules.Outcome outcome = week.outcomes().get(i).get(userId);
      if (outcome == null || !outcome.counted()) {
        continue;
      }
      OccurrenceCredits.Occurrence occurrence = week.occurrences().get(i);
      chores.add(
          new CountedChore(
              occurrence.id(),
              occurrence.title(),
              occurrence.category(),
              occurrence.dueAt(),
              ProgressWeeks.dueDate(occurrence.dueAt(), occurrence.scheduledFor(), zone),
              occurrence.doneAt(),
              outcome));
    }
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
}
