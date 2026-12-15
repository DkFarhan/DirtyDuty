package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.progress.ProgressMomentsResponse;
import com.dirtyduty.app.dto.progress.ThanksRequest;
import com.dirtyduty.app.dto.progress.ThanksSummary;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.ProgressMomentsService;
import com.dirtyduty.app.progress.ThanksService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Phase 7: the send rules, removal with the source, summaries on the job card, the grouped daily
 * push, and the Thanks medals. The clock is pinned to the moment the class loads (the notification
 * engine compares schedules with the database's own clock, so it can't be far off).
 */
@SpringBootTest(
    properties = {
      // The test runs the scheduler itself; the background one stays out of the way.
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000"
    })
class ThanksIntegrationTest {
  private static final String PASSWORD = "thanks-test-pw-1";
  private static final Instant NOW = Instant.now().truncatedTo(ChronoUnit.SECONDS);

  @TestConfiguration
  static class FixedClock {
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ThanksService thanksService;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private ProgressMomentsService momentsService;
  @Autowired private NotificationScheduler scheduler;
  @Autowired private PasswordEncoder passwordEncoder;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID ana;
  private UUID ben;
  private UUID cal;
  private UUID outsider;

  @BeforeEach
  void setUp() {
    ana = createUser("Ana");
    ben = createUser("Ben");
    cal = createUser("Cal");
    outsider = createUser("Out");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled) "
            + "VALUES (?, 'Thanks home', 'UTC', ?, TRUE)",
        householdId,
        ana);
    addMember(ana, "OWNER");
    addMember(ben, "MEMBER");
    addMember(cal, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    jdbc.update(
        "DELETE FROM notifications WHERE recipient_user_id = ANY(CAST(? AS uuid[]))",
        "{" + String.join(",", userIds.stream().map(UUID::toString).toList()) + "}");
    jdbc.update("DELETE FROM notification_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM board_posts WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID userId : userIds) {
      jdbc.update("DELETE FROM users WHERE id=?", userId);
    }
    userIds.clear();
  }

  /**
   * The window runs to the end of the day after the completion in the household's time zone (UTC+14
   * here, so a UTC day would give a different answer): yesterday's first second is in, the second
   * before it is out, for canThank and the send alike.
   */
  @Test
  void windowEndsAtTheEndOfTheDayAfterInHouseholdTime() {
    ZoneId zone = ZoneId.of("Pacific/Kiritimati");
    jdbc.update("UPDATE households SET timezone=? WHERE id=?", zone.getId(), householdId);
    Instant yesterdayStarts =
        LocalDate.ofInstant(NOW, zone).minusDays(1).atStartOfDay(zone).toInstant();
    UUID inside = completion("Clean the bathroom", ben, yesterdayStarts);
    UUID outside = completion("Clean the bathroom", ben, yesterdayStarts.minusSeconds(1));

    Map<UUID, ThanksSummary> summaries =
        thanksService.forCompletions(householdId, ana, List.of(inside, outside));
    assertThat(summaries.get(inside).canThank()).isTrue();
    assertThat(summaries.get(outside).canThank()).isFalse();

    assertThatThrownBy(() -> send(ana, "COMPLETION", outside, "sparkling"))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage("Thanks can be sent until the end of the day after it's done.");
    assertThat(send(ana, "COMPLETION", inside, "sparkling").viewerThanked()).isTrue();
  }

  @Test
  void sendRulesSelfDuplicateWindowStickerSetAndMembership() {
    UUID washroom = completion("Clean the bathroom", ben, NOW.minus(Duration.ofHours(2)));
    UUID old = completion("Clean the bathroom", ben, NOW.minus(Duration.ofDays(8)));

    ThanksSummary sent = send(ana, "COMPLETION", washroom, "sparkling");
    assertThat(sent.count()).isEqualTo(1);
    assertThat(sent.viewerThanked()).isTrue();
    assertThat(sent.viewerSticker()).isEqualTo("sparkling");
    assertThat(sent.canThank()).isFalse();
    assertThat(sent.set()).isEqualTo("bathroom");
    assertThat(sent.topSticker().key()).isEqualTo("sparkling");

    assertThatThrownBy(() -> send(ana, "COMPLETION", washroom, "lifesaver"))
        .isInstanceOf(DuplicateResourceException.class);
    assertThatThrownBy(() -> send(ben, "COMPLETION", washroom, "sparkling"))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessageContaining("yourself");
    assertThatThrownBy(() -> send(cal, "COMPLETION", old, "sparkling"))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessageContaining("end of the day after");
    // Chef's kiss is a kitchen sticker, not a bathroom one.
    assertThatThrownBy(() -> send(cal, "COMPLETION", washroom, "chefs_kiss"))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessageContaining("set");
    assertThatThrownBy(() -> send(outsider, "COMPLETION", washroom, "sparkling"))
        .isInstanceOf(HouseholdAccessDeniedException.class);

    // A recipient who has left can't be thanked.
    jdbc.update(
        "UPDATE household_memberships SET status='LEFT', left_at=NOW() "
            + "WHERE household_id=? AND user_id=?",
        householdId,
        ben);
    assertThatThrownBy(() -> send(cal, "COMPLETION", washroom, "sparkling"))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessageContaining("no longer");
  }

  @Test
  void aFixedBoardProblemUsesTheHouseSet() {
    UUID post = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO board_posts (id, household_id, author_user_id, type, title, fixed_at,
                                     fixed_by_user_id)
            VALUES (?, ?, ?, 'PROBLEM', 'Leaky tap', ?, ?)
            """,
        post,
        householdId,
        ana,
        NOW.minus(Duration.ofHours(1)).atOffset(ZoneOffset.UTC),
        ben);

    assertThatThrownBy(() -> send(ana, "BOARD_FIX", post, "squeaky_clean"))
        .isInstanceOf(InvalidHouseholdException.class);
    ThanksSummary summary = send(ana, "BOARD_FIX", post, "strong_work");
    assertThat(summary.set()).isEqualTo("house");
    assertThat(summary.recipient().userId()).isEqualTo(ben);

    // Deleting the post takes its thanks with it.
    jdbc.update("DELETE FROM board_posts WHERE id=?", post);
    assertThat(thanksCount()).isZero();
  }

  @Test
  void undoingACompletionRemovesItsThanksAndTheJobCardCarriesTheSummary() {
    UUID completion = completion("Wash dishes", ben, NOW.minus(Duration.ofHours(1)));
    UUID occurrence =
        jdbc.queryForObject(
            "SELECT assignment_id FROM chore_completions WHERE id=?", UUID.class, completion);
    send(ana, "COMPLETION", completion, "chefs_kiss");
    send(cal, "COMPLETION", completion, "chefs_kiss");

    ThanksSummary forBen =
        occurrenceService.occurrence(householdId, occurrence, auth(ben)).thanks();
    assertThat(forBen.count()).isEqualTo(2);
    assertThat(forBen.canThank()).isFalse(); // your own completion
    assertThat(forBen.topSticker().count()).isEqualTo(2);
    assertThat(forBen.senders())
        .extracting(ThanksSummary.Person::userId)
        .containsExactlyInAnyOrder(ana, cal); // same instant: clock is fixed
    assertThat(forBen.set()).isEqualTo("kitchen");

    jdbc.update("UPDATE chore_assignments SET status='PENDING' WHERE id=?", occurrence);
    assertThat(thanksCount()).isZero();
    assertThat(occurrenceService.occurrence(householdId, occurrence, auth(ben)).thanks()).isNull();
  }

  @Test
  void onePushPerRecipientPerDayCountingDistinctSendersWhenItFires() {
    UUID first = completion("Clean the bathroom", ben, NOW.minus(Duration.ofHours(1)));
    UUID second = completion("Vacuum", ben, NOW.minus(Duration.ofHours(1)));
    send(ana, "COMPLETION", first, "sparkling");
    send(ana, "COMPLETION", second, "lifesaver");
    send(cal, "COMPLETION", first, "sparkling"); // sparkling ×2: the most sent

    List<Map<String, Object>> pushes = thanksPushes(ben);
    assertThat(pushes).hasSize(1);
    assertThat(pushes.getFirst().get("status")).isEqualTo("PENDING");
    assertThat(((java.sql.Timestamp) pushes.getFirst().get("scheduled_at")).toInstant())
        .isEqualTo(NOW.plus(Duration.ofMinutes(60)));

    fireThanksPushes();

    Map<String, Object> push = thanksPushes(ben).getFirst();
    assertThat(push.get("status")).isEqualTo("SENT");
    assertThat(push.get("title")).isEqualTo("2 people thanked you today");

    var today = thanksService.today(householdId, auth(ben));
    assertThat(today.count()).isEqualTo(2);
    assertThat(today.sources()).hasSize(2);
    assertThat(today.stickers()).first().isEqualTo("sparkling");
  }

  @Test
  void oneSenderIsNamedAndNothingGoesWhenSwitchedOffOrProgressIsOff() {
    UUID washroom = completion("Washroom", ben, NOW.minus(Duration.ofHours(1)));
    UUID kitchen = completion("Kitchen", cal, NOW.minus(Duration.ofHours(1)));
    send(ana, "COMPLETION", washroom, "sparkling");
    send(ana, "COMPLETION", kitchen, "sparkling");
    jdbc.update(
        "INSERT INTO notification_preferences (user_id, thanks_enabled) VALUES (?, FALSE)", cal);

    fireThanksPushes();
    assertThat(thanksPushes(ben).getFirst().get("title")).isEqualTo("Ana thanked you for Washroom");
    assertThat(thanksPushes(cal)).allSatisfy(n -> assertThat(n.get("status")).isNotEqualTo("SENT"));

    // Progress off: no push is planned at all, and the API is 404.
    UUID laundry = completion("Laundry", ana, NOW.minus(Duration.ofHours(1)));
    jdbc.update("UPDATE households SET progress_enabled=FALSE WHERE id=?", householdId);
    assertThatThrownBy(() -> send(cal, "COMPLETION", laundry, "fresh"))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> thanksService.today(householdId, auth(ben)))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThat(thanksService.forOccurrences(householdId, ben, List.of(UUID.randomUUID())))
        .isEmpty();
    assertThat(thanksPushes(ana)).isEmpty();
  }

  @Test
  void aRetriedPushIsCountedAgainAndGatedByProgress() {
    UUID washroom = completion("Washroom", ben, NOW.minus(Duration.ofHours(1)));
    send(ana, "COMPLETION", washroom, "sparkling");
    fireThanksPushes();
    assertThat(thanksPushes(ben).getFirst().get("title")).isEqualTo("Ana thanked you for Washroom");

    // A later sender is counted when the push is retried.
    send(cal, "COMPLETION", washroom, "lifesaver");
    failThanksPush(ben);
    scheduler.run();
    assertThat(thanksPushes(ben).getFirst().get("title")).isEqualTo("2 people thanked you today");

    // With Progress off, the retry is cancelled before any provider sees it.
    failThanksPush(ben);
    jdbc.update("UPDATE households SET progress_enabled=FALSE WHERE id=?", householdId);
    scheduler.run();
    Map<String, Object> push =
        jdbc.queryForMap(
            """
                SELECT d.status, d.last_error FROM notification_deliveries d
                JOIN notifications n ON n.id=d.notification_id
                WHERE n.recipient_user_id=? AND n.type='THANKS_RECEIVED' AND d.channel='WEB_PUSH'
                """,
            ben);
    assertThat(push).containsEntry("status", "CANCELLED").containsEntry("last_error", "retry");
  }

  @Test
  void fiveThanksReceivedUnlockAppreciatedAsAMedalMoment() {
    momentsService.moments(householdId, auth(ben)); // baseline
    for (int i = 0; i < 5; i++) {
      send(
          ana, "COMPLETION", completion("Chore " + i, ben, NOW.minusSeconds(60L * i)), "lifesaver");
    }

    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM badge_awards WHERE user_id=? AND badge_key='thanks_received'",
                Integer.class,
                ben))
        .isEqualTo(1);
    List<ProgressMomentsResponse.ProgressMoment> moments =
        momentsService.moments(householdId, auth(ben)).moments();
    assertThat(
            moments.stream()
                .filter(
                    m ->
                        m instanceof ProgressMomentsResponse.MedalUnlocked medal
                            && medal.medal().equals("thanks_received")))
        .hasSize(1);
  }

  // ---- helpers ------------------------------------------------------------------------------

  private ThanksSummary send(UUID sender, String type, UUID sourceId, String sticker) {
    return thanksService.send(
        householdId, auth(sender), new ThanksRequest(type, sourceId, sticker));
  }

  private int thanksCount() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM thanks WHERE household_id=?", Integer.class, householdId);
  }

  private List<Map<String, Object>> thanksPushes(UUID recipient) {
    return jdbc.queryForList(
        "SELECT status, title, scheduled_at FROM notifications "
            + "WHERE recipient_user_id=? AND type='THANKS_RECEIVED'",
        recipient);
  }

  /** Puts the recipient's Thanks push back up for a Web Push retry. */
  private void failThanksPush(UUID recipient) {
    jdbc.update(
        """
            UPDATE notification_deliveries d
            SET status='FAILED', next_attempt_at=NULL, quiet_held_until=NULL,
                push_targets_snapshotted_at=NULL, last_error='retry'
            FROM notifications n
            WHERE n.id=d.notification_id AND d.channel='WEB_PUSH'
              AND n.recipient_user_id=? AND n.type='THANKS_RECEIVED'
            """,
        recipient);
  }

  /** Brings this household's Thanks pushes due, then runs the scheduler as it runs every minute. */
  private void fireThanksPushes() {
    jdbc.update(
        """
            UPDATE notifications n SET scheduled_at=NOW() - INTERVAL '1 minute'
            FROM notification_events e
            WHERE e.id=n.event_id AND e.household_id=? AND n.type='THANKS_RECEIVED'
            """,
        householdId);
    scheduler.run();
  }

  /** A completed one-off chore done by {@code by} at {@code at}; returns the completion id. */
  private UUID completion(String title, UUID by, Instant at) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id) "
            + "VALUES (?, ?, ?, 2, ?)",
        chore,
        householdId,
        title,
        ana);
    UUID occurrence = UUID.randomUUID();
    OffsetDateTime when = at.atOffset(ZoneOffset.UTC);
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
                 due_at, status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'COMPLETED', ?, 'NORMAL', 2)
            """,
        occurrence,
        householdId,
        chore,
        by,
        when.toLocalDate(),
        when.toLocalDate(),
        when.plusHours(1),
        title);
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id) "
            + "VALUES (?, ?, ?)",
        householdId,
        occurrence,
        by);
    UUID completion = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO chore_completions
                (id, household_id, assignment_id, completed_by_user_id, completed_at, effort_points)
            VALUES (?, ?, ?, ?, ?, 2)
            """,
        completion,
        householdId,
        occurrence,
        by,
        when);
    TestCompletionCredits.creditCompleters(jdbc, householdId);
    return completion;
  }

  private UUID createUser(String name) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "thanks-" + name.toLowerCase() + "-" + id + "@example.test",
        passwordEncoder.encode(PASSWORD),
        name);
    return id;
  }

  private void addMember(UUID userId, String role) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, ?, 'ACTIVE', ?)
            """,
        householdId,
        userId,
        role,
        NOW.minus(Duration.ofDays(200)).atOffset(ZoneOffset.UTC));
  }

  private UsernamePasswordAuthenticationToken auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
