package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.dirtyduty.app.dto.chore.AssignmentResponse;
import com.dirtyduty.app.dto.chore.CalendarResponse;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.IntervalUnit;
import com.dirtyduty.app.entity.enums.ScheduleKind;
import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.notification.WebPushClient;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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
 * F53: a When needed job whose deadline came from "Needs doing" says so ({@code deadlineFromFlag})
 * until that deadline and is late like any other chore after it. It gives 12 hours, or less when
 * the job's own deadline is sooner, and nothing after that moves the deadline later.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class FlagDeadlineIntegrationTest {
  private static final LocalTime EIGHT_PM = LocalTime.of(20, 0);

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ChoreService choreService;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private CalendarService calendarService;
  @Autowired private NotificationScheduler notificationScheduler;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID owner;
  private UUID ana;
  private UUID ben;
  private OffsetDateTime now;

  @BeforeEach
  void setUp() {
    // Every occurrence read and the flag itself use this instant (whole seconds, as stored).
    Instant pinned = Instant.now().truncatedTo(ChronoUnit.SECONDS);
    now = pinned.atOffset(ZoneOffset.UTC);
    occurrenceService.useClock(Clock.fixed(pinned, ZoneOffset.UTC));
    owner = createUser("owner", "Olive Owner");
    ana = createUser("ana", "Ana Lee");
    ben = createUser("ben", "Ben Carter");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, default_reminder_mode)"
            + " VALUES (?, 'Flag deadline', 'UTC', ?, 'AGGRESSIVE')",
        householdId,
        owner);
    addMember(owner, "OWNER");
    addMember(ana, "MEMBER");
    addMember(ben, "MEMBER");
  }

  @AfterEach
  void cleanFixtures() {
    occurrenceService.useClock(null);
    String notificationIds =
        """
        SELECT n.id FROM notifications n
        WHERE (n.reference_type='CHORE_ASSIGNMENT'
               AND n.reference_id IN (SELECT id FROM chore_assignments WHERE household_id=?))
           OR n.event_id IN (SELECT id FROM notification_events WHERE household_id=?)
        """;
    for (String table : List.of("notification_push_delivery_targets", "notification_deliveries")) {
      jdbc.update(
          "DELETE FROM " + table + " WHERE notification_id IN (" + notificationIds + ")",
          householdId,
          householdId);
    }
    jdbc.update(
        "DELETE FROM notifications WHERE id IN (" + notificationIds + ")",
        householdId,
        householdId);
    jdbc.update("DELETE FROM notification_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM activity_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update(
        "DELETE FROM recurring_chore_assignment_announcements WHERE schedule_id IN "
            + "(SELECT id FROM chore_schedules WHERE household_id=?)",
        householdId);
    jdbc.update("DELETE FROM chore_schedules WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID userId : userIds) {
      jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", userId);
      jdbc.update("DELETE FROM notification_preferences WHERE user_id=?", userId);
      jdbc.update("DELETE FROM users WHERE id=?", userId);
    }
    userIds.clear();
  }

  @Test
  void needsDoingGivesTwelveHoursAndSaysSoOnEveryRead() {
    UUID chore = whenNeeded("Garbage", 2);
    UUID open = openOf(chore);
    assertThat(view(open, ana).deadlineFromFlag()).isFalse(); // not flagged

    AssignmentResponse flagged = occurrenceService.flag(householdId, open, auth(ben));

    assertThat(dueAt(open)).isEqualTo(now.plusHours(12));
    assertThat(flagged.scheduledFor()).isEqualTo(now.toLocalDate());
    assertThat(flagged.deadlineFromFlag()).isTrue();
    assertThat(flagged.overdue()).isFalse();
    assertVisitWritesNothing(open);
    // Past that it is late for every rule; the marker only says where the deadline came from.
    at(now.plusHours(12).plusMinutes(5));
    AssignmentResponse later = view(open, owner);
    assertThat(later.deadlineFromFlag()).isTrue();
    assertThat(later.overdue()).isTrue();
    assertThat(
            occurrenceService.myChores(householdId, "UPCOMING", auth(owner)).stream()
                .filter(assignment -> assignment.id().equals(open))
                .map(AssignmentResponse::deadlineFromFlag))
        .containsExactly(true);

    // Done: no longer open, so no longer from the flag.
    assertThat(occurrenceService.complete(householdId, open, auth(owner)).deadlineFromFlag())
        .isFalse();
    assertThat(view(open, ana).deadlineFromFlag()).isFalse();
  }

  @Test
  void pressingNeedsDoingAgainLaterKeepsItNeedsDoing() {
    UUID open = openOf(whenNeeded("Garbage", 2));
    occurrenceService.flag(householdId, open, auth(ben));
    // Past the two-hour repeat window someone asks again: the flag time moves on, the deadline
    // stays the first flag's, and it still reads as needing doing.
    occurrenceService.useClock(
        Clock.fixed(now.plusHours(2).plusMinutes(30).toInstant(), ZoneOffset.UTC));

    AssignmentResponse again = occurrenceService.flag(householdId, open, auth(ana));

    assertThat(dueAt(open)).isEqualTo(now.plusHours(12));
    assertThat(again.flag().at()).isAtSameInstantAs(now.plusHours(2).plusMinutes(30));
    assertThat(again.overdue()).isFalse();
    assertThat(again.deadlineFromFlag()).isTrue();
  }

  @Test
  void aSoonerDeadlineOfItsOwnIsKeptAndStillReadsNeedsDoing() {
    UUID open = openOf(whenNeeded("Garbage", 2));
    jdbc.update("UPDATE chore_assignments SET due_at=? WHERE id=?", now.plusHours(5), open);

    AssignmentResponse flagged = occurrenceService.flag(householdId, open, auth(ben));

    assertThat(dueAt(open)).isEqualTo(now.plusHours(5));
    assertThat(flagged.scheduledFor()).isEqualTo(now.toLocalDate());
    assertThat(flagged.deadlineFromFlag()).isTrue();
  }

  @Test
  void noEditMovesAnAskedForDeadlineLaterOrMakesItLate() {
    UUID chore = whenNeeded("Garbage", 3);
    UUID open = openOf(chore);
    occurrenceService.flag(householdId, open, auth(ben));
    at(now.plusHours(3));

    edit(chore, "Garbage out", 3);
    assertThat(dueAt(open)).isEqualTo(now.plusHours(12));
    edit(chore, "Garbage out", 14);
    assertThat(dueAt(open)).isEqualTo(now.plusHours(12));
    edit(chore, "Garbage out", null);
    assertThat(dueAt(open)).isEqualTo(now.plusHours(12));
    AssignmentResponse edited = view(open, owner);
    assertThat(edited.deadlineFromFlag()).isTrue();
    assertThat(edited.scheduledFor()).isEqualTo(now.toLocalDate());
    assertVisitWritesNothing(open);
  }

  @Test
  void aJobAskedForBeforeThereWasADayKeepsItsDeadlineThroughEditsAndVisits() {
    UUID chore = whenNeeded("Garbage", 3);
    UUID open = openOf(chore);
    flaggedTheOldWay(open);
    at(now.plusHours(3));

    edit(chore, "Garbage out", 14);
    occurrenceService.generateHousehold(householdId);

    assertThat(dueAt(open)).isEqualTo(now);
    assertThat(view(open, owner).deadlineFromFlag()).isTrue();
  }

  @Test
  void aFlagFromBeforeTheMarkerKeepsNeedsDoingWhenPressedAgain() {
    UUID open = openOf(whenNeeded("Garbage", 2));
    flaggedTheOldWay(open);
    occurrenceService.useClock(
        Clock.fixed(now.plusHours(2).plusMinutes(30).toInstant(), ZoneOffset.UTC));

    // After the cooldown someone asks again; the deadline (already the flag's) doesn't move.
    AssignmentResponse again = occurrenceService.flag(householdId, open, auth(ana));

    assertThat(dueAt(open)).isEqualTo(now);
    assertThat(again.deadlineFromFlag()).isTrue();
    // The second flag records the marker, so the label survives any later flag too.
    assertThat(
            jdbc.queryForObject(
                "SELECT metadata->>'flagDueAt' FROM chore_assignments WHERE id=?",
                String.class,
                open))
        .isNotNull();
    notificationScheduler.run();
    assertThat(reminders(open, owner))
        .isNotEmpty()
        .allSatisfy(row -> assertThat(row.get("title")).isEqualTo("Chore overdue"));
  }

  @Test
  void aPlannedDeadlineStaysUnmarkedWhenFlaggedAgain() {
    UUID open = openOf(whenNeeded("Garbage", 2));
    jdbc.update("UPDATE chore_assignments SET due_at=? WHERE id=?", now.minusMinutes(30), open);
    occurrenceService.flag(householdId, open, auth(ben));
    occurrenceService.useClock(
        Clock.fixed(now.plusHours(2).plusMinutes(30).toInstant(), ZoneOffset.UTC));

    AssignmentResponse again = occurrenceService.flag(householdId, open, auth(ana));

    assertThat(again.deadlineFromFlag()).isFalse();
    assertThat(
            jdbc.queryForObject(
                "SELECT metadata->>'flagDueAt' FROM chore_assignments WHERE id=?",
                String.class,
                open))
        .isNull();
  }

  @Test
  void anEarlierPlannedDeadlineIsKeptAndIsNotFromTheFlag() {
    UUID open = openOf(whenNeeded("Garbage", 2));
    jdbc.update("UPDATE chore_assignments SET due_at=? WHERE id=?", now.minusMinutes(30), open);

    AssignmentResponse flagged = occurrenceService.flag(householdId, open, auth(ben));

    assertThat(dueAt(open)).isEqualTo(now.minusMinutes(30));
    assertThat(flagged.overdue()).isTrue();
    assertThat(flagged.deadlineFromFlag()).isFalse();
  }

  @Test
  void aTapAt1159SaysTheTimeIsItsOwnAlsoAfterASecondReminder() {
    OffsetDateTime tap = now.toLocalDate().atTime(11, 59).atOffset(ZoneOffset.UTC);
    OffsetDateTime endOfDay = tap.plusHours(12);
    UUID given = openOf(whenNeeded("Garbage", null));
    UUID own = openOf(whenNeeded("Filter", null));
    // This one's own deadline is the end of the day: 23:59 that stands for no time.
    jdbc.update("UPDATE chore_assignments SET due_at=? WHERE id=?", endOfDay, own);
    occurrenceService.useClock(Clock.fixed(tap.toInstant(), ZoneOffset.UTC));
    assertThat(view(given, ana).dueTimeFromFlag()).isFalse(); // not asked for yet
    occurrenceService.flag(householdId, given, auth(ben));
    occurrenceService.flag(householdId, own, auth(ben));
    occurrenceService.useClock(Clock.fixed(tap.plusHours(3).toInstant(), ZoneOffset.UTC));
    occurrenceService.flag(householdId, given, auth(ana));

    assertThat(dueAt(given)).isEqualTo(endOfDay);
    assertThat(dueAt(own)).isEqualTo(endOfDay);
    assertThat(view(given, ana).dueTimeFromFlag()).isTrue();
    assertThat(view(own, ana).deadlineFromFlag()).isTrue();
    assertThat(view(own, ana).dueTimeFromFlag()).isFalse();
    assertThat(
            calendarService
                .calendar(householdId, tap.toLocalDate(), tap.toLocalDate(), auth(ana))
                .undated())
        .extracting(CalendarResponse.Undated::id, CalendarResponse.Undated::dueTimeFromFlag)
        .containsExactlyInAnyOrder(tuple(given, true), tuple(own, false));
  }

  @Test
  void aReminderOnAScheduledChoreIsNeverFromTheFlag() {
    UUID open = openOf(afterChore("Vacuum"));
    // A reminder's flag time that happens to equal the deadline still isn't "Needs doing".
    jdbc.update(
        "UPDATE chore_assignments SET due_at=?, flagged_at=?, flagged_by_user_id=? WHERE id=?",
        now.minusHours(1),
        now.minusHours(1),
        owner,
        open);

    AssignmentResponse view = view(open, owner);

    assertThat(view.overdue()).isTrue();
    assertThat(view.flag()).isNotNull();
    assertThat(view.deadlineFromFlag()).isFalse();
  }

  @Test
  void overdueRemindersForAFlagDueJobReadLikeAnyLateChore() {
    UUID open = openOf(whenNeeded("Garbage", 2));
    assertThat(assignees(open)).containsExactly(owner);

    occurrenceService.flag(householdId, open, auth(ben));
    notificationScheduler.run();

    List<Map<String, Object>> overdue = reminders(open, owner);
    assertThat(overdue).hasSize(2); // AGGRESSIVE: an hour and three hours after the new deadline
    assertThat(
            jdbc.queryForObject(
                """
                    SELECT COUNT(*) FROM notifications WHERE reference_id=? AND status='PENDING'
                      AND type='CHORE_OVERDUE' AND scheduled_at<=?
                    """,
                Integer.class,
                open,
                now.plusHours(12)))
        .isZero();
    assertThat(overdue)
        .allSatisfy(
            row -> {
              assertThat(row.get("title")).isEqualTo("Chore overdue");
              assertThat((String) row.get("message")).contains("Garbage").doesNotContain("asked");
            });
  }

  private void at(OffsetDateTime instant) {
    occurrenceService.useClock(Clock.fixed(instant.toInstant(), ZoneOffset.UTC));
  }

  /** As asked for before it gave a day: the deadline is the tap itself, with no marker. */
  private void flaggedTheOldWay(UUID open) {
    jdbc.update(
        "UPDATE chore_assignments SET flagged_at=?, flagged_by_user_id=?, due_at=? WHERE id=?",
        now,
        ben,
        now,
        open);
  }

  private void assertVisitWritesNothing(UUID open) {
    String row = "SELECT xmin::text FROM chore_assignments WHERE id=?";
    String before = jdbc.queryForObject(row, String.class, open);
    occurrenceService.generateHousehold(householdId);
    assertThat(jdbc.queryForObject(row, String.class, open)).isEqualTo(before);
  }

  private void edit(UUID chore, String title, Integer backstopDays) {
    choreService.updateChore(
        householdId, chore, request(title, whenNeededSchedule(backstopDays)), auth(owner));
  }

  private List<Map<String, Object>> reminders(UUID occurrence, UUID recipient) {
    return jdbc.queryForList(
        """
            SELECT title, message FROM notifications
            WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=? AND recipient_user_id=?
              AND type='CHORE_OVERDUE'
            ORDER BY scheduled_at
            """,
        occurrence,
        recipient);
  }

  private UUID whenNeeded(String title, Integer backstopDays) {
    return choreService
        .createChore(householdId, request(title, whenNeededSchedule(backstopDays)), auth(owner))
        .id();
  }

  private ChoreScheduleRequest whenNeededSchedule(Integer backstopDays) {
    return new ChoreScheduleRequest(
        null,
        null,
        null,
        null,
        EIGHT_PM,
        AssignmentStrategy.ROUND_ROBIN,
        null,
        List.of(owner, ana),
        1,
        ScheduleKind.AS_NEEDED,
        null,
        null,
        backstopDays != null,
        backstopDays);
  }

  private UUID afterChore(String title) {
    ChoreScheduleRequest schedule =
        new ChoreScheduleRequest(
            null,
            null,
            LocalDate.now(ZoneOffset.UTC).plusDays(1),
            null,
            EIGHT_PM,
            AssignmentStrategy.FIXED,
            ana,
            List.of(ana),
            1,
            ScheduleKind.AFTER_COMPLETION,
            3,
            IntervalUnit.DAY,
            null,
            null);
    return choreService.createChore(householdId, request(title, schedule), auth(owner)).id();
  }

  private ChoreRequest request(String title, ChoreScheduleRequest schedule) {
    return new ChoreRequest(title, null, null, null, null, null, false, schedule);
  }

  private AssignmentResponse view(UUID occurrence, UUID viewer) {
    return occurrenceService.occurrence(householdId, occurrence, auth(viewer));
  }

  private UUID openOf(UUID chore) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=? AND status IN ('PENDING','SUBMITTED')",
        UUID.class,
        chore);
  }

  private OffsetDateTime dueAt(UUID occurrence) {
    return jdbc.queryForObject(
            "SELECT due_at FROM chore_assignments WHERE id=?", OffsetDateTime.class, occurrence)
        .withOffsetSameInstant(ZoneOffset.UTC);
  }

  private List<UUID> assignees(UUID occurrence) {
    return jdbc.queryForList(
        "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=?",
        UUID.class,
        occurrence);
  }

  private UUID createUser(String label, String displayName) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "flag-deadline-" + label + "-" + id + "@example.test",
        UUID.randomUUID().toString(),
        displayName);
    return id;
  }

  private void addMember(UUID userId, String role) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, ?, 'ACTIVE', NOW())
            """,
        householdId,
        userId,
        role);
  }

  private Authentication auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
