package com.dirtyduty.app.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.service.AuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Progress stories: the one-time Welcome, the Monday recap and the streak-at-risk dismissal. The
 * clock is pinned to Wednesday Nov 25 2026 in UTC, so the latest closed week is Nov 16 (it closed
 * Monday Nov 23 at noon) and the open week is Nov 23.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ProgressStoriesIntegrationTest {
  private static final String PASSWORD = "StrongPassword123!";
  private static final Instant NOW = Instant.parse("2026-11-25T15:00:00Z");
  private static final LocalDate THIS_WEEK = LocalDate.parse("2026-11-23");
  private static final LocalDate LAST_WEEK = LocalDate.parse("2026-11-16");
  private static final LocalDate EARLIER = LocalDate.parse("2026-11-09");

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
  @MockitoBean private WebPushClient webPushClient;
  private final ObjectMapper objectMapper = new ObjectMapper();

  private Cookie session;
  private String csrfHeader;
  private String csrfToken;
  private UUID userId;
  private UUID householdId;
  private String base;
  private final List<UUID> users = new ArrayList<>();

  @BeforeEach
  void setUp() throws Exception {
    userId = register("Alex");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled) "
            + "VALUES (?, 'Common Room', 'UTC', ?, TRUE)",
        householdId,
        userId);
    join(userId, NOW.minus(Duration.ofDays(120)));
    base = "/api/households/" + householdId + "/progress";
  }

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM thanks WHERE household_id=?", householdId);
    // The membership delete cascades to the ledger, weekly results and member_progress.
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID user : users) {
      jdbc.update("DELETE FROM progress_seen WHERE user_id=?", user);
      jdbc.update("DELETE FROM progress_badge_seen WHERE user_id=?", user);
      jdbc.update("DELETE FROM badge_awards WHERE user_id=?", user);
    }
  }

  @Test
  void theWelcomeShowsOnceAndBaselinesTheRecapAndTheMoments() throws Exception {
    UUID sam = register("Sam");
    join(sam, NOW.minus(Duration.ofDays(120)));
    houseWeek(LAST_WEEK, 1);
    result(userId, LAST_WEEK, "CLEAN", 40, 4, 1, 1); // all on time: Flawless
    jdbc.update(
        "INSERT INTO member_progress (household_id, user_id, current_streak, best_streak) "
            + "VALUES (?, ?, 1, 1)",
        householdId,
        userId);
    event(userId, LAST_WEEK, "CHORE_COMPLETED", 20, false, true); // a takeover: Sidekick

    mockMvc
        .perform(get(base + "/welcome").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.show").value(true))
        .andExpect(jsonPath("$.start.totalChores").value(1))
        .andExpect(jsonPath("$.start.joinedMonth").value("2026-07-01"))
        .andExpect(jsonPath("$.start.streak").value(1))
        .andExpect(jsonPath("$.start.orb").value("spark"))
        .andExpect(jsonPath("$.start.medalsUnlocked").value(2))
        .andExpect(jsonPath("$.revealMedals").value(true))
        .andExpect(jsonPath("$.medals.length()").value(2))
        // The rarest is held back for last.
        .andExpect(jsonPath("$.medals[1].rarest").value(true))
        .andExpect(jsonPath("$.medals[0].rarest").value(false))
        .andExpect(jsonPath("$.medals[0].reason").isNotEmpty())
        .andExpect(jsonPath("$.cabinet.earnedCount").value(2));

    // The Welcome showed level 1 and both medals; a third medal lands before it's closed.
    String shown = "{\"keys\":[\"level:1\",\"medal:flawless:1\",\"medal:takeovers:1\"]}";
    event(userId, LAST_WEEK, "CLUTCH_SAVE", 40, false, false); // Clutch Player
    post(base + "/welcome/seen", shown).andExpect(status().isNoContent());
    post(base + "/welcome/seen", shown).andExpect(status().isNoContent());

    mockMvc
        .perform(get(base + "/welcome").cookie(session))
        .andExpect(jsonPath("$.show").value(false))
        .andExpect(jsonPath("$.start").value(nullValue()));
    assertThat(recapSeenWeek(userId)).isEqualTo(LAST_WEEK);
    // Launch day: no recap behind the Welcome; the medals it revealed aren't moments, the one it
    // didn't show is.
    recap().andExpect(jsonPath("$.recap").value(nullValue()));
    mockMvc
        .perform(get(base + "/moments").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.moments.length()").value(1))
        .andExpect(jsonPath("$.moments[0].key").value("medal:clutch_saves:1"));
  }

  @Test
  void aWeekClosedAfterTheWelcomeLoadedStaysAnOrbMomentAndARecap() throws Exception {
    houseWeek(EARLIER, 1);
    result(userId, EARLIER, "MISSED", 0, 0, 0, 1);
    mockMvc
        .perform(get(base + "/welcome").cookie(session))
        .andExpect(jsonPath("$.show").value(true))
        .andExpect(jsonPath("$.week").value(EARLIER.toString()));

    // Last week closes (the first orb) before the Welcome is closed.
    houseWeek(LAST_WEEK, 1);
    result(userId, LAST_WEEK, "CLEAN", 40, 4, 1, 1);
    String shown = "{\"keys\":[\"level:1\"],\"week\":\"" + EARLIER + "\"}";
    post(base + "/welcome/seen", shown).andExpect(status().isNoContent());
    assertThat(recapSeenWeek(userId)).isEqualTo(EARLIER);
    assertThat(seenOrbWeek(userId)).isEqualTo(EARLIER);

    // A repeated acknowledgement moves nothing.
    String again = "{\"keys\":[\"level:1\"],\"week\":\"" + LAST_WEEK + "\"}";
    post(base + "/welcome/seen", again).andExpect(status().isNoContent());
    assertThat(recapSeenWeek(userId)).isEqualTo(EARLIER);
    assertThat(seenOrbWeek(userId)).isEqualTo(EARLIER);

    recap().andExpect(jsonPath("$.recap.weekStart").value(LAST_WEEK.toString()));
    mockMvc
        .perform(get(base + "/moments").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.moments[*].key", hasItem("orb:" + LAST_WEEK)));
  }

  @Test
  void theRecapShowsTheLatestUnseenWeekWithEveryCardThenNothingOnceSeen() throws Exception {
    UUID sam = register("Sam");
    join(sam, NOW.minus(Duration.ofDays(120)));
    houseWeek(EARLIER, 2);
    result(userId, EARLIER, "CLEAN", 200, 8, 6, 2);
    result(sam, EARLIER, "CLEAN", 300, 9, 6, 1);
    houseWeek(LAST_WEEK, 2);
    result(userId, LAST_WEEK, "CLEAN", 340, 12, 7, 2);
    result(sam, LAST_WEEK, "CLEAN", 420, 12, 3, 1);
    // Two on-time chores averaging 30 points, a late takeover, the clean bonus, a thanks.
    event(userId, LAST_WEEK, "CHORE_COMPLETED", 30, true, false);
    event(userId, LAST_WEEK, "CHORE_COMPLETED", 30, true, false);
    event(userId, LAST_WEEK, "CHORE_COMPLETED", 15, false, true);
    event(userId, LAST_WEEK, "CLEAN_WEEK", 25, true, false);
    jdbc.update(
        """
            INSERT INTO thanks (household_id, sender_user_id, recipient_user_id, source_type,
                                source_id, sticker_key, created_at)
            VALUES (?, ?, ?, 'COMPLETION', ?, 'sparkling', ?)
            """,
        householdId,
        sam,
        userId,
        UUID.randomUUID(),
        OffsetDateTime.parse("2026-11-18T10:00:00Z"));

    recap()
        .andExpect(jsonPath("$.recap.weekStart").value(LAST_WEEK.toString()))
        .andExpect(jsonPath("$.recap.yourWeek.outcome").value("CLEAN"))
        .andExpect(jsonPath("$.recap.yourWeek.points").value(340))
        .andExpect(jsonPath("$.recap.yourWeek.chores").value(12))
        .andExpect(jsonPath("$.recap.yourWeek.streakAfter").value(7))
        .andExpect(jsonPath("$.recap.yourWeek.nextOrb.orb").value("unbroken"))
        .andExpect(jsonPath("$.recap.yourWeek.nextOrb.weeksToGo").value(1))
        .andExpect(jsonPath("$.recap.house.done").value(33))
        .andExpect(jsonPath("$.recap.house.due").value(35))
        .andExpect(jsonPath("$.recap.house.stage").value("radiant"))
        .andExpect(jsonPath("$.recap.house.members.length()").value(2))
        .andExpect(jsonPath("$.recap.ranking.place").value(2))
        .andExpect(jsonPath("$.recap.ranking.leader.displayName").value("Sam"))
        .andExpect(jsonPath("$.recap.ranking.gap").value(80))
        // ceil(80 / 30) = 3
        .andExpect(jsonPath("$.recap.ranking.choresToClose").value(3))
        .andExpect(jsonPath("$.recap.ranking.thanks").value(1))
        .andExpect(jsonPath("$.recap.ranking.takeovers").value(1))
        .andExpect(jsonPath("$.recap.ranking.cleanBonus").value(25))
        .andExpect(jsonPath("$.recap.records.newRecords.length()").value(3))
        .andExpect(jsonPath("$.recap.records.newRecords[0].key").value("POINTS"))
        .andExpect(jsonPath("$.recap.records.newRecords[0].value").value(340));

    // A week past the latest closed one is capped at it.
    post(base + "/recap/seen", "{\"week\":\"2027-03-01\"}").andExpect(status().isNoContent());
    assertThat(recapSeenWeek(userId)).isEqualTo(LAST_WEEK);
    recap().andExpect(jsonPath("$.recap").value(nullValue()));
    // An older week never moves the mark back.
    post(base + "/recap/seen", "{\"week\":\"" + EARLIER + "\"}").andExpect(status().isNoContent());
    assertThat(recapSeenWeek(userId)).isEqualTo(LAST_WEEK);
  }

  @Test
  void aSoloWeekHasNoHouseOrRankingCardAndABrokenStreakIsNamedSo() throws Exception {
    houseWeek(LAST_WEEK, 1);
    result(userId, LAST_WEEK, "MISSED", 30, 1, 0, 1);
    event(userId, LAST_WEEK, "CHORE_COMPLETED", 20, true, false);
    recap().andExpect(jsonPath("$.recap.yourWeek.late").value(nullValue()));
    // A chore of the week before, done after that week had closed.
    event(userId, LAST_WEEK, "CHORE_COMPLETED", 10, false, false);
    jdbc.update(
        "UPDATE progress_events SET details = details || jsonb_build_object('choreWeek', ?)"
            + " WHERE user_id=? AND points=10",
        EARLIER.toString(),
        userId);

    recap()
        .andExpect(jsonPath("$.recap.yourWeek.outcome").value("BROKEN"))
        .andExpect(jsonPath("$.recap.yourWeek.late.chores").value(1))
        .andExpect(jsonPath("$.recap.yourWeek.late.points").value(10))
        .andExpect(jsonPath("$.recap.house").value(nullValue()))
        .andExpect(jsonPath("$.recap.ranking").value(nullValue()))
        .andExpect(jsonPath("$.recap.records.newRecords.length()").value(0));
  }

  @Test
  void someoneWhoJoinedAfterTheWeekGetsNoRecap() throws Exception {
    UUID sam = register("Sam");
    join(sam, NOW.minus(Duration.ofDays(120)));
    houseWeek(LAST_WEEK, 1);
    result(sam, LAST_WEEK, "CLEAN", 40, 4, 1, 1);
    // The viewer has no result for last week, as if they had joined after it.
    recap().andExpect(jsonPath("$.recap").value(nullValue()));
    // And marking it seen writes nothing without a closed week of their own.
    post(base + "/recap/seen", "{\"week\":\"" + LAST_WEEK + "\"}")
        .andExpect(status().isNoContent());
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM member_progress WHERE household_id=? AND user_id=?",
                Integer.class,
                householdId,
                userId))
        .isZero();
  }

  @Test
  void dismissingTheRiskBannerRecordsTheOpenWeekAndMeCarriesIt() throws Exception {
    post(base + "/risk/dismiss", null).andExpect(status().isNoContent());

    mockMvc
        .perform(get(base + "/me").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.risk.weekStart").value(THIS_WEEK.toString()))
        .andExpect(jsonPath("$.risk.dismissedWeek").value(THIS_WEEK.toString()))
        .andExpect(jsonPath("$.risk.opensAt").value("2026-11-28T00:00:00Z"))
        .andExpect(jsonPath("$.risk.closesAt").value("2026-11-30T12:00:00Z"));
  }

  @Test
  void aSoloHomesHouseStreakFollowsTheMembersOwnStreak() throws Exception {
    jdbc.update(
        "INSERT INTO member_progress (household_id, user_id, current_streak, best_streak) "
            + "VALUES (?, ?, 6, 9)",
        householdId,
        userId);
    // A house streak stored before the solo rule (or while someone else was here) is ignored.
    jdbc.update(
        "INSERT INTO household_progress (household_id, house_streak, best_house_streak) "
            + "VALUES (?, 2, 4)",
        householdId);

    mockMvc
        .perform(get(base + "/household").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.house.memberCount").value(1))
        .andExpect(jsonPath("$.house.streak").value(6))
        .andExpect(jsonPath("$.house.best").value(9))
        .andExpect(jsonPath("$.house.stage").value("bloom"));
  }

  @Test
  void theStoryEndpointsAreNotFoundWhileTheFlagIsOff() throws Exception {
    jdbc.update("UPDATE households SET progress_enabled=FALSE WHERE id=?", householdId);
    mockMvc.perform(get(base + "/welcome").cookie(session)).andExpect(status().isNotFound());
    mockMvc.perform(get(base + "/recap").cookie(session)).andExpect(status().isNotFound());
    post(base + "/welcome/seen", null).andExpect(status().isNotFound());
    post(base + "/recap/seen", "{\"week\":\"" + LAST_WEEK + "\"}").andExpect(status().isNotFound());
    post(base + "/risk/dismiss", null).andExpect(status().isNotFound());
  }

  // ---- Helpers -------------------------------------------------------------------------------

  private ResultActions recap() throws Exception {
    return mockMvc.perform(get(base + "/recap").cookie(session)).andExpect(status().isOk());
  }

  private ResultActions post(String url, String body) throws Exception {
    var request =
        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(url)
            .cookie(session)
            .header(csrfHeader, csrfToken);
    if (body != null) {
      request = request.contentType(APPLICATION_JSON).content(body);
    }
    return mockMvc.perform(request);
  }

  private LocalDate recapSeenWeek(UUID user) {
    return jdbc.queryForObject(
        "SELECT recap_seen_week FROM member_progress WHERE household_id=? AND user_id=?",
        LocalDate.class,
        householdId,
        user);
  }

  private LocalDate seenOrbWeek(UUID user) {
    return jdbc.queryForObject(
        "SELECT seen_orb_week FROM member_progress WHERE household_id=? AND user_id=?",
        LocalDate.class,
        householdId,
        user);
  }

  /** Registers a user; the first one registered is logged in as the viewer. */
  private UUID register(String name) throws Exception {
    String email = "stories-" + UUID.randomUUID() + "@example.com";
    authService.register(new RegisterRequest(name, email, PASSWORD));
    UUID id = userRepository.findByEmailIgnoreCase(email).orElseThrow().getId();
    users.add(id);
    if (session == null) {
      login(email);
    }
    return id;
  }

  private void join(UUID user, Instant joinedAt) {
    jdbc.update(
        "INSERT INTO household_memberships (household_id, user_id, role, status, joined_at) "
            + "VALUES (?, ?, ?, 'ACTIVE', ?)",
        householdId,
        user,
        user.equals(userId) ? "OWNER" : "MEMBER",
        joinedAt.atOffset(ZoneOffset.UTC));
  }

  /** A closed house week with 33 of 35 done and a house streak of 9. */
  private void houseWeek(LocalDate weekStart, int members) {
    jdbc.update(
        """
            INSERT INTO household_weeks
                (household_id, week_start, closes_at, due_count, done_count, on_time_count,
                 completion_rate, perfect, outcome, house_streak_after, active_members)
            VALUES (?, ?, ?, 35, 33, 30, 0.9429, FALSE, 'MET', 9, ?)
            """,
        householdId,
        weekStart,
        weekStart.plusDays(7).atTime(12, 0).atOffset(ZoneOffset.UTC),
        members);
  }

  /** A member's closed week; everything done is on time. */
  private void result(
      UUID user, LocalDate weekStart, String outcome, int points, int done, int streak, int rank) {
    int unfinished = "MISSED".equals(outcome) ? 1 : 0;
    jdbc.update(
        """
            INSERT INTO weekly_results
                (household_id, user_id, week_start, counted, done, on_time, unfinished, outcome,
                 points, rank, on_time_rate, streak_after, shields_after)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1.0, ?, 0)
            """,
        householdId,
        user,
        weekStart,
        done + unfinished,
        done,
        done,
        unfinished,
        outcome,
        points,
        rank,
        streak);
  }

  private void event(
      UUID user, LocalDate weekStart, String type, int points, boolean onTime, boolean takeover) {
    jdbc.update(
        """
            INSERT INTO progress_events
                (household_id, user_id, event_type, points, source_type, source_id, occurred_at,
                 week_start, details)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?,
                    jsonb_build_object('onTime', ?, 'wasAssigned', ?,
                                       'assigneeIds', jsonb_build_array(?::text)))
            """,
        householdId,
        user,
        type,
        points,
        "CLEAN_WEEK".equals(type) ? "WEEKLY_RESULT" : "CHORE_COMPLETION",
        UUID.randomUUID(),
        weekStart.plusDays(2).atTime(9, 0).atOffset(ZoneOffset.UTC),
        weekStart,
        onTime,
        !takeover,
        UUID.randomUUID().toString());
  }

  private void login(String email) throws Exception {
    MvcResult csrfResult = mockMvc.perform(get("/api/auth/csrf")).andReturn();
    CsrfResponse csrf =
        objectMapper.readValue(csrfResult.getResponse().getContentAsString(), CsrfResponse.class);
    MvcResult loginResult =
        mockMvc
            .perform(
                org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(
                        "/api/auth/login")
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
