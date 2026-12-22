package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import com.dirtyduty.app.dto.chore.AssignmentResponse;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.notification.QuietHoursRelease;
import com.dirtyduty.app.notification.QuietHoursService;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.WeekSnapshotReader;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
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
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * "Who did it?" (C-b): an assignee of a shared turn credits the others who did it with them. Each
 * person credited is done with full points and told once; without a list only the tapper is
 * credited; a list that breaks the rules writes nothing; Undo takes everyone's credit and the
 * notice back. The notice is held in quiet hours like other chore pushes. Every instant is pinned
 * (a UTC household, the week of Monday 8 March 2027).
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false",
      "app.progress.reconcile.enabled=false"
    })
class SharedCreditIntegrationTest {
  private static final ZoneId UTC = ZoneOffset.UTC;
  private static final LocalDate MON = LocalDate.of(2027, 3, 8);
  private static final AtomicReference<Instant> NOW = new AtomicReference<>(Instant.EPOCH);

  @TestConfiguration
  static class SettableClock {
    @Bean
    @Primary
    Clock settableClock() {
      return new Clock() {
        @Override
        public ZoneId getZone() {
          return UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return Clock.fixed(NOW.get(), zone);
        }

        @Override
        public Instant instant() {
          return NOW.get();
        }
      };
    }
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private WeekSnapshotReader weekSnapshots;
  @Autowired private QuietHoursService quietHours;
  @Autowired private QuietHoursRelease quietRelease;
  @Autowired private NotificationScheduler scheduler;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID farhan;
  private UUID ben;
  private UUID sam;
  private UUID kazi;

  @BeforeEach
  void setUp() throws Exception {
    when(webPushClient.send(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
        .thenReturn(201);
    farhan = createUser("Farhan");
    ben = createUser("Ben");
    sam = createUser("Sam");
    kazi = createUser("Kazi");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled)"
            + " VALUES (?, 'Shared', 'UTC', ?, TRUE)",
        householdId,
        farhan);
    addMember(farhan, "OWNER");
    addMember(ben, "MEMBER");
    addMember(sam, "MEMBER");
    addMember(kazi, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    occurrenceService.useClock(null);
    quietHours.useClock(null);
    NOW.set(Instant.EPOCH);
    jdbc.update(
        "DELETE FROM notifications WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id IN"
            + " (SELECT id FROM chore_assignments WHERE household_id=?)",
        householdId);
    jdbc.update("DELETE FROM notification_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM activity_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM member_away_periods WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID userId : userIds) {
      jdbc.update("DELETE FROM notification_push_digests WHERE recipient_user_id=?", userId);
      jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", userId);
      jdbc.update("DELETE FROM badge_awards WHERE user_id=?", userId);
      jdbc.update("DELETE FROM users WHERE id=?", userId);
    }
    userIds.clear();
  }

  @Test
  void twoPeopleCreditedAreBothDoneWithFullPointsAndBenIsToldOnce() {
    at(MON.atTime(12, 0));
    UUID turn = occurrence(MON.atTime(18, 0), 2, farhan, ben);

    AssignmentResponse done =
        occurrenceService.complete(householdId, turn, List.of(ben, farhan, ben), auth(farhan));

    UUID completion = completionOf(turn);
    assertThat(credited(completion)).containsExactlyInAnyOrder(farhan, ben);
    // Both on time with the full award (effort × 10), as if each had done it alone.
    assertThat(points(completion, farhan)).isEqualTo(20);
    assertThat(points(completion, ben)).isEqualTo(20);
    WeekSnapshotReader.Snapshot week = liveWeek();
    assertMember(week, farhan, 1, 1, 1);
    assertMember(week, ben, 1, 1, 1);
    // The tapper first; the response says who did it.
    assertThat(done.credited())
        .extracting(AssignmentResponse.Person::userId)
        .containsExactly(farhan, ben);

    assertThat(notices(turn, ben)).containsExactly("CHORE_DONE_WITH_YOU");
    Map<String, Object> notice = notice(turn, ben);
    assertThat(notice)
        .containsEntry("title", "Farhan marked Bins done with you")
        .containsEntry("message", "You both got the points");
    assertThat(notices(turn, farhan)).isEmpty();
    // Everyone else hears it was done, as before.
    assertThat(notices(turn, sam)).containsExactly("CHORE_COMPLETED");
  }

  @Test
  void threeOrMoreAreToldTheyAllGotThePoints() {
    at(MON.atTime(12, 0));
    UUID turn = occurrence(MON.atTime(18, 0), 1, farhan, ben, sam);

    occurrenceService.complete(householdId, turn, List.of(farhan, ben, sam), auth(farhan));

    assertThat(notice(turn, sam)).containsEntry("message", "You all got the points");
    assertThat(notices(turn, ben)).containsExactly("CHORE_DONE_WITH_YOU");
  }

  @Test
  void withProgressOffTheNoticeDoesNotMentionPoints() {
    jdbc.update("UPDATE households SET progress_enabled=FALSE WHERE id=?", householdId);
    at(MON.atTime(12, 0));
    UUID turn = occurrence(MON.atTime(18, 0), 2, farhan, ben);

    occurrenceService.complete(householdId, turn, List.of(farhan, ben), auth(farhan));

    assertThat(notice(turn, ben))
        .containsEntry("title", "Farhan marked Bins done with you")
        .containsEntry("message", "Done together. Thanks for pitching in");
  }

  @Test
  void withoutABodyOnlyTheTapperIsCredited() {
    at(MON.atTime(12, 0));
    UUID turn = occurrence(MON.atTime(18, 0), 2, farhan, ben);

    occurrenceService.complete(householdId, turn, auth(farhan));

    UUID completion = completionOf(turn);
    assertThat(credited(completion)).containsExactly(farhan);
    assertThat(points(completion, ben)).isNull();
    assertThat(notices(turn, ben)).containsExactly("CHORE_COMPLETED");
  }

  @Test
  void justMeOnAnOverdueTurnLeavesTheOtherAssigneeMissed() {
    at(MON.plusDays(1).atTime(12, 0));
    UUID turn = occurrence(MON.atTime(18, 0), 2, farhan, kazi);

    occurrenceService.complete(householdId, turn, List.of(farhan), auth(farhan));

    assertThat(credited(completionOf(turn))).containsExactly(farhan);
    WeekSnapshotReader.Snapshot week = liveWeek();
    // Farhan did it, late (an assignee after the deadline); Kazi missed it (#110's rule).
    assertMember(week, farhan, 1, 1, 0);
    assertMember(week, kazi, 1, 0, 0);
  }

  @Test
  void aListThatBreaksTheRulesIsRefusedAndWritesNothing() {
    at(MON.atTime(12, 0));
    UUID shared = occurrence(MON.atTime(18, 0), 2, farhan, ben, kazi);
    UUID alone = occurrence(MON.atTime(18, 0), 2, farhan);
    away(kazi, MON, MON.plusDays(2));

    // Someone not on the turn.
    assertRefused(shared, farhan, List.of(farhan, sam), OccurrenceService.CREDIT_NOT_ASSIGNEE);
    // Someone away on its due date.
    assertRefused(shared, farhan, List.of(farhan, kazi), OccurrenceService.CREDIT_AWAY);
    // The tapper left out.
    assertRefused(shared, farhan, List.of(ben), OccurrenceService.CREDIT_WITHOUT_YOU);
    assertRefused(shared, farhan, List.of(), OccurrenceService.CREDIT_WITHOUT_YOU);
    // A turn only the tapper is on.
    assertRefused(alone, farhan, List.of(farhan), OccurrenceService.CREDIT_NOT_SHARED);
    // A tapper who isn't on the turn.
    assertRefused(shared, sam, List.of(sam, farhan), OccurrenceService.CREDIT_NOT_ON_TURN);
  }

  @Test
  void someoneAwayOnTheDayItIsDoneIsNotOfferedOrAccepted() {
    // Due Monday, done Wednesday while Ben is away: he'd be credited but never told.
    at(MON.plusDays(2).atTime(12, 0));
    UUID turn = occurrence(MON.atTime(18, 0), 2, farhan, ben);
    away(ben, MON.plusDays(2), MON.plusDays(3));

    assertThat(occurrenceService.occurrence(householdId, turn, auth(farhan)).awayAssigneeIds())
        .containsExactly(ben);
    assertRefused(turn, farhan, List.of(farhan, ben), OccurrenceService.CREDIT_AWAY);
  }

  @Test
  void justBeforeHouseholdMidnightTheAwayCheckAndCompletedAtAreTheSameInstant() {
    // A Toronto household (UTC-5 that week), so the day is the household's, not UTC's: Monday
    // 23:59:59.999 there on the clock's first read (Tuesday 04:59 UTC), Tuesday 00:00:01 there on
    // every later one. Ben is away from Tuesday, so a second read, or the day taken in UTC, would
    // refuse him or store a Tuesday completion the check never saw.
    ZoneId toronto = ZoneId.of("America/Toronto");
    jdbc.update("UPDATE households SET timezone=? WHERE id=?", toronto.getId(), householdId);
    Instant beforeMidnight = MON.atTime(23, 59, 59, 999_000_000).atZone(toronto).toInstant();
    Instant afterMidnight = MON.plusDays(1).atTime(0, 0, 1).atZone(toronto).toInstant();
    NOW.set(beforeMidnight);
    UUID turn = occurrence(MON.atTime(18, 0), 2, farhan, ben);
    away(ben, MON.plusDays(1), MON.plusDays(3));
    java.util.concurrent.atomic.AtomicInteger reads =
        new java.util.concurrent.atomic.AtomicInteger();
    occurrenceService.useClock(
        new Clock() {
          @Override
          public ZoneId getZone() {
            return UTC;
          }

          @Override
          public Clock withZone(ZoneId zone) {
            return Clock.fixed(afterMidnight, zone);
          }

          @Override
          public Instant instant() {
            return reads.getAndIncrement() == 0 ? beforeMidnight : afterMidnight;
          }
        });

    occurrenceService.complete(householdId, turn, List.of(farhan, ben), auth(farhan));

    // Checked on Monday (Ben wasn't away), stored on Monday: the one instant read first.
    assertThat(credited(completionOf(turn))).containsExactlyInAnyOrder(farhan, ben);
    assertThat(
            jdbc.queryForObject(
                "SELECT completed_at FROM chore_completions WHERE assignment_id=?",
                OffsetDateTime.class,
                turn))
        .isEqualTo(beforeMidnight.atOffset(ZoneOffset.UTC));
  }

  @Test
  void undoTakesBackEveryonesCreditPointsAndTheNoticeNotYetSent() {
    at(MON.atTime(12, 0));
    UUID turn = occurrence(MON.atTime(18, 0), 2, farhan, ben);
    occurrenceService.complete(householdId, turn, List.of(farhan, ben), auth(farhan));
    UUID completion = completionOf(turn);
    assertThat(points(completion, ben)).isEqualTo(20);
    assertThat(notices(turn, ben)).containsExactly("CHORE_DONE_WITH_YOU");

    // Only the tapper may undo it.
    assertThatThrownBy(() -> occurrenceService.uncomplete(householdId, turn, auth(ben)))
        .hasMessage(OccurrenceService.UNDO_NOT_YOURS);
    occurrenceService.uncomplete(householdId, turn, auth(farhan));

    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM completion_credits WHERE completion_id=?",
                Integer.class,
                completion))
        .isZero();
    assertThat(points(completion, farhan)).isNull();
    assertThat(points(completion, ben)).isNull();
    assertThat(notices(turn, ben)).doesNotContain("CHORE_DONE_WITH_YOU");
  }

  // ---- Quiet hours ------------------------------------------------------------------------------

  @Test
  void quietHoursHoldTheNoticeLikeOtherChorePushesAndItGoesInTheMorning() {
    quiet(ben);
    at(MON.atTime(23, 0));
    UUID turn = occurrence(MON.plusDays(1).atTime(18, 0), 2, farhan, ben);

    occurrenceService.complete(householdId, turn, List.of(farhan, ben), auth(farhan));

    // In the app at once; the push waits for the end of Ben's window (08:00).
    assertThat(notice(turn, ben)).containsEntry("status", "SENT");
    assertThat(push(turn, ben)).containsEntry("status", "PENDING");
    assertThat(pushesSent()).isZero();
    // The scheduler's pass overnight keeps it: the chore being done doesn't make it stale.
    scheduler.run();
    assertThat(push(turn, ben)).containsEntry("status", "PENDING");
    assertThat(pushesSent()).isZero();

    // It still applies once the chore is done (a reminder wouldn't): sent as itself.
    at(MON.plusDays(1).atTime(8, 0));
    quietRelease.releaseDue(List.of(ben));
    assertThat(push(turn, ben)).containsEntry("status", "SENT");
    assertThat(pushesSent()).isEqualTo(1);
  }

  @Test
  void undoRemovesAHeldNoticeSoItNeverGoes() {
    quiet(ben);
    at(MON.atTime(23, 0));
    UUID turn = occurrence(MON.plusDays(1).atTime(18, 0), 2, farhan, ben);
    occurrenceService.complete(householdId, turn, List.of(farhan, ben), auth(farhan));
    assertThat(push(turn, ben)).containsEntry("status", "PENDING");

    occurrenceService.uncomplete(householdId, turn, auth(farhan));

    assertThat(notices(turn, ben)).isEmpty();
    at(MON.plusDays(1).atTime(8, 0));
    quietRelease.releaseDue(List.of(ben));
    assertThat(pushesSent()).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM notification_push_digests WHERE recipient_user_id=?",
                Integer.class,
                ben))
        .isZero();
  }

  @Test
  void twoPeopleTappingWeDidItTogetherAtOnceEachGetAtMostOneMessage() {
    at(MON.atTime(12, 0));
    UUID turn = occurrence(MON.atTime(18, 0), 2, farhan, ben);

    // Both tap "We did it together" at nearly the same moment. The household lock serialises the
    // two requests, so they land one after the other, as here: the second finds it done.
    occurrenceService.complete(householdId, turn, List.of(farhan, ben), auth(farhan));
    occurrenceService.complete(householdId, turn, List.of(ben, farhan), auth(ben));

    assertThat(notices(turn, ben)).containsExactly("CHORE_DONE_WITH_YOU");
    assertThat(notices(turn, farhan)).isEmpty();
    assertThat(notices(turn, sam)).containsExactly("CHORE_COMPLETED");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_completions WHERE assignment_id=?",
                Integer.class,
                turn))
        .isEqualTo(1);
  }

  @Test
  void undoCancelsTheCompletionPushStillHeldOrWaitingToRetry() {
    quiet(sam);
    quiet(kazi);
    at(MON.atTime(23, 0));
    UUID turn = occurrence(MON.plusDays(1).atTime(18, 0), 2, farhan);
    occurrenceService.complete(householdId, turn, auth(farhan));
    assertThat(completionPush(turn, sam)).containsEntry("status", "PENDING");
    // Kazi's had a failed try and waits to retry.
    jdbc.update(
        """
            UPDATE notification_deliveries d SET status='FAILED' FROM notifications n
            WHERE d.notification_id=n.id AND d.channel='WEB_PUSH' AND n.reference_id=?
              AND n.recipient_user_id=? AND n.type='CHORE_COMPLETED'
            """,
        turn,
        kazi);

    occurrenceService.uncomplete(householdId, turn, auth(farhan));

    assertThat(completionPush(turn, sam)).containsEntry("status", "CANCELLED");
    assertThat(completionPush(turn, kazi)).containsEntry("status", "CANCELLED");
    at(MON.plusDays(1).atTime(8, 0));
    quietRelease.releaseDue(List.of(sam, kazi));
    scheduler.run();
    assertThat(pushesSent()).isZero();
  }

  private Map<String, Object> completionPush(UUID turn, UUID recipient) {
    return jdbc.queryForMap(
        """
            SELECT d.status FROM notification_deliveries d
            JOIN notifications n ON n.id=d.notification_id
            WHERE d.channel='WEB_PUSH' AND n.reference_id=? AND n.recipient_user_id=?
              AND n.type='CHORE_COMPLETED'
            """,
        turn,
        recipient);
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  /** Quiet hours 22:00 to 08:00 for a person with push on and one subscription. */
  private void quiet(UUID userId) {
    jdbc.update(
        """
            INSERT INTO notification_preferences
                (user_id, push_enabled, quiet_hours_enabled, quiet_hours_start, quiet_hours_end)
            VALUES (?, TRUE, TRUE, '22:00', '08:00')
            """,
        userId);
    jdbc.update(
        """
            INSERT INTO push_subscriptions (user_id, endpoint, public_key, auth_secret)
            VALUES (?, ?, ?, ?)
            """,
        userId,
        "https://push.example.test/" + userId,
        UUID.randomUUID().toString(),
        UUID.randomUUID().toString());
  }

  private Map<String, Object> push(UUID turn, UUID recipient) {
    return jdbc.queryForMap(
        """
            SELECT d.status FROM notifications n
            JOIN notification_deliveries d ON d.notification_id=n.id AND d.channel='WEB_PUSH'
            WHERE n.reference_id=? AND n.recipient_user_id=? AND n.type='CHORE_DONE_WITH_YOU'
            """,
        turn,
        recipient);
  }

  private long pushesSent() {
    return mockingDetails(webPushClient).getInvocations().stream()
        .filter(invocation -> invocation.getMethod().getName().equals("send"))
        .count();
  }

  private void assertRefused(UUID turn, UUID tapper, List<UUID> credited, String message) {
    assertThatThrownBy(() -> occurrenceService.complete(householdId, turn, credited, auth(tapper)))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage(message);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_completions WHERE assignment_id=?",
                Integer.class,
                turn))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?", String.class, turn))
        .isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE reference_id=?", Integer.class, turn))
        .isZero();
  }

  private WeekSnapshotReader.Snapshot liveWeek() {
    return weekSnapshots.readLive(householdId, UTC, MON, NOW.get());
  }

  private static void assertMember(
      WeekSnapshotReader.Snapshot week, UUID userId, int counted, int done, int onTime) {
    WeekSnapshotReader.MemberWeek member = week.member(userId);
    assertThat(List.of(member.counted(), member.done(), member.onTime()))
        .as("week for %s", member.displayName())
        .containsExactly(counted, done, onTime);
  }

  private UUID completionOf(UUID turn) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_completions WHERE assignment_id=?", UUID.class, turn);
  }

  private List<UUID> credited(UUID completion) {
    return jdbc.queryForList(
        "SELECT user_id FROM completion_credits WHERE completion_id=?", UUID.class, completion);
  }

  private Integer points(UUID completion, UUID userId) {
    List<Integer> points =
        jdbc.queryForList(
            "SELECT points FROM progress_events WHERE source_id=? AND user_id=?"
                + " AND event_type='CHORE_COMPLETED'",
            Integer.class,
            completion,
            userId);
    return points.isEmpty() ? null : points.getFirst();
  }

  private List<String> notices(UUID turn, UUID recipient) {
    return jdbc.queryForList(
        "SELECT type FROM notifications WHERE reference_id=? AND recipient_user_id=?",
        String.class,
        turn,
        recipient);
  }

  private Map<String, Object> notice(UUID turn, UUID recipient) {
    return jdbc.queryForMap(
        "SELECT title, message, status FROM notifications WHERE reference_id=? AND recipient_user_id=?"
            + " AND type='CHORE_DONE_WITH_YOU'",
        turn,
        recipient);
  }

  private void at(LocalDateTime utc) {
    Instant instant = utc.toInstant(ZoneOffset.UTC);
    NOW.set(instant);
    occurrenceService.useClock(Clock.fixed(instant, ZoneOffset.UTC));
    quietHours.useClock(Clock.fixed(instant, ZoneOffset.UTC));
  }

  /** A one-off calendar occurrence (no schedule), due at {@code due} UTC. */
  private UUID occurrence(LocalDateTime due, int effort, UUID... assignees) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id)"
            + " VALUES (?, ?, 'Bins', ?, ?)",
        chore,
        householdId,
        effort,
        farhan);
    UUID occurrence = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
                 due_at, status, kind_snapshot, title_snapshot, priority_snapshot,
                 difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', 'CALENDAR', 'Bins', 'NORMAL', ?)
            """,
        occurrence,
        householdId,
        chore,
        assignees[0],
        due.toLocalDate(),
        due.toLocalDate(),
        due.atOffset(ZoneOffset.UTC),
        effort);
    for (UUID assignee : assignees) {
      jdbc.update(
          "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)"
              + " VALUES (?, ?, ?)",
          householdId,
          occurrence,
          assignee);
    }
    return occurrence;
  }

  private void away(UUID userId, LocalDate from, LocalDate until) {
    jdbc.update(
        "INSERT INTO member_away_periods (household_id, user_id, starts_on, ends_on)"
            + " VALUES (?, ?, ?, ?)",
        householdId,
        userId,
        from,
        until);
  }

  private UUID createUser(String name) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "shared-" + name.toLowerCase() + "-" + id + "@example.test",
        UUID.randomUUID().toString(),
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
        OffsetDateTime.of(2027, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC));
  }

  private Authentication auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
