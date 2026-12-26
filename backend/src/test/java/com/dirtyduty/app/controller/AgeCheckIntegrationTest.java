package com.dirtyduty.app.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.security.SessionCredentials;
import com.dirtyduty.app.service.AuthService;
import com.dirtyduty.app.service.GoogleIdentityService;
import com.dirtyduty.app.service.LegalDocumentVersions;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.Year;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.web.servlet.MockMvc;

/** The 13+ check over HTTP: email sign-up, new Google accounts and existing accounts. */
@SpringBootTest
@AutoConfigureMockMvc
@ExtendWith(OutputCaptureExtension.class)
class AgeCheckIntegrationTest {
  private static final int CHILD_YEAR = Year.now(ZoneOffset.UTC).getValue() - 9;
  private static final String CHILD = born(7, CHILD_YEAR);
  private static final String ADULT = born(7, 1987);

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private GoogleIdentityService googleIdentityService;
  @Autowired private UserRepository users;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private SessionRepository<? extends Session> sessions;

  private final ObjectMapper json = new ObjectMapper();
  private final List<UUID> userIds = new ArrayList<>();
  private final List<UUID> householdIds = new ArrayList<>();

  @AfterEach
  void cleanUp() {
    for (UUID household : householdIds) {
      jdbc.update(
          "DELETE FROM notifications WHERE event_id IN "
              + "(SELECT id FROM notification_events WHERE household_id=?)",
          household);
      jdbc.update("DELETE FROM notification_events WHERE household_id=?", household);
      jdbc.update("DELETE FROM activity_events WHERE household_id=?", household);
      jdbc.update("DELETE FROM household_memberships WHERE household_id=?", household);
      jdbc.update("DELETE FROM households WHERE id=?", household);
    }
    for (UUID user : userIds) jdbc.update("DELETE FROM users WHERE id=?", user);
  }

  // ---- Email sign-up ----------------------------------------------------------------------------

  @Test
  void emailSignUpUnderThirteenLeavesNothingBehind() throws Exception {
    String email = email();
    Map<String, Long> before = rowCounts();

    MockHttpServletResponse response = register(email, CHILD);

    assertThat(response.getStatus()).isEqualTo(403);
    JsonNode body = json.readTree(response.getContentAsString());
    assertThat(body.path("error").asText()).isEqualTo("AGE_REQUIREMENT");
    assertThat(body.path("message").asText())
        .isEqualTo(
            "You can't create a DirtyDuty account right now."
                + " DirtyDuty is for people aged 13 and over.");
    assertThat(users.existsByEmailIgnoreCase(email)).isFalse();
    // No account, code, rate-limit count or event. (Fetching the CSRF token opened a session.)
    assertThat(rowCounts()).isEqualTo(before);
  }

  @Test
  void emailSignUpFromThirteenSavesTheOutcomeWithTheAcceptance() throws Exception {
    String email = email();
    assertThat(register(email, ADULT).getStatus()).isEqualTo(201);
    User user = remember(email);
    assertThat(user.getAgeConfirmedAt()).isNotNull();
    assertThat(user.getAgeRefusedAt()).isNull();
    assertThat(user.getTermsAcceptedVersion()).isEqualTo(LegalDocumentVersions.TERMS);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "",
        ",\"bornIn\":null",
        ",\"bornIn\":{\"month\":13,\"year\":1990}",
        ",\"bornIn\":{\"month\":1,\"year\":1801}",
        ",\"bornIn\":{\"month\":1,\"year\":2999}",
        ",\"bornIn\":{\"month\":\"July\",\"year\":1990}"
      })
  void anUnusableAnswerIsRefusedWithoutBeingRepeated(String bornIn) throws Exception {
    String email = email();
    MockHttpServletResponse response = register(email, bornIn);
    assertThat(response.getStatus()).isEqualTo(400);
    assertThat(response.getContentAsString()).doesNotContain("1801", "2999", "July");
    assertThat(users.existsByEmailIgnoreCase(email)).isFalse();
  }

  // ---- New Google accounts ----------------------------------------------------------------------

  @Test
  void aNewGoogleAccountUnderThirteenIsDeletedAndSignedOut() throws Exception {
    User user = googleUser();
    Browser browser = signedIn(user);
    JsonNode me = json.readTree(browser.get("/api/auth/me").getContentAsString());
    assertThat(me.path("ageConfirmationRequired").asBoolean()).isTrue();
    assertThat(me.path("signUpUnfinished").asBoolean()).isTrue();
    assertThat(me.path("ageRefused").asBoolean()).isFalse();
    Browser otherDevice = signedIn(user);

    MockHttpServletResponse response = browser.accept(CHILD);

    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(json.readTree(response.getContentAsString()).path("error").asText())
        .isEqualTo("AGE_REQUIREMENT");
    assertThat(users.findById(user.getId())).isEmpty();
    for (String table :
        List.of("external_auth_identity", "notification_preferences", "email_verification")) {
      assertThat(count("SELECT COUNT(*) FROM " + table + " WHERE user_id=?", user.getId()))
          .as(table)
          .isZero();
    }
    assertThat(count("SELECT COUNT(*) FROM spring_session WHERE principal_name=?", user.getEmail()))
        .isZero();
    assertThat(browser.get("/api/auth/me").getStatus()).isEqualTo(401);
    assertThat(otherDevice.get("/api/auth/me").getStatus()).isEqualTo(401);
  }

  @Test
  void aNewGoogleAccountFromThirteenGetsInOnceTermsAndAgeAreSavedTogether() throws Exception {
    User user = googleUser();
    Browser browser = signedIn(user);
    assertThat(browser.get("/api/households").getStatus()).isEqualTo(403);

    // Neither half is saved without the other.
    assertThat(browser.accept("").getStatus()).isEqualTo(400);
    assertThat(
            browser
                .post(
                    "/api/auth/legal-acceptance",
                    "{\"userId\":\""
                        + user.getId()
                        + "\",\"termsAccepted\":false,\"privacyPolicyAcknowledged\":true"
                        + ADULT
                        + "}")
                .getStatus())
        .isEqualTo(400);
    User untouched = users.findById(user.getId()).orElseThrow();
    assertThat(untouched.getAgeConfirmedAt()).isNull();
    assertThat(untouched.getLegalAcceptedAt()).isNull();

    assertThat(browser.accept(ADULT).getStatus()).isEqualTo(200);
    User accepted = users.findById(user.getId()).orElseThrow();
    assertThat(accepted.getAgeConfirmedAt()).isNotNull();
    assertThat(accepted.getLegalAcceptedAt()).isNotNull();
    assertThat(browser.get("/api/households").getStatus()).isEqualTo(200);
  }

  // ---- Existing accounts ------------------------------------------------------------------------

  @Test
  void anExistingUserWhoPassesIsAskedOnlyOnce() throws Exception {
    User user = existingUser(secret());
    Browser browser = signedIn(user);
    assertThat(browser.get("/api/households").getStatus()).isEqualTo(403);
    assertThat(browser.accept(ADULT).getStatus()).isEqualTo(200);
    assertThat(browser.get("/api/households").getStatus()).isEqualTo(200);

    // The next change of terms needs no second answer.
    jdbc.update("UPDATE users SET terms_accepted_version='2025-01-01' WHERE id=?", user.getId());
    assertThat(browser.get("/api/households").getStatus()).isEqualTo(403);
    assertThat(browser.accept("").getStatus()).isEqualTo(200);
  }

  @Test
  void aNewPrivacyPolicyIsAskedOnceWithoutTheBirthMonth() throws Exception {
    User user = existingUser(secret());
    jdbc.update(
        "UPDATE users SET terms_accepted_version='2026-12-26',"
            + " privacy_policy_accepted_version='2026-12-26', age_confirmed_at=NOW() WHERE id=?",
        user.getId());
    Browser browser = signedIn(user);
    JsonNode due = json.readTree(browser.get("/api/auth/me").getContentAsString());
    assertThat(due.path("legalAcceptanceRequired").asBoolean()).isTrue();
    assertThat(due.path("ageConfirmationRequired").asBoolean()).isFalse();
    assertThat(browser.get("/api/households").getStatus()).isEqualTo(403);

    assertThat(browser.accept("").getStatus()).isEqualTo(200);

    assertThat(browser.get("/api/households").getStatus()).isEqualTo(200);
    // Nor when they sign in again.
    JsonNode later = json.readTree(signedIn(user).get("/api/auth/me").getContentAsString());
    assertThat(later.path("legalAcceptanceRequired").asBoolean()).isFalse();
  }

  @Test
  void anExistingUserUnderThirteenIsLockedAndASecondAnswerIsNotTaken() throws Exception {
    User user = existingUser(secret());
    Browser browser = signedIn(user);

    for (String answer : List.of(CHILD, ADULT, "")) {
      MockHttpServletResponse response = browser.accept(answer);
      assertThat(response.getStatus()).isEqualTo(403);
      assertThat(json.readTree(response.getContentAsString()).path("error").asText())
          .isEqualTo("AGE_REFUSED");
    }

    User locked = users.findById(user.getId()).orElseThrow();
    assertThat(locked.getAgeRefusedAt()).isNotNull();
    assertThat(locked.getAgeConfirmedAt()).isNull();
    assertThat(locked.getTermsAcceptedVersion()).isEqualTo("2025-01-01");
    JsonNode me = json.readTree(browser.get("/api/auth/me").getContentAsString());
    assertThat(me.path("ageRefused").asBoolean()).isTrue();
    assertThat(me.path("signUpUnfinished").asBoolean()).isFalse();
    assertThat(browser.get("/api/households").getStatus()).isEqualTo(403);
  }

  /** Never accepted anything, but has a household: an existing account, so locked, not deleted. */
  @Test
  void anAccountWithAHouseholdIsNeverDeletedOnTheSpot() throws Exception {
    User user = googleUser();
    household(user);
    assertThat(signedIn(user).accept(CHILD).getStatus()).isEqualTo(403);
    assertThat(users.findById(user.getId()).orElseThrow().getAgeRefusedAt()).isNotNull();
  }

  @Test
  void aLockedPasswordAccountCanBeDeleted() throws Exception {
    String secret = secret();
    User user = existingUser(secret);
    Browser browser = signedIn(user);
    browser.accept(CHILD);

    assertThat(browser.delete(user.getEmail(), "wrong-" + secret).getStatus()).isEqualTo(400);
    assertThat(browser.delete(user.getEmail(), secret).getStatus()).isEqualTo(204);

    assertDeleted(user.getId());
  }

  @Test
  void aLockedGoogleAccountCanBeDeletedAfterConfirmingWithGoogle() throws Exception {
    User user = googleUser();
    jdbc.update(
        "UPDATE users SET legal_accepted_at=NOW() - INTERVAL '1 year' WHERE id=?", user.getId());
    signedIn(user).accept(CHILD);

    assertThat(signedIn(user).delete(user.getEmail(), null).getStatus()).isEqualTo(400);
    assertThat(confirmedWithGoogle(user).delete(user.getEmail(), null).getStatus()).isEqualTo(204);

    assertDeleted(user.getId());
  }

  @Test
  void aLockedOwnerKeepsTheHouseholdAndCannotDeleteTheAccount() throws Exception {
    String secret = secret();
    User user = existingUser(secret);
    UUID household = household(user);
    Browser browser = signedIn(user);
    browser.accept(CHILD);
    JsonNode me = json.readTree(browser.get("/api/auth/me").getContentAsString());
    assertThat(me.path("ownedHouseholds").get(0).path("name").asText()).isEqualTo("Home");
    assertThat(browser.delete(user.getEmail(), secret).getStatus()).isEqualTo(409);
    assertThat(
            count(
                "SELECT COUNT(*) FROM household_memberships"
                    + " WHERE household_id=? AND role='OWNER' AND status='ACTIVE'",
                household))
        .isEqualTo(1);
    assertThat(users.findById(user.getId()).orElseThrow().getAgeRefusedAt()).isNotNull();
  }

  /** Someone else signed in while an earlier account's review screen was still open. */
  @Test
  void anAnswerForAnotherAccountChangesNothing() throws Exception {
    User user = googleUser();
    Browser browser = signedIn(user);
    browser.askedUserId = existingUser(secret()).getId();

    for (String answer : List.of(CHILD, ADULT)) {
      assertThat(browser.accept(answer).getStatus()).isEqualTo(409);
    }
    browser.askedUserId = null;
    assertThat(browser.accept(ADULT).getStatus()).isEqualTo(400);

    User untouched = users.findById(user.getId()).orElseThrow();
    assertThat(untouched.getAgeConfirmedAt()).isNull();
    assertThat(untouched.getAgeRefusedAt()).isNull();
    assertThat(untouched.getLegalAcceptedAt()).isNull();
  }

  @Test
  void aLockedAccountCannotChangeItsPassword() throws Exception {
    String secret = secret();
    User user = existingUser(secret);
    Browser browser = signedIn(user);
    browser.accept(CHILD);

    String body =
        json.writeValueAsString(Map.of("currentPassword", secret, "newPassword", secret()));
    assertThat(browser.post("/api/auth/change-password", body).getStatus()).isEqualTo(400);

    assertThat(users.findById(user.getId()).orElseThrow().getPasswordHash())
        .isEqualTo(user.getPasswordHash());
  }

  @Test
  void aLockedAccountGetsNoMorePushes() throws Exception {
    User user = existingUser(secret());
    User other = existingUser(secret());
    for (User person : List.of(user, other)) {
      jdbc.update(
          "INSERT INTO push_subscriptions (user_id, endpoint, public_key, auth_secret)"
              + " VALUES (?, ?, 'public', ?)",
          person.getId(),
          "https://push.example.test/" + person.getId(),
          secret());
    }

    signedIn(user).accept(CHILD);

    String active = "SELECT COUNT(*) FROM push_subscriptions WHERE user_id=? AND active";
    assertThat(count(active, user.getId())).isZero();
    assertThat(count(active, other.getId())).isEqualTo(1);
  }

  @Test
  void aHouseholdCannotBeHandedToALockedAccount() throws Exception {
    User owner = existingUser(secret());
    UUID household = household(owner);
    Browser browser = signedIn(owner);
    assertThat(browser.accept(ADULT).getStatus()).isEqualTo(200);
    User member = existingUser(secret());
    jdbc.update(
        "INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)"
            + " VALUES (?, ?, 'MEMBER', 'ACTIVE', NOW())",
        household,
        member.getId());
    signedIn(member).accept(CHILD);

    String path =
        "/api/households/" + household + "/members/" + member.getId() + "/transfer-ownership";
    MockHttpServletResponse response = browser.post(path, "{}");

    assertThat(response.getStatus()).isEqualTo(400);
    assertThat(response.getContentAsString()).contains("can't take over the household");
    // Nor by handing it on while leaving.
    MockHttpServletResponse leaving =
        browser.post(
            "/api/households/" + household + "/leave",
            json.writeValueAsString(Map.of("newOwnerUserId", member.getId().toString())));
    assertThat(leaving.getStatus()).isEqualTo(400);
    assertThat(leaving.getContentAsString()).contains("can't take over the household");
    assertThat(
            jdbc.queryForObject(
                "SELECT user_id FROM household_memberships WHERE household_id=? AND role='OWNER'",
                UUID.class,
                household))
        .isEqualTo(owner.getId());
  }

  // ---- The answer is never kept -----------------------------------------------------------------

  @Test
  void theMonthAndYearNeverReachTheLogsTheDatabaseOrAResponse(CapturedOutput output)
      throws Exception {
    // A year nothing else uses, and one that is refused as too long ago.
    int adultYear = 1931;
    int tooOld = 1893;
    List<Integer> years = List.of(CHILD_YEAR, adultYear, tooOld);
    Map<Integer, Map<String, Long>> before = new TreeMap<>();
    for (int year : years) before.put(year, rowsMentioning(year));

    StringBuilder responses = new StringBuilder();
    String email = email();
    responses.append(register(email, born(7, CHILD_YEAR)).getContentAsString());
    responses.append(register(email, born(7, tooOld)).getContentAsString());
    responses.append(register(email, born(7, adultYear)).getContentAsString());
    remember(email);
    Browser passed = signedIn(existingUser(secret()));
    responses.append(passed.accept(born(7, adultYear)).getContentAsString());
    responses.append(passed.get("/api/auth/me").getContentAsString());
    Browser refused = signedIn(existingUser(secret()));
    responses.append(refused.accept(born(7, tooOld)).getContentAsString());
    responses.append(refused.accept(born(7, CHILD_YEAR)).getContentAsString());
    responses.append(refused.get("/api/auth/me").getContentAsString());

    // Every line holds the process ID, which can look like a year.
    String logs = output.getAll().replaceAll(" \\d+ --- \\[", " --- [");
    for (int year : years) {
      Pattern alone = Pattern.compile("(?<![0-9A-Za-z.-])" + year + "(?![0-9A-Za-z-])");
      assertThat(alone.matcher(logs).find()).as("%s in the logs", year).isFalse();
      assertThat(alone.matcher(responses).find()).as("%s in a response", year).isFalse();
      assertThat(rowsMentioning(year)).as("%s in the database", year).isEqualTo(before.get(year));
    }
    assertThat(output.getAll()).doesNotContain("bornIn");
    assertThat(responses).doesNotContain("bornIn", "born_in");
  }

  // ---- Helpers ----------------------------------------------------------------------------------

  private static String born(int month, int year) {
    return ",\"bornIn\":{\"month\":" + month + ",\"year\":" + year + "}";
  }

  private static String secret() {
    return "Pw-" + UUID.randomUUID();
  }

  private static String email() {
    return "age-" + UUID.randomUUID() + "@example.com";
  }

  private User remember(String email) {
    User user = users.findByEmailIgnoreCase(email).orElseThrow();
    userIds.add(user.getId());
    return user;
  }

  private User googleUser() {
    String email = email();
    googleIdentityService.authenticateVerifiedIdentity(
        "subject-" + UUID.randomUUID(), email, "Google Person", true);
    return remember(email);
  }

  /** Accepted an earlier version, before the age question existed. */
  private User existingUser(String secret) {
    String email = email();
    authService.register(new RegisterRequest("Existing Person", email, secret));
    jdbc.update(
        """
        UPDATE users SET age_confirmed_at=NULL, terms_accepted_version='2025-01-01',
            privacy_policy_accepted_version='2025-01-01', email_verified_at=NOW()
        WHERE email=?
        """,
        email);
    return remember(email);
  }

  private UUID household(User owner) {
    UUID id = UUID.randomUUID();
    householdIds.add(id);
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id)"
            + " VALUES (?, 'Home', 'UTC', ?)",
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

  private void assertDeleted(UUID userId) {
    User deleted = users.findById(userId).orElseThrow();
    assertThat(deleted.getAccountStatus().name()).isEqualTo("DELETED");
    assertThat(deleted.getAgeRefusedAt()).isNull();
    assertThat(deleted.getAgeConfirmedAt()).isNull();
  }

  private long count(String sql, Object argument) {
    return jdbc.queryForObject(sql, Long.class, argument);
  }

  private List<String> tables() {
    return jdbc.queryForList(
        """
        SELECT table_name FROM information_schema.tables
        WHERE table_schema='public' AND table_type='BASE TABLE'
          AND table_name NOT LIKE 'spring_session%' AND table_name <> 'flyway_schema_history'
        ORDER BY 1
        """,
        String.class);
  }

  private Map<String, Long> rowCounts() {
    Map<String, Long> counts = new TreeMap<>();
    for (String table : tables()) {
      counts.put(table, jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class));
    }
    return counts;
  }

  /** Rows of each table holding {@code year} as a value of its own, not inside an id or date. */
  private Map<String, Long> rowsMentioning(int year) {
    Map<String, Long> counts = new TreeMap<>();
    for (String table : tables()) {
      long rows =
          count(
              "SELECT COUNT(*) FROM " + table + " t WHERE t::text ~ ?",
              "(^|[^0-9A-Za-z.-])" + year + "($|[^0-9A-Za-z-])");
      if (rows > 0) counts.put(table, rows);
    }
    return counts;
  }

  private MockHttpServletResponse register(String email, String bornIn) throws Exception {
    MockHttpServletResponse csrf = mockMvc.perform(get("/api/auth/csrf")).andReturn().getResponse();
    return new Browser(null, csrf.getCookie("SESSION"))
        .post(
            "/api/auth/register",
            """
            {"displayName":"New Person","email":"%s","password":"%s",
             "termsAccepted":true,"privacyPolicyAcknowledged":true%s}
            """
                .formatted(email, secret(), bornIn));
  }

  private Browser signedIn(User user) {
    return signedIn(sessions, user, false);
  }

  private Browser confirmedWithGoogle(User user) {
    return signedIn(sessions, user, true);
  }

  private <S extends Session> Browser signedIn(
      SessionRepository<S> repository, User user, boolean confirmedWithGoogle) {
    S session = repository.createSession();
    var principal =
        new org.springframework.security.core.userdetails.User(user.getEmail(), "", List.of());
    session.setAttribute(
        HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
        new SecurityContextImpl(
            UsernamePasswordAuthenticationToken.authenticated(principal, null, List.of())));
    session.setAttribute(
        SessionCredentials.VERSION_ATTRIBUTE,
        count("SELECT credentials_version FROM users WHERE id=?", user.getId()));
    if (confirmedWithGoogle) {
      session.setAttribute(GoogleIdentityService.REAUTHENTICATION_TIME, System.currentTimeMillis());
    }
    repository.save(session);
    return new Browser(
        user.getId(),
        new Cookie(
            "SESSION",
            Base64.getEncoder().encodeToString(session.getId().getBytes(StandardCharsets.UTF_8))));
  }

  private final class Browser {
    private final Cookie cookie;

    /** The account the open review screen was showing. */
    private UUID askedUserId;

    private Browser(UUID askedUserId, Cookie cookie) {
      this.askedUserId = askedUserId;
      this.cookie = cookie;
    }

    MockHttpServletResponse get(String path) throws Exception {
      return mockMvc
          .perform(
              org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(path)
                  .cookie(cookie))
          .andReturn()
          .getResponse();
    }

    MockHttpServletResponse accept(String bornIn) throws Exception {
      return post(
          "/api/auth/legal-acceptance",
          "{\"userId\":"
              + (askedUserId == null ? "null" : "\"" + askedUserId + "\"")
              + ",\"termsAccepted\":true,\"privacyPolicyAcknowledged\":true"
              + bornIn
              + "}");
    }

    MockHttpServletResponse delete(String email, String secret) throws Exception {
      Map<String, String> body = new TreeMap<>(Map.of("email", email));
      if (secret != null) body.put("password", secret);
      return post("/api/auth/delete-account", json.writeValueAsString(body));
    }

    MockHttpServletResponse post(String path, String body) throws Exception {
      CsrfResponse csrf =
          json.readValue(get("/api/auth/csrf").getContentAsString(), CsrfResponse.class);
      return mockMvc
          .perform(
              org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
                  .cookie(cookie)
                  .header(csrf.headerName(), csrf.token())
                  .contentType(APPLICATION_JSON)
                  .content(body))
          .andReturn()
          .getResponse();
    }
  }
}
