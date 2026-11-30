package com.dirtyduty.app.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.dto.household.DeleteHouseholdRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.ProgressScoringService;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.service.AuthService;
import com.dirtyduty.app.service.HouseholdService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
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
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Progress moments: the first request baselines, a level or rank crossed afterwards is a moment, a
 * ladder week is an orb unlock, and an ack hides it. The clock is pinned to a Wednesday in UTC.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ProgressMomentsIntegrationTest {
  private static final String PASSWORD = "StrongPassword123!";
  private static final Instant NOW = Instant.parse("2026-11-25T15:00:00Z");
  private static final LocalDate THIS_WEEK =
      ProgressScoringService.currentWeekStart(NOW, ZoneOffset.UTC);

  @TestConfiguration
  static class FixedClock {
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(NOW, ZoneId.of("UTC"));
    }
  }

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private UserRepository userRepository;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private HouseholdService householdService;
  @MockitoBean private WebPushClient webPushClient;
  private final ObjectMapper objectMapper = new ObjectMapper();

  private String email;
  private Cookie session;
  private String csrfHeader;
  private String csrfToken;
  private UUID userId;
  private UUID householdId;
  private String path;

  @BeforeEach
  void setUp() throws Exception {
    email = "moments-" + UUID.randomUUID() + "@example.com";
    authService.register(new RegisterRequest("Moments Tester", email, PASSWORD));
    userId = userRepository.findByEmailIgnoreCase(email).orElseThrow().getId();
    login(email);
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled) "
            + "VALUES (?, 'Moments', 'UTC', ?, TRUE)",
        householdId,
        userId);
    jdbc.update(
        "INSERT INTO household_memberships (household_id, user_id, role, status, joined_at) "
            + "VALUES (?, ?, 'OWNER', 'ACTIVE', ?)",
        householdId,
        userId,
        NOW.minus(java.time.Duration.ofDays(120)).atOffset(ZoneOffset.UTC));
    path = "/api/households/" + householdId + "/progress/moments";
  }

  @AfterEach
  void cleanUp() {
    // The membership delete cascades to the ledger, weekly results and member_progress.
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    jdbc.update("DELETE FROM progress_seen WHERE user_id=?", userId);
    jdbc.update("DELETE FROM progress_badge_seen WHERE user_id=?", userId);
    jdbc.update("DELETE FROM badge_awards WHERE user_id=?", userId);
  }

  @Test
  void theFirstCallBaselinesAndShowsNothing() throws Exception {
    points(700, THIS_WEEK);
    week(THIS_WEEK.minusWeeks(1), "CLEAN", 4, 1);

    moments().andExpect(jsonPath("$.moments.length()").value(0));

    assertThat(seenLevel()).isEqualTo(5); // 700 points
    assertThat(seenOrbWeek()).isEqualTo(THIS_WEEK.minusWeeks(1));
    moments().andExpect(jsonPath("$.moments.length()").value(0));

    // Deleting the household still works with the new rows; the seen level stays with the user.
    householdService.deleteHousehold(
        householdId,
        new DeleteHouseholdRequest("Moments", PASSWORD),
        new UsernamePasswordAuthenticationToken(email, null));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM member_progress WHERE household_id=?",
                Integer.class,
                householdId))
        .isZero();
    assertThat(seenLevel()).isEqualTo(5);
  }

  @Test
  void aLevelCrossedAfterTheBaselineIsALevelUp() throws Exception {
    points(150, THIS_WEEK.minusWeeks(2)); // level 2
    moments().andExpect(jsonPath("$.moments.length()").value(0));

    points(100, THIS_WEEK); // 250: level 3, still Rookie
    moments()
        .andExpect(jsonPath("$.moments.length()").value(1))
        .andExpect(jsonPath("$.moments[0].type").value("LEVEL_UP"))
        .andExpect(jsonPath("$.moments[0].key").value("level:3"))
        .andExpect(jsonPath("$.moments[0].fromLevel").value(2))
        .andExpect(jsonPath("$.moments[0].toLevel").value(3))
        .andExpect(jsonPath("$.moments[0].rank").value("Rookie"))
        .andExpect(jsonPath("$.moments[0].previousRank").value("Rookie"))
        .andExpect(jsonPath("$.moments[0].nextRank.name").value("Recruit"))
        .andExpect(jsonPath("$.moments[0].nextRank.level").value(5))
        .andExpect(jsonPath("$.moments[0].ringTier").value(0))
        .andExpect(jsonPath("$.moments[0].previousRingTier").value(0))
        .andExpect(jsonPath("$.moments[0].pointsThisWeek").value(100))
        // Level 4 takes 420.
        .andExpect(jsonPath("$.moments[0].pointsToNext").value(170));

    ack("level:3").andExpect(status().isNoContent());
    ack("level:3").andExpect(status().isNoContent());
    moments().andExpect(jsonPath("$.moments.length()").value(0));
    assertThat(seenLevel()).isEqualTo(3);
  }

  @Test
  void crossingIntoANewRankIsOnlyARankUp() throws Exception {
    points(500, THIS_WEEK.minusWeeks(2)); // level 4, Rookie
    moments();

    points(1300, THIS_WEEK); // 1800: level 8, Recruit
    moments()
        .andExpect(jsonPath("$.moments.length()").value(1))
        .andExpect(jsonPath("$.moments[0].type").value("RANK_UP"))
        .andExpect(jsonPath("$.moments[0].fromLevel").value(4))
        .andExpect(jsonPath("$.moments[0].rank").value("Recruit"))
        .andExpect(jsonPath("$.moments[0].previousRank").value("Rookie"))
        .andExpect(jsonPath("$.moments[0].nextRank.name").value("Regular"));
  }

  @Test
  void aLadderWeekIsAnOrbUnlockWithItsShieldAndANonLadderWeekIsNot() throws Exception {
    week(THIS_WEEK.minusWeeks(4), "CLEAN", 3, 0);
    moments().andExpect(jsonPath("$.moments.length()").value(0));

    week(THIS_WEEK.minusWeeks(3), "CLEAN", 4, 1); // Steadfast, and the 4th clean week's shield
    week(THIS_WEEK.minusWeeks(2), "CLEAN", 5, 1); // not on the ladder
    moments()
        .andExpect(jsonPath("$.moments.length()").value(1))
        .andExpect(jsonPath("$.moments[0].type").value("ORB_UNLOCKED"))
        .andExpect(jsonPath("$.moments[0].key").value("orb:" + THIS_WEEK.minusWeeks(3)))
        .andExpect(jsonPath("$.moments[0].orb").value("steadfast"))
        .andExpect(jsonPath("$.moments[0].weeks").value(4))
        .andExpect(jsonPath("$.moments[0].shieldEarned").value(true))
        .andExpect(jsonPath("$.moments[0].nextOrb").value("unbroken"))
        .andExpect(jsonPath("$.moments[0].weeksToNextOrb").value(4));

    // An ack past the latest closed week is capped at it.
    ack("orb:" + THIS_WEEK.plusWeeks(5), "level:abc", "orb:2026-13-45", "nonsense")
        .andExpect(status().isNoContent());
    assertThat(seenOrbWeek()).isEqualTo(THIS_WEEK.minusWeeks(2));
    moments().andExpect(jsonPath("$.moments.length()").value(0));

    week(THIS_WEEK.minusWeeks(1), "CLEAN", 6, 1); // not on the ladder either
    moments().andExpect(jsonPath("$.moments.length()").value(0));
  }

  @Test
  void aNewMembersFirstOrbIsShownEvenThoughTheyHadNoWeekAtTheBaseline() throws Exception {
    moments().andExpect(jsonPath("$.moments.length()").value(0));

    week(THIS_WEEK.minusWeeks(1), "CLEAN", 1, 0);
    moments()
        .andExpect(jsonPath("$.moments.length()").value(2))
        .andExpect(jsonPath("$.moments[0].orb").value("spark"))
        .andExpect(jsonPath("$.moments[0].shieldEarned").value(false))
        // The week was also perfect (all on time): the orb comes first, then the medal.
        .andExpect(jsonPath("$.moments[1].type").value("MEDAL_UNLOCKED"))
        .andExpect(jsonPath("$.moments[1].key").value("medal:flawless:1"));
  }

  @Test
  void isNotFoundWhileTheFlagIsOffAndMeCarriesTheRankTier() throws Exception {
    points(9000, THIS_WEEK); // level 20: Elite
    mockMvc
        .perform(get("/api/households/" + householdId + "/progress/me").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.rank").value("Elite"))
        .andExpect(jsonPath("$.rankTier").value(1));

    jdbc.update("UPDATE households SET progress_enabled=FALSE WHERE id=?", householdId);
    mockMvc.perform(get(path).cookie(session)).andExpect(status().isNotFound());
    ack("level:2").andExpect(status().isNotFound());
  }

  private ResultActions moments() throws Exception {
    return mockMvc.perform(get(path).cookie(session)).andExpect(status().isOk());
  }

  private ResultActions ack(String... keys) throws Exception {
    return mockMvc.perform(
        post(path + "/ack")
            .cookie(session)
            .header(csrfHeader, csrfToken)
            .contentType(APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(java.util.Map.of("keys", keys))));
  }

  private Integer seenLevel() {
    return jdbc.queryForObject(
        "SELECT seen_level FROM progress_seen WHERE user_id=?", Integer.class, userId);
  }

  private LocalDate seenOrbWeek() {
    return jdbc.queryForObject(
        "SELECT seen_orb_week FROM member_progress WHERE household_id=? AND user_id=?",
        LocalDate.class,
        householdId,
        userId);
  }

  private void points(int points, LocalDate weekStart) {
    jdbc.update(
        """
            INSERT INTO progress_events
                (household_id, user_id, event_type, points, source_type, source_id, occurred_at,
                 week_start, details)
            VALUES (?, ?, 'CHORE_COMPLETED', ?, 'CHORE_COMPLETION', ?, NOW(), ?,
                    jsonb_build_object('onTime', TRUE))
            """,
        householdId,
        userId,
        points,
        UUID.randomUUID(),
        weekStart);
  }

  /** A closed week: the household row and this member's result. */
  private void week(LocalDate weekStart, String outcome, int streakAfter, int shieldsAfter) {
    jdbc.update(
        """
            INSERT INTO household_weeks
                (household_id, week_start, closes_at, due_count, done_count, on_time_count,
                 completion_rate, perfect, outcome, house_streak_after, active_members)
            VALUES (?, ?, NOW(), 4, 4, 4, 1.0, TRUE, 'MET', 1, 1)
            """,
        householdId,
        weekStart);
    jdbc.update(
        """
            INSERT INTO weekly_results
                (household_id, user_id, week_start, counted, done, on_time, unfinished, outcome,
                 points, rank, streak_after, shields_after)
            VALUES (?, ?, ?, 4, 4, 4, 0, ?, 40, 1, ?, ?)
            """,
        householdId,
        userId,
        weekStart,
        outcome,
        streakAfter,
        shieldsAfter);
  }

  private void login(String email) throws Exception {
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
    session = loginResult.getResponse().getCookie("SESSION");
    CsrfResponse authenticated =
        objectMapper.readValue(
            mockMvc
                .perform(get("/api/auth/csrf").cookie(session))
                .andReturn()
                .getResponse()
                .getContentAsString(),
            CsrfResponse.class);
    csrfHeader = authenticated.headerName();
    csrfToken = authenticated.token();
  }
}
