package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreRequestCreate;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.household.AwayPeriodRequest;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.IntervalUnit;
import com.dirtyduty.app.entity.enums.ScheduleKind;
import com.dirtyduty.app.notification.WebPushClient;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Two weeks in a house with every kind of chore and way of sharing it, with turns moved, skipped,
 * given away, covered while someone is away and left behind by someone who leaves. After each step
 * the whole plan is written down and compared with {@code planned-turns.txt}, recorded before turns
 * were compared in memory: planning must keep giving exactly that.
 *
 * <p>Each line is a chore: day:people, then {@code (X)} covered for X, {@code >d} moved to day d,
 * {@code ~} waiting while everyone is away, {@code s} skipped, {@code +} done, {@code x} cancelled.
 * After a wanted change of the rules, run it with {@code -DrecordPlannedTurns=true} and review the
 * difference.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class PlannedTurnsRecordingIntegrationTest {
  private static final Path RECORDING = Path.of("src/test/resources/planned-turns.txt");
  private static final ZoneId HALIFAX = ZoneId.of("America/Halifax");

  /** A Wednesday; daylight time starts on Sunday the 14th. */
  private static final LocalDate START = LocalDate.of(2027, 3, 3);

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ChoreService choreService;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private AwayModeService awayModeService;
  @Autowired private ChoreRequestService choreRequestService;
  @Autowired private HouseholdService householdService;
  @MockitoBean private WebPushClient webPushClient;

  private final Map<String, UUID> people = new LinkedHashMap<>();
  private final Map<String, UUID> chores = new LinkedHashMap<>();
  private final StringBuilder record = new StringBuilder();
  private UUID householdId;

  @BeforeEach
  void setUp() {
    pin(START);
    householdId = UUID.randomUUID();
    for (String name : List.of("O", "A", "B", "C", "D")) {
      UUID id = UUID.randomUUID();
      people.put(name, id);
      jdbc.update(
          "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
          id,
          id + "@example.test",
          UUID.randomUUID().toString(),
          name);
    }
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) VALUES (?, 'Plan', ?, ?)",
        householdId,
        HALIFAX.getId(),
        people.get("O"));
    for (String name : List.of("O", "A", "B", "C")) {
      join(name);
    }
  }

  @AfterEach
  void cleanFixtures() {
    pinTo(null);
    for (UUID id : people.values()) {
      jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", id);
    }
    for (String table :
        List.of(
            "chore_requests",
            "notification_events",
            "activity_events",
            "member_away_periods",
            "board_posts",
            "chore_completions",
            "chore_assignment_assignees",
            "chore_assignments")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id=?", householdId);
    }
    jdbc.update(
        "DELETE FROM recurring_chore_assignment_announcements WHERE schedule_id IN"
            + " (SELECT id FROM chore_schedules WHERE household_id=?)",
        householdId);
    for (String table : List.of("chore_schedules", "chores", "household_memberships")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id=?", householdId);
    }
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    people.values().forEach(id -> jdbc.update("DELETE FROM users WHERE id=?", id));
  }

  @Test
  void twoWeeksOfPlanningGiveTheRecordedTurns() throws IOException {
    AssignmentStrategy turns = AssignmentStrategy.ROUND_ROBIN;
    chore("Dishes", "FREQ=DAILY", turns, List.of("O", "A", "B", "C"), 1, false, null);
    chore("Bins", "FREQ=DAILY", turns, List.of(), 1, true, null);
    chore("Kitchen", "FREQ=DAILY", turns, List.of("B", "A", "C"), 1, false, 1);
    chore("Pairs", "FREQ=WEEKLY;BYDAY=MO,TH", turns, List.of("A", "B", "C"), 2, false, null);
    chore("Laundry", "FREQ=DAILY", AssignmentStrategy.BALANCED, List.of(), 1, true, null);
    chore("Plants", "FREQ=DAILY", AssignmentStrategy.FIXED, List.of("A"), 1, false, null);
    chore("Floors", "FREQ=DAILY", AssignmentStrategy.FIXED, List.of("A", "B"), 2, false, null);
    // Everyone in the draw is drawn: Balanced counts these turns, so luck would change its picks.
    List<String> all = List.of("O", "A", "B", "C");
    chore("Windows", "FREQ=DAILY;COUNT=9", AssignmentStrategy.RANDOM, all, 4, false, null);
    chore("Report", "FREQ=ONCE", turns, List.of("A", "B"), 1, false, null);
    openCopy("Filter", ScheduleKind.AFTER_COMPLETION, List.of("A", "B", "O"));
    openCopy("Trash", ScheduleKind.AS_NEEDED, List.of("C", "A", "O"));
    record("created");

    day(1);
    act("Dishes", 4, id -> occurrenceService.complete(householdId, id, holder(id)));
    act("Trash", 5, id -> occurrenceService.complete(householdId, id, auth("O")));
    act("Report", 12, id -> move(id, 11, LocalTime.of(9, 0)));
    act("Bins", 7, id -> occurrenceService.skip(householdId, id, auth("O")));
    act("Laundry", 8, id -> reassign(id, "O"));
    act("Pairs", 8, id -> move(id, 13, null));
    record("done, moved, skipped and reassigned");

    day(2);
    away("A", 8, 11);
    away("B", 10, 10);
    record("A away 8 to 11, B away on the 10th");

    day(3);
    UUID asked = turn("Dishes", 9);
    choreRequestService.create(
        householdId, new ChoreRequestCreate("HANDOFF", asked, null, null), holder(asked));
    join("D");
    record("D joined, a hand-off asked");

    day(5);
    householdService.removeMember(householdId, people.get("C"), auth("O"));
    record("C removed");

    day(6);
    act("Plants", 16, id -> occurrenceService.skip(householdId, id, auth("O")));
    act("Plants", 13, id -> move(id, 16, null));
    choreService.pauseChore(householdId, chores.get("Floors"), auth("O"));
    ChoreRequest renamed =
        new ChoreRequest(
            "Dishes",
            null,
            null,
            null,
            5,
            20,
            false,
            calendar(
                "FREQ=DAILY",
                turns,
                List.of("O", "A", "B", "D"),
                1,
                false,
                null,
                LocalTime.of(21, 0)));
    choreService.updateChore(householdId, chores.get("Dishes"), renamed, auth("O"));
    record("Floors paused, Dishes due at 9 PM");

    day(9);
    choreService.activateChore(householdId, chores.get("Floors"), auth("O"));
    record("after A came back, Floors on again");

    day(13);
    householdService.removeMember(householdId, people.get("B"), auth("O"));
    record("two days after the clocks changed, B removed");

    if (Boolean.getBoolean("recordPlannedTurns")) {
      Files.writeString(RECORDING, record.toString());
    }
    assertThat(record.toString()).isEqualTo(Files.readString(RECORDING));
  }

  /** The hourly pass and a visit, twice: the second one never changes anything. */
  private void record(String step) {
    awayModeService.maintain(householdId);
    occurrenceService.generateHousehold(householdId);
    String plan = plan();
    occurrenceService.generateHousehold(householdId);
    assertThat(plan()).as(step).isEqualTo(plan);
    record.append("== ").append(step).append('\n').append(plan).append('\n');
  }

  private String plan() {
    StringBuilder plan = new StringBuilder();
    chores.forEach(
        (title, chore) ->
            plan.append(title)
                .append(' ')
                .append(
                    String.join(
                        " ",
                        jdbc.queryForList(
                            """
                                SELECT EXTRACT(DAY FROM a.planned_for)::int || ':'
                                  || CASE WHEN s.assignment_strategy='RANDOM'
                                          THEN (SELECT COUNT(*)::text FROM chore_assignment_assignees aa
                                                WHERE aa.assignment_id=a.id)
                                          ELSE COALESCE((SELECT string_agg(u.display_name, ''
                                                                           ORDER BY u.display_name)
                                                FROM chore_assignment_assignees aa
                                                JOIN users u ON u.id=aa.user_id
                                                WHERE aa.assignment_id=a.id), '') END
                                  || COALESCE('(' || f.display_name || ')', '')
                                  || CASE WHEN a.scheduled_for<>a.planned_for
                                          THEN '>' || EXTRACT(DAY FROM a.scheduled_for)::int
                                          ELSE '' END
                                  || CASE WHEN a.away_paused THEN '~' ELSE '' END
                                  || CASE a.status WHEN 'COMPLETED' THEN '+' WHEN 'CANCELLED' THEN 'x'
                                       WHEN 'SKIPPED' THEN CASE WHEN a.away_paused THEN '' ELSE 's' END
                                       ELSE '' END
                                FROM chore_assignments a
                                JOIN chore_schedules s ON s.id=a.schedule_id
                                LEFT JOIN users f ON f.id=a.away_from_user_id
                                WHERE a.chore_id=? ORDER BY a.planned_for, a.created_at
                                """,
                            String.class,
                            chore)))
                .append("\n  due ")
                .append(
                    String.join(
                        " ",
                        jdbc.queryForList(
                            """
                                SELECT at || '=' || string_agg(day, ',' ORDER BY planned_for) FROM (
                                    SELECT COALESCE(to_char(
                                               (due_at AT TIME ZONE 'UTC') - planned_for::timestamp,
                                               'FMDD"d"HH24:MI'), 'never') AS at,
                                           EXTRACT(DAY FROM planned_for)::int::text AS day,
                                           planned_for
                                    FROM chore_assignments WHERE chore_id=? AND status='PENDING') d
                                GROUP BY at ORDER BY MIN(planned_for), at
                                """,
                            String.class,
                            chore)))
                .append('\n'));
    plan.append("told ")
        .append(
            counted(
                "SELECT event_type FROM notification_events WHERE household_id=?"
                    + " AND event_type NOT LIKE 'BOARD%'"))
        .append("\nactivity ")
        .append(counted("SELECT event_type FROM activity_events WHERE household_id=?"))
        .append('\n');
    return plan.toString();
  }

  private String counted(String types) {
    return String.join(
        " ",
        jdbc.queryForList(
            "SELECT event_type || 'x' || COUNT(*) FROM ("
                + types
                + ") t GROUP BY event_type ORDER BY event_type",
            String.class,
            householdId));
  }

  // ---- Fixtures
  // ---------------------------------------------------------------------------------

  private void chore(
      String title,
      String rule,
      AssignmentStrategy strategy,
      List<String> names,
      int needed,
      boolean everyone,
      Integer weeks) {
    create(title, calendar(rule, strategy, names, needed, everyone, weeks, LocalTime.of(18, 0)));
  }

  private ChoreScheduleRequest calendar(
      String rule,
      AssignmentStrategy strategy,
      List<String> names,
      int needed,
      boolean everyone,
      Integer weeks,
      LocalTime dueTime) {
    return new ChoreScheduleRequest(
        rule,
        null,
        "FREQ=ONCE".equals(rule) ? START.plusDays(9) : START,
        null,
        dueTime,
        strategy,
        strategy == AssignmentStrategy.FIXED ? people.get(names.getFirst()) : null,
        ids(names),
        needed,
        ScheduleKind.CALENDAR,
        null,
        null,
        null,
        null,
        everyone,
        weeks);
  }

  private void openCopy(String title, ScheduleKind kind, List<String> names) {
    boolean after = kind == ScheduleKind.AFTER_COMPLETION;
    create(
        title,
        new ChoreScheduleRequest(
            null,
            null,
            START.plusDays(6),
            null,
            null,
            AssignmentStrategy.ROUND_ROBIN,
            null,
            ids(names),
            1,
            kind,
            after ? 5 : null,
            after ? IntervalUnit.DAY : null,
            after ? null : true,
            after ? null : 3));
  }

  private void create(String title, ChoreScheduleRequest schedule) {
    int effort = 1 + chores.size() % 5;
    chores.put(
        title,
        choreService
            .createChore(
                householdId,
                new ChoreRequest(title, null, null, null, effort, null, false, schedule),
                auth("O"))
            .id());
  }

  private List<UUID> ids(List<String> names) {
    return names.stream().map(people::get).toList();
  }

  /** Members join one minute apart, so "everyone" always has the same order. */
  private void join(String name) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, ?, 'ACTIVE', TIMESTAMPTZ '2027-01-01 00:00:00+00' + ? * INTERVAL '1 minute')
            """,
        householdId,
        people.get(name),
        "O".equals(name) ? "OWNER" : "MEMBER",
        List.copyOf(people.keySet()).indexOf(name));
  }

  /** The chore's turn planned for this day of March (its open one, for the other kinds). */
  private UUID turn(String title, int dayOfMonth) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=?"
            + " AND (planned_for=? OR kind_snapshot<>'CALENDAR') AND status='PENDING'",
        UUID.class,
        chores.get(title),
        START.withDayOfMonth(dayOfMonth));
  }

  private void act(String title, int dayOfMonth, Consumer<UUID> action) {
    action.accept(turn(title, dayOfMonth));
  }

  private void move(UUID id, int dayOfMonth, LocalTime time) {
    occurrenceService.move(householdId, id, START.withDayOfMonth(dayOfMonth), time, auth("O"));
  }

  private void reassign(UUID id, String name) {
    occurrenceService.reassign(householdId, id, List.of(people.get(name)), auth("O"));
  }

  private void away(String name, int from, int until) {
    awayModeService.set(
        householdId,
        people.get(name),
        new AwayPeriodRequest(
            START.withDayOfMonth(from), START.withDayOfMonth(until), false, false),
        auth(name));
  }

  /** Noon, Halifax, that many days after the start. */
  private void day(int days) {
    pin(START.plusDays(days));
    occurrenceService.generateHousehold(householdId);
  }

  private void pin(LocalDate day) {
    OffsetDateTime noon = day.atTime(12, 0).atZone(HALIFAX).toOffsetDateTime();
    pinTo(Clock.fixed(noon.toInstant(), ZoneOffset.UTC));
  }

  private void pinTo(Clock clock) {
    occurrenceService.useClock(clock);
    awayModeService.useClock(clock);
    choreRequestService.useClock(clock);
  }

  private Authentication holder(UUID turn) {
    return new UsernamePasswordAuthenticationToken(
        jdbc.queryForObject(
            "SELECT u.email FROM users u JOIN chore_assignment_assignees aa ON aa.user_id=u.id"
                + " WHERE aa.assignment_id=? ORDER BY u.display_name LIMIT 1",
            String.class,
            turn),
        null);
  }

  private Authentication auth(String name) {
    return new UsernamePasswordAuthenticationToken(people.get(name) + "@example.test", null);
  }
}
