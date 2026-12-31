package com.dirtyduty.app.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Chore reminders of one kind whose time comes together are one push, each its own line. */
@DirtiesContext
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key"
    })
class GroupedRemindersIntegrationTest {
  @Autowired private JdbcTemplate jdbc;
  @Autowired private NotificationScheduler scheduler;
  @MockitoBean private WebPushClient client;

  private final ObjectMapper json = new ObjectMapper();
  private UUID home;
  private UUID ana;
  private String phone;

  @BeforeEach
  void setUp() throws Exception {
    answers(201);
    ana = UUID.randomUUID();
    home = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, display_name, email, timezone) VALUES (?, 'Ana', ?, 'UTC')",
        ana,
        ana + "@example.test");
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) VALUES (?, 'Home', 'UTC', ?)",
        home,
        ana);
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, 'OWNER', 'ACTIVE', NOW())
            """,
        home,
        ana);
    jdbc.update(
        "INSERT INTO notification_preferences (user_id, push_enabled) VALUES (?, TRUE)", ana);
    phone = device();
  }

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", ana);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", home);
    jdbc.update("DELETE FROM chores WHERE household_id=?", home);
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", home);
    jdbc.update("DELETE FROM households WHERE id=?", home);
    jdbc.update("DELETE FROM users WHERE id=?", ana);
  }

  @Test
  void choresDueTogetherAreOnePushAndEachItsOwnLine() {
    due("CHORE_DUE_NOW", "Dishes");
    due("CHORE_DUE_NOW", "Trash");
    due("CHORE_DUE_NOW", "Floors");
    due("CHORE_OVERDUE", "Bins");

    scheduler.run();
    scheduler.run();

    assertThat(bodies()).hasSize(2);
    assertThat(bodies())
        .anySatisfy(body -> assertThat(body).startsWith("Dishes, trash and floors are "))
        .contains("Bins text");
    assertThat(pushes())
        .filteredOn(push -> push.get("body").asText().startsWith("Dishes"))
        .allSatisfy(
            push -> {
              assertThat(push.get("title").asText()).isEqualTo("Chores due now");
              assertThat(push.get("targetPath").asText()).isEqualTo("/?screen=dashboard");
            });
    assertThat(sentInApp()).isEqualTo(4);
    assertThat(unsentPushes()).isZero();
  }

  /** The hourly limit is about one chore: another one's reminder is never held back by it. */
  @Test
  void aChoreDueAFewMinutesLaterGetsItsOwnReminder() {
    due("CHORE_DUE_NOW", "Dishes");
    scheduler.run();
    due("CHORE_DUE_NOW", "Trash");
    scheduler.run();
    assertThat(bodies()).containsExactly("Dishes text", "Trash text");
    assertThat(sentInApp()).isEqualTo(2);
  }

  @ParameterizedTest
  @ValueSource(strings = {"NORMAL", "FUNNY", "MOTIVATIONAL", "COMPETITIVE", "MINIMAL"})
  void thePushIsInThePersonsStyle(String style) {
    jdbc.update("UPDATE households SET notification_style='FUNNY' WHERE id=?", home);
    if (!"FUNNY".equals(style)) {
      jdbc.update(
          "UPDATE notification_preferences SET notification_style_override=? WHERE user_id=?",
          style,
          ana);
    }
    due("CHORE_OVERDUE", "Dishes");
    due("CHORE_OVERDUE", "Trash");
    scheduler.run();
    assertThat(bodies()).hasSize(1);
    assertThat(
            GroupedReminderTexts.texts(GroupedReminderTexts.Kind.OVERDUE, style, 2).stream()
                .map(text -> text.together().replace("{chores}", "Dishes and trash")))
        .contains(bodies().getFirst());
  }

  @Test
  void aChoreThatIsDoneOrHandedOverBeforehandIsNotInIt() {
    UUID dishes = due("CHORE_DUE_NOW", "Dishes");
    due("CHORE_DUE_NOW", "Trash");
    UUID floors = due("CHORE_DUE_NOW", "Floors");
    jdbc.update("UPDATE chore_assignments SET status='SKIPPED' WHERE id=?", dishes);
    jdbc.update("UPDATE chore_assignments SET assigned_to_user_id=NULL WHERE id=?", floors);
    scheduler.run();
    // One left: the normal single push, which opens that chore.
    assertThat(bodies()).containsExactly("Trash text");
    assertThat(pushes().getFirst().get("targetPath").asText()).contains("my-chores&assignmentId=");
  }

  /** Only the device that didn't get it is tried again, with one push for what is still open. */
  @Test
  void aRetryGroupsAgainAndNeverRepeatsWhatArrived() throws Exception {
    String tablet = device();
    when(client.send(any(), any(), any(), eq(tablet), any(), any(), any())).thenReturn(503);
    UUID dishes = due("CHORE_DUE_NOW", "Dishes");
    due("CHORE_DUE_NOW", "Trash");
    due("CHORE_DUE_NOW", "Floors");
    scheduler.run();
    assertThat(bodies(phone)).hasSize(1);
    assertThat(bodies(tablet)).hasSize(1);

    answers(201);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", dishes);
    makeRetriesDue();
    scheduler.run();
    scheduler.run();
    assertThat(bodies(phone)).hasSize(1);
    assertThat(bodies(tablet)).hasSize(2);
    assertThat(bodies(tablet).getLast()).startsWith("Trash and floors are ");
  }

  /** "Due now" held for quiet hours goes as overdue afterwards; a second try says the same. */
  @Test
  void aRetryStaysOverdueWhenThatIsHowItWent() throws Exception {
    answers(503);
    due("CHORE_DUE_NOW", "Dishes");
    due("CHORE_DUE_NOW", "Trash");
    scheduler.run();
    jdbc.update(
        "UPDATE notifications SET title='Chore overdue' WHERE recipient_user_id"
            + " IN (SELECT user_id FROM push_subscriptions WHERE endpoint=?)",
        phone);

    answers(201);
    makeRetriesDue();
    scheduler.run();
    assertThat(pushes().getLast().get("title").asText()).isEqualTo("Chores overdue");
  }

  /** Stopped after claiming, before the push went: the next pass sends it, once. */
  @Test
  void aRestartInTheMiddleLosesNothing() {
    UUID dishes = due("CHORE_DUE_NOW", "Dishes");
    UUID trash = due("CHORE_DUE_NOW", "Trash");
    for (UUID chore : List.of(dishes, trash)) {
      jdbc.update(
          "UPDATE notifications SET status='SENT', sent_at=NOW() WHERE reference_id=?", chore);
      jdbc.update(
          """
              INSERT INTO notification_deliveries
                  (notification_id, channel, status, push_targets_snapshotted_at, next_attempt_at)
              SELECT id, 'WEB_PUSH', 'PENDING', NOW(), NOW() + INTERVAL '10 minutes'
              FROM notifications WHERE reference_id=?
              """,
          chore);
      jdbc.update(
          """
              INSERT INTO notification_push_delivery_targets
                  (notification_id, subscription_id, next_attempt_at)
              SELECT n.id, s.id, NOW() + INTERVAL '10 minutes'
              FROM notifications n JOIN push_subscriptions s ON s.user_id=n.recipient_user_id
              WHERE n.reference_id=?
              """,
          chore);
    }
    scheduler.run();
    assertThat(bodies()).isEmpty();
    makeRetriesDue();
    scheduler.run();
    scheduler.run();
    assertThat(bodies()).hasSize(1);
    assertThat(bodies().getFirst()).startsWith("Dishes and trash are ");
  }

  /** The deadline was moved earlier after the reminder was planned, or passes while it waits. */
  @Test
  void aDueSoonIsNeverSentOnceTheDeadlineHasPassed() throws Exception {
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    reminder("CHORE_DUE_SOON", "Dishes", now.minusMinutes(1), now.plusHours(1));
    scheduler.run();
    assertThat(bodies()).isEmpty();
    assertThat(sentInApp()).isZero();

    // The push service doesn't keep it for a phone that is off longer than that either.
    reminder("CHORE_DUE_SOON", "Trash", now.plusMinutes(20), now.plusMinutes(20));
    scheduler.run();
    org.mockito.Mockito.verify(client)
        .sendWithin(
            org.mockito.ArgumentMatchers.intThat(seconds -> seconds > 1000 && seconds <= 1200),
            any(),
            any(),
            any(),
            any(),
            any(),
            any(),
            any());
  }

  @Test
  void twoRunsAtOnceSendItOnce() {
    due("CHORE_DUE_NOW", "Dishes");
    due("CHORE_DUE_NOW", "Trash");
    CompletableFuture.allOf(
            CompletableFuture.runAsync(scheduler::run), CompletableFuture.runAsync(scheduler::run))
        .join();
    scheduler.run();
    assertThat(bodies()).hasSize(1);
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private void answers(int status) throws Exception {
    when(client.send(any(), any(), any(), any(), any(), any(), any())).thenReturn(status);
    when(client.sendWithin(anyInt(), any(), any(), any(), any(), any(), any(), any()))
        .thenReturn(status);
  }

  private String device() {
    String endpoint = "https://push.example.test/" + UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO push_subscriptions (user_id, endpoint, public_key, auth_secret)
            VALUES (?, ?, ?, ?)
            """,
        ana,
        endpoint,
        UUID.randomUUID().toString(),
        UUID.randomUUID().toString());
    return endpoint;
  }

  private UUID due(String type, String title) {
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
    // The reminders of the chore itself are off: only the one made here goes.
    return reminder(
        type, title, "CHORE_DUE_SOON".equals(type) ? now.plusHours(3) : now, now.plusHours(1));
  }

  private UUID reminder(String type, String title, OffsetDateTime dueAt, OffsetDateTime expires) {
    UUID chore = UUID.randomUUID();
    UUID turn = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO chores (id, household_id, title, created_by_user_id, reminder_mode)
            VALUES (?, ?, ?, ?, 'OFF')
            """,
        chore,
        home,
        title,
        ana);
    // In the order they were made: the earliest first.
    OffsetDateTime at = dueAt.plusNanos(1000L * count());
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for, due_at,
                 status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 'NORMAL', 1)
            """,
        turn,
        home,
        chore,
        ana,
        at.toLocalDate(),
        at.toLocalDate(),
        at,
        title);
    UUID notification = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO notifications
                (id, recipient_user_id, type, category, title, message, status, reference_type,
                 reference_id, scheduled_at, expires_at, deduplication_key)
            VALUES (?, ?, ?, 'CHORE_REMINDER', 'Single', ?, 'PENDING', 'CHORE_ASSIGNMENT', ?,
                    NOW() - INTERVAL '1 minute', ?, ?)
            """,
        notification,
        ana,
        type,
        title + " text",
        turn,
        expires,
        "grouped-" + notification);
    jdbc.update(
        """
            INSERT INTO notification_deliveries (notification_id, channel, status)
            VALUES (?, 'IN_APP', 'PENDING')
            """,
        notification);
    return turn;
  }

  private int count() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM chore_assignments WHERE household_id=?", Integer.class, home);
  }

  private void makeRetriesDue() {
    jdbc.update(
        """
            UPDATE notification_deliveries SET next_attempt_at=NOW() - INTERVAL '1 second'
            WHERE channel='WEB_PUSH' AND status IN ('PENDING', 'FAILED') AND notification_id IN
              (SELECT id FROM notifications WHERE recipient_user_id=?)
            """,
        ana);
    jdbc.update(
        """
            UPDATE notification_push_delivery_targets SET next_attempt_at=NOW() - INTERVAL '1 second'
            WHERE status IN ('PENDING', 'FAILED') AND notification_id IN
              (SELECT id FROM notifications WHERE recipient_user_id=?)
            """,
        ana);
  }

  private int sentInApp() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM notifications WHERE recipient_user_id=? AND status='SENT'",
        Integer.class,
        ana);
  }

  private int unsentPushes() {
    return jdbc.queryForObject(
        """
            SELECT COUNT(*) FROM notification_deliveries d JOIN notifications n ON n.id=d.notification_id
            WHERE n.recipient_user_id=? AND d.channel='WEB_PUSH' AND d.status<>'SENT'
            """,
        Integer.class,
        ana);
  }

  private List<String> bodies() {
    return pushes().stream().map(push -> push.get("body").asText()).toList();
  }

  private List<JsonNode> pushes() {
    return pushes(null);
  }

  private List<String> bodies(String endpoint) {
    return pushes(endpoint).stream().map(push -> push.get("body").asText()).toList();
  }

  private List<JsonNode> pushes(String endpoint) {
    List<JsonNode> sent = new ArrayList<>();
    mockingDetails(client).getInvocations().stream()
        .filter(call -> call.getMethod().getName().startsWith("send"))
        .forEach(
            call -> {
              Object[] args = call.getArguments();
              if (endpoint == null || endpoint.equals(args[args.length - 4])) {
                try {
                  sent.add(
                      json.readTree(
                          new String((byte[]) args[args.length - 1], StandardCharsets.UTF_8)));
                } catch (java.io.IOException exception) {
                  throw new java.io.UncheckedIOException(exception);
                }
              }
            });
    return sent;
  }
}
