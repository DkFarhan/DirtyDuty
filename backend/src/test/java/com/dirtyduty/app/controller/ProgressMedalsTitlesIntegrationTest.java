package com.dirtyduty.app.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.BadgeService;
import com.dirtyduty.app.progress.ProgressScoringService;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.service.AuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Map;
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
 * Phase 5: medals are awarded once from the ledger and the closed weeks, titles unlock from
 * speciality counts and ranks, only unlocked titles can be worn, and a medal unlock is a moment
 * after the baseline until it is acked. The clock is pinned to a Wednesday in UTC.
 */
@SpringBootTest
@AutoConfigureMockMvc
class ProgressMedalsTitlesIntegrationTest {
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
  @Autowired private BadgeService badgeService;
  @MockitoBean private WebPushClient webPushClient;
  private final ObjectMapper objectMapper = new ObjectMapper();

  private Cookie session;
  private String csrfHeader;
  private String csrfToken;
  private UUID userId;
  private UUID householdId;
  private String base;

  @BeforeEach
  void setUp() throws Exception {
    String email = "medals-" + UUID.randomUUID() + "@example.com";
    authService.register(new RegisterRequest("Medal Tester", email, PASSWORD));
    userId = userRepository.findByEmailIgnoreCase(email).orElseThrow().getId();
    login(email);
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled) "
            + "VALUES (?, 'Medals', 'UTC', ?, TRUE)",
        householdId,
        userId);
    jdbc.update(
        "INSERT INTO household_memberships (household_id, user_id, role, status, joined_at) "
            + "VALUES (?, ?, 'OWNER', 'ACTIVE', ?)",
        householdId,
        userId,
        NOW.minus(java.time.Duration.ofDays(120)).atOffset(ZoneOffset.UTC));
    base = "/api/households/" + householdId + "/progress";
  }

  @AfterEach
  void cleanUp() {
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    jdbc.update("DELETE FROM progress_seen WHERE user_id=?", userId);
    jdbc.update("DELETE FROM progress_badge_seen WHERE user_id=?", userId);
    jdbc.update("DELETE FROM badge_awards WHERE user_id=?", userId);
  }

  @Test
  void awardingIsIdempotentAndEachTierIsDatedByTheEventThatCrossedIt() {
    for (int i = 1; i <= 11; i++) {
      completion(10, true, null, NOW.minusSeconds(3600L * (20 - i)));
    }
    completion(10, false, null, NOW); // on the chore: not a takeover

    assertThat(badgeService.sync(userId)).isEqualTo(2); // Sidekick (1) and Backup Hero (10)
    assertThat(badgeService.sync(userId)).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT earned_at FROM badge_awards WHERE user_id=? AND badge_key='takeovers' "
                    + "AND tier=2",
                OffsetDateTime.class,
                userId))
        .isEqualTo(NOW.minusSeconds(3600L * 10).atOffset(ZoneOffset.UTC));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM badge_awards WHERE user_id=?", Integer.class, userId))
        .isEqualTo(2);

    // A takeover scored late that happened before the awarded crossing moves the award back.
    Instant earlier = NOW.minusSeconds(3600L * 30);
    completion(10, true, null, earlier);
    assertThat(badgeService.sync(userId)).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT earned_at FROM badge_awards WHERE user_id=? AND badge_key='takeovers' "
                    + "AND tier=1",
                OffsetDateTime.class,
                userId))
        .isEqualTo(earlier.atOffset(ZoneOffset.UTC));
  }

  @Test
  void toUnlockCountsEveryEarnableFamilyWithNoTierIncludingOnesUnderway() throws Exception {
    // One early completion: Early Bird is 1 of 10, so it is under way, not still to earn.
    completion(10, false, NOW.plusSeconds(3600L * 48), NOW.minusSeconds(60));

    mockMvc
        .perform(get(base + "/trophy-case").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.earnedCount").value(0))
        .andExpect(jsonPath("$.closestToNext.length()").value(1))
        .andExpect(jsonPath("$.closestToNext[0].key").value("early_bird"))
        .andExpect(jsonPath("$.stillToEarn.length()").value(10))
        .andExpect(jsonPath("$.toUnlockCount").value(11));
  }

  @Test
  void flawlessCountsPerfectWeeksAndComebackKidNeedsABrokenStreakRebuiltToThree() throws Exception {
    week(THIS_WEEK.minusWeeks(6), "CLEAN", 1, 4);
    week(THIS_WEEK.minusWeeks(5), "CLEAN", 2, 3); // done, but one late: not perfect
    week(THIS_WEEK.minusWeeks(4), "MISSED", 0, 0);
    week(THIS_WEEK.minusWeeks(3), "CLEAN", 1, 4);
    week(THIS_WEEK.minusWeeks(2), "CLEAN", 2, 4);
    week(THIS_WEEK.minusWeeks(1), "CLEAN", 3, 4);

    mockMvc
        .perform(get(base + "/trophy-case").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.earnedCount").value(2))
        .andExpect(jsonPath("$.earned[0].key").value("flawless"))
        .andExpect(jsonPath("$.earned[0].count").value(4))
        .andExpect(jsonPath("$.earned[1].key").value("comeback_kid"))
        // Comeback Kid is a top tier, so it is the rarest.
        .andExpect(jsonPath("$.centrepiece.key").value("comeback_kid"))
        .andExpect(jsonPath("$.closestToNext[0].key").value("flawless"))
        .andExpect(jsonPath("$.closestToNext[0].name").value("Flawless ×5"))
        .andExpect(jsonPath("$.closestToNext[0].current").value(4))
        .andExpect(jsonPath("$.closestToNext[0].target").value(5))
        // Families that earn nothing yet (Needs doing) are never offered; Thanks, the walls and
        // Quests are.
        .andExpect(jsonPath("$.stillToEarn.length()").value(9))
        .andExpect(jsonPath("$.toUnlockCount").value(9));
  }

  @Test
  void specialityTiersUnlockTitlesAndOnlyAnUnlockedTitleCanBeWorn() throws Exception {
    for (int i = 0; i < 10; i++) {
      completion(10, false, null, NOW.minusSeconds(60L * i)); // no chore: All-rounder
    }

    mockMvc
        .perform(get(base + "/titles").cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.chosenKey").doesNotExist())
        .andExpect(jsonPath("$.suggested.key").value("spec:all_rounder:1"))
        .andExpect(jsonPath("$.suggested.name").value("Handy Helper"))
        .andExpect(jsonPath("$.groups[2].titles[0].key").value("spec:all_rounder:1"))
        .andExpect(jsonPath("$.groups[2].titles[1].unlocked").value(false))
        .andExpect(jsonPath("$.groups[2].titles[1].current").value(10))
        .andExpect(jsonPath("$.groups[2].titles[1].target").value(25));

    choose("spec:all_rounder:2").andExpect(status().isBadRequest());
    choose("award:mvp").andExpect(status().isBadRequest());
    choose("rank:veteran").andExpect(status().isBadRequest());
    choose("nonsense").andExpect(status().isBadRequest());

    choose("rank:rookie")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.chosenKey").value("rank:rookie"))
        .andExpect(jsonPath("$.worn.name").value("Rookie"));
    mockMvc
        .perform(get(base + "/me").cookie(session))
        .andExpect(jsonPath("$.chosenTitle.name").value("Rookie"));
    mockMvc
        .perform(get(base + "/household").cookie(session))
        .andExpect(jsonPath("$.ranking[0].chosenTitle.key").value("rank:rookie"));

    choose(null)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.chosenKey").doesNotExist())
        .andExpect(jsonPath("$.worn.key").value("spec:all_rounder:1"));
  }

  @Test
  void aMedalAfterTheBaselineIsAMomentUntilAcked() throws Exception {
    // No points, so no level-up moment joins in.
    completion(0, true, null, NOW.minusSeconds(7200)); // Sidekick before the baseline
    moments().andExpect(jsonPath("$.moments.length()").value(0));
    assertThat(seenTier("takeovers")).isEqualTo(1);

    for (int i = 0; i < 9; i++) {
      completion(0, true, null, NOW.minusSeconds(60L * i)); // 10 takeovers: Backup Hero
    }
    moments()
        .andExpect(jsonPath("$.moments.length()").value(1))
        .andExpect(jsonPath("$.moments[0].type").value("MEDAL_UNLOCKED"))
        .andExpect(jsonPath("$.moments[0].key").value("medal:takeovers:2"))
        .andExpect(jsonPath("$.moments[0].medal").value("takeovers"))
        .andExpect(jsonPath("$.moments[0].name").value("Backup Hero"))
        .andExpect(jsonPath("$.moments[0].tier").value(2))
        .andExpect(jsonPath("$.moments[0].maxTier").value(3))
        .andExpect(jsonPath("$.moments[0].count").value(10))
        .andExpect(
            jsonPath("$.moments[0].reason").value("You took over 10 chores for your housemates."))
        .andExpect(jsonPath("$.moments[0].next.name").value("Savior"))
        .andExpect(jsonPath("$.moments[0].next.remaining").value("15 more takeovers"))
        .andExpect(jsonPath("$.moments[0].next.current").value(10))
        .andExpect(jsonPath("$.moments[0].next.target").value(25));

    // Capped at the tier awarded; malformed and unknown medals are ignored.
    ack("medal:takeovers:3", "medal:nope:1", "medal:takeovers:x").andExpect(status().isNoContent());
    assertThat(seenTier("takeovers")).isEqualTo(2);
    assertThat(seenTier("nope")).isNull();
    moments().andExpect(jsonPath("$.moments.length()").value(0));
  }

  @Test
  void theMedalBaselineWaitsUntilAwardingSucceeds() throws Exception {
    completion(0, true, null, NOW.minusSeconds(7200)); // Sidekick, not yet awarded
    // A ledger row whose deadline doesn't parse makes the Early Bird count, so the sync, fail.
    UUID broken = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO progress_events
                (id, household_id, user_id, event_type, points, source_type, source_id,
                 occurred_at, week_start, details)
            VALUES (?, ?, ?, 'CHORE_COMPLETED', 0, 'CHORE_COMPLETION', ?, ?, ?,
                    '{"onTime": true, "wasAssigned": true, "dueAt": "not a date"}'::jsonb)
            """,
        broken,
        householdId,
        userId,
        UUID.randomUUID(),
        NOW.minusSeconds(60).atOffset(ZoneOffset.UTC),
        THIS_WEEK);

    moments().andExpect(jsonPath("$.moments.length()").value(0));
    assertThat(
            jdbc.queryForObject(
                "SELECT badges_baselined_at IS NULL FROM progress_seen WHERE user_id=?",
                Boolean.class,
                userId))
        .isTrue(); // the level baseline is set, the medal one waits
    assertThat(seenTier("takeovers")).isNull();

    jdbc.update("DELETE FROM progress_events WHERE id=?", broken);
    // The recovered sync awards Sidekick and the baseline takes it in: no backlog moment.
    moments().andExpect(jsonPath("$.moments.length()").value(0));
    assertThat(seenTier("takeovers")).isEqualTo(1);
    moments().andExpect(jsonPath("$.moments.length()").value(0));
  }

  @Test
  void aHousemateCardIsForbiddenToOutsidersAndMissingForNonMembers() throws Exception {
    mockMvc
        .perform(get(base + "/housemate/" + userId).cookie(session))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.displayName").value("Medal Tester"))
        .andExpect(jsonPath("$.title.kind").value("RANK"))
        .andExpect(jsonPath("$.monthlyAwards.length()").value(0));
    mockMvc
        .perform(get(base + "/housemate/" + UUID.randomUUID()).cookie(session))
        .andExpect(status().isNotFound());

    jdbc.update(
        "UPDATE household_memberships SET status='LEFT' WHERE household_id=? AND user_id=?",
        householdId,
        userId);
    mockMvc
        .perform(get(base + "/housemate/" + userId).cookie(session))
        .andExpect(status().isForbidden());
  }

  private ResultActions moments() throws Exception {
    return mockMvc.perform(get(base + "/moments").cookie(session)).andExpect(status().isOk());
  }

  private ResultActions ack(String... keys) throws Exception {
    return mockMvc.perform(
        post(base + "/moments/ack")
            .cookie(session)
            .header(csrfHeader, csrfToken)
            .contentType(APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(Map.of("keys", keys))));
  }

  private ResultActions choose(String key) throws Exception {
    return mockMvc.perform(
        put(base + "/titles/chosen")
            .cookie(session)
            .header(csrfHeader, csrfToken)
            .contentType(APPLICATION_JSON)
            .content(key == null ? "{\"key\":null}" : "{\"key\":\"" + key + "\"}"));
  }

  private Integer seenTier(String badgeKey) {
    return jdbc
        .query(
            "SELECT seen_tier FROM progress_badge_seen WHERE user_id=? AND badge_key=?",
            (rs, row) -> rs.getInt(1),
            userId,
            badgeKey)
        .stream()
        .findFirst()
        .orElse(null);
  }

  /** A ledger completion; a takeover is one where someone else was on the chore. */
  private void completion(int points, boolean takeover, Instant dueAt, Instant at) {
    jdbc.update(
        """
            INSERT INTO progress_events
                (household_id, user_id, event_type, points, source_type, source_id, occurred_at,
                 week_start, details)
            VALUES (?, ?, 'CHORE_COMPLETED', ?, 'CHORE_COMPLETION', ?, ?, ?,
                    jsonb_build_object('onTime', TRUE, 'wasAssigned', ?::boolean,
                                       'dueAt', ?::text,
                                       'assigneeIds', jsonb_build_array(?::text)))
            """,
        householdId,
        userId,
        points,
        UUID.randomUUID(),
        at.atOffset(ZoneOffset.UTC),
        ProgressScoringService.currentWeekStart(at, ZoneOffset.UTC),
        !takeover,
        dueAt == null ? null : dueAt.toString(),
        takeover ? UUID.randomUUID().toString() : userId.toString());
  }

  /** A closed week with 4 counted chores; {@code onTime} of them on time. */
  private void week(LocalDate weekStart, String outcome, int streakAfter, int onTime) {
    jdbc.update(
        """
            INSERT INTO household_weeks
                (household_id, week_start, closes_at, due_count, done_count, on_time_count,
                 completion_rate, perfect, outcome, house_streak_after, active_members)
            VALUES (?, ?, ?, 4, 4, 4, 1.0, TRUE, 'MET', 1, 1)
            """,
        householdId,
        weekStart,
        weekStart.plusDays(7).atTime(12, 0).atOffset(ZoneOffset.UTC));
    boolean missed = outcome.equals("MISSED");
    jdbc.update(
        """
            INSERT INTO weekly_results
                (household_id, user_id, week_start, counted, done, on_time, unfinished, outcome,
                 points, rank, streak_after, shields_after)
            VALUES (?, ?, ?, 4, ?, ?, ?, ?, 40, 1, ?, 0)
            """,
        householdId,
        userId,
        weekStart,
        missed ? 2 : 4,
        missed ? Math.min(onTime, 2) : onTime,
        missed ? 2 : 0,
        outcome,
        streakAfter);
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
