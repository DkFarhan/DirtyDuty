package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

import com.dirtyduty.app.dto.household.DeleteHouseholdRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.ops.OpsSignalReadings;
import com.dirtyduty.app.ops.OpsSignals;
import com.dirtyduty.app.progress.ProgressReconciler;
import com.dirtyduty.app.progress.ProgressScoringService;
import com.dirtyduty.app.progress.ProgressWeeks;
import com.dirtyduty.app.progress.WeekCloseService;
import com.dirtyduty.app.progress.WeekSnapshotReader;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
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
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The weekly close end to end on a UTC household, over weeks that closed in the past: member
 * outcomes and shields, the house streak, CLEAN_WEEK bonuses, idempotency; and Clutch Save.
 */
@SpringBootTest
class WeekCloseIntegrationTest {
  private static final String PASSWORD = "week-close-test-pw-1";

  /**
   * The close's clock, pinned to Wednesday 15:00 UTC of the current week so "which weeks are due"
   * can't change mid-test (a Monday-noon turnover between the close and the assertions).
   */
  private static final Instant NOW =
      ProgressWeeks.mondayOf(LocalDate.now(ZoneOffset.UTC))
          .plusDays(2)
          .atTime(15, 0)
          .toInstant(ZoneOffset.UTC);

  @TestConfiguration
  static class FixedClock {
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private WeekCloseService weekCloseService;
  @Autowired private HouseholdService householdService;
  @Autowired private PasswordEncoder passwordEncoder;
  @MockitoBean private WebPushClient webPushClient;
  @MockitoSpyBean private WeekSnapshotReader weekSnapshots;
  @MockitoSpyBean private ProgressScoringService scoringSpy;
  @Autowired private ProgressReconciler reconciler;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID ana;
  private UUID ben;
  private LocalDate thisMonday;

  @BeforeEach
  void setUp() {
    thisMonday = ProgressWeeks.mondayOf(NOW.atZone(ZoneOffset.UTC).toLocalDate());
    ana = createUser("ana");
    ben = createUser("ben");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) "
            + "VALUES (?, 'Week close home', 'UTC', ?)",
        householdId,
        ana);
    addMember(ana, "OWNER");
    addMember(ben, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM chore_requests WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM member_away_periods WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    // Memberships cascade to the ledger, weekly results and member progress; the household to
    // its weeks and house progress.
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID userId : userIds) {
      jdbc.update("DELETE FROM users WHERE id=?", userId);
    }
    userIds.clear();
  }

  @Test
  void threeWeeksCloseIntoStreaksShieldsAndTheHouseStreakOnceOnly() {
    LocalDate w1 = thisMonday.minusWeeks(5);
    LocalDate w2 = thisMonday.minusWeeks(4);
    LocalDate w3 = thisMonday.minusWeeks(3);
    // Ana starts one clean week short of her second shield.
    jdbc.update(
        "INSERT INTO member_progress (household_id, user_id, current_streak, best_streak, "
            + "shields, shield_progress) VALUES (?, ?, 5, 5, 1, 3)",
        householdId,
        ana);

    // Week 1: both done on time.
    done(chore(ana, w1.plusDays(1), 2), ana, at(w1.plusDays(1), 10));
    done(chore(ben, w1.plusDays(2), 1), ben, at(w1.plusDays(2), 10));
    // Week 2: Ana leaves one unfinished (shield), Ben leaves his (no shield).
    done(chore(ana, w2.plusDays(1), 2), ana, at(w2.plusDays(1), 10));
    chore(ana, w2.plusDays(3), 2);
    chore(ben, w2.plusDays(4), 1);
    // Week 3: Ana away all week (her chore doesn't count); Ben finishes his a day late.
    jdbc.update(
        "INSERT INTO member_away_periods (household_id, user_id, starts_on, ends_on) "
            + "VALUES (?, ?, ?, ?)",
        householdId,
        ana,
        w3,
        w3.plusDays(6));
    chore(ana, w3.plusDays(2), 3);
    done(chore(ben, w3.plusDays(2), 1), ben, at(w3.plusDays(3), 9));

    int closed = weekCloseService.closeDueWeeks(householdId, 100);

    LocalDate latest = ProgressWeeks.latestClosedWeek(NOW, ZoneOffset.UTC);
    assertThat(closed).isEqualTo((int) (latest.toEpochDay() - w1.toEpochDay()) / 7 + 1);
    assertThat(result(ana, w1))
        .containsEntry("outcome", "CLEAN")
        .containsEntry("streak_after", 6)
        .containsEntry("shields_after", 2)
        .containsEntry("rank", 1)
        .containsEntry("points", 20);
    assertThat(result(ben, w1))
        .containsEntry("outcome", "CLEAN")
        .containsEntry("streak_after", 1)
        .containsEntry("rank", 2);
    assertThat(result(ana, w2))
        .containsEntry("outcome", "SHIELD_USED")
        .containsEntry("streak_after", 6)
        .containsEntry("shields_after", 1)
        .containsEntry("unfinished", 1);
    assertThat(result(ben, w2)).containsEntry("outcome", "MISSED").containsEntry("streak_after", 0);
    assertThat(result(ana, w3))
        .containsEntry("outcome", "FROZEN")
        .containsEntry("counted", 0)
        .containsEntry("streak_after", 6);
    assertThat(result(ben, w3))
        .containsEntry("outcome", "CLEAN")
        .containsEntry("on_time", 0)
        .containsEntry("streak_after", 1);

    assertThat(memberProgress(ana))
        .containsEntry("current_streak", 6)
        .containsEntry("best_streak", 6)
        .containsEntry("shields", 1)
        .containsEntry("shield_progress", 0)
        .containsEntry("broken_week", null);
    assertThat(memberProgress(ben))
        .containsEntry("current_streak", 1)
        .containsEntry("best_streak", 1)
        .containsEntry("shield_progress", 1)
        .containsEntry("broken_week", java.sql.Date.valueOf(w2));

    assertThat(houseWeek(w1))
        .containsEntry("outcome", "MET")
        .containsEntry("perfect", true)
        .containsEntry("house_streak_after", 1)
        .containsEntry("active_members", 2);
    assertThat(houseWeek(w2))
        .containsEntry("outcome", "MISSED")
        .containsEntry("due_count", 3)
        .containsEntry("done_count", 1)
        .containsEntry("house_streak_after", 0);
    assertThat(houseWeek(w3))
        .containsEntry("outcome", "MET")
        .containsEntry("perfect", false)
        .containsEntry("due_count", 1)
        .containsEntry("house_streak_after", 1);
    assertThat(
            jdbc.queryForMap(
                "SELECT house_streak, best_house_streak, house_shields, perfect_weeks, "
                    + "last_closed_week FROM household_progress WHERE household_id=?",
                householdId))
        .containsEntry("house_streak", 1)
        .containsEntry("best_house_streak", 1)
        .containsEntry("perfect_weeks", 1)
        .containsEntry("last_closed_week", java.sql.Date.valueOf(latest));

    List<Map<String, Object>> cleanWeeks = cleanWeekEvents();
    assertThat(cleanWeeks)
        .extracting(row -> row.get("user_id") + "@" + row.get("week_start"))
        .containsExactlyInAnyOrder(ana + "@" + w1, ben + "@" + w1, ben + "@" + w3);
    assertThat(cleanWeeks).allSatisfy(row -> assertThat(row.get("points")).isEqualTo(25));

    // A second run finds nothing to close and changes nothing.
    int results = count("weekly_results");
    assertThat(weekCloseService.closeDueWeeks(householdId, 100)).isZero();
    assertThat(count("weekly_results")).isEqualTo(results);
    assertThat(cleanWeekEvents()).hasSize(3);

    householdService.deleteHousehold(
        householdId, new DeleteHouseholdRequest("Week close home", PASSWORD), auth(ana));
    assertThat(count("household_weeks")).isZero();
    assertThat(count("household_progress")).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM households WHERE id=?", Integer.class, householdId))
        .isZero();
  }

  @Test
  void aLateSundayEveningTakeoverIsAClutchSaveUnlessItWasJustHandedOver() {
    LocalDate week = thisMonday.minusWeeks(2);
    LocalDate sunday = week.plusDays(6);
    OffsetDateTime dueAt = at(sunday, 17);
    OffsetDateTime sundayEvening = at(sunday, 19);
    UUID takenOver = chore(ana, dueAt, 2);
    UUID handedOver = chore(ana, dueAt, 2);
    // Ana gave it away ten hours before (an accepted hand-off records the give-away, V52); the
    // check reads the give-away, so it holds even once the request itself is gone.
    jdbc.update(
        """
            INSERT INTO occurrence_give_aways (occurrence_id, household_id, user_id, given_at)
            VALUES (?, ?, ?, ?)
            """,
        handedOver,
        householdId,
        ana,
        sundayEvening.minusHours(10));

    // Ben (not on either chore) finishes both at 19:00 with the house at 0 of 2.
    UUID clutch = done(takenOver, ben, sundayEvening);
    UUID notClutch = done(handedOver, ben, sundayEvening);
    scoringSpy.scoreCompletion(clutch);
    scoringSpy.scoreCompletion(notClutch);

    // Helping is never late for the helper: on time, effort × 10; the Clutch Save adds effort × 10,
    // so the save is still worth effort × 20 in all.
    assertThat(points(clutch, "CHORE_COMPLETED")).isEqualTo(20);
    assertThat(points(clutch, "CLUTCH_SAVE")).isEqualTo(20);
    assertThat(points(notClutch, "CHORE_COMPLETED")).isEqualTo(20);
    assertThat(points(notClutch, "CLUTCH_SAVE")).isNull();
  }

  @Test
  void aTurnHandedOffAgainRecentlyIsNotAClutchSave() {
    LocalDate sunday = thisMonday.minusWeeks(2).plusDays(6);
    OffsetDateTime sundayEvening = at(sunday, 19);
    UUID turn = chore(ana, at(sunday, 17), 2);
    // Ana first gave it away days ago (the give-away keeps that first time), got it back, and
    // handed it off again ten hours before: only the accepted request shows the repeat.
    jdbc.update(
        """
            INSERT INTO occurrence_give_aways (occurrence_id, household_id, user_id, given_at)
            VALUES (?, ?, ?, ?)
            """,
        turn,
        householdId,
        ana,
        sundayEvening.minusDays(4));
    jdbc.update(
        """
            INSERT INTO chore_requests
                (household_id, type, status, requester_user_id, occurrence_id, occurrence_day,
                 occurrence_people, expires_at, created_at, resolved_at)
            VALUES (?, 'HANDOFF', 'ACCEPTED', ?, ?, ?, CAST(? AS uuid[]), ?, ?, ?)
            """,
        householdId,
        ana,
        turn,
        sunday,
        "{" + ana + "}",
        sundayEvening,
        sundayEvening.minusHours(11),
        sundayEvening.minusHours(10));

    UUID completion = done(turn, ben, sundayEvening);
    scoringSpy.scoreCompletion(completion);

    assertThat(points(completion, "CHORE_COMPLETED")).isEqualTo(20);
    assertThat(points(completion, "CLUTCH_SAVE")).isNull();
  }

  @Test
  void aFailingClutchEvaluationKeepsTheBasePoints() {
    LocalDate sunday = thisMonday.minusWeeks(2).plusDays(6);
    UUID completion = done(chore(ana, at(sunday, 17), 2), ben, at(sunday, 19));
    // A real SQL error inside the evaluation: without the savepoint it would abort the whole
    // scoring transaction and take the CHORE_COMPLETED row with it.
    doAnswer(invocation -> jdbc.queryForObject("SELECT 1/0", Integer.class))
        .when(weekSnapshots)
        .read(eq(householdId), any(), any(), any());

    assertThat(scoringSpy.scoreCompletion(completion)).isTrue();

    assertThat(points(completion, "CHORE_COMPLETED")).isEqualTo(20);
    assertThat(points(completion, "CLUTCH_SAVE")).isNull();
    // No evaluation marker either, so the backfill tries it again.
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM progress_clutch_evaluations WHERE completion_id=?",
                Integer.class,
                completion))
        .isZero();
  }

  @Test
  void aRejectedClutchCandidateIsEvaluatedOnceAndNeverSelectedAgain() {
    LocalDate week = thisMonday.minusWeeks(2);
    LocalDate sunday = week.plusDays(6);
    // Nine of ten done on time already: the house is at its 90% goal, so no Clutch Save.
    for (int i = 0; i < 9; i++) {
      done(chore(ana, week.plusDays(i % 6), 1), ana, at(week.plusDays(i % 6), 10));
    }
    UUID late = done(chore(ana, at(sunday, 17), 2), ben, at(sunday, 19));

    scoringSpy.scoreCompletion(late);
    assertThat(points(late, "CLUTCH_SAVE")).isNull();
    assertThat(
            jdbc.queryForList(
                "SELECT awarded FROM progress_clutch_evaluations WHERE completion_id=?",
                Boolean.class,
                late))
        .containsExactly(false);

    reconciler.run();
    weekCloseService.closeDueWeeks(householdId, 100);
    verify(scoringSpy, never()).scoreClutchSave(late);
  }

  @Test
  void aCompletionThatCannotBeScoredDoesNotStopTheWeekClosing() {
    LocalDate week = thisMonday.minusWeeks(2);
    UUID unscorable = done(chore(ana, week.plusDays(1), 2), ana, at(week.plusDays(1), 10));
    doThrow(new IllegalStateException("scoring broken"))
        .when(scoringSpy)
        .scoreCompletion(unscorable);

    int failures = OpsSignalReadings.failures(OpsSignals.Job.WEEK_CLOSE);
    weekCloseService.closeDueWeeks(householdId, 100);
    assertThat(OpsSignalReadings.failures(OpsSignals.Job.WEEK_CLOSE)).isGreaterThan(failures);

    // Streaks read the completion directly; only Ana's ranking points are missing.
    assertThat(result(ana, week))
        .containsEntry("outcome", "CLEAN")
        .containsEntry("done", 1)
        .containsEntry("points", 0);
    assertThat(points(unscorable, "CHORE_COMPLETED")).isNull();
  }

  @Test
  void theScoringBudgetStopsBeforeClosingAndTheNextRunCarriesOn() {
    LocalDate week = thisMonday.minusWeeks(2);
    // Done after noon: a Monday-morning completion would count for the week before (still open).
    for (int day = 0; day < 3; day++) {
      done(chore(ana, week.plusDays(day), 1), ana, at(week.plusDays(day), 13));
    }

    WeekCloseService.Budget first = new WeekCloseService.Budget(100, 2);
    weekCloseService.closeDueWeeks(householdId, first);
    assertThat(first.scoringAttempts()).isEqualTo(2);
    assertThat(first.closed()).isZero();
    assertThat(count("household_weeks")).isZero();
    assertThat(scoredCompletions()).isEqualTo(2);

    WeekCloseService.Budget second = new WeekCloseService.Budget(100, 2);
    weekCloseService.closeDueWeeks(householdId, second);
    assertThat(second.scoringAttempts()).isEqualTo(1);
    assertThat(second.closed()).isPositive();
    assertThat(scoredCompletions()).isEqualTo(3);
    assertThat(result(ana, week)).containsEntry("outcome", "CLEAN").containsEntry("points", 30);
  }

  private int scoredCompletions() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM progress_events WHERE household_id=? AND event_type='CHORE_COMPLETED'",
        Integer.class,
        householdId);
  }

  private Map<String, Object> result(UUID userId, LocalDate week) {
    return jdbc.queryForMap(
        "SELECT * FROM weekly_results WHERE household_id=? AND user_id=? AND week_start=?",
        householdId,
        userId,
        week);
  }

  private Map<String, Object> memberProgress(UUID userId) {
    return jdbc.queryForMap(
        "SELECT * FROM member_progress WHERE household_id=? AND user_id=?", householdId, userId);
  }

  private Map<String, Object> houseWeek(LocalDate week) {
    return jdbc.queryForMap(
        "SELECT * FROM household_weeks WHERE household_id=? AND week_start=?", householdId, week);
  }

  private List<Map<String, Object>> cleanWeekEvents() {
    return jdbc.queryForList(
        "SELECT user_id, week_start, points FROM progress_events "
            + "WHERE household_id=? AND event_type='CLEAN_WEEK'",
        householdId);
  }

  private Integer points(UUID completionId, String eventType) {
    List<Integer> points =
        jdbc.queryForList(
            "SELECT points FROM progress_events WHERE source_id=? AND event_type=?",
            Integer.class,
            completionId,
            eventType);
    return points.isEmpty() ? null : points.getFirst();
  }

  private int count(String table) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM " + table + " WHERE household_id=?", Integer.class, householdId);
  }

  private static OffsetDateTime at(LocalDate day, int hour) {
    return LocalDateTime.of(day, java.time.LocalTime.of(hour, 0)).atOffset(ZoneOffset.UTC);
  }

  /** A one-off chore for {@code assignee}, due at 18:00 UTC on {@code day}. */
  private UUID chore(UUID assignee, LocalDate day, int effort) {
    return chore(assignee, at(day, 18), effort);
  }

  private UUID chore(UUID assignee, OffsetDateTime dueAt, int effort) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id) "
            + "VALUES (?, ?, 'Chore', ?, ?)",
        chore,
        householdId,
        effort,
        ana);
    UUID occurrence = UUID.randomUUID();
    LocalDate day = dueAt.toLocalDate();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
                 due_at, status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', 'Chore', 'NORMAL', ?)
            """,
        occurrence,
        householdId,
        chore,
        assignee,
        day,
        day,
        dueAt,
        effort);
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id) "
            + "VALUES (?, ?, ?)",
        householdId,
        occurrence,
        assignee);
    return occurrence;
  }

  private UUID done(UUID occurrence, UUID by, OffsetDateTime at) {
    UUID completionId = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO chore_completions
                (id, household_id, assignment_id, completed_by_user_id, completed_at, effort_points)
            SELECT ?, ?, a.id, ?, ?, a.difficulty_snapshot FROM chore_assignments a WHERE a.id=?
            """,
        completionId,
        householdId,
        by,
        at,
        occurrence);
    TestCompletionCredits.creditCompleters(jdbc, householdId);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", occurrence);
    return completionId;
  }

  private UUID createUser(String label) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "weekclose-" + label + "-" + id + "@example.test",
        passwordEncoder.encode(PASSWORD),
        "Week " + label);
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
        NOW.minus(java.time.Duration.ofDays(90)).atOffset(ZoneOffset.UTC));
  }

  private UsernamePasswordAuthenticationToken auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
