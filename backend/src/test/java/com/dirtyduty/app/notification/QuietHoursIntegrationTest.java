package com.dirtyduty.app.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import com.dirtyduty.app.dto.board.BoardPostRequest;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.ops.OpsSignalReadings;
import com.dirtyduty.app.ops.OpsSignals;
import com.dirtyduty.app.service.BoardPostService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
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
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Quiet hours on real PostgreSQL: pushes held in the recipient's window (household time zone,
 * windows crossing midnight or inside a day, DST), the in-app row created right away, and the
 * morning release (stale pushes dropped, same-subject pushes collapsed, one or two sent as
 * themselves 5 minutes apart, more grouped into named pushes). Urgent posts bypass, at most one an
 * hour. The quiet-hours clock is pinned per test.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class QuietHoursIntegrationTest {
  private static final ZoneId TORONTO = ZoneId.of("America/Toronto");

  @Autowired private JdbcTemplate jdbc;
  @Autowired private NotificationEventService events;
  @Autowired private QuietHoursService quietHours;
  @Autowired private QuietHoursRelease release;
  @Autowired private NotificationScheduler scheduler;
  @Autowired private org.springframework.transaction.PlatformTransactionManager transactionManager;
  @Autowired private BoardPostService board;
  @Autowired private com.dirtyduty.app.service.ChoreService choreService;
  @Autowired private com.dirtyduty.app.service.OccurrenceService occurrenceService;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private final List<UUID> householdIds = new ArrayList<>();
  private UUID householdId;
  private UUID ana;
  private UUID ben;

  @BeforeEach
  void setUp() throws Exception {
    when(webPushClient.send(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
        .thenReturn(201);
    ana = createUser("Ana");
    ben = createUser("Ben");
    householdId = createHousehold("America/Toronto", ana, ben);
  }

  @AfterEach
  void cleanUp() {
    quietHours.useClock(null);
    for (UUID id : householdIds) {
      jdbc.update(
          "DELETE FROM notifications WHERE event_id IN"
              + " (SELECT id FROM notification_events WHERE household_id=?)",
          id);
      jdbc.update("DELETE FROM notification_events WHERE household_id=?", id);
      jdbc.update("DELETE FROM activity_events WHERE household_id=?", id);
      jdbc.update("DELETE FROM member_away_periods WHERE household_id=?", id);
      jdbc.update("DELETE FROM board_posts WHERE household_id=?", id);
      jdbc.update("DELETE FROM board_lists WHERE household_id=?", id);
      jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", id);
      jdbc.update("DELETE FROM chore_completions WHERE household_id=?", id);
      jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", id);
      jdbc.update(
          "DELETE FROM recurring_chore_assignment_announcements WHERE schedule_id IN"
              + " (SELECT id FROM chore_schedules WHERE household_id=?)",
          id);
      jdbc.update("DELETE FROM chore_schedules WHERE household_id=?", id);
      jdbc.update("DELETE FROM chores WHERE household_id=?", id);
      jdbc.update("DELETE FROM household_memberships WHERE household_id=?", id);
      jdbc.update("DELETE FROM households WHERE id=?", id);
    }
    for (UUID id : userIds) {
      jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", id);
      jdbc.update("DELETE FROM users WHERE id=?", id);
    }
  }

  // ---- Holding ---------------------------------------------------------------------------------

  @Test
  void offByDefaultThePushGoesAtOnce() {
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID chore = assignment("Dishes", ana, null);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", chore, ana);

    assertThat(delivery(chore, ana)).containsEntry("status", "SENT");
    assertThat(delivery(chore, ana).get("quiet_held_until")).isNull();
    assertThat(pushesSent()).isEqualTo(1);
  }

  @Test
  void aPushAtElevenAtNightWaitsUntilEightInHouseholdTimeAndTheInAppRowIsThereAtOnce() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID chore = assignment("Dishes", ana, null);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", chore, ana);

    assertThat(inApp(chore, ana)).isEqualTo("SENT");
    Map<String, Object> push = delivery(chore, ana);
    assertThat(push).containsEntry("status", "PENDING");
    assertThat(heldUntil(push)).isEqualTo(local(2030, 3, 14, 8, 0, TORONTO));
    assertThat(pushesSent()).isZero();

    // After midnight, still inside the window: the same morning.
    at(LocalDateTime.of(2030, 3, 14, 1, 30), TORONTO);
    UUID late = assignment("Bins", ana, null);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", late, ana);
    assertThat(heldUntil(delivery(late, ana))).isEqualTo(local(2030, 3, 14, 8, 0, TORONTO));
  }

  @Test
  void aWindowInsideOneDayHoldsOnlyDuringIt() {
    quiet(ana, "13:00", "15:00");
    at(LocalDateTime.of(2030, 3, 13, 14, 0), TORONTO);
    UUID nap = assignment("Laundry", ana, null);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", nap, ana);
    assertThat(heldUntil(delivery(nap, ana))).isEqualTo(local(2030, 3, 13, 15, 0, TORONTO));

    at(LocalDateTime.of(2030, 3, 13, 16, 0), TORONTO);
    UUID after = assignment("Floors", ana, null);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", after, ana);
    assertThat(delivery(after, ana)).containsEntry("status", "SENT");
  }

  @Test
  void theWindowEndFollowsTheWallClockAcrossADaylightSavingChange() {
    jdbc.update("UPDATE households SET timezone='America/Halifax' WHERE id=?", householdId);
    ZoneId halifax = ZoneId.of("America/Halifax");
    quiet(ana, "22:00", "08:00");
    // Clocks spring forward in Halifax at 2 AM on Sunday, March 14 2027.
    at(LocalDateTime.of(2027, 3, 13, 23, 30), halifax);
    UUID chore = assignment("Dishes", ana, null);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", chore, ana);

    OffsetDateTime until = heldUntil(delivery(chore, ana));
    assertThat(until.atZoneSameInstant(halifax).toLocalDateTime())
        .isEqualTo(LocalDateTime.of(2027, 3, 14, 8, 0));
    // 8 AM ADT is 11:00 UTC (it would be 12:00 before the change).
    assertThat(until.toInstant()).isEqualTo(Instant.parse("2027-03-14T11:00:00Z"));
  }

  @Test
  void eachRecipientIsJudgedOnTheirOwnQuietHours() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID post = board.create(householdId, headsUp("Guests tonight"), auth(ben)).id();
    UUID owen = createUser("Owen");
    addMember(householdId, owen);
    UUID second = board.create(householdId, headsUp("Pizza in the fridge"), auth(ben)).id();

    assertThat(delivery(post, ana)).containsEntry("status", "PENDING");
    assertThat(delivery(second, owen)).containsEntry("status", "SENT");
  }

  // ---- Urgent posts ----------------------------------------------------------------------------

  @Test
  void anUrgentPostNotifiesDuringQuietHoursAndOnlyOneAnHour() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID urgent = board.create(householdId, urgent("Water leak in the hall"), auth(ben)).id();
    assertThat(delivery(urgent, ana)).containsEntry("status", "SENT");
    assertThat(board.get(householdId, urgent, auth(ana)).urgent()).isTrue();

    UUID normal = board.create(householdId, headsUp("Recycling is out"), auth(ben)).id();
    assertThat(delivery(normal, ana)).containsEntry("status", "PENDING");

    assertThatThrownBy(() -> board.create(householdId, urgent("Smoke alarm"), auth(ben)))
        .isInstanceOf(DuplicateResourceException.class)
        .hasMessageMatching("You can post one urgent post an hour\\. Try again at .+\\.");
    // Others may still post one.
    assertThat(board.create(householdId, urgent("Front door stuck"), auth(ana)).urgent()).isTrue();
  }

  @Test
  void aSubscriptionWithAnInvalidKeyNeverFailsThePostThatPushed() throws Exception {
    when(webPushClient.send(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
        .thenThrow(new IllegalArgumentException("Last unit does not have enough valid bits"));
    at(LocalDateTime.of(2030, 3, 13, 12, 0), TORONTO);
    UUID post = board.create(householdId, urgent("Water leak in the hall"), auth(ben)).id();

    assertThat(delivery(post, ana)).containsEntry("status", "CANCELLED");
    assertThat(
            jdbc.queryForObject(
                "SELECT active FROM push_subscriptions WHERE user_id=?", Boolean.class, ana))
        .isFalse();
  }

  // ---- Morning release -------------------------------------------------------------------------

  @Test
  void oneHeldPushGoesAsItselfAtTheEndOfTheWindow() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID chore = assignment("Dishes", ana, null);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", chore, ana);

    morning();
    // Sent at the end of the window, in the same run.
    Map<String, Object> push = delivery(chore, ana);
    assertThat(push).containsEntry("status", "SENT");
    assertThat(push.get("quiet_held_until")).isNull();
    assertThat(pushesSent()).isEqualTo(1);
    assertThat(digests(ana)).isEmpty();
  }

  @Test
  void choresAssignedTogetherMakeOneGroupedNoticeAndOnePush() {
    at(LocalDateTime.of(2030, 3, 13, 12, 0), TORONTO);
    List<UUID> chores =
        List.of(
            assignment("Wash the dishes", ana, null),
            assignment("Mop floors", ana, null),
            assignment("Take out the bins", ana, null),
            assignment("Water the plants", ana, null));
    // One batch (e.g. joining a household with chores): one transaction.
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(status -> chores.forEach(chore -> assigned(chore, ana)));

    List<Map<String, Object>> shown =
        jdbc.queryForList(
            "SELECT title, message, read_at FROM notifications"
                + " WHERE recipient_user_id=? AND type='CHORE_ASSIGNED' AND status='SENT'",
            ana);
    assertThat(shown).hasSize(1);
    assertThat(shown.getFirst())
        .containsEntry("title", "4 new chores assigned to you")
        .containsEntry(
            "message",
            "Wash the dishes, Mop floors and 2 more. We'll remind you when each one is yours to"
                + " do.");
    assertThat(pushesSent()).isEqualTo(1);
    assertThat(lastPushPayload()).contains("4 new chores assigned to you");
  }

  @Test
  void aGroupStillPushesTheChoresLeftWhenItsFirstChoreIsDoneBeforeTheMorning() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID first = assignment("Wash the dishes", ana, null);
    UUID second = assignment("Mop floors", ana, null);
    UUID third = assignment("Water the plants", ana, null);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              assigned(first, ana);
              assigned(second, ana);
              assigned(third, ana);
            });
    assertThat(pushesSent()).isZero();

    // Water the plants is done overnight (not the leader: nothing moves), then the first: its
    // held push goes, but Mop floors still needs one, and the plants aren't named.
    occurrenceService.complete(householdId, third, auth(ana));
    occurrenceService.complete(householdId, first, auth(ana));
    assertThat(delivery(first, ana)).containsEntry("status", "CANCELLED");
    assertThat(delivery(second, ana)).containsEntry("status", "PENDING");
    assertThat(inApp(second, ana)).isEqualTo("SENT");
    // (Housemates hear about the completion at once; only Ana's morning push is counted.)
    int before = pushesSent();

    morning();
    assertThat(pushesSent() - before).isEqualTo(1);
    assertThat(lastPushPayload()).contains("Mop floors").doesNotContain("Water the plants");
  }

  @Test
  void undoingTheChoreThatHandedItsGroupOverNamesItAgainInTheNewLeader() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID first = assignment("Wash the dishes", ana, null);
    UUID second = assignment("Mop floors", ana, null);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              assigned(first, ana);
              assigned(second, ana);
            });
    // Done overnight: the held push and the group go to Mop floors, which only names itself.
    occurrenceService.complete(householdId, first, auth(ana));
    assertThat(inApp(second, ana)).isEqualTo("SENT");
    assertThat(groupedInto(first, ana)).isEqualTo(notice(second, ana));

    occurrenceService.uncomplete(householdId, first, auth(ana));
    assertThat(
            jdbc.queryForMap(
                "SELECT title, message FROM notifications WHERE id=?", notice(second, ana)))
        .containsEntry("title", "2 new chores assigned to you")
        .containsEntry(
            "message",
            "Mop floors and Wash the dishes. We'll remind you when each one is yours to do.");
    assertThat(inApp(first, ana)).isEqualTo("CANCELLED");
  }

  @Test
  void undoingAChoreWhoseGroupHasNoLiveLeaderShowsItsNoticeOnItsOwn() {
    at(LocalDateTime.of(2030, 3, 13, 12, 0), TORONTO);
    UUID first = assignment("Wash the dishes", ana, null);
    UUID second = assignment("Mop floors", ana, null);
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              assigned(first, ana);
              assigned(second, ana);
            });
    assertThat(groupedInto(second, ana)).isEqualTo(notice(first, ana));
    occurrenceService.complete(householdId, second, auth(ana));
    // Its leader is no longer shown (cancelled since).
    jdbc.update("UPDATE notifications SET status='CANCELLED' WHERE id=?", notice(first, ana));

    occurrenceService.uncomplete(householdId, second, auth(ana));
    assertThat(
            jdbc.queryForMap(
                "SELECT status, grouped_into_id, read_at FROM notifications WHERE id=?",
                notice(second, ana)))
        .containsEntry("status", "SENT")
        .containsEntry("grouped_into_id", null)
        .containsEntry("read_at", null);
  }

  private UUID notice(UUID chore, UUID recipient) {
    return jdbc.queryForObject(
        "SELECT id FROM notifications WHERE reference_id=? AND recipient_user_id=?"
            + " AND type='CHORE_ASSIGNED'",
        UUID.class,
        chore,
        recipient);
  }

  private UUID groupedInto(UUID chore, UUID recipient) {
    return jdbc.queryForObject(
        "SELECT grouped_into_id FROM notifications WHERE id=?",
        UUID.class,
        notice(chore, recipient));
  }

  @Test
  void aSingleAssignmentIsNotGrouped() {
    at(LocalDateTime.of(2030, 3, 13, 12, 0), TORONTO);
    assigned(assignment("Wash the dishes", ana, null), ana);
    // Someone else's assignment never joins Ana's notice.
    assigned(assignment("Mop floors", ben, null), ben);

    assertThat(
            jdbc.queryForList(
                "SELECT title FROM notifications WHERE recipient_user_id=? AND type='CHORE_ASSIGNED'",
                String.class,
                ana))
        .containsExactly("New chore assigned");
    assertThat(pushesSent()).isEqualTo(2);
  }

  /** An "assigned" notice worded as the app sends it, with no back-dating. */
  private void assigned(UUID chore, UUID recipient) {
    String title =
        jdbc.queryForObject(
            "SELECT title_snapshot FROM chore_assignments WHERE id=?", String.class, chore);
    events.publish(
        new NotificationEvent(
            "CHORE_ASSIGNED",
            null,
            householdId,
            "CHORE_ASSIGNMENT",
            chore,
            "CHORE_REMINDER",
            Map.of(
                "chore_name",
                title,
                "notification_title",
                "New chore assigned",
                "notification_message",
                "You're on " + title + "."),
            List.of(recipient)));
  }

  @Test
  void aHeldDueSoonPushIsWordedFromTheChoreAsItIsWhenItGoes() throws Exception {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    // Due at 7:00, before the window ends: by the morning it's overdue, not "due soon" (F29).
    UUID chore = assignment("Bins", ana, local(2030, 3, 14, 7, 0, TORONTO));
    publish("CHORE_DUE_SOON", "CHORE_ASSIGNMENT", chore, ana);

    morning();

    assertThat(pushesSent()).isEqualTo(1);
    assertThat(lastPushPayload()).contains("\"title\":\"Chore overdue\"", "Bins is overdue.");
  }

  @Test
  void theGroupedChoresPushPutsOverdueFirstThenDueTodayByTime() {
    at(LocalDateTime.of(2030, 3, 14, 8, 0), TORONTO);
    UUID laundry = assignment("Laundry", ana, local(2030, 3, 14, 18, 0, TORONTO));
    UUID dishes = assignment("Wash the dishes", ana, local(2030, 3, 14, 12, 0, TORONTO));
    UUID vacuum = assignment("Vacuum", ana, null);
    UUID bins = assignment("Bins", ana, local(2030, 3, 14, 7, 0, TORONTO));

    // F30: the earliest due names the push and the rest are counted...
    assertThat(
            release.choresMessage(
                List.of(
                    held("CHORE_DUE_SOON", laundry),
                    held("CHORE_ASSIGNED", vacuum),
                    held("CHORE_DUE_SOON", dishes))))
        .isEqualTo("Wash the dishes and 2 more today");
    // ...but anything overdue (here a "due soon" held past its 7:00 deadline) comes first.
    assertThat(
            release.choresMessage(
                List.of(
                    held("CHORE_DUE_SOON", laundry),
                    held("CHORE_DUE_SOON", dishes),
                    held("CHORE_DUE_SOON", bins))))
        .isEqualTo("Bins is overdue, and 2 more today");
    // One or two are named in full, overdue first, then by time.
    assertThat(
            release.choresMessage(
                List.of(held("CHORE_DUE_SOON", laundry), held("CHORE_DUE_SOON", dishes))))
        .isEqualTo("Wash the dishes due by 12:00 PM · Laundry due by 6:00 PM");
  }

  @Test
  void aWhenNeededJobsPushSaysItsTimeUnlessNoneWasSet() {
    at(LocalDateTime.of(2030, 3, 14, 8, 0), TORONTO);
    UUID garbage = assignment("Garbage", ana, local(2030, 3, 14, 20, 49, TORONTO));
    UUID towels = assignment("Towels", ana, local(2030, 3, 14, 23, 59, TORONTO));
    jdbc.update(
        "UPDATE chore_assignments SET kind_snapshot='AS_NEEDED' WHERE id IN (?,?)",
        garbage,
        towels);

    assertThat(
            release.choresMessage(
                List.of(held("CHORE_DUE_SOON", garbage), held("CHORE_DUE_SOON", towels))))
        .isEqualTo("Garbage due by 8:49 PM · Towels is due today");
  }

  @Test
  void aChoreRemindedDaysAheadSaysItsDay() {
    at(LocalDateTime.of(2030, 3, 14, 8, 0), TORONTO);
    UUID bins = assignment("Bins", ana, local(2030, 3, 15, 23, 0, TORONTO));
    UUID towels = assignment("Towels", ana, local(2030, 3, 16, 23, 59, TORONTO));
    jdbc.update("UPDATE chore_assignments SET kind_snapshot='AS_NEEDED' WHERE id=?", towels);

    assertThat(
            release.choresMessage(
                List.of(held("CHORE_DUE_SOON", bins), held("CHORE_DUE_SOON", towels))))
        .isEqualTo("Bins due by 11:00 PM tomorrow · Towels is due on Sat");
  }

  private QuietHoursRelease.Held held(String type, UUID occurrence) {
    OffsetDateTime created = OffsetDateTime.now(ZoneOffset.UTC);
    return new QuietHoursRelease.Held(
        UUID.randomUUID(),
        ana,
        type,
        "CHORE_REMINDER",
        "Reminder",
        "CHORE_ASSIGNMENT",
        occurrence,
        "SENT",
        null,
        created,
        created,
        null);
  }

  @Test
  void twoHeldPushesGoMostImportantFirstThenFiveMinutesLater() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID post = board.create(householdId, headsUp("Guests Saturday"), auth(ben)).id();
    UUID chore = assignment("Take out organic", ana, null);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", chore, ana);

    morning();
    // The overdue chore goes at the window end; the post 5 minutes after it.
    assertThat(delivery(chore, ana)).containsEntry("status", "SENT");
    assertThat(delivery(post, ana)).containsEntry("status", "PENDING");
    assertThat(delivery(post, ana).get("quiet_held_until")).isNull();
    assertThat(nextAttempt(delivery(post, ana))).isEqualTo(local(2030, 3, 14, 8, 5, TORONTO));
    assertThat(digests(ana)).isEmpty();
  }

  @Test
  void moreThanTwoBecomeAChoresGroupAndAnotherGroupFiveMinutesLaterNamingThem() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID organic = assignment("Take out organic", ana, null);
    UUID dishes = assignment("Dishes", ana, local(2030, 3, 14, 18, 0, TORONTO));
    publish("CHORE_DUE_SOON", "CHORE_ASSIGNMENT", dishes, ana);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", organic, ana);
    UUID pest =
        board
            .create(
                householdId,
                new BoardPostRequest(
                    "EVENT",
                    "Pest control",
                    null,
                    LocalDate.of(2030, 3, 14),
                    LocalTime.of(10, 0),
                    null,
                    null,
                    null,
                    null),
                auth(ben))
            .id();
    UUID pkg =
        board
            .create(
                householdId,
                new BoardPostRequest(
                    "HEADS_UP",
                    "Package for you",
                    null,
                    null,
                    null,
                    null,
                    null,
                    "PICKED",
                    List.of(ana)),
                auth(ben))
            .id();

    morning();
    List<Map<String, Object>> digests = digests(ana);
    assertThat(digests).hasSize(2);
    assertThat(digests.getFirst())
        .containsEntry("kind", "CHORES")
        .containsEntry("message", "Take out organic is overdue · Dishes due by 6:00 PM")
        .containsEntry("target_path", "/?screen=my-chores");
    assertThat(sendAt(digests.getFirst())).isEqualTo(local(2030, 3, 14, 8, 0, TORONTO));
    assertThat(digests.get(1))
        .containsEntry("kind", "OTHER")
        .containsEntry("message", "Package for you · Pest control Thu 10:00 AM")
        .containsEntry("target_path", "/?screen=board");
    assertThat(sendAt(digests.get(1))).isEqualTo(local(2030, 3, 14, 8, 5, TORONTO));
    // The held pushes themselves never go; the in-app rows stay.
    for (UUID subject : List.of(organic, dishes, pest, pkg)) {
      assertThat(delivery(subject, ana)).containsEntry("status", "CANCELLED");
      assertThat(inApp(subject, ana)).isEqualTo("SENT");
    }

    // The grouped pushes go when due.
    release.sendDue(List.of(ana));
    assertThat(digests(ana))
        .extracting(row -> row.get("status"))
        .containsExactly("SENT", "PENDING");
    at(LocalDateTime.of(2030, 3, 14, 8, 5), TORONTO);
    release.sendDue(List.of(ana));
    assertThat(digests(ana)).extracting(row -> row.get("status")).containsExactly("SENT", "SENT");
  }

  /** A2 item 12: "done with you" names who tapped and goes after the chores that need doing. */
  @Test
  void aDoneWithYouNoticeNamesTheTapperAndComesAfterChoresToDo() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID bins = assignment("Bins", ana, null);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", bins);
    events.publish(
        new NotificationEvent(
            "CHORE_DONE_WITH_YOU",
            ben,
            householdId,
            "CHORE_ASSIGNMENT",
            bins,
            "CHORE_COMPLETION",
            Map.of(
                "chore_name",
                "Bins",
                "notification_title",
                "Ben marked Bins done with you",
                "notification_message",
                "Thanks for pitching in"),
            List.of(ana)));
    publish("CHORE_DUE_NOW", "CHORE_ASSIGNMENT", assignment("Dishes", ana, null), ana);
    board.create(
        householdId,
        new BoardPostRequest(
            "HEADS_UP", "Package for you", null, null, null, null, null, "PICKED", List.of(ana)),
        auth(ben));

    morning();

    assertThat(digests(ana).getFirst())
        .containsEntry("kind", "CHORES")
        .containsEntry("message", "Dishes is due now · Ben marked Bins done with you");
  }

  @Test
  void manyChoresAreSummedUpAndAnEmptyGroupIsLeftOut() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", assignment("Take out organic", ana, null), ana);
    publish("CHORE_DUE_NOW", "CHORE_ASSIGNMENT", assignment("Dishes", ana, null), ana);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", assignment("Vacuum", ana, null), ana);

    morning();
    List<Map<String, Object>> digests = digests(ana);
    assertThat(digests).hasSize(1);
    assertThat(digests.getFirst())
        .containsEntry("kind", "CHORES")
        .containsEntry("message", "Take out organic is overdue, and 2 more today");
    assertThat(sendAt(digests.getFirst())).isEqualTo(local(2030, 3, 14, 8, 0, TORONTO));
  }

  /** Bug 9: the jobs were off from before the morning until the next night. */
  @Test
  void aReleaseThatComesTheNextNightWaitsForThatMorningAndSaysHowThingsAreThen() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID organic = assignment("Take out organic", ana, null);
    UUID dishes = assignment("Dishes", ana, null);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", organic, ana);
    publish("CHORE_DUE_NOW", "CHORE_ASSIGNMENT", dishes, ana);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", assignment("Vacuum", ana, null), ana);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", assignment("Floors", ana, null), ana);

    at(LocalDateTime.of(2030, 3, 14, 22, 30), TORONTO);
    release.releaseDue(List.of(ana));
    release.sendDue(List.of(ana));
    assertThat(pushesSent()).isZero();
    assertThat(digests(ana)).isEmpty();
    assertThat(heldUntil(delivery(dishes, ana))).isEqualTo(local(2030, 3, 15, 8, 0, TORONTO));

    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", organic);
    at(LocalDateTime.of(2030, 3, 15, 8, 0), TORONTO);
    release.releaseDue(List.of(ana));
    release.sendDue(List.of(ana));
    assertThat(pushesSent()).isEqualTo(1);
    assertThat(lastPushPayload()).contains("Dishes and 2 more today").doesNotContain("organic");
  }

  /** The push service refuses the grouped push once: it goes a little later, once. */
  @Test
  void aGroupedPushThatIsRefusedIsTriedAgain() throws Exception {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    for (String title : List.of("Dishes", "Vacuum", "Floors")) {
      publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", assignment(title, ana, null), ana);
    }
    morning();
    when(webPushClient.send(any(), any(), any(), any(), any(), any(), any())).thenReturn(503);
    release.sendDue(List.of(ana));
    assertThat(digests(ana)).extracting(row -> row.get("status")).containsExactly("PENDING");

    when(webPushClient.send(any(), any(), any(), any(), any(), any(), any())).thenReturn(201);
    release.sendDue(List.of(ana));
    assertThat(digests(ana)).extracting(row -> row.get("status")).containsExactly("PENDING");
    at(LocalDateTime.of(2030, 3, 14, 8, 6), TORONTO);
    release.sendDue(List.of(ana));
    release.sendDue(List.of(ana));
    assertThat(digests(ana)).extracting(row -> row.get("status")).containsExactly("SENT");
    assertThat(pushesSent()).isEqualTo(2);
  }

  /** A chore done before the second try is not in it any more. */
  @Test
  void aRefusedGroupedPushIsGroupedAgainWhenAChoreIsDoneMeanwhile() throws Exception {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID organic = assignment("Take out organic", ana, null);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", organic, ana);
    for (String title : List.of("Dishes", "Vacuum", "Floors")) {
      publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", assignment(title, ana, null), ana);
    }
    morning();
    pushServiceAnswers(503);
    release.sendDue(List.of(ana));
    assertThat(lastPushPayload()).contains("organic");

    pushServiceAnswers(201);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", organic);
    at(LocalDateTime.of(2030, 3, 14, 8, 6), TORONTO);
    release.sendDue(List.of(ana));
    release.releaseDue(List.of(ana));
    release.sendDue(List.of(ana));
    assertThat(pushesSent()).isEqualTo(2);
    assertThat(lastPushPayload()).contains("and 2 more today").doesNotContain("organic");
  }

  /** The same for a grouped push that was already written, but not sent before the job stopped. */
  @Test
  void aGroupedPushLeftOverUntilTheNextNightIsGroupedAgainInTheMorning() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID organic = assignment("Take out organic", ana, null);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", organic, ana);
    for (String title : List.of("Dishes", "Vacuum", "Floors")) {
      publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", assignment(title, ana, null), ana);
    }
    morning();
    assertThat(digests(ana)).extracting(row -> row.get("status")).containsExactly("PENDING");

    at(LocalDateTime.of(2030, 3, 14, 23, 0), TORONTO);
    release.sendDue(List.of(ana));
    assertThat(pushesSent()).isZero();
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", organic);

    at(LocalDateTime.of(2030, 3, 15, 8, 0), TORONTO);
    release.releaseDue(List.of(ana));
    release.sendDue(List.of(ana));
    assertThat(pushesSent()).isEqualTo(1);
    assertThat(lastPushPayload()).contains("and 2 more today").doesNotContain("organic");
    assertThat(digests(ana))
        .extracting(row -> row.get("status"))
        .containsExactlyInAnyOrder("CANCELLED", "SENT");
  }

  /** Two reminders of the same kind are one push after quiet hours too. */
  @Test
  void twoHeldRemindersOfTheSameKindGoAsOnePush() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", assignment("Bins", ana, null), ana);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", assignment("Dishes", ana, null), ana);

    morning();
    assertThat(pushesSent()).isEqualTo(1);
    assertThat(lastPushPayload()).contains("Chores overdue", "Bins and dishes are ");
  }

  @Test
  void theGroupedPushAfterQuietHoursEndsInThePersonsStyle() {
    jdbc.update(
        "UPDATE notification_preferences SET notification_style_override='FUNNY' WHERE user_id=?",
        ana);
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", assignment("Take out organic", ana, null), ana);
    publish("CHORE_DUE_NOW", "CHORE_ASSIGNMENT", assignment("Dishes", ana, null), ana);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", assignment("Vacuum", ana, null), ana);

    morning();
    assertThat(
            GroupedReminderTexts.afterQuietHours("FUNNY").stream()
                .map(line -> "Take out organic is overdue, and 2 more today. " + line))
        .hasSize(8)
        .contains((String) digests(ana).getFirst().get("message"));
  }

  @Test
  void aGroupedPushCountsForTheFailureRateLikeAnyOther() throws Exception {
    long sent = OpsSignalReadings.lastHour(OpsSignals.Event.PUSH_SENT);
    long failed = OpsSignalReadings.lastHour(OpsSignals.Event.PUSH_FAILED);
    sendOneGroupedPush();
    assertThat(OpsSignalReadings.lastHour(OpsSignals.Event.PUSH_SENT)).isEqualTo(sent + 1);
    assertThat(OpsSignalReadings.lastHour(OpsSignals.Event.PUSH_FAILED)).isEqualTo(failed);
  }

  @Test
  void aRejectedGroupedPushCountsAsFailedAndAGoneSubscriptionDoesNot() throws Exception {
    long failed = OpsSignalReadings.lastHour(OpsSignals.Event.PUSH_FAILED);
    pushServiceAnswers(410);
    sendOneGroupedPush();
    assertThat(OpsSignalReadings.lastHour(OpsSignals.Event.PUSH_FAILED)).isEqualTo(failed);

    jdbc.update("UPDATE push_subscriptions SET active=TRUE WHERE user_id=?", ana);
    jdbc.update(
        "UPDATE notification_push_digests SET status='PENDING' WHERE recipient_user_id=?", ana);
    pushServiceAnswers(503);
    release.sendDue(List.of(ana));
    assertThat(OpsSignalReadings.lastHour(OpsSignals.Event.PUSH_FAILED)).isEqualTo(failed + 1);
  }

  /** Three held chore pushes become one grouped push, sent in the morning. */
  private void sendOneGroupedPush() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    for (String type : List.of("CHORE_OVERDUE", "CHORE_DUE_NOW", "CHORE_ASSIGNED")) {
      publish(type, "CHORE_ASSIGNMENT", assignment("Chore " + type, ana, null), ana);
    }
    morning();
    assertThat(digests(ana)).hasSize(1);
    release.sendDue(List.of(ana));
  }

  private void pushServiceAnswers(int status) throws Exception {
    when(webPushClient.send(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
        .thenReturn(status);
  }

  @Test
  void aChoresDueSoonAndOverdueCollapseToOverdueAndStalePushesAreDropped() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID organic = assignment("Take out organic", ana, null);
    publish("CHORE_DUE_SOON", "CHORE_ASSIGNMENT", organic, ana);
    publish("CHORE_OVERDUE", "CHORE_ASSIGNMENT", organic, ana);
    UUID done = assignment("Dishes", ana, null);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", done, ana);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", done);

    morning();
    // One left: the overdue reminder, as itself.
    assertThat(deliveries(organic, ana))
        .containsEntry("CHORE_OVERDUE", "SENT")
        .containsEntry("CHORE_DUE_SOON", "CANCELLED");
    assertThat(delivery(done, ana))
        .containsEntry("status", "CANCELLED")
        .containsEntry("last_error", "No longer applies after quiet hours.");
    assertThat(digests(ana)).isEmpty();
  }

  @Test
  void aNewJobAndItsNeedsDoingCollapseToNeedsDoing() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    jdbc.update(
        "UPDATE household_memberships SET role='ADMIN' WHERE household_id=? AND user_id=?",
        householdId,
        ben);
    UUID chore =
        choreService
            .createChore(
                householdId,
                new com.dirtyduty.app.dto.chore.ChoreRequest(
                    "Towels",
                    null,
                    null,
                    null,
                    null,
                    null,
                    false,
                    new com.dirtyduty.app.dto.chore.ChoreScheduleRequest(
                        null,
                        null,
                        null,
                        null,
                        null,
                        com.dirtyduty.app.entity.enums.AssignmentStrategy.ROUND_ROBIN,
                        null,
                        List.of(ana),
                        1,
                        com.dirtyduty.app.entity.enums.ScheduleKind.AS_NEEDED,
                        null,
                        null,
                        false,
                        null)),
                auth(ben))
            .id();
    UUID open =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=? AND status='PENDING'",
            UUID.class,
            chore);
    occurrenceService.flag(householdId, open, auth(ben));
    UUID schedule =
        jdbc.queryForObject("SELECT id FROM chore_schedules WHERE chore_id=?", UUID.class, chore);
    assertThat(delivery(schedule, ana)).containsEntry("status", "PENDING");
    assertThat(delivery(open, ana)).containsEntry("status", "PENDING");

    morning();
    // One job, one push: "needs doing" goes as itself; "New shared job" is replaced by it.
    assertThat(delivery(open, ana)).containsEntry("status", "SENT");
    assertThat(delivery(open, ana).get("quiet_held_until")).isNull();
    assertThat(delivery(schedule, ana))
        .containsEntry("status", "CANCELLED")
        .containsEntry("last_error", "Replaced by a newer push after quiet hours.");
    assertThat(digests(ana)).isEmpty();
  }

  @Test
  void aHeldPushWhoseInAppRowIsntLiveYetGoesBackToTheNormalFlowInsteadOfBeingDropped() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID chore = assignment("Dishes", ana, null);
    publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", chore, ana);
    // As if a reminder cooldown had kept the in-app row back while its push was held.
    jdbc.update(
        "UPDATE notifications SET status='PENDING', sent_at=NULL WHERE reference_id=?", chore);

    morning();
    Map<String, Object> push = delivery(chore, ana);
    assertThat(push).containsEntry("status", "PENDING");
    assertThat(push.get("quiet_held_until")).isNull();
    assertThat(push.get("next_attempt_at")).isNull();
    assertThat(push.get("last_error")).isNull();
    assertThat(digests(ana)).isEmpty();
  }

  // ---- Checked again at release (A1.1) ---------------------------------------------------------

  /** Item 8: a "done with you" push held overnight isn't sent once its type is switched off. */
  @Test
  void aHeldPushWhoseTypeWasSwitchedOffOvernightIsDropped() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID chore = assignment("Dishes", ben, null);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", chore);
    publish("CHORE_DONE_WITH_YOU", "CHORE_ASSIGNMENT", chore, ana);
    assertThat(delivery(chore, ana)).containsEntry("status", "PENDING");
    jdbc.update(
        "UPDATE notification_preferences SET chore_assigned_enabled=FALSE WHERE user_id=?", ana);

    morning();

    assertThat(delivery(chore, ana))
        .containsEntry("status", "CANCELLED")
        .containsEntry("last_error", "No longer applies after quiet hours.");
    assertThat(pushesSent()).isZero();
  }

  /**
   * Item 8: someone away on the delivery day gets none of their held chore pushes, alone or in the
   * grouped push; other pushes still go.
   */
  @Test
  void heldChorePushesAreDroppedForSomeoneAwayOnTheDeliveryDay() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID post = board.create(householdId, headsUp("Guests Saturday"), auth(ben)).id();
    List<UUID> chores =
        List.of(
            assignment("Dishes", ana, null),
            assignment("Bins", ana, null),
            assignment("Laundry", ana, null));
    for (UUID chore : chores) {
      publish("CHORE_ASSIGNED", "CHORE_ASSIGNMENT", chore, ana);
    }
    // Away from the morning the pushes would go (added after they were held).
    jdbc.update(
        "INSERT INTO member_away_periods (household_id, user_id, starts_on, ends_on)"
            + " VALUES (?, ?, ?, ?)",
        householdId,
        ana,
        LocalDate.of(2030, 3, 14),
        LocalDate.of(2030, 3, 20));

    morning();

    for (UUID chore : chores) {
      assertThat(delivery(chore, ana))
          .containsEntry("status", "CANCELLED")
          .containsEntry("last_error", "No longer applies after quiet hours.");
    }
    assertThat(digests(ana)).isEmpty();
    assertThat(delivery(post, ana)).containsEntry("status", "SENT");
  }

  /**
   * Item 11: a held "you're covering" push is dropped if the chore it names was paused or edited
   * overnight, and goes as usual if it wasn't.
   */
  @Test
  void aHeldCoveringPushIsDroppedIfItsChoreChangedOvernight() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID paused = assignment("Dishes", ana, null);
    UUID edited = assignment("Bins", ana, null);
    UUID unchanged = assignment("Laundry", ben, null);
    quiet(ben, "22:00", "08:00");
    covering(ana, paused);
    covering(ana, edited);
    covering(ben, unchanged);
    jdbc.update(
        "UPDATE chores SET is_active=FALSE WHERE id=(SELECT chore_id FROM chore_assignments"
            + " WHERE id=?)",
        paused);
    jdbc.update(
        "UPDATE chores SET version=version+1 WHERE id=(SELECT chore_id FROM chore_assignments"
            + " WHERE id=?)",
        edited);

    morning();

    assertThat(coveringPushes(ana))
        .allSatisfy(status -> assertThat(status).isEqualTo("CANCELLED"))
        .hasSize(2);
    assertThat(coveringPushes(ben)).containsExactly("SENT");
  }

  /**
   * Item 11: a held "you're covering" push naming a turn is dropped once that turn isn't the
   * recipient's to cover any more (given back overnight), and goes if it still is.
   */
  @Test
  void aHeldCoveringPushIsDroppedIfTheTurnWasGivenBackOvernight() {
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID givenBack = assignment("Dishes", ana, null);
    UUID stillCovered = assignment("Bins", ana, null);
    jdbc.update(
        "UPDATE chore_assignments SET away_from_user_id=? WHERE id IN (?, ?)",
        ben,
        givenBack,
        stillCovered);
    coveringTurn(ana, givenBack);
    coveringTurn(ana, stillCovered);
    // Ben is back: Dishes is his again.
    jdbc.update(
        "UPDATE chore_assignment_assignees SET user_id=? WHERE assignment_id=?", ben, givenBack);
    jdbc.update(
        "UPDATE chore_assignments SET assigned_to_user_id=?, away_from_user_id=NULL WHERE id=?",
        ben,
        givenBack);

    morning();

    assertThat(coveringPushes(ana)).containsExactlyInAnyOrder("CANCELLED", "SENT");
  }

  /**
   * CodeRabbit 1 and 2: a held "you're covering" push is dropped once a re-plan covers the turn for
   * someone else, or the turn moved to another day; unchanged coverage still goes.
   */
  @Test
  void aHeldCoveringPushIsDroppedIfTheCoverOrTheDayChangedOvernight() {
    UUID carl = createUser("Carl");
    addMember(householdId, carl);
    quiet(ana, "22:00", "08:00");
    at(LocalDateTime.of(2030, 3, 13, 23, 0), TORONTO);
    UUID coverMoved = assignment("Dishes", ana, null);
    UUID dayMoved = assignment("Bins", ana, null);
    UUID unchanged = assignment("Laundry", ana, null);
    for (UUID turn : List.of(coverMoved, dayMoved, unchanged)) {
      jdbc.update("UPDATE chore_assignments SET away_from_user_id=? WHERE id=?", ben, turn);
      coveringTurn(ana, turn, ", \"day\": \"2030-03-14\", \"awayFrom\": \"" + ben + "\"");
    }
    // Overnight: Ben is back but Carl is away, and Ana covers Dishes for Carl now; Bins moved.
    jdbc.update("UPDATE chore_assignments SET away_from_user_id=? WHERE id=?", carl, coverMoved);
    jdbc.update(
        "UPDATE chore_assignments SET scheduled_for=DATE '2030-03-15' WHERE id=?", dayMoved);

    morning();

    assertThat(coveringStatus(ana, coverMoved)).isEqualTo("CANCELLED");
    assertThat(coveringStatus(ana, dayMoved)).isEqualTo("CANCELLED");
    assertThat(coveringStatus(ana, unchanged)).isEqualTo("SENT");
  }

  /**
   * F32: a covering notice for someone away when it's sent waits for the morning they're back, and
   * then goes only if the turn it names is still theirs to do.
   */
  @Test
  void aCoveringNoticeForSomeoneAwayWaitsUntilTheyAreBackAndIsDroppedIfTheTurnIsOver() {
    // The notification engine reads the real clock: Ana is away around today.
    LocalDate today = LocalDate.now(TORONTO);
    jdbc.update(
        "INSERT INTO member_away_periods (household_id, user_id, starts_on, ends_on)"
            + " VALUES (?, ?, ?, ?)",
        householdId,
        ana,
        today.minusDays(1),
        today.plusDays(1));
    UUID stillHers = assignment("Laundry", ana, null);
    UUID doneMeanwhile = assignment("Dishes", ana, null);
    for (UUID turn : List.of(stillHers, doneMeanwhile)) {
      // Ana covers these for Ben (covering turns carry who they're covered for), days ahead of
      // today so the turns are still to come whenever this runs.
      jdbc.update(
          "UPDATE chore_assignments SET away_from_user_id=?, scheduled_for=?, planned_for=?"
              + " WHERE id=?",
          ben,
          today.plusDays(5),
          today.plusDays(5),
          turn);
      coveringTurn(ana, turn);
    }

    // Kept, not dropped: in the app and as a push from 8:00 on the day she's back.
    OffsetDateTime back = today.plusDays(2).atTime(8, 0).atZone(TORONTO).toOffsetDateTime();
    List<Map<String, Object>> kept =
        jdbc.queryForList(
            "SELECT status, scheduled_at FROM notifications"
                + " WHERE recipient_user_id=? AND type='CHORE_COVERING'",
            ana);
    assertThat(kept).hasSize(2);
    for (Map<String, Object> row : kept) {
      assertThat(row.get("status")).isEqualTo("PENDING");
      assertThat(((java.sql.Timestamp) row.get("scheduled_at")).toInstant())
          .isEqualTo(back.toInstant());
    }

    // Her away period is extended: at the old time the notices wait for the new return morning.
    jdbc.update("UPDATE member_away_periods SET ends_on=? WHERE user_id=?", today.plusDays(2), ana);
    jdbc.update(
        "UPDATE notifications SET scheduled_at=NOW() - INTERVAL '1 minute'"
            + " WHERE recipient_user_id=? AND type='CHORE_COVERING'",
        ana);
    scheduler.run();
    OffsetDateTime later = today.plusDays(3).atTime(8, 0).atZone(TORONTO).toOffsetDateTime();
    for (Map<String, Object> row :
        jdbc.queryForList(
            "SELECT status, scheduled_at FROM notifications"
                + " WHERE recipient_user_id=? AND type='CHORE_COVERING'",
            ana)) {
      assertThat(row.get("status")).isEqualTo("PENDING");
      assertThat(((java.sql.Timestamp) row.get("scheduled_at")).toInstant())
          .isEqualTo(later.toInstant());
    }

    // She's back; one turn was done meanwhile.
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", doneMeanwhile);
    jdbc.update("DELETE FROM member_away_periods WHERE user_id=?", ana);
    jdbc.update(
        "UPDATE notifications SET scheduled_at=NOW() - INTERVAL '1 minute'"
            + " WHERE recipient_user_id=? AND type='CHORE_COVERING'",
        ana);
    scheduler.run();

    assertThat(coveringNotice(ana, stillHers)).isEqualTo("SENT");
    assertThat(coveringNotice(ana, doneMeanwhile)).isEqualTo("CANCELLED");
  }

  @Test
  void aCoveringNoticeForAnOverdueOpenCopyIsKeptForTheReturnMorning() {
    LocalDate today = LocalDate.now(TORONTO);
    jdbc.update(
        "INSERT INTO member_away_periods (household_id, user_id, starts_on, ends_on)"
            + " VALUES (?, ?, ?, ?)",
        householdId,
        ana,
        today.minusDays(1),
        today.plusDays(1));
    // A "when needed" copy dated days ago and still open: overdue, not over.
    UUID open = assignment("Bins", ana, null);
    jdbc.update(
        "UPDATE chore_assignments SET kind_snapshot='AS_NEEDED', away_from_user_id=?,"
            + " scheduled_for=?, planned_for=? WHERE id=?",
        ben,
        today.minusDays(3),
        today.minusDays(3),
        open);
    coveringTurn(ana, open);

    // Due while she's still away: deferred again to her return morning, not dropped.
    jdbc.update(
        "UPDATE notifications SET scheduled_at=NOW() - INTERVAL '1 minute'"
            + " WHERE recipient_user_id=? AND type='CHORE_COVERING'",
        ana);
    scheduler.run();
    OffsetDateTime back = today.plusDays(2).atTime(8, 0).atZone(TORONTO).toOffsetDateTime();
    Map<String, Object> row =
        jdbc.queryForMap(
            "SELECT status, scheduled_at FROM notifications"
                + " WHERE recipient_user_id=? AND type='CHORE_COVERING'",
            ana);
    assertThat(row.get("status")).isEqualTo("PENDING");
    assertThat(((java.sql.Timestamp) row.get("scheduled_at")).toInstant())
        .isEqualTo(back.toInstant());

    // Back, and the copy still needs doing: it's sent.
    jdbc.update("DELETE FROM member_away_periods WHERE user_id=?", ana);
    jdbc.update(
        "UPDATE notifications SET scheduled_at=NOW() - INTERVAL '1 minute'"
            + " WHERE recipient_user_id=? AND type='CHORE_COVERING'",
        ana);
    scheduler.run();
    assertThat(coveringNotice(ana, open)).isEqualTo("SENT");
  }

  /** The in-app status of the covering notice whose reference names {@code occurrence}. */
  private String coveringNotice(UUID recipient, UUID occurrence) {
    return jdbc.queryForObject(
        """
            SELECT n.status FROM notifications n
            JOIN notification_events e ON e.id=n.event_id
            WHERE n.recipient_user_id=? AND n.type='CHORE_COVERING'
              AND e.chore_refs->0->>'occurrenceId'=?
            """,
        String.class,
        recipient,
        occurrence.toString());
  }

  /** The push status of the covering notice whose reference names {@code occurrence}. */
  private String coveringStatus(UUID recipient, UUID occurrence) {
    return jdbc.queryForObject(
        """
            SELECT d.status FROM notifications n
            JOIN notification_events e ON e.id=n.event_id
            JOIN notification_deliveries d ON d.notification_id=n.id AND d.channel='WEB_PUSH'
            WHERE n.recipient_user_id=? AND n.type='CHORE_COVERING'
              AND e.chore_refs->0->>'occurrenceId'=?
            """,
        String.class,
        recipient,
        occurrence.toString());
  }

  /** A "you're covering" notice naming one turn, as MembershipNotices stores it. */
  private void coveringTurn(UUID recipient, UUID occurrence) {
    coveringTurn(recipient, occurrence, "");
  }

  /** As above, with the extra reference fields MembershipNotices adds (away member, day). */
  private void coveringTurn(UUID recipient, UUID occurrence, String extra) {
    UUID chore =
        jdbc.queryForObject(
            "SELECT chore_id FROM chore_assignments WHERE id=?", UUID.class, occurrence);
    events.publish(
        new NotificationEvent(
            "CHORE_COVERING",
            null,
            householdId,
            "HOUSEHOLD",
            householdId,
            "CHORE_REMINDER",
            Map.of(
                "notification_title",
                "You're covering",
                "notification_message",
                "You're covering a chore while someone is away."),
            List.of(recipient)),
        null,
        "[{\"choreId\": \""
            + chore
            + "\", \"version\": 0, \"occurrenceId\": \""
            + occurrence
            + "\""
            + extra
            + "}]");
  }

  /**
   * A "you're covering" notice naming the chore of {@code occurrence}, as MembershipNotices does.
   */
  private void covering(UUID recipient, UUID occurrence) {
    UUID chore =
        jdbc.queryForObject(
            "SELECT chore_id FROM chore_assignments WHERE id=?", UUID.class, occurrence);
    events.publish(
        new NotificationEvent(
            "CHORE_COVERING",
            null,
            householdId,
            "HOUSEHOLD",
            householdId,
            "CHORE_REMINDER",
            Map.of(
                "notification_title",
                "You're covering",
                "notification_message",
                "You're covering a chore while someone is away."),
            List.of(recipient)),
        null,
        "[{\"choreId\": \"" + chore + "\", \"version\": 0}]");
  }

  private List<String> coveringPushes(UUID recipient) {
    return jdbc.queryForList(
        """
            SELECT d.status FROM notifications n
            JOIN notification_deliveries d ON d.notification_id=n.id AND d.channel='WEB_PUSH'
            WHERE n.recipient_user_id=? AND n.type='CHORE_COVERING'
            """,
        String.class,
        recipient);
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private void at(LocalDateTime local, ZoneId zone) {
    quietHours.useClock(Clock.fixed(local.atZone(zone).toInstant(), ZoneOffset.UTC));
  }

  /** The end of the window, as the scheduler would release it. */
  private void morning() {
    at(LocalDateTime.of(2030, 3, 14, 8, 0), TORONTO);
    release.releaseDue(List.of(ana, ben));
  }

  private static OffsetDateTime local(int y, int m, int d, int h, int min, ZoneId zone) {
    return LocalDateTime.of(y, m, d, h, min).atZone(zone).toOffsetDateTime();
  }

  private void quiet(UUID user, String start, String end) {
    jdbc.update(
        """
            UPDATE notification_preferences
            SET quiet_hours_enabled=TRUE, quiet_hours_start=?::time, quiet_hours_end=?::time
            WHERE user_id=?
            """,
        start,
        end,
        user);
  }

  private void publish(String type, String referenceType, UUID referenceId, UUID recipient) {
    if ("CHORE_ASSIGNED".equals(type)) {
      // Only the quiet-hours clock is faked: these tests mean each assignment as its own, minutes
      // apart, so earlier ones are moved out of the same-minute grouping window (F13).
      jdbc.update(
          "UPDATE notifications SET created_at=created_at - INTERVAL '2 minutes'"
              + " WHERE recipient_user_id=? AND type='CHORE_ASSIGNED'",
          recipient);
    }
    events.publish(
        new NotificationEvent(
            type,
            null,
            householdId,
            referenceType,
            referenceId,
            "CHORE_REMINDER",
            Map.of(
                "chore_name",
                "a chore",
                "due_time",
                "6 PM",
                "hours_late",
                "1",
                "due_date",
                "today"),
            List.of(recipient)));
  }

  /**
   * The push of the latest notification about this subject. Rows written in one transaction share
   * created_at (NOW() is the transaction's start): an event post's creation push and its reminders
   * for later, so the one due first (the push sent at once) breaks the tie, then the id.
   */
  private Map<String, Object> delivery(UUID referenceId, UUID recipient) {
    return jdbc.queryForMap(
        """
            SELECT d.status, d.quiet_held_until, d.next_attempt_at, d.last_error
            FROM notifications n
            JOIN notification_deliveries d ON d.notification_id=n.id AND d.channel='WEB_PUSH'
            WHERE n.reference_id=? AND n.recipient_user_id=?
            ORDER BY n.created_at DESC, n.scheduled_at, n.id LIMIT 1
            """,
        referenceId,
        recipient);
  }

  private Map<String, Object> deliveries(UUID referenceId, UUID recipient) {
    Map<String, Object> byType = new java.util.HashMap<>();
    jdbc.query(
        """
            SELECT n.type, d.status FROM notifications n
            JOIN notification_deliveries d ON d.notification_id=n.id AND d.channel='WEB_PUSH'
            WHERE n.reference_id=? AND n.recipient_user_id=?
            """,
        rs -> {
          byType.put(rs.getString("type"), rs.getString("status"));
        },
        referenceId,
        recipient);
    return byType;
  }

  private String inApp(UUID referenceId, UUID recipient) {
    return jdbc.queryForObject(
        // Same tie-break as delivery(): a post's own scheduled reminders share its created_at.
        "SELECT status FROM notifications WHERE reference_id=? AND recipient_user_id=?"
            + " ORDER BY created_at DESC, scheduled_at, id LIMIT 1",
        String.class,
        referenceId,
        recipient);
  }

  private static OffsetDateTime heldUntil(Map<String, Object> delivery) {
    return offset(delivery.get("quiet_held_until"));
  }

  private static OffsetDateTime nextAttempt(Map<String, Object> delivery) {
    return offset(delivery.get("next_attempt_at"));
  }

  private static OffsetDateTime sendAt(Map<String, Object> digest) {
    return offset(digest.get("send_at"));
  }

  private static OffsetDateTime offset(Object value) {
    if (value == null) {
      return null;
    }
    Instant instant =
        value instanceof java.sql.Timestamp timestamp
            ? timestamp.toInstant()
            : ((OffsetDateTime) value).toInstant();
    return instant.atZone(TORONTO).toOffsetDateTime();
  }

  private List<Map<String, Object>> digests(UUID recipient) {
    return jdbc.queryForList(
        """
            SELECT kind, message, target_path, send_at, status FROM notification_push_digests
            WHERE recipient_user_id=? ORDER BY send_at, kind
            """,
        recipient);
  }

  /** The body of the last push sent, as JSON. */
  private String lastPushPayload() {
    return mockingDetails(webPushClient).getInvocations().stream()
        .filter(invocation -> invocation.getMethod().getName().equals("send"))
        .reduce((first, second) -> second)
        .map(invocation -> new String((byte[]) invocation.getArgument(6), StandardCharsets.UTF_8))
        .orElse("");
  }

  private int pushesSent() {
    return (int)
        mockingDetails(webPushClient).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().equals("send"))
            .count();
  }

  private UUID assignment(String title, UUID assignee, OffsetDateTime dueAt) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, created_by_user_id) VALUES (?, ?, ?, ?)",
        chore,
        householdId,
        title,
        assignee);
    UUID id = UUID.randomUUID();
    LocalDate day = dueAt == null ? LocalDate.of(2030, 3, 14) : dueAt.toLocalDate();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for, due_at,
                 status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 'NORMAL', 1)
            """,
        id,
        householdId,
        chore,
        assignee,
        day,
        day,
        dueAt,
        title);
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)"
            + " VALUES (?, ?, ?)",
        householdId,
        id,
        assignee);
    return id;
  }

  private static BoardPostRequest headsUp(String title) {
    return new BoardPostRequest("HEADS_UP", title, null, null, null, null, null, null, null);
  }

  private static BoardPostRequest urgent(String title) {
    return new BoardPostRequest("HEADS_UP", title, null, null, null, null, null, null, null, true);
  }

  private UUID createUser(String name) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, 'test-hash', ?)",
        id,
        "quiet-" + name.toLowerCase() + "-" + id + "@example.test",
        name);
    jdbc.update(
        "INSERT INTO notification_preferences (user_id, push_enabled) VALUES (?, TRUE)", id);
    jdbc.update(
        """
            INSERT INTO push_subscriptions (user_id, endpoint, public_key, auth_secret)
            VALUES (?, ?, 'key', 'secret')
            """,
        id,
        "https://push.example.test/" + id);
    clearInvocations(webPushClient);
    return id;
  }

  private UUID createHousehold(String timezone, UUID owner, UUID... members) {
    UUID id = UUID.randomUUID();
    householdIds.add(id);
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) VALUES (?, 'Quiet', ?, ?)",
        id,
        timezone,
        owner);
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, 'OWNER', 'ACTIVE', NOW())
            """,
        id,
        owner);
    for (UUID member : members) {
      addMember(id, member);
    }
    return id;
  }

  private void addMember(UUID household, UUID userId) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, 'MEMBER', 'ACTIVE', NOW() + INTERVAL '1 second')
            """,
        household,
        userId);
  }

  private Authentication auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
