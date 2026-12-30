package com.dirtyduty.app.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.ProgressScoringService;
import com.dirtyduty.app.progress.ProgressWeeks;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.service.AuthService;
import com.dirtyduty.app.service.TestCompletionCredits;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class ProgressControllerIntegrationTest {
  private static final String PASSWORD = "StrongPassword123!";
  // A Wednesday, so "this week" can't change while the test runs.
  private static final Instant NOW = Instant.parse("2026-11-25T15:00:00Z");
  private static final ZoneId HALIFAX = ZoneId.of("America/Halifax");

  /** The time the endpoint sees; each test may set it, and it's reset to {@link #NOW}. */
  private static final AtomicReference<Instant> CLOCK_NOW = new AtomicReference<>(NOW);

  @TestConfiguration
  static class SettableClock {
    @Bean
    @Primary
    Clock settableClock() {
      return new Clock() {
        @Override
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return Clock.fixed(CLOCK_NOW.get(), zone);
        }

        @Override
        public Instant instant() {
          return CLOCK_NOW.get();
        }
      };
    }
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private UserRepository userRepository;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ProgressScoringService scoringService;
  @MockitoBean private WebPushClient webPushClient;
  private final ObjectMapper objectMapper = new ObjectMapper();

  private Cookie session;
  private UUID userId;
  private UUID householdId;
  private String path;

  @BeforeEach
  void setUp() throws Exception {
    String email = "progress-" + UUID.randomUUID() + "@example.com";
    authService.register(new RegisterRequest("Progress Tester", email, PASSWORD));
    userId = userRepository.findByEmailIgnoreCase(email).orElseThrow().getId();
    session = login(email);
    householdId = UUID.randomUUID();
    jdbc.update(
        // Off to start with (households default to on since V38); tests switch it on.
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled) "
            + "VALUES (?, 'Progress API', 'UTC', ?, FALSE)",
        householdId,
        userId);
    jdbc.update(
        "INSERT INTO household_memberships (household_id, user_id, role, status, joined_at) "
            + "VALUES (?, ?, 'OWNER', 'ACTIVE', ?)",
        householdId,
        userId,
        // From the pinned clock, not the database's: membership is checked against week closes.
        NOW.minus(java.time.Duration.ofDays(90)).atOffset(ZoneOffset.UTC));
    path = "/api/households/" + householdId + "/progress/me";
  }

  @AfterEach
  void cleanUp() {
    CLOCK_NOW.set(NOW);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    // The membership delete cascades to progress_events.
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
  }

  @Test
  void isNotFoundWhileTheHouseholdFlagIsOff() throws Exception {
    mockMvc
        .perform(get(path).cookie(session))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.status").value(404))
        .andExpect(jsonPath("$.message").value("Progress is not enabled for this household."))
        .andExpect(jsonPath("$.path").value(path));
  }

  @Test
  void returnsTheViewersLevelRankAndWeekWhenTheFlagIsOn() throws Exception {
    jdbc.update("UPDATE households SET progress_enabled=TRUE WHERE id=?", householdId);
    LocalDate thisWeek = ProgressWeeks.openWeek(NOW, ZoneOffset.UTC);
    ledgerRow(700, true, thisWeek);
    ledgerRow(15, false, thisWeek);
    ledgerRow(25, true, thisWeek.minusWeeks(1));

    // 740 points: level 5 (640) + 100 into its 260-point level; Recruit, Regular next at 10.
    mockMvc
        .perform(get(path).cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalPoints").value(740))
        .andExpect(jsonPath("$.level").value(5))
        .andExpect(jsonPath("$.rank").value("Recruit"))
        .andExpect(jsonPath("$.pointsIntoLevel").value(100))
        .andExpect(jsonPath("$.pointsForNextLevel").value(260))
        .andExpect(jsonPath("$.nextRank.name").value("Regular"))
        .andExpect(jsonPath("$.nextRank.level").value(10))
        .andExpect(jsonPath("$.thisWeek.weekStart").value(thisWeek.toString()))
        .andExpect(jsonPath("$.thisWeek.points").value(715))
        .andExpect(jsonPath("$.thisWeek.onTimeCount").value(1))
        .andExpect(jsonPath("$.thisWeek.lateCount").value(1));
  }

  @Test
  void householdIsNotFoundWhileTheFlagIsOff() throws Exception {
    String householdPath = "/api/households/" + householdId + "/progress/household";
    mockMvc
        .perform(get(householdPath).cookie(session))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.message").value("Progress is not enabled for this household."));
  }

  @Test
  void householdAndStreakShapesWhenTheFlagIsOn() throws Exception {
    jdbc.update("UPDATE households SET progress_enabled=TRUE WHERE id=?", householdId);
    LocalDate thisWeek = ProgressWeeks.openWeek(NOW, ZoneOffset.UTC);
    LocalDate lastWeek = thisWeek.minusWeeks(1);
    jdbc.update(
        "INSERT INTO household_progress (household_id, house_streak, best_house_streak, "
            + "house_shields, perfect_weeks, last_closed_week) VALUES (?, 3, 4, 1, 2, ?)",
        householdId,
        lastWeek);
    jdbc.update(
        """
            INSERT INTO household_weeks
                (household_id, week_start, closes_at, due_count, done_count, on_time_count,
                 completion_rate, perfect, outcome, house_streak_after, active_members)
            VALUES (?, ?, NOW(), 10, 8, 8, 0.8000, FALSE, 'SHIELD_USED', 3, 1)
            """,
        householdId,
        lastWeek);
    jdbc.update(
        """
            INSERT INTO weekly_results
                (household_id, user_id, week_start, counted, done, on_time, unfinished, outcome,
                 points, rank, streak_after, shields_after)
            VALUES (?, ?, ?, 5, 5, 5, 0, 'CLEAN', 60, 1, 5, 1)
            """,
        householdId,
        userId,
        lastWeek);
    jdbc.update(
        "INSERT INTO member_progress (household_id, user_id, current_streak, best_streak, "
            + "shields, shield_progress) VALUES (?, ?, 5, 7, 1, 2)",
        householdId,
        userId);
    // This week: one chore due Tuesday, done on time.
    completedChore(
        thisWeek.plusDays(1),
        thisWeek.plusDays(1).atStartOfDay(ZoneOffset.UTC).plusHours(9).toInstant(),
        ZoneOffset.UTC);
    ledgerRow(20, true, thisWeek);

    mockMvc
        .perform(get("/api/households/" + householdId + "/progress/household").cookie(session))
        .andExpect(status().isOk())
        // A solo home: the house orb follows the member's own streak (5, best 7), not the
        // stored house streak (3, best 4).
        .andExpect(jsonPath("$.house.streak").value(5))
        .andExpect(jsonPath("$.house.best").value(7))
        .andExpect(jsonPath("$.house.shields").value(1))
        .andExpect(jsonPath("$.house.perfectWeeks").value(2))
        .andExpect(jsonPath("$.house.stage").value("bloom"))
        .andExpect(jsonPath("$.house.bestStage").value("bloom"))
        .andExpect(jsonPath("$.house.memberCount").value(1))
        .andExpect(jsonPath("$.thisWeek.weekStart").value(thisWeek.toString()))
        .andExpect(jsonPath("$.thisWeek.due").value(1))
        .andExpect(jsonPath("$.thisWeek.done").value(1))
        .andExpect(jsonPath("$.thisWeek.rate").value(1.0))
        .andExpect(jsonPath("$.thisWeek.goal").value(0.9))
        .andExpect(jsonPath("$.ranking[0].userId").value(userId.toString()))
        .andExpect(jsonPath("$.ranking[0].displayName").value("Progress Tester"))
        .andExpect(jsonPath("$.ranking[0].points").value(20))
        .andExpect(jsonPath("$.ranking[0].onTimeRate").value(1.0))
        .andExpect(jsonPath("$.ranking[0].rank").value(1))
        .andExpect(jsonPath("$.lastWeek.weekStart").value(lastWeek.toString()))
        .andExpect(jsonPath("$.lastWeek.outcome").value("SHIELD_USED"))
        .andExpect(jsonPath("$.lastWeek.rate").value(0.8))
        .andExpect(jsonPath("$.lastWeek.shieldUsed").value(true))
        .andExpect(jsonPath("$.lastWeek.you.outcome").value("CLEAN"))
        .andExpect(jsonPath("$.lastWeek.you.points").value(60))
        .andExpect(jsonPath("$.lastWeek.you.rank").value(1));

    mockMvc
        .perform(get(path).cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.streak.current").value(5))
        .andExpect(jsonPath("$.streak.best").value(7))
        .andExpect(jsonPath("$.streak.shields").value(1))
        .andExpect(jsonPath("$.streak.shieldProgress").value(2))
        .andExpect(jsonPath("$.streak.currentOrb").value("steadfast"))
        .andExpect(jsonPath("$.streak.nextOrb").value("unbroken"))
        .andExpect(jsonPath("$.streak.weeksToNextOrb").value(3))
        .andExpect(jsonPath("$.streak.brokenWeek").doesNotExist())
        // This week live: the Tuesday chore is counted and done.
        .andExpect(jsonPath("$.thisWeek.counted").value(1))
        .andExpect(jsonPath("$.thisWeek.done").value(1))
        .andExpect(jsonPath("$.history.length()").value(1))
        .andExpect(jsonPath("$.history[0].weekStart").value(lastWeek.toString()))
        .andExpect(jsonPath("$.history[0].outcome").value("CLEAN"))
        .andExpect(jsonPath("$.records.bestWeekChores").value(5))
        .andExpect(jsonPath("$.records.longestStreak").value(7))
        .andExpect(jsonPath("$.records.totalChores").value(1))
        .andExpect(jsonPath("$.records.onTimeRate").value(1.0));
  }

  @Test
  void aMondayChoreDoneOnMondayMorningCountsForItsOwnWeekFromNoonOn() throws Exception {
    // Monday 2026-11-30 10:00 in Halifax (14:00 UTC): last week is open until its Monday-noon
    // close, so "this week" is still last week's; the chore and its points are the new week's.
    LocalDate monday = LocalDate.of(2026, 11, 30);
    Instant mondayMorning =
        LocalDateTime.of(monday, java.time.LocalTime.of(10, 0)).atZone(HALIFAX).toInstant();
    CLOCK_NOW.set(mondayMorning);
    jdbc.update(
        "UPDATE households SET progress_enabled=TRUE, timezone='America/Halifax' WHERE id=?",
        householdId);
    UUID completionId = completedChore(monday, mondayMorning, HALIFAX);
    assertThat(scoringService.scoreCompletion(completionId)).isTrue();

    mockMvc
        .perform(get(path).cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.totalPoints").value(20))
        .andExpect(jsonPath("$.thisWeek.weekStart").value(monday.minusWeeks(1).toString()))
        .andExpect(jsonPath("$.thisWeek.done").value(0))
        .andExpect(jsonPath("$.thisWeek.points").value(0));

    CLOCK_NOW.set(mondayMorning.plusSeconds(2 * 60 * 60));
    mockMvc
        .perform(get(path).cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.thisWeek.weekStart").value(monday.toString()))
        .andExpect(jsonPath("$.thisWeek.done").value(1))
        .andExpect(jsonPath("$.thisWeek.points").value(20))
        .andExpect(jsonPath("$.thisWeek.onTimeCount").value(1))
        .andExpect(jsonPath("$.thisWeek.lateCount").value(0));
  }

  /** A chore due on {@code monday} (23:59 in {@code zone}), completed by the viewer at doneAt. */
  private UUID completedChore(LocalDate monday, Instant doneAt, ZoneId zone) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id) "
            + "VALUES (?, ?, 'Bins', 2, ?)",
        chore,
        householdId,
        userId);
    UUID occurrence = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
                 due_at, status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'COMPLETED', 'Bins', 'NORMAL', 2)
            """,
        occurrence,
        householdId,
        chore,
        userId,
        monday,
        monday,
        monday.atTime(23, 59).atZone(zone).toOffsetDateTime());
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id) "
            + "VALUES (?, ?, ?)",
        householdId,
        occurrence,
        userId);
    UUID completionId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chore_completions (id, household_id, assignment_id, completed_by_user_id, "
            + "completed_at, effort_points) VALUES (?, ?, ?, ?, ?, 2)",
        completionId,
        householdId,
        occurrence,
        userId,
        OffsetDateTime.ofInstant(doneAt, ZoneOffset.UTC));
    TestCompletionCredits.creditCompleters(jdbc, householdId);
    return completionId;
  }

  private void ledgerRow(int points, boolean onTime, LocalDate weekStart) {
    jdbc.update(
        """
            INSERT INTO progress_events
                (household_id, user_id, event_type, points, source_type, source_id, occurred_at,
                 week_start, details)
            VALUES (?, ?, 'CHORE_COMPLETED', ?, 'CHORE_COMPLETION', ?, NOW(), ?,
                    jsonb_build_object('onTime', ?::boolean))
            """,
        householdId,
        userId,
        points,
        UUID.randomUUID(),
        weekStart,
        onTime);
  }

  private Cookie login(String email) throws Exception {
    MvcResult csrfResult = mockMvc.perform(get("/api/auth/csrf")).andReturn();
    CsrfResponse csrf =
        objectMapper.readValue(csrfResult.getResponse().getContentAsString(), CsrfResponse.class);
    MvcResult loginResult =
        mockMvc
            .perform(
                post("/api/auth/login")
                    .cookie(csrfResult.getResponse().getCookie("SESSION"))
                    .header(csrf.headerName(), csrf.token())
                    .contentType(APPLICATION_JSON)
                    .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
            .andReturn();
    assertThat(loginResult.getResponse().getStatus()).isEqualTo(200);
    return loginResult.getResponse().getCookie("SESSION");
  }
}
