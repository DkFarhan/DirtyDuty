package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import com.dirtyduty.app.dto.household.WallOfShameRequest;
import com.dirtyduty.app.dto.progress.ProgressHallOfFameResponse;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse;
import com.dirtyduty.app.dto.progress.ProgressWallsResponse;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.ops.OpsSignalReadings;
import com.dirtyduty.app.ops.OpsSignals;
import com.dirtyduty.app.progress.MonthCloseService;
import com.dirtyduty.app.progress.ProgressDetailsService;
import com.dirtyduty.app.progress.ProgressMomentsService;
import com.dirtyduty.app.progress.ProgressScoringService;
import com.dirtyduty.app.progress.ProgressWallsService;
import com.dirtyduty.app.progress.WeekCloseService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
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
 * Phase 6: the monthly close end to end on a UTC household over months that closed in the past
 * (September and October 2026; the clock is pinned to November 25): awards, catch-up and
 * idempotency, the Wall of Shame and its setting, the medals, and the read endpoints.
 */
@SpringBootTest
class MonthCloseIntegrationTest {
  private static final String PASSWORD = "month-close-test-pw-1";
  private static final Instant NOW = Instant.parse("2026-11-25T15:00:00Z");
  private static final LocalDate SEPTEMBER = LocalDate.of(2026, 9, 1);
  private static final LocalDate OCTOBER = LocalDate.of(2026, 10, 1);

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
  @Autowired private MonthCloseService monthCloseService;
  @Autowired private ProgressWallsService wallsService;
  @Autowired private ProgressMomentsService momentsService;
  @Autowired private ProgressDetailsService detailsService;
  @Autowired private HouseholdSettingsService settingsService;
  @Autowired private PasswordEncoder passwordEncoder;
  @MockitoBean private WebPushClient webPushClient;
  @MockitoSpyBean private ProgressScoringService scoringSpy;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID ana;
  private UUID ben;
  private UUID cal;

  @BeforeEach
  void setUp() {
    ana = createUser("ana");
    ben = createUser("ben");
    cal = createUser("cal");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled) "
            + "VALUES (?, 'Month close home', 'UTC', ?, TRUE)",
        householdId,
        ana);
    addMember(ana, "OWNER");
    addMember(ben, "ADMIN");
    addMember(cal, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM activity_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    // The household cascades to its weeks, months and awards.
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID userId : userIds) {
      jdbc.update("DELETE FROM users WHERE id=?", userId);
    }
    userIds.clear();
  }

  @Test
  void missedMonthsCloseOldestFirstOnceWithEachAwardAndItsStats() {
    // September: Ana 3 on time (60 points); Ben 2 late, 1 left; Cal only 1 chore (doesn't qualify).
    for (int day = 2; day <= 4; day++) {
      done(chore(ana, SEPTEMBER.plusDays(day)), ana, at(SEPTEMBER.plusDays(day), 10));
    }
    done(chore(ben, SEPTEMBER.plusDays(2)), ben, at(SEPTEMBER.plusDays(3), 10));
    done(chore(ben, SEPTEMBER.plusDays(3)), ben, at(SEPTEMBER.plusDays(4), 10));
    chore(ben, SEPTEMBER.plusDays(4));
    done(chore(cal, SEPTEMBER.plusDays(5)), cal, at(SEPTEMBER.plusDays(5), 10));
    // October: both 3 on time; Ben also takes over one of Ana's, which counts only for him.
    for (int day = 6; day <= 8; day++) {
      done(chore(ana, OCTOBER.plusDays(day)), ana, at(OCTOBER.plusDays(day), 10));
      done(chore(ben, OCTOBER.plusDays(day)), ben, at(OCTOBER.plusDays(day), 9));
    }
    done(chore(ana, OCTOBER.plusDays(9)), ben, at(OCTOBER.plusDays(9), 9));

    closeAll();

    assertThat(month(SEPTEMBER))
        .containsEntry("members_qualified", 2)
        .containsEntry("shame_enabled_at_close", false);
    assertThat(winner(SEPTEMBER, "mvp")).isEqualTo(ana);
    assertThat(winner(SEPTEMBER, "most_reliable")).isEqualTo(ana);
    assertThat(award(SEPTEMBER, "mvp"))
        .containsEntry("points", 60)
        .containsEntry("counted", 3)
        .containsEntry("done", 3);
    assertThat(award(SEPTEMBER, "best_teammate")).as("nobody helped").isNull();
    assertThat(award(SEPTEMBER, "wall_of_shame")).as("the wall was off").isNull();

    assertThat(winner(OCTOBER, "mvp")).isEqualTo(ben);
    assertThat(winner(OCTOBER, "best_teammate")).isEqualTo(ben);
    assertThat(award(OCTOBER, "best_teammate")).containsEntry("helps", 1);
    // Both 100% on time; Ben has done more (4, his takeover included).
    assertThat(award(OCTOBER, "most_reliable"))
        .containsEntry("user_id", ben)
        .containsEntry("counted", 4)
        .containsEntry("done", 4);

    // Idempotent: nothing more to close, nothing changes.
    int awards = count("monthly_awards");
    assertThat(monthCloseService.closeDueMonths(householdId, 100)).isZero();
    assertThat(count("monthly_awards")).isEqualTo(awards);
    assertThat(count("household_months")).isEqualTo(2);

    // Hall of Fame: newest first, all-time wins, and the housemate card's chips.
    ProgressHallOfFameResponse hall = wallsService.hallOfFame(householdId, auth(cal));
    assertThat(hall.months())
        .extracting(ProgressHallOfFameResponse.Month::month)
        .containsExactly(OCTOBER, SEPTEMBER);
    assertThat(hall.allTime().getFirst().member().userId()).isEqualTo(ben);
    assertThat(hall.allTime().getFirst().total()).isEqualTo(3);
    assertThat(detailsService.housemate(householdId, ben, auth(ana)).monthlyAwards())
        .extracting(chip -> chip.key() + "=" + chip.count())
        .containsExactly("mvp=1", "most_reliable=1", "best_teammate=1");

    ProgressWallsResponse walls = wallsService.walls(householdId, auth(cal));
    assertThat(walls.month()).isEqualTo(OCTOBER);
    assertThat(walls.fameState()).isEqualTo("awarded");
    assertThat(walls.fame().mvp().member().userId()).isEqualTo(ben);
    assertThat(walls.openMonth()).isEqualTo(LocalDate.of(2026, 11, 1));
    assertThat(walls.shame()).isNull();
  }

  @Test
  void withFewerThanTwoQualifiersTheMonthClosesWithoutAwards() {
    for (int day = 2; day <= 5; day++) {
      done(chore(ana, OCTOBER.plusDays(day)), ana, at(OCTOBER.plusDays(day), 10));
    }
    chore(ben, OCTOBER.plusDays(2));
    closeAll();

    assertThat(month(OCTOBER)).containsEntry("members_qualified", 1);
    assertThat(count("monthly_awards")).isZero();
    assertThat(wallsService.walls(householdId, auth(ana)).fameState())
        .isEqualTo("not_enough_members");
  }

  @Test
  void theWallOfShameOnlyCountsWhenOnAtTheCloseAndNeverRepeatsItsTitle() {
    LocalDate august = LocalDate.of(2026, 8, 1);
    jdbc.update("UPDATE households SET wall_of_shame_enabled=TRUE WHERE id=?", householdId);
    // August and September: Ben leaves one unfinished each month. October: a clean month.
    for (LocalDate month : List.of(august, SEPTEMBER, OCTOBER)) {
      for (int day = 2; day <= 4; day++) {
        done(chore(ana, month.plusDays(day)), ana, at(month.plusDays(day), 10));
      }
      done(chore(ben, month.plusDays(2)), ben, at(month.plusDays(2), 10));
      done(chore(ben, month.plusDays(3)), ben, at(month.plusDays(3), 10));
      UUID third = chore(ben, month.plusDays(4));
      if (month.equals(OCTOBER)) {
        done(third, ben, at(month.plusDays(4), 10));
        // Without this Ana and Ben tie on every stat in October and the MVP falls to the user-id
        // tie-break (random ids), so Ben could win it. Ana leads every month: Ben wins no fame.
        done(chore(ana, month.plusDays(5)), ana, at(month.plusDays(5), 10));
      }
    }
    closeAll();

    for (LocalDate month : List.of(august, SEPTEMBER, OCTOBER)) {
      assertThat(winner(month, "mvp")).isEqualTo(ana);
      assertThat(winner(month, "most_reliable")).isEqualTo(ana);
    }

    assertThat(winner(august, "wall_of_shame")).isEqualTo(ben);
    assertThat(winner(SEPTEMBER, "wall_of_shame")).isEqualTo(ben);
    assertThat(award(SEPTEMBER, "wall_of_shame")).containsEntry("unfinished", 1);
    String augustTitle = jokeTitle(august);
    assertThat(augustTitle).isNotNull();
    assertThat(jokeTitle(SEPTEMBER)).isNotNull().isNotEqualTo(augustTitle);
    // October: a row with nobody, the clean month.
    assertThat(award(OCTOBER, "wall_of_shame")).containsEntry("user_id", null);
    assertThat(wallsService.walls(householdId, auth(cal)).shame().state()).isEqualTo("clean");
    // Shame never earns a medal: Ben, who won only shame, has no monthly-award medal. Users are
    // created fresh per test, so nothing from another test method can count here.
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM badge_awards WHERE user_id=? AND source_type='MONTHLY_AWARD'",
                Integer.class,
                ben))
        .isZero();
    // ...and never shows in the Hall of Fame.
    assertThat(wallsService.hallOfFame(householdId, auth(cal)).allTime())
        .extracting(entry -> entry.member().userId())
        .containsExactly(ana);

    // Switched off: hidden at once.
    settingsService.updateWallOfShame(householdId, new WallOfShameRequest(false), auth(ana));
    assertThat(wallsService.walls(householdId, auth(cal)).shame()).isNull();
  }

  @Test
  void shameOffAtTheCloseRecordsNoShameAndShowsPendingWhenSwitchedOnLater() {
    for (int day = 2; day <= 4; day++) {
      done(chore(ana, OCTOBER.plusDays(day)), ana, at(OCTOBER.plusDays(day), 10));
      chore(ben, OCTOBER.plusDays(day));
    }
    closeAll();
    assertThat(month(OCTOBER)).containsEntry("shame_enabled_at_close", false);
    assertThat(award(OCTOBER, "wall_of_shame")).isNull();

    // Only owners and admins can switch it; Cal is a member.
    assertThatThrownBy(
            () ->
                settingsService.updateWallOfShame(
                    householdId, new WallOfShameRequest(true), auth(cal)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    assertThat(
            settingsService
                .updateWallOfShame(householdId, new WallOfShameRequest(true), auth(ben))
                .wallOfShameEnabled())
        .isTrue();
    assertThat(wallsService.walls(householdId, auth(cal)).shame().state()).isEqualTo("pending");
  }

  @Test
  void pastItsGraceAMonthClosesEvenWhenScoringFailsAndTheBudgetIsSmaller() {
    // Six completions that can't be scored, and a scoring budget of two.
    for (int day = 2; day <= 4; day++) {
      done(chore(ana, OCTOBER.plusDays(day)), ana, at(OCTOBER.plusDays(day), 10));
      done(chore(ben, OCTOBER.plusDays(day)), ben, at(OCTOBER.plusDays(day), 10));
    }
    doThrow(new IllegalStateException("scoring down")).when(scoringSpy).scoreCompletion(any());
    weekCloseService.closeDueWeeks(householdId, 500);

    int failures = OpsSignalReadings.failures(OpsSignals.Job.WEEK_CLOSE);
    WeekCloseService.Budget budget = new WeekCloseService.Budget(10, 2);
    monthCloseService.closeDueMonths(householdId, budget);
    assertThat(OpsSignalReadings.failures(OpsSignals.Job.WEEK_CLOSE)).isEqualTo(failures + 2);

    // October is long past November 1 + the grace: it closes with what is scored (nothing).
    assertThat(budget.closed()).isEqualTo(1);
    assertThat(budget.scoringAttempts()).isEqualTo(2);
    assertThat(month(OCTOBER)).containsEntry("members_qualified", 2);
    assertThat(award(OCTOBER, "mvp")).as("no points scored, no MVP").isNull();
    assertThat(winner(OCTOBER, "most_reliable")).isNotNull();
  }

  @Test
  void aMonthClosingLateIgnoresAShameSwitchedOnAfterItWasDue() {
    for (int day = 2; day <= 4; day++) {
      done(chore(ana, OCTOBER.plusDays(day)), ana, at(OCTOBER.plusDays(day), 10));
      chore(ben, OCTOBER.plusDays(day));
    }
    // Switched on after October was due (November 1), before the close got to it.
    settingsService.updateWallOfShame(householdId, new WallOfShameRequest(true), auth(ana));
    closeAll();

    assertThat(month(OCTOBER)).containsEntry("shame_enabled_at_close", false);
    assertThat(award(OCTOBER, "wall_of_shame")).isNull();
  }

  @Test
  void aFirstWinIsOneMedalMomentAndCatchUpWinsDontFlood() {
    // Both baselined before any month closes.
    momentsService.moments(householdId, auth(ana));
    momentsService.moments(householdId, auth(ben));
    // Ben is MVP in September and October.
    for (LocalDate month : List.of(SEPTEMBER, OCTOBER)) {
      for (int day = 2; day <= 4; day++) {
        done(chore(ana, month.plusDays(day)), ana, at(month.plusDays(day), 10));
        done(chore(ben, month.plusDays(day)), ben, at(month.plusDays(day), 9));
      }
      done(chore(ben, month.plusDays(5)), ben, at(month.plusDays(5), 9));
    }
    closeAll();

    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM monthly_awards WHERE user_id=? AND award_key='mvp'",
                Integer.class,
                ben))
        .isEqualTo(2);
    List<ProgressMomentsResponse.ProgressMoment> moments =
        momentsService.moments(householdId, auth(ben)).moments();
    assertThat(
            moments.stream()
                .filter(
                    m ->
                        m instanceof ProgressMomentsResponse.MedalUnlocked medal
                            && medal.medal().equals("mvp")))
        .singleElement()
        // One tier, so the unlock shows "Won 2 times" from the win count.
        .extracting(m -> ((ProgressMomentsResponse.MedalUnlocked) m).count())
        .isEqualTo(2L);
    // The award title unlocks, dated by the month won.
    assertThat(
            detailsService.titles(householdId, auth(ben)).groups().stream()
                .flatMap(group -> group.titles().stream())
                .filter(title -> title.key().equals("award:mvp"))
                .findFirst()
                .orElseThrow()
                .detail())
        .isEqualTo("Won 2 times, last in October 2026");
  }

  @Test
  void bestTeammateCountsThanksReceivedThatMonth() {
    // October: both 3 on time; Ben takes over one of Ana's (1 help), Ana gets 2 thanks (2 helps).
    for (int day = 6; day <= 8; day++) {
      done(chore(ana, OCTOBER.plusDays(day)), ana, at(OCTOBER.plusDays(day), 10));
      done(chore(ben, OCTOBER.plusDays(day)), ben, at(OCTOBER.plusDays(day), 9));
    }
    done(chore(ana, OCTOBER.plusDays(9)), ben, at(OCTOBER.plusDays(9), 9));
    thanks(ben, ana, at(OCTOBER.plusDays(10), 12));
    thanks(cal, ana, at(OCTOBER.plusDays(11), 12));
    thanks(cal, ana, at(SEPTEMBER.plusDays(11), 12)); // another month: not counted

    closeAll();

    assertThat(winner(OCTOBER, "best_teammate")).isEqualTo(ana);
    assertThat(award(OCTOBER, "best_teammate")).containsEntry("helps", 2);
  }

  /** A thanks row sent at {@code at} (the send rules are ThanksIntegrationTest's). */
  private void thanks(UUID from, UUID to, OffsetDateTime at) {
    jdbc.update(
        """
            INSERT INTO thanks (household_id, sender_user_id, recipient_user_id, source_type,
                                source_id, sticker_key, created_at)
            VALUES (?, ?, ?, 'COMPLETION', ?, 'sparkling', ?)
            """,
        householdId,
        from,
        to,
        UUID.randomUUID(),
        at);
  }

  @Test
  void everythingIs404WhileProgressIsOff() {
    jdbc.update("UPDATE households SET progress_enabled=FALSE WHERE id=?", householdId);
    assertThatThrownBy(() -> wallsService.walls(householdId, auth(ana)))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> wallsService.hallOfFame(householdId, auth(ana)))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(
            () ->
                settingsService.updateWallOfShame(
                    householdId, new WallOfShameRequest(true), auth(ana)))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  // ---- helpers ------------------------------------------------------------------------------

  /** The weekly close then the monthly close, as the scheduler runs them. */
  private void closeAll() {
    weekCloseService.closeDueWeeks(householdId, 500);
    monthCloseService.closeDueMonths(householdId, 500);
  }

  private Map<String, Object> month(LocalDate month) {
    return jdbc.queryForMap(
        "SELECT * FROM household_months WHERE household_id=? AND month=?", householdId, month);
  }

  private Map<String, Object> award(LocalDate month, String key) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            "SELECT * FROM monthly_awards WHERE household_id=? AND month=? AND award_key=?",
            householdId,
            month,
            key);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private UUID winner(LocalDate month, String key) {
    Map<String, Object> award = award(month, key);
    return award == null ? null : (UUID) award.get("user_id");
  }

  private String jokeTitle(LocalDate month) {
    Map<String, Object> award = award(month, "wall_of_shame");
    return award == null ? null : (String) award.get("joke_title_key");
  }

  private int count(String table) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM " + table + " WHERE household_id=?", Integer.class, householdId);
  }

  private static OffsetDateTime at(LocalDate day, int hour) {
    return LocalDateTime.of(day, LocalTime.of(hour, 0)).atOffset(ZoneOffset.UTC);
  }

  /** A one-off effort-2 chore for {@code assignee}, due at 18:00 UTC on {@code day}. */
  private UUID chore(UUID assignee, LocalDate day) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id) "
            + "VALUES (?, ?, 'Chore', 2, ?)",
        chore,
        householdId,
        ana);
    UUID occurrence = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
                 due_at, status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', 'Chore', 'NORMAL', 2)
            """,
        occurrence,
        householdId,
        chore,
        assignee,
        day,
        day,
        at(day, 18));
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id) "
            + "VALUES (?, ?, ?)",
        householdId,
        occurrence,
        assignee);
    return occurrence;
  }

  private void done(UUID occurrence, UUID by, OffsetDateTime at) {
    jdbc.update(
        """
            INSERT INTO chore_completions
                (id, household_id, assignment_id, completed_by_user_id, completed_at, effort_points)
            SELECT ?, ?, a.id, ?, ?, a.difficulty_snapshot FROM chore_assignments a WHERE a.id=?
            """,
        UUID.randomUUID(),
        householdId,
        by,
        at,
        occurrence);
    TestCompletionCredits.creditCompleters(jdbc, householdId);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", occurrence);
  }

  private UUID createUser(String label) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "monthclose-" + label + "-" + id + "@example.test",
        passwordEncoder.encode(PASSWORD),
        "Month " + label);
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
        NOW.minus(java.time.Duration.ofDays(200)).atOffset(ZoneOffset.UTC));
  }

  private UsernamePasswordAuthenticationToken auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
