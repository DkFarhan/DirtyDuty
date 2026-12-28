package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.dto.household.DeleteHouseholdRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.ProgressReconciler;
import com.dirtyduty.app.progress.ProgressScoringService;
import com.dirtyduty.app.progress.ProgressWeeks;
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
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Completion → ledger, end to end: the after-commit listener, idempotency and the catch-up job. */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class ProgressScoringIntegrationTest {
  private static final String PASSWORD = "progress-test-pw-1";

  @Autowired private JdbcTemplate jdbc;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private ProgressScoringService scoringService;
  @Autowired private ProgressReconciler reconciler;
  @Autowired private HouseholdService householdService;
  @Autowired private PasswordEncoder passwordEncoder;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID owner;
  private UUID ana;
  private OffsetDateTime now;

  @BeforeEach
  void setUp() {
    now = OffsetDateTime.ofInstant(Instant.now().truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC);
    occurrenceService.useClock(Clock.fixed(now.toInstant(), ZoneOffset.UTC));
    owner = createUser("owner");
    ana = createUser("ana");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) "
            + "VALUES (?, 'Progress home', 'UTC', ?)",
        householdId,
        owner);
    addMember(owner, "OWNER");
    addMember(ana, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    occurrenceService.useClock(null);
    // Memberships cascade to progress_events; a deleted household leaves nothing behind.
    jdbc.update(
        "DELETE FROM notifications WHERE event_id IN "
            + "(SELECT id FROM notification_events WHERE household_id=?)",
        householdId);
    jdbc.update(
        "DELETE FROM notifications WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id IN "
            + "(SELECT id FROM chore_assignments WHERE household_id=?)",
        householdId);
    jdbc.update("DELETE FROM notification_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM activity_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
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
  void completingScoresOnTimeAndLateAndScoringTwiceInsertsOnce() {
    pinMidWeek();
    UUID onTime = occurrence("Dishes", 3, now.plusHours(2), ana);
    UUID late = occurrence("Bins", 4, now.minusHours(1), ana);

    occurrenceService.complete(householdId, onTime, auth(ana));
    occurrenceService.complete(householdId, late, auth(ana));

    Map<String, Object> onTimeRow = eventFor(onTime);
    assertThat(onTimeRow.get("points")).isEqualTo(30);
    assertThat(onTimeRow.get("user_id")).isEqualTo(ana);
    assertThat(onTimeRow.get("week_start"))
        .isEqualTo(java.sql.Date.valueOf(expectedWeek(now.toLocalDate())));
    assertThat((String) onTimeRow.get("details"))
        .contains("\"onTime\": true", "\"effort\": 3", "\"wasAssigned\": true", ana.toString());
    Map<String, Object> lateRow = eventFor(late);
    assertThat(lateRow.get("points")).isEqualTo(20);
    assertThat((String) lateRow.get("details")).contains("\"onTime\": false");

    UUID completionId = completionOf(onTime);
    assertThat(scoringService.scoreCompletion(completionId)).isFalse();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM progress_events WHERE source_id=?",
                Integer.class,
                completionId))
        .isEqualTo(1);
  }

  @Test
  void reconcilerScoresACompletionThatHasNoRowAndHouseholdDeletionStillWorks() {
    UUID occurrence = occurrence("Hoover", 2, now.plusDays(1), owner);
    // A completion the listener never saw (older data, or a failed scoring call).
    UUID completionId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chore_completions (id, household_id, assignment_id, completed_by_user_id, "
            + "completed_at, effort_points) VALUES (?, ?, ?, ?, ?, 2)",
        completionId,
        householdId,
        occurrence,
        owner,
        now);
    TestCompletionCredits.creditCompleters(jdbc, householdId);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", occurrence);
    assertThat(eventsFor(completionId)).isZero();

    ProgressReconciler.Result result = reconciler.run();

    assertThat(result).isNotNull();
    assertThat(result.scored()).isGreaterThanOrEqualTo(1);
    assertThat(eventsFor(completionId)).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT points FROM progress_events WHERE source_id=?",
                Integer.class,
                completionId))
        .isEqualTo(20);

    householdService.deleteHousehold(
        householdId, new DeleteHouseholdRequest("Progress home", PASSWORD), auth(owner));

    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM households WHERE id=?", Integer.class, householdId))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM progress_events WHERE household_id=?",
                Integer.class,
                householdId))
        .isZero();
  }

  /**
   * Wednesday noon of this week. A week closes on Monday at noon, so until then the open week is
   * still last week's, whatever day the calendar shows.
   */
  private void pinMidWeek() {
    LocalDate wednesday = ProgressWeeks.mondayOf(now.toLocalDate()).plusDays(2);
    now = wednesday.atTime(LocalTime.NOON).atOffset(ZoneOffset.UTC);
    occurrenceService.useClock(Clock.fixed(now.toInstant(), ZoneOffset.UTC));
  }

  /** The completion counts for the week of its scheduled day (completed the same day). */
  private static LocalDate expectedWeek(LocalDate day) {
    return day.with(
        java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY));
  }

  private UUID occurrence(String title, int effort, OffsetDateTime dueAt, UUID assignee) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id) "
            + "VALUES (?, ?, ?, ?, ?)",
        chore,
        householdId,
        title,
        effort,
        owner);
    UUID occurrence = UUID.randomUUID();
    LocalDate day = now.toLocalDate();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
                 due_at, status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 'NORMAL', ?)
            """,
        occurrence,
        householdId,
        chore,
        assignee,
        day,
        day,
        dueAt,
        title,
        effort);
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id) "
            + "VALUES (?, ?, ?)",
        householdId,
        occurrence,
        assignee);
    return occurrence;
  }

  private UUID completionOf(UUID occurrence) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_completions WHERE assignment_id=?", UUID.class, occurrence);
  }

  private Map<String, Object> eventFor(UUID occurrence) {
    return jdbc.queryForMap(
        "SELECT user_id, points, week_start, details::text AS details FROM progress_events "
            + "WHERE source_type='CHORE_COMPLETION' AND source_id=?",
        completionOf(occurrence));
  }

  private int eventsFor(UUID completionId) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM progress_events WHERE source_id=?", Integer.class, completionId);
  }

  private UUID createUser(String label) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "progress-" + label + "-" + id + "@example.test",
        passwordEncoder.encode(PASSWORD),
        "Progress " + label);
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
