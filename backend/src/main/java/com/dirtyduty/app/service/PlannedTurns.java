package com.dirtyduty.app.service;

import com.dirtyduty.app.entity.Chore;
import com.dirtyduty.app.progress.OccurrenceCredits;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Reads planned turns with their people in one query, so generation can compare them in memory and
 * only touch the ones that change. Read-only; the caller holds the household and schedule locks.
 */
@Component
class PlannedTurns {
  private final JdbcTemplate jdbc;

  PlannedTurns(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * A turn as it is stored. {@code people} are in id order; {@code judgedDueAt} is the deadline it
   * is late by (the first one missed, else {@code dueAt}).
   */
  record Turn(
      UUID id,
      UUID scheduleId,
      String kind,
      String status,
      LocalDate plannedFor,
      LocalDate scheduledFor,
      OffsetDateTime dueAt,
      OffsetDateTime judgedDueAt,
      String title,
      String priority,
      int difficulty,
      Integer estimatedMinutes,
      boolean exitCancelled,
      boolean closedAtExit,
      boolean dateOverridden,
      boolean assigneesOverridden,
      boolean awayPaused,
      UUID assignedTo,
      UUID label,
      boolean waitsForReturn,
      boolean peopleAddedTogether,
      List<UUID> people,
      AwayPlan awayPlan) {
    /** The person the planner has somebody stand in for; {@link #label} is who is shown. */
    UUID awayFrom() {
      return awayPlan.slot() == null ? label : awayPlan.slot().person();
    }

    /** Whether it is shown as, or planned as, covered for {@code person}. */
    boolean covers(UUID person) {
      return person.equals(label) || person.equals(awayFrom());
    }

    boolean calendar() {
      return "CALENDAR".equals(kind);
    }

    boolean pending() {
      return "PENDING".equals(status);
    }

    /** Skipped because everyone who would do it is away. */
    boolean pausedForAway() {
      return "SKIPPED".equals(status) && awayPaused;
    }

    /** To do on its own day, at this deadline ({@code null}: none). */
    boolean isOn(LocalDate day, OffsetDateTime due) {
      return scheduledFor.equals(day)
          && (dueAt == null ? due == null : due != null && dueAt.isEqual(due));
    }

    /** Still says what the chore says now. */
    boolean describes(Chore chore) {
      return title.equals(chore.getTitle())
          && priority.equals(chore.getDefaultPriority().name())
          && difficulty == chore.getDifficulty()
          && Objects.equals(estimatedMinutes, chore.getEstimatedMinutes());
    }

    /** The person kept on the turn itself is one of its people (older turns had only that one). */
    boolean listsItsAssignee() {
      return assignedTo == null || people.contains(assignedTo);
    }

    /** Its people, the one kept on the turn itself first. */
    List<UUID> peopleInOrder() {
      if (assignedTo == null || !people.contains(assignedTo)) {
        return people;
      }
      List<UUID> ordered = new ArrayList<>(people);
      ordered.remove(assignedTo);
      ordered.addFirst(assignedTo);
      return List.copyOf(ordered);
    }

    /** Stored exactly as giving it to {@code assignees}, covering for {@code from}, would. */
    boolean isWith(List<UUID> assignees, UUID from) {
      return peopleAddedTogether
          && Objects.equals(awayFrom(), from)
          && Objects.equals(assignedTo, assignees.isEmpty() ? null : assignees.getFirst())
          && people.size() == assignees.size()
          && Set.copyOf(people).equals(Set.copyOf(assignees));
    }
  }

  private static final String TURN =
      """
      SELECT a.id, a.schedule_id, a.kind_snapshot, a.status, a.planned_for, a.scheduled_for,
             a.due_at, %s judged_due_at, a.title_snapshot, a.priority_snapshot, a.difficulty_snapshot,
             a.estimated_minutes_snapshot, a.cancelled_by_membership_exit, a.date_overridden,
             a.assignees_overridden, a.away_paused, a.assigned_to_user_id, a.away_from_user_id,
             a.metadata->>'awayShiftedDue' IS NOT NULL waits_for_return,
             a.metadata->>'awayPlan' away_plan,
             a.metadata->>'closedAtExit' IS NOT NULL closed_at_exit,
             (SELECT COUNT(DISTINCT aa.created_at)<=1 FROM chore_assignment_assignees aa
              WHERE aa.assignment_id=a.id) added_together,
             ARRAY(SELECT aa.user_id FROM chore_assignment_assignees aa
                   WHERE aa.assignment_id=a.id ORDER BY aa.user_id) people
      FROM chore_assignments a
      """
          .formatted(OccurrenceCredits.DUE_AT);

  /** One turn as it is now. */
  Turn one(UUID id) {
    return jdbc.queryForObject(TURN + " WHERE a.id=?", (rs, row) -> turn(rs), id);
  }

  /** A calendar chore's turns planned from {@code from} on, by planned day (one a day at most). */
  Map<LocalDate, Turn> calendar(UUID scheduleId, LocalDate from) {
    Map<LocalDate, Turn> turns = new HashMap<>();
    jdbc.query(
        TURN + " WHERE a.schedule_id=? AND a.kind_snapshot='CALENDAR' AND a.planned_for>=?",
        rs -> {
          Turn turn = turn(rs);
          turns.put(turn.plannedFor(), turn);
        },
        scheduleId,
        from);
    return turns;
  }

  /**
   * Every turn generation looks at for these schedules, by schedule: calendar turns planned for or
   * moved to {@code from} or later, all turns of a one-time chore, and the open copies of the other
   * kinds. Each part follows an index, so a long history isn't read.
   */
  Map<UUID, List<Turn>> household(
      UUID householdId, Collection<UUID> scheduleIds, Collection<UUID> oneTime, LocalDate from) {
    Map<UUID, List<Turn>> turns = new HashMap<>();
    jdbc.query(
        TURN
            + """
               WHERE a.id IN (
                  SELECT p.id FROM chore_assignments p
                  WHERE p.schedule_id IN (SELECT unnest(CAST(? AS uuid[]))) AND p.kind_snapshot='CALENDAR'
                    AND p.planned_for>=?
                  UNION
                  SELECT m.id FROM chore_assignments m
                  WHERE m.household_id=? AND m.schedule_id IS NOT NULL AND m.scheduled_for>=?
                  UNION
                  SELECT c.id FROM chore_assignments c
                  WHERE c.schedule_id IN (SELECT unnest(CAST(? AS uuid[]))) AND c.kind_snapshot<>'CALENDAR'
                    AND c.status IN ('PENDING','SUBMITTED')
                  UNION
                  SELECT o.id FROM chore_assignments o WHERE o.schedule_id IN (SELECT unnest(CAST(? AS uuid[]))))
              """,
        rs -> {
          Turn turn = turn(rs);
          turns.computeIfAbsent(turn.scheduleId(), id -> new ArrayList<>()).add(turn);
        },
        array(scheduleIds),
        from,
        householdId,
        from,
        array(scheduleIds),
        array(oneTime));
    return turns;
  }

  /** Who was already told a repeating chore is theirs, by schedule. */
  Map<UUID, Set<UUID>> announced(Collection<UUID> scheduleIds) {
    Map<UUID, Set<UUID>> announced = new HashMap<>();
    jdbc.query(
        """
            SELECT schedule_id, user_id FROM recurring_chore_assignment_announcements
            WHERE schedule_id IN (SELECT unnest(CAST(? AS uuid[])))
            """,
        rs -> {
          announced
              .computeIfAbsent(rs.getObject("schedule_id", UUID.class), id -> new HashSet<>())
              .add(rs.getObject("user_id", UUID.class));
        },
        array(scheduleIds));
    return announced;
  }

  private static Turn turn(ResultSet rs) throws SQLException {
    return new Turn(
        rs.getObject("id", UUID.class),
        rs.getObject("schedule_id", UUID.class),
        rs.getString("kind_snapshot"),
        rs.getString("status"),
        rs.getObject("planned_for", LocalDate.class),
        rs.getObject("scheduled_for", LocalDate.class),
        rs.getObject("due_at", OffsetDateTime.class),
        rs.getObject("judged_due_at", OffsetDateTime.class),
        rs.getString("title_snapshot"),
        rs.getString("priority_snapshot"),
        rs.getInt("difficulty_snapshot"),
        (Integer) rs.getObject("estimated_minutes_snapshot"),
        rs.getBoolean("cancelled_by_membership_exit"),
        rs.getBoolean("closed_at_exit"),
        rs.getBoolean("date_overridden"),
        rs.getBoolean("assignees_overridden"),
        rs.getBoolean("away_paused"),
        rs.getObject("assigned_to_user_id", UUID.class),
        rs.getObject("away_from_user_id", UUID.class),
        rs.getBoolean("waits_for_return"),
        rs.getBoolean("added_together"),
        uuids(rs.getArray("people")),
        AwayPlan.parse(rs.getString("away_plan")));
  }

  /** SQL: whom the planner has somebody stand in for on {@code a} (see {@link AwayPlan#slot}). */
  static final String SLOT =
      "NULLIF(COALESCE(a.metadata->'awayPlan'->>'slot', a.away_from_user_id::text), '')::uuid";

  /**
   * A chore's turns that count for its rotation (all but the cancelled ones), as Take turns and
   * Week by week read them for any day.
   */
  static final class History {
    private record Entry(
        LocalDate plannedFor,
        boolean calendar,
        UUID assignedTo,
        UUID awayFrom,
        boolean reassigned,
        AwayPlan awayPlan,
        List<UUID> people) {
      /** Whose day it was: covered days are the person's they were covered for. */
      UUID owner() {
        return awayFrom != null ? awayFrom : assignedTo;
      }
    }

    static final History NONE = new History(List.of());

    /** In planned order. */
    private final List<Entry> entries;

    private History(List<Entry> entries) {
      this.entries = entries;
    }

    /**
     * Turns each person had before {@code date}. One they left with whoever covered it when they
     * came back early counts for them too: they don't get another for it.
     */
    Map<UUID, Integer> turnsBefore(LocalDate date) {
      Map<UUID, Integer> turns = new HashMap<>();
      for (Entry entry : entries) {
        if (entry.plannedFor().isBefore(date)) {
          entry.people().forEach(userId -> turns.merge(userId, 1, Integer::sum));
          for (UUID credit : entry.awayPlan().credit()) {
            if (!entry.people().contains(credit)) {
              turns.merge(credit, 1, Integer::sum);
            }
          }
        }
      }
      return turns;
    }

    /** The same turns with the people they would have if nobody were away, where that is known. */
    History withNobodyAway() {
      return new History(
          entries.stream()
              .map(
                  entry -> {
                    List<UUID> usual = entry.awayPlan().usual();
                    return usual == null || entry.reassigned()
                        ? entry
                        : new Entry(
                            entry.plannedFor(),
                            entry.calendar(),
                            usual.isEmpty() ? null : usual.getFirst(),
                            null,
                            false,
                            AwayPlan.NONE,
                            usual);
                  })
              .toList());
    }

    /** How often each two people had a turn together before {@code date}. */
    Map<String, Integer> pairsBefore(LocalDate date) {
      Map<String, Integer> pairs = new HashMap<>();
      for (Entry entry : entries) {
        if (!entry.plannedFor().isBefore(date)) {
          continue;
        }
        List<UUID> people = entry.people();
        for (int i = 0; i < people.size(); i++) {
          for (int j = i + 1; j < people.size(); j++) {
            pairs.merge(OccurrenceService.pairKey(people.get(i), people.get(j)), 1, Integer::sum);
          }
        }
      }
      return pairs;
    }

    /**
     * Periods of {@code days} days, counted from {@code anchor}, in which each person did it before
     * {@code date}; covered days and days given away by hand don't count.
     */
    Map<UUID, Integer> periodsBefore(LocalDate anchor, int days, LocalDate date) {
      Map<UUID, Set<Long>> periods = new HashMap<>();
      for (Entry entry : entries) {
        if (entry.calendar()
            && entry.plannedFor().isBefore(date)
            && entry.awayFrom() == null
            && !entry.reassigned()
            && entry.assignedTo() != null) {
          periods
              .computeIfAbsent(entry.assignedTo(), id -> new HashSet<>())
              .add(Math.floorDiv(entry.plannedFor().toEpochDay() - anchor.toEpochDay(), days));
        }
      }
      Map<UUID, Integer> counts = new HashMap<>();
      periods.forEach((userId, had) -> counts.put(userId, had.size()));
      return counts;
    }

    /** These turns without those in {@code [from, until)}. */
    History without(LocalDate from, LocalDate until) {
      return new History(
          entries.stream()
              .filter(
                  entry -> entry.plannedFor().isBefore(from) || !entry.plannedFor().isBefore(until))
              .toList());
    }

    /** Who has the days in {@code [from, until)}, but for those given away by hand. */
    Set<UUID> doers(LocalDate from, LocalDate until) {
      Set<UUID> doers = new HashSet<>();
      days(from, until).forEach(entry -> doers.addAll(entry.people()));
      return doers;
    }

    /** Who last covered for {@code owner} in {@code [from, until)}, or null. */
    UUID coverer(UUID owner, LocalDate from, LocalDate until) {
      return days(from, until)
          .filter(entry -> owner.equals(entry.awayFrom()))
          .map(Entry::assignedTo)
          .reduce((first, second) -> second)
          .orElse(null);
    }

    private java.util.stream.Stream<Entry> days(LocalDate from, LocalDate until) {
      return entries.stream()
          .filter(entry -> entry.calendar() && !entry.reassigned())
          .filter(
              entry -> !entry.plannedFor().isBefore(from) && entry.plannedFor().isBefore(until));
    }

    /** Whose the last day in {@code [from, until)} not given away by hand is, or null. */
    UUID lastOwner(LocalDate from, LocalDate until) {
      List<UUID> owners = owners(from, until);
      return owners.isEmpty() ? null : owners.getLast();
    }

    private List<UUID> owners(LocalDate from, LocalDate until) {
      return days(from, until).map(Entry::owner).filter(Objects::nonNull).toList();
    }
  }

  /** Who does each of these calendar chores' days from {@code from} on, by schedule. */
  Map<UUID, NavigableMap<LocalDate, UUID>> doers(Collection<UUID> scheduleIds, LocalDate from) {
    Map<UUID, NavigableMap<LocalDate, UUID>> doers = new HashMap<>();
    jdbc.query(
        """
            SELECT a.schedule_id, a.planned_for, a.assigned_to_user_id
            FROM chore_assignments a
            WHERE a.schedule_id IN (SELECT unnest(CAST(? AS uuid[]))) AND a.kind_snapshot='CALENDAR'
              AND a.planned_for>=? AND a.status NOT IN ('CANCELLED', 'SKIPPED')
              AND a.assigned_to_user_id IS NOT NULL
            """,
        rs -> {
          doers
              .computeIfAbsent(rs.getObject("schedule_id", UUID.class), id -> new TreeMap<>())
              .put(
                  rs.getObject("planned_for", LocalDate.class),
                  rs.getObject("assigned_to_user_id", UUID.class));
        },
        array(scheduleIds),
        from);
    return doers;
  }

  /**
   * Whose each of these Week by week chores' days from {@code from} on is, by schedule: covered
   * days are the person's they are covered for; cancelled days and days given away by hand are left
   * out.
   */
  Map<UUID, NavigableMap<LocalDate, UUID>> owners(Collection<UUID> scheduleIds, LocalDate from) {
    Map<UUID, NavigableMap<LocalDate, UUID>> owners = new HashMap<>();
    jdbc.query(
        """
            SELECT a.schedule_id, a.planned_for,
                   COALESCE(%1$s, a.assigned_to_user_id) owner_id
            FROM chore_assignments a
            WHERE a.schedule_id IN (SELECT unnest(CAST(? AS uuid[]))) AND a.kind_snapshot='CALENDAR'
              AND a.planned_for>=? AND a.status<>'CANCELLED' AND NOT a.assignees_overridden
              AND COALESCE(%1$s, a.assigned_to_user_id) IS NOT NULL
            """
            .formatted(SLOT),
        rs -> {
          owners
              .computeIfAbsent(rs.getObject("schedule_id", UUID.class), id -> new TreeMap<>())
              .put(
                  rs.getObject("planned_for", LocalDate.class),
                  rs.getObject("owner_id", UUID.class));
        },
        array(scheduleIds),
        from);
    return owners;
  }

  History history(UUID scheduleId) {
    if (scheduleId == null) {
      return History.NONE;
    }
    return new History(
        jdbc.query(
            """
                SELECT a.planned_for, a.kind_snapshot, a.assigned_to_user_id, %s slot_user_id,
                       a.assignees_overridden, a.metadata->>'awayPlan' away_plan,
                       ARRAY(SELECT aa.user_id FROM chore_assignment_assignees aa
                             WHERE aa.assignment_id=a.id ORDER BY aa.user_id) people
                FROM chore_assignments a
                WHERE a.schedule_id=? AND a.status<>'CANCELLED'
                ORDER BY a.planned_for
                """
                .formatted(SLOT),
            (rs, row) ->
                new History.Entry(
                    rs.getObject("planned_for", LocalDate.class),
                    "CALENDAR".equals(rs.getString("kind_snapshot")),
                    rs.getObject("assigned_to_user_id", UUID.class),
                    rs.getObject("slot_user_id", UUID.class),
                    rs.getBoolean("assignees_overridden"),
                    AwayPlan.parse(rs.getString("away_plan")),
                    uuids(rs.getArray("people"))),
            scheduleId));
  }

  /**
   * Ids for {@code IN (SELECT unnest(CAST(? AS uuid[])))}, which reads the list once; compared with
   * {@code =ANY(CAST(? AS uuid[]))} it is read again for every row looked at.
   */
  static String array(Collection<UUID> ids) {
    return "{" + String.join(",", ids.stream().map(UUID::toString).toList()) + "}";
  }

  private static List<UUID> uuids(Array array) throws SQLException {
    if (array == null) {
      return List.of();
    }
    List<UUID> ids = new ArrayList<>();
    for (Object value : (Object[]) array.getArray()) {
      ids.add((UUID) value);
    }
    return List.copyOf(ids);
  }
}
