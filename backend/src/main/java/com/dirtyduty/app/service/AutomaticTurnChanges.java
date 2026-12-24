package com.dirtyduty.app.service;

import com.dirtyduty.app.activity.ActivityDetails;
import com.dirtyduty.app.activity.ActivityDetails.Field;
import com.dirtyduty.app.activity.ActivityDetails.Reason;
import com.dirtyduty.app.activity.ActivityEntity;
import com.dirtyduty.app.activity.ActivityRecorder;
import com.dirtyduty.app.activity.ActivityType;
import java.sql.Array;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Records what a re-plan (away mode, someone joining or leaving) did to turns people could already
 * see, as automatic activity: given to someone else, paused or resumed for away mode, or waiting
 * for a return. Read {@link #upcoming} before the re-plan and {@link #record} after it, under the
 * household lock.
 *
 * <p>Turns that only came into being, or went, are generation and aren't recorded. Turns of one
 * chore that changed the same way (Ana to Ben) are one event with their number, so a re-plan writes
 * a few rows per chore however many days are planned ahead.
 */
@Component
class AutomaticTurnChanges {
  private final JdbcTemplate jdbc;
  private final MembershipNotices notices;
  private final ActivityRecorder activity;

  AutomaticTurnChanges(JdbcTemplate jdbc, MembershipNotices notices, ActivityRecorder activity) {
    this.jdbc = jdbc;
    this.notices = notices;
    this.activity = activity;
  }

  record Turn(
      UUID id,
      UUID choreId,
      String title,
      LocalDate day,
      OffsetDateTime dueAt,
      boolean paused,
      UUID awayFrom,
      List<UUID> people) {}

  /** What happened to a turn; the turns of one chore with the same change are recorded together. */
  private record Change(
      UUID choreId,
      ActivityType type,
      List<UUID> from,
      List<UUID> to,
      UUID coveredFor,
      UUID movedTurn) {}

  /** The household's turns still to do from today on, by id, soonest first. */
  Map<UUID, Turn> upcoming(UUID householdId) {
    Map<UUID, Turn> turns = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT a.id, a.chore_id, a.title_snapshot, a.scheduled_for, a.due_at, a.away_paused,
               a.away_from_user_id,
               ARRAY(SELECT aa.user_id FROM chore_assignment_assignees aa
                     WHERE aa.assignment_id=a.id ORDER BY aa.user_id) people
        FROM chore_assignments a
        WHERE a.household_id=? AND (a.status='PENDING' OR (a.status='SKIPPED' AND a.away_paused))
          AND (a.scheduled_for>=? OR a.kind_snapshot<>'CALENDAR')
        ORDER BY a.scheduled_for, a.id
        """,
        rs -> {
          UUID id = rs.getObject("id", UUID.class);
          turns.put(
              id,
              new Turn(
                  id,
                  rs.getObject("chore_id", UUID.class),
                  rs.getString("title_snapshot"),
                  rs.getObject("scheduled_for", LocalDate.class),
                  rs.getObject("due_at", OffsetDateTime.class),
                  rs.getBoolean("away_paused"),
                  rs.getObject("away_from_user_id", UUID.class),
                  uuids(rs.getArray("people"))));
        },
        householdId,
        notices.today(householdId));
    return turns;
  }

  void record(UUID householdId, Map<UUID, Turn> before, Reason reason) {
    Map<Change, List<Turn>> changed = new LinkedHashMap<>();
    for (Turn now : upcoming(householdId).values()) {
      Turn was = before.get(now.id());
      if (was == null) {
        continue;
      }
      if (was.paused() != now.paused()) {
        add(
            changed,
            now.paused() ? ActivityType.TURN_SKIPPED : ActivityType.TURN_UNSKIPPED,
            was,
            now,
            null);
      } else if (!was.people().equals(now.people())) {
        add(changed, ActivityType.TURN_REASSIGNED, was, now, null);
      }
      if (!was.day().equals(now.day()) || !sameInstant(was.dueAt(), now.dueAt())) {
        add(changed, ActivityType.TURN_MOVED, was, now, now.id());
      }
    }
    changed.forEach(
        (change, turns) -> {
          Turn first = turns.getFirst();
          ActivityDetails details =
              ActivityDetails.titled(first.title())
                  .turn(first.id(), first.day(), first.dueAt())
                  .because(reason);
          if (change.movedTurn() != null) {
            Turn was = before.get(first.id());
            details
                .change(Field.DAY, was.day(), first.day())
                .change(Field.DUE_AT, was.dueAt(), first.dueAt());
          } else {
            details
                .coveredFor(change.coveredFor())
                .changePeople(Field.PEOPLE, change.from(), change.to())
                .turns(turns.size(), turns.getLast().day());
          }
          activity.record(
              householdId, null, change.type(), ActivityEntity.CHORE, change.choreId(), details);
        });
  }

  private static void add(
      Map<Change, List<Turn>> changed, ActivityType type, Turn was, Turn now, UUID movedTurn) {
    changed
        .computeIfAbsent(
            new Change(now.choreId(), type, was.people(), now.people(), now.awayFrom(), movedTurn),
            change -> new ArrayList<>())
        .add(now);
  }

  private static boolean sameInstant(OffsetDateTime left, OffsetDateTime right) {
    return left == null || right == null ? Objects.equals(left, right) : left.isEqual(right);
  }

  private static List<UUID> uuids(Array array) throws SQLException {
    return List.of((UUID[]) array.getArray());
  }
}
