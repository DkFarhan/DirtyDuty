package com.dirtyduty.app.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.service.AccountSecurityNotice;
import com.dirtyduty.app.service.GoogleIdentityService;
import com.dirtyduty.app.service.LegalAcceptanceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc // the context most integration tests share
@RecordApplicationEvents
class SessionAndPasswordHardeningIntegrationTest {
  private static final int SIGNED_OUT = 30 * 60;
  private static final int SIGNED_IN = 30 * 24 * 60 * 60;

  @Autowired private MockMvc mockMvc;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private UserRepository users;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private GoogleIdentityService googleIdentities;
  @Autowired private LegalAcceptanceService legalAcceptance;
  @Autowired private ApplicationEvents events;

  private final ObjectMapper json = new ObjectMapper();
  private final List<User> testUsers = new ArrayList<>();

  /** Its own address per test, so failures here never count towards another test's. */
  private final String ip = "test-ip-" + UUID.randomUUID();

  @AfterEach
  void cleanUp() {
    for (User user : testUsers) {
      jdbc.update("DELETE FROM spring_session WHERE principal_name=?", user.getEmail());
      jdbc.update("DELETE FROM household_memberships WHERE user_id=?", user.getId());
      jdbc.update("DELETE FROM households WHERE created_by_user_id=?", user.getId());
      jdbc.update("DELETE FROM external_auth_identity WHERE user_id=?", user.getId());
      users.findById(user.getId()).ifPresent(users::delete);
    }
  }

  @Test
  void refusedSignedOutRequestsStoreNoSession() throws Exception {
    long started = System.currentTimeMillis();
    MvcResult read =
        perform(get("/api/households")).andExpect(status().isUnauthorized()).andReturn();
    MvcResult write =
        perform(post("/api/auth/login").contentType(APPLICATION_JSON).content("{}"))
            .andExpect(status().isForbidden())
            .andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"))
            .andReturn();
    perform(post("/api/auth/csrf")).andExpect(status().isForbidden());
    assertThat(read.getResponse().getCookie("SESSION")).isNull();
    assertThat(write.getResponse().getCookie("SESSION")).isNull();
    assertThat(sessionsCreatedSince(started)).isZero();
  }

  @Test
  void aSessionIsShortUntilSignInThenGetsTheFullTimeout() throws Exception {
    String secret = secret();
    User user = createUser(secret);
    Cookie anonymous =
        perform(get("/api/auth/csrf")).andReturn().getResponse().getCookie("SESSION");
    assertThat(timeout(anonymous)).isEqualTo(SIGNED_OUT);

    Cookie signedIn = login(user, secret);
    assertThat(timeout(signedIn)).isEqualTo(SIGNED_IN);
  }

  @Test
  void aTokenFromAnExpiredSessionIsRefusedWithTheCodeTheAppRetriesOn() throws Exception {
    MvcResult csrf = perform(get("/api/auth/csrf")).andReturn();
    Cookie expired = csrf.getResponse().getCookie("SESSION");
    jdbc.update("DELETE FROM spring_session WHERE session_id=?", id(expired));
    perform(
            post("/api/auth/login")
                .cookie(expired)
                .header("X-CSRF-TOKEN", token(csrf))
                .contentType(APPLICATION_JSON)
                .content("{}"))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.code").value("CSRF_TOKEN_INVALID"));
  }

  @Test
  void wrongPasswordsOnEveryRecheckCountTowardsTheSameLimitAsSignIn() throws Exception {
    String secret = secret();
    User user = createUser(secret);
    UUID household = household(user);
    Cookie session = login(user, secret);
    String wrong = secret();

    for (int i = 0; i < 2; i++) {
      changePassword(session, wrong)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("Current password is incorrect."));
      deleteAccount(session, user, wrong)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.message").value("Password is incorrect."));
    }
    deleteHousehold(session, household, wrong)
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.message").value("Current password is incorrect."));

    // Five wrong: even the right password now waits, on all of them and on sign-in.
    changePassword(session, secret).andExpect(status().isTooManyRequests());
    deleteAccount(session, user, secret).andExpect(status().isTooManyRequests());
    deleteHousehold(session, household, secret).andExpect(status().isTooManyRequests());
    send(null, post("/api/auth/login"), Map.of("email", user.getEmail(), "password", secret))
        .andExpect(status().isTooManyRequests());
    assertThat(users.findById(user.getId()).orElseThrow().getAccountStatus())
        .isEqualTo(AccountStatus.ACTIVE);
  }

  @Test
  void signingOutOtherDevicesKeepsOnlyThisOne() throws Exception {
    String secret = secret();
    User user = createUser(secret);
    Cookie here = login(user, secret);
    Cookie other = login(user, secret);
    Cookie hidden = login(user, secret);
    // As if deleting its row failed: the raised version alone must sign it out.
    jdbc.update("UPDATE spring_session SET principal_name=NULL WHERE session_id=?", id(hidden));

    send(here, post("/api/auth/sign-out-others"), Map.of()).andExpect(status().isNoContent());

    perform(get("/api/auth/me").cookie(here)).andExpect(status().isOk());
    perform(get("/api/auth/me").cookie(other)).andExpect(status().isUnauthorized());
    perform(get("/api/auth/me").cookie(hidden)).andExpect(status().isUnauthorized());
    // Again from the same session: its new stamp is the current one.
    send(here, post("/api/auth/sign-out-others"), Map.of()).andExpect(status().isNoContent());
    perform(get("/api/auth/me").cookie(here)).andExpect(status().isOk());
  }

  @Test
  void passwordChangesAndGoogleLinksAnnounceThemselves() throws Exception {
    String secret = secret();
    User user = createUser(secret);
    changePassword(login(user, secret), secret).andExpect(status().isNoContent());
    googleIdentities.linkToPasswordAccount("subject-" + UUID.randomUUID(), user.getEmail());

    assertThat(events.stream(AccountSecurityNotice.class))
        .containsExactly(
            new AccountSecurityNotice(user.getEmail(), AccountSecurityNotice.Kind.PASSWORD_CHANGED),
            new AccountSecurityNotice(user.getEmail(), AccountSecurityNotice.Kind.GOOGLE_LINKED));
  }

  private ResultActions changePassword(Cookie session, String current) throws Exception {
    return send(
        session,
        post("/api/auth/change-password"),
        Map.of("currentPassword", current, "newPassword", secret()));
  }

  private ResultActions deleteAccount(Cookie session, User user, String password) throws Exception {
    return send(
        session,
        post("/api/auth/delete-account"),
        Map.of("password", password, "email", user.getEmail()));
  }

  private ResultActions deleteHousehold(Cookie session, UUID household, String password)
      throws Exception {
    return send(
        session,
        delete("/api/households/" + household),
        Map.of("householdName", "Home", "password", password));
  }

  private Cookie login(User user, String secret) throws Exception {
    return send(null, post("/api/auth/login"), Map.of("email", user.getEmail(), "password", secret))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getCookie("SESSION");
  }

  /** With a CSRF token of {@code session}, or of a new signed-out session. */
  private ResultActions send(
      Cookie session, MockHttpServletRequestBuilder request, Map<String, String> body)
      throws Exception {
    var csrfRequest = get("/api/auth/csrf");
    if (session != null) csrfRequest.cookie(session);
    MvcResult csrf = perform(csrfRequest).andReturn();
    return perform(
        request
            .cookie(session != null ? session : csrf.getResponse().getCookie("SESSION"))
            .header("X-CSRF-TOKEN", token(csrf))
            .contentType(APPLICATION_JSON)
            .content(json.writeValueAsString(body)));
  }

  private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
    return mockMvc.perform(
        request.with(
            built -> {
              built.setRemoteAddr(ip);
              return built;
            }));
  }

  private String token(MvcResult csrf) throws Exception {
    return json.readValue(csrf.getResponse().getContentAsString(), CsrfResponse.class).token();
  }

  private static String id(Cookie cookie) {
    return new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
  }

  private int timeout(Cookie cookie) {
    return jdbc.queryForObject(
        "SELECT max_inactive_interval FROM spring_session WHERE session_id=?",
        Integer.class,
        id(cookie));
  }

  private int sessionsCreatedSince(long millis) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM spring_session WHERE creation_time >= ?", Integer.class, millis);
  }

  /** Generated per run: no credential-like literals in the source. */
  private static String secret() {
    return "Pw-" + UUID.randomUUID();
  }

  private User createUser(String secret) {
    User user = new User();
    user.setEmail("hardening-" + UUID.randomUUID() + "@example.com");
    user.setDisplayName("Test User");
    user.setPasswordHash(passwordEncoder.encode(secret));
    user.setTimezone("UTC");
    user.setAccountStatus(AccountStatus.ACTIVE);
    user.setEmailVerifiedAt(OffsetDateTime.now(ZoneOffset.UTC));
    User saved = users.saveAndFlush(user);
    testUsers.add(saved);
    legalAcceptance.accept(
        saved.getEmail(), saved.getId(), new com.dirtyduty.app.dto.auth.BirthMonth(1, 1990));
    return saved;
  }

  private UUID household(User owner) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) VALUES (?, 'Home', 'UTC', ?)",
        id,
        owner.getId());
    jdbc.update(
        """
        INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
        VALUES (?, ?, 'OWNER', 'ACTIVE', NOW())
        """,
        id,
        owner.getId());
    return id;
  }
}
