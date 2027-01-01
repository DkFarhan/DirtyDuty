package com.dirtyduty.app.service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Fairness effort (E8): how much chore work each member has done, and how many days they were
 * around to do it. A completion's {@code effort_points} is the chore's effort (difficulty 1–5) when
 * it was done. This is fairness effort only; reward points (bonuses, streaks) are a separate,
 * future number and never feed into it.
 */
@Component
public class EffortLedger {
  /** How far back "lately" looks. */
  public static final int WINDOW_DAYS = 28;

  /** Fewer present days than this count as this many, so newcomers aren't treated as idle. */
  public static final int MIN_PRESENT_DAYS = 7;

  private final JdbcTemplate jdbc;
  private final AwayPeriods awayPeriods;

  public EffortLedger(JdbcTemplate jdbc, AwayPeriods awayPeriods) {
    this.jdbc = jdbc;
    this.awayPeriods = awayPeriods;
  }

  /**
   * Completed fairness effort per member from {@code from} up to and including {@code to}: the
   * points of each completed occurrence's latest completion, in full to each person credited with
   * it (never split).
   */
  public Map<UUID, Integer> completedEffort(
      UUID householdId, OffsetDateTime from, OffsetDateTime to) {
    Map<UUID, Integer> effort = new HashMap<>();
    jdbc.query(
        """
            SELECT cr.user_id, SUM(last.effort_points)
            FROM chore_assignments a
            JOIN LATERAL (SELECT id, completed_at, effort_points
                          FROM chore_completions c WHERE c.assignment_id=a.id
                          ORDER BY c.completed_at DESC, c.attempt_number DESC LIMIT 1) last ON TRUE
            JOIN completion_credits cr ON cr.completion_id=last.id
            -- Only what was done in this time, not the home's whole history.
            WHERE a.id IN (SELECT w.assignment_id FROM chore_completions w
                           WHERE w.household_id=? AND w.completed_at>=? AND w.completed_at<=?)
              AND a.status='COMPLETED'
              AND last.completed_at>=? AND last.completed_at<=?
            GROUP BY cr.user_id
            """,
        rs -> {
          effort.put(rs.getObject(1, UUID.class), rs.getInt(2));
        },
        householdId,
        from,
        to,
        from,
        to);
    return effort;
  }

  /**
   * Days in {@code [from, until)} each active member was a member and not away. Members who are no
   * longer active are left out.
   */
  public Map<UUID, Integer> presentDays(UUID householdId, LocalDate from, LocalDate until) {
    Snapshot presence = presence(householdId);
    Map<UUID, Integer> days = new LinkedHashMap<>();
    for (UUID userId : presence.joinedOn.keySet()) {
      days.put(userId, presence.presentDays(userId, from, until));
    }
    return days;
  }

  /**
   * What Balanced reads, loaded once for a household and kept up to date by the caller as it
   * assigns: completed effort from {@value #WINDOW_DAYS} days before {@code today} up to {@code
   * now}, the pending occurrences dated from today on, membership start days and away periods.
   */
  public Workloads workloads(UUID householdId, ZoneId zone, LocalDate today, OffsetDateTime now) {
    return workloads(householdId, zone, today, now, false);
  }

  /**
   * With {@code nobodyAway}: as if the away days that aren't over had never been set. Each turn
   * they touched counts for whoever would have it then ({@link AwayPlan#usual}), also one that is
   * paused because everyone is away.
   */
  Workloads workloads(
      UUID householdId, ZoneId zone, LocalDate today, OffsetDateTime now, boolean nobodyAway) {
    LocalDate windowStart = today.minusDays(WINDOW_DAYS);
    OffsetDateTime since = windowStart.atStartOfDay(zone).toOffsetDateTime();
    Map<UUID, Integer> completed = completedEffort(householdId, since, now);
    if (nobodyAway) {
      creditUsualPeople(householdId, since, now, completed);
    }
    Map<UUID, PendingWork> pending = new HashMap<>();
    jdbc.query(
        """
            SELECT a.id, a.scheduled_for, a.difficulty_snapshot,
                   ARRAY(SELECT aa.user_id FROM chore_assignment_assignees aa
                         WHERE aa.assignment_id=a.id ORDER BY aa.user_id) users
            FROM chore_assignments a
            WHERE a.household_id=? AND a.status='PENDING' AND a.scheduled_for>=?
            """,
        rs -> {
          pending.put(
              rs.getObject("id", UUID.class),
              new PendingWork(
                  rs.getObject("scheduled_for", LocalDate.class),
                  rs.getInt("difficulty_snapshot"),
                  uuids(rs.getArray("users"))));
        },
        householdId,
        today);
    Snapshot presence = presence(householdId);
    if (nobodyAway) {
      List<AwayPeriods.Period> notOver = notOver(presence.periods(), today);
      giveToUsualPeople(householdId, windowStart, today, notOver, pending, completed);
      presence =
          new Snapshot(
              presence.joinedOn(),
              presence.periods().stream().filter(period -> !notOver.contains(period)).toList());
    }
    return new Workloads(householdId, today, windowStart, completed, pending, presence);
  }

  /**
   * The turns away days touched, for whoever would have them with nobody away: the covered ones,
   * the ones paused because everyone is away, and those of a fixed chore ({@link
   * #fixedWithNobodyAway}). One that was paused on a day gone by would have been done.
   */
  private void giveToUsualPeople(
      UUID householdId,
      LocalDate from,
      LocalDate today,
      List<AwayPeriods.Period> notOver,
      Map<UUID, PendingWork> pending,
      Map<UUID, Integer> completed) {
    jdbc.query(
        """
            SELECT a.id, a.scheduled_for, a.planned_for, a.date_overridden, a.difficulty_snapshot,
                   a.metadata->>'awayPlan' away_plan,
                   ARRAY(SELECT aa.user_id FROM chore_assignment_assignees aa
                         WHERE aa.assignment_id=a.id ORDER BY aa.user_id) users,
                   CASE WHEN s.assignment_strategy='FIXED' AND NOT a.assignees_overridden THEN
                       COALESCE(
                           ARRAY(SELECT person::uuid
                                 FROM jsonb_array_elements_text(
                                     s.strategy_config->'participantUserIds')
                                     WITH ORDINALITY AS people(person, place)
                                 ORDER BY place
                                 LIMIT GREATEST(1, COALESCE(
                                     (s.strategy_config->>'peopleNeeded')::int, 1))),
                           ARRAY[]::uuid[])
                   END fixed_people,
                   s.fixed_assignee_user_id
            FROM chore_assignments a LEFT JOIN chore_schedules s ON s.id=a.schedule_id
            WHERE a.household_id=?
              AND ((a.status='PENDING' AND a.scheduled_for>=?)
                   OR (a.status='SKIPPED' AND a.away_paused AND a.scheduled_for>=?))
            """,
        rs -> {
          LocalDate day = rs.getObject("scheduled_for", LocalDate.class);
          int effort = rs.getInt("difficulty_snapshot");
          List<UUID> saved = uuids(rs.getArray("users"));
          List<UUID> people = AwayPlan.parse(rs.getString("away_plan")).peopleWithNobodyAway(saved);
          if (rs.getArray("fixed_people") != null) {
            List<UUID> chosen = uuids(rs.getArray("fixed_people"));
            UUID only = rs.getObject("fixed_assignee_user_id", UUID.class);
            if (chosen.isEmpty() && only != null) {
              chosen = List.of(only);
            }
            LocalDate planned = rs.getObject("planned_for", LocalDate.class);
            people =
                fixedWithNobodyAway(
                    saved,
                    chosen,
                    rs.getBoolean("date_overridden"),
                    person ->
                        notOver.stream()
                            .anyMatch(p -> p.userId().equals(person) && p.covers(planned)));
          }
          if (!day.isBefore(today)) {
            pending.put(rs.getObject("id", UUID.class), new PendingWork(day, effort, people));
            return;
          }
          for (UUID person : people) {
            if (notOver.stream().anyMatch(p -> p.userId().equals(person) && p.covers(day))) {
              completed.merge(person, effort, Integer::sum);
            }
          }
        },
        householdId,
        today,
        from);
  }

  /** The away days that "nobody away" leaves out: those still to come or running. */
  static List<AwayPeriods.Period> notOver(List<AwayPeriods.Period> periods, LocalDate today) {
    return periods.stream()
        .filter(period -> !period.levelled() && !period.endsOn().isBefore(today))
        .toList();
  }

  /**
   * Whose turn of a fixed chore this is with nobody away. {@code chosen} are the people the chore
   * has now, {@code awayThen} whether someone is away on the day it was planned for. A turn on its
   * own day follows the chore, and so does one without people (paused). One moved by hand stays
   * with the people {@code saved} on it, also after the chore went to somebody else, and with those
   * of the group who are only missing because they are away.
   */
  static List<UUID> fixedWithNobodyAway(
      List<UUID> saved, List<UUID> chosen, boolean moved, Predicate<UUID> awayThen) {
    if (!moved || saved.isEmpty()) {
      return chosen;
    }
    if (!chosen.containsAll(saved)) {
      return saved;
    }
    return chosen.stream().filter(p -> saved.contains(p) || awayThen.test(p)).toList();
  }

  /** Moves what was done of the turns away days touched to whoever would have had them. */
  private void creditUsualPeople(
      UUID householdId, OffsetDateTime from, OffsetDateTime to, Map<UUID, Integer> completed) {
    jdbc.query(
        """
            SELECT a.metadata->>'awayPlan' away_plan, last.effort_points,
                   ARRAY(SELECT cr.user_id FROM completion_credits cr
                         WHERE cr.completion_id=last.id) users
            FROM chore_assignments a
            JOIN LATERAL (SELECT id, completed_at, effort_points
                          FROM chore_completions c WHERE c.assignment_id=a.id
                          ORDER BY c.completed_at DESC, c.attempt_number DESC LIMIT 1) last ON TRUE
            WHERE a.id IN (SELECT w.assignment_id FROM chore_completions w
                           WHERE w.household_id=? AND w.completed_at>=? AND w.completed_at<=?)
              AND a.status='COMPLETED' AND last.completed_at>=? AND last.completed_at<=?
              AND jsonb_array_length(a.metadata->'awayPlan'->'before')>0
            """,
        rs -> {
          int effort = rs.getInt("effort_points");
          List<UUID> users = uuids(rs.getArray("users"));
          for (UUID person : users) {
            completed.merge(person, -effort, Integer::sum);
          }
          for (UUID person :
              AwayPlan.parse(rs.getString("away_plan")).peopleWithNobodyAway(users)) {
            completed.merge(person, effort, Integer::sum);
          }
        },
        householdId,
        from,
        to,
        from,
        to);
  }

  private Snapshot presence(UUID householdId) {
    Map<UUID, LocalDate> joinedOn = new LinkedHashMap<>();
    jdbc.query(
        """
            SELECT m.user_id, (m.joined_at AT TIME ZONE h.timezone)::date joined_on
            FROM household_memberships m JOIN households h ON h.id=m.household_id
            WHERE m.household_id=? AND m.status='ACTIVE'
            ORDER BY m.user_id
            """,
        rs -> {
          joinedOn.put(
              rs.getObject("user_id", UUID.class), rs.getObject("joined_on", LocalDate.class));
        },
        householdId);
    return new Snapshot(joinedOn, awayPeriods.household(householdId));
  }

  private static List<UUID> uuids(java.sql.Array array) throws java.sql.SQLException {
    List<UUID> ids = new ArrayList<>();
    if (array != null) {
      for (Object value : (Object[]) array.getArray()) {
        ids.add(value instanceof UUID id ? id : UUID.fromString(String.valueOf(value)));
      }
    }
    return List.copyOf(ids);
  }

  /** A pending occurrence's date, fairness effort and people. */
  public record PendingWork(LocalDate day, int effort, List<UUID> users) {}

  /** Membership start days of active members and the household's away periods. */
  private record Snapshot(Map<UUID, LocalDate> joinedOn, List<AwayPeriods.Period> periods) {
    int presentDays(UUID userId, LocalDate from, LocalDate until) {
      if (!joinedOn.containsKey(userId)) {
        return 0;
      }
      LocalDate joined = joinedOn.get(userId);
      LocalDate start = joined != null && joined.isAfter(from) ? joined : from;
      if (!start.isBefore(until)) {
        return 0;
      }
      long days = start.until(until, java.time.temporal.ChronoUnit.DAYS);
      for (AwayPeriods.Period period : periods) {
        if (!period.userId().equals(userId)) {
          continue;
        }
        LocalDate awayFrom = period.startsOn().isAfter(start) ? period.startsOn() : start;
        LocalDate awayUntil = period.returnsOn().isBefore(until) ? period.returnsOn() : until;
        if (awayFrom.isBefore(awayUntil)) {
          days -= awayFrom.until(awayUntil, java.time.temporal.ChronoUnit.DAYS);
        }
      }
      return (int) Math.max(0, days);
    }
  }

  /** A member's workload for a pick: effort over present days (at least the minimum). */
  public record Workload(UUID userId, long effort, int presentDays) {
    /** Lower workload first, compared exactly (no floating point). */
    static final Comparator<Workload> LIGHTEST_FIRST =
        (left, right) ->
            Long.compare(left.effort * right.presentDays, right.effort * left.presentDays);
  }

  /**
   * Balanced's working view of one household during a generation run. Picks read it; every
   * assignment Balanced makes (or re-makes) is written back through {@link #assigned} so later
   * picks in the same run see it, without reloading.
   */
  public static final class Workloads {
    private final UUID householdId;
    private final LocalDate today;
    private final LocalDate windowStart;
    private final Map<UUID, Integer> completed;
    private final Map<UUID, PendingWork> pending;
    private final Snapshot presence;
    private final Map<UUID, Map<UUID, OffsetDateTime>> lastDoneBySchedule = new HashMap<>();

    Workloads(
        UUID householdId,
        LocalDate today,
        LocalDate windowStart,
        Map<UUID, Integer> completed,
        Map<UUID, PendingWork> pending,
        Snapshot presence) {
      this.householdId = householdId;
      this.today = today;
      this.windowStart = windowStart;
      this.completed = completed;
      this.pending = pending;
      this.presence = presence;
    }

    public UUID householdId() {
      return householdId;
    }

    public LocalDate today() {
      return today;
    }

    /** Each person's latest completion of a schedule, loaded once per schedule per run. */
    public Map<UUID, OffsetDateTime> lastDone(
        UUID scheduleId, java.util.function.Function<UUID, Map<UUID, OffsetDateTime>> loader) {
      return lastDoneBySchedule.computeIfAbsent(scheduleId, loader);
    }

    /**
     * Workload for an occurrence on {@code day}: completed effort in the window, plus the effort of
     * pending occurrences already theirs dated from today through {@code day} (leaving out {@code
     * exclude}, the occurrence being re-picked), over the days they were present from the window
     * start up to {@code day} (at least {@value #MIN_PRESENT_DAYS}).
     */
    public Workload workload(UUID userId, LocalDate day, UUID exclude) {
      LocalDate last = day.isBefore(today) ? today : day;
      long effort = completed.getOrDefault(userId, 0);
      for (Map.Entry<UUID, PendingWork> entry : pending.entrySet()) {
        PendingWork work = entry.getValue();
        if (!entry.getKey().equals(exclude)
            && work.users().contains(userId)
            && !work.day().isBefore(today)
            && !work.day().isAfter(last)) {
          effort += work.effort();
        }
      }
      int present = Math.max(MIN_PRESENT_DAYS, presence.presentDays(userId, windowStart, last));
      return new Workload(userId, effort, present);
    }

    /**
     * The {@code count} lightest of {@code eligible} (in participant order) for {@code day}. Ties
     * go to whoever completed this chore longest ago (never counts as longest), then to the earlier
     * participant.
     */
    public List<UUID> pick(
        List<UUID> eligible,
        LocalDate day,
        int count,
        Map<UUID, OffsetDateTime> lastDone,
        UUID exclude) {
      List<Workload> loads = new ArrayList<>();
      for (UUID userId : eligible) {
        loads.add(workload(userId, day, exclude));
      }
      Comparator<Workload> longestSinceDone =
          (left, right) -> {
            OffsetDateTime a = lastDone.get(left.userId());
            OffsetDateTime b = lastDone.get(right.userId());
            if (a == null || b == null) {
              return a == null ? (b == null ? 0 : -1) : 1;
            }
            return a.compareTo(b);
          };
      // List.sort is stable, so equal people keep participant order.
      loads.sort(Workload.LIGHTEST_FIRST.thenComparing(longestSinceDone));
      return loads.stream().limit(Math.max(0, count)).map(Workload::userId).toList();
    }

    /** Records who now has a pending occurrence ({@code users} empty: it no longer counts). */
    public void assigned(UUID occurrenceId, LocalDate day, int effort, List<UUID> users) {
      if (users == null || users.isEmpty() || day == null) {
        pending.remove(occurrenceId);
      } else {
        pending.put(occurrenceId, new PendingWork(day, effort, List.copyOf(users)));
      }
    }
  }
}
