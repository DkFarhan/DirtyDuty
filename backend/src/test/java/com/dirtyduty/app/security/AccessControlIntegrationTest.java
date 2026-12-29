package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.service.AuthService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Access control across the whole API (OWASP ASVS V8). Endpoints are discovered from Spring's
 * handler mappings, so a new endpoint is covered without editing this test:
 *
 * <ul>
 *   <li>signed out: every endpoint that isn't public answers 401;
 *   <li>horizontal: a member of another household gets 403/404 on every household-scoped endpoint,
 *       with the victim household's real ids (chore, occurrence, post, list, item, member);
 *   <li>vertical: a plain member gets 403 on the owner/admin actions;
 *   <li>a removed member loses access, on the session they already had.
 * </ul>
 */
@SpringBootTest
@AutoConfigureMockMvc
class AccessControlIntegrationTest {
  private static final String EMAIL_PREFIX = "acltest-";

  /** Reachable without a session (each has its own abuse limits). */
  private static final Set<String> PUBLIC =
      Set.of(
          "GET /api/auth/csrf",
          "GET /api/auth/providers",
          "POST /api/auth/login",
          "POST /api/auth/register",
          "POST /api/auth/password-reset/request",
          "POST /api/auth/password-reset/confirm",
          "POST /api/auth/password-reset/check",
          "POST /api/auth/email-verification/recovery/complete",
          "POST /api/auth/google/link",
          "POST /api/household-links/preview",
          "POST /api/events",
          "POST /api/help-votes",
          "POST /api/csp-report",
          // Redirects into Google sign-in; checks its own session state.
          "GET /api/auth/google/reauthenticate");

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private UserRepository userRepository;
  @Autowired private JdbcTemplate jdbc;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping mappings;

  @MockitoBean private WebPushClient webPushClient;

  private final ObjectMapper objectMapper = new ObjectMapper();

  @BeforeEach
  void setUp() {
    clearData();
  }

  @AfterEach
  void tearDown() {
    clearData();
  }

  @Test
  void signedOutRequestsToNonPublicEndpointsGet401() throws Exception {
    Cookie anonymous =
        mockMvc.perform(get("/api/auth/csrf")).andReturn().getResponse().getCookie("SESSION");
    CsrfResponse csrf =
        readCsrf(mockMvc.perform(get("/api/auth/csrf").cookie(anonymous)).andReturn());
    UUID id = UUID.randomUUID();
    List<String> failures = new ArrayList<>();
    for (Endpoint endpoint : endpoints()) {
      if (PUBLIC.contains(endpoint.key())) continue;
      String path = endpoint.path().replaceAll("\\{[^}]+}", id.toString());
      MockHttpServletRequestBuilder call =
          request(HttpMethod.valueOf(endpoint.method()), path)
              .header(csrf.headerName(), csrf.token())
              .contentType(APPLICATION_JSON)
              .content("{}");
      if (anonymous != null) call = call.cookie(anonymous);
      int status = mockMvc.perform(call).andReturn().getResponse().getStatus();
      if (status != 401) failures.add(endpoint.key() + " -> " + status);
    }
    assertThat(failures).as("signed-out requests that weren't refused with 401").isEmpty();
  }

  @Test
  void aMemberOfAnotherHouseholdIsRefusedEverywhereInTheVictimsHousehold() throws Exception {
    Victim victim = victimHousehold();
    Session outsider = login("outsider");
    createHousehold(outsider, "Outsider Home");

    String today = LocalDate.now(ZoneOffset.UTC).toString();
    Map<String, String> bodies =
        Map.of(
            "POST /api/households/{householdId}/chores",
            choreJson("Sneaky chore", today, outsider.userId()),
            "PUT /api/households/{householdId}/chores/{choreId}",
            choreJson("Renamed", today, outsider.userId()),
            "PUT /api/households/{householdId}/settings",
            "{\"name\":\"Mine now\",\"timezone\":\"UTC\"}",
            "PUT /api/households/{householdId}/members/{userId}/role",
            "{\"role\":\"ADMIN\"}",
            "POST /api/households/{householdId}/transfer-ownership",
            "{\"userId\":\"" + outsider.userId() + "\"}",
            // Valid requests, so the membership check (not request validation) answers.
            "DELETE /api/households/{householdId}",
            "{\"householdName\":\"Victim Home\",\"password\":\"" + UUID.randomUUID() + "\"}",
            "PUT /api/households/{householdId}/assignments/{assignmentId}/steps/{stepId}",
            "{\"ticked\":true}",
            "PUT /api/notifications/households/{householdId}/style",
            "{\"style\":\"FUNNY\"}");
    List<String> failures = new ArrayList<>();
    int checked = 0;
    for (Endpoint endpoint : endpoints()) {
      if (!endpoint.path().contains("{householdId}")) continue;
      checked++;
      int status =
          call(outsider, endpoint, victim.ids(), bodies.getOrDefault(endpoint.key(), "{}"));
      if (status != 403 && status != 404) failures.add(endpoint.key() + " -> " + status);
    }
    assertThat(checked).as("household-scoped endpoints found").isGreaterThan(80);
    assertThat(failures).as("cross-household requests that weren't refused").isEmpty();
    assertVictimUntouched(victim);
  }

  @Test
  void aPlainMemberCannotDoOwnerOrAdminActions() throws Exception {
    Victim victim = victimHousehold();
    String today = LocalDate.now(ZoneOffset.UTC).toString();
    Map<String, String> adminOnly = new LinkedHashMap<>();
    adminOnly.put(
        "POST /api/households/{householdId}/chores",
        choreJson("Sneaky chore", today, victim.owner().userId()));
    adminOnly.put(
        "PUT /api/households/{householdId}/chores/{choreId}",
        choreJson("Renamed", today, victim.owner().userId()));
    adminOnly.put("POST /api/households/{householdId}/chores/{choreId}/archive", "{}");
    adminOnly.put("POST /api/households/{householdId}/chores/{choreId}/pause", "{}");
    adminOnly.put(
        "PUT /api/households/{householdId}/settings",
        "{\"name\":\"Mine now\",\"timezone\":\"UTC\"}");
    adminOnly.put("POST /api/households/{householdId}/invite-link/reset", "{}");
    adminOnly.put(
        "PUT /api/households/{householdId}/members/{userId}/role", "{\"role\":\"MEMBER\"}");
    adminOnly.put("POST /api/households/{householdId}/members/{userId}/remove", "{}");
    adminOnly.put("DELETE /api/households/{householdId}/members/{userId}", "{}");
    adminOnly.put("POST /api/households/{householdId}/members/{userId}/transfer-ownership", "{}");
    adminOnly.put(
        "POST /api/households/{householdId}/members/{userId}/away",
        "{\"startsOn\":\"" + today + "\",\"endsOn\":\"" + today + "\"}");
    adminOnly.put("GET /api/households/{householdId}/activity", "{}");
    adminOnly.put("GET /api/households/{householdId}/activity/latest", "{}");
    adminOnly.put("GET /api/households/{householdId}/activity/people", "{}");

    Map<String, String> ids = new LinkedHashMap<>(victim.ids());
    ids.put("userId", victim.owner().userId().toString());
    List<String> failures = new ArrayList<>();
    for (Map.Entry<String, String> action : adminOnly.entrySet()) {
      String[] parts = action.getKey().split(" ", 2);
      int status = call(victim.member(), new Endpoint(parts[0], parts[1]), ids, action.getValue());
      if (status != 403) failures.add(action.getKey() + " -> " + status);
    }
    assertThat(failures).as("owner/admin actions a plain member could reach").isEmpty();
    // A chore's own history is for every member.
    assertThat(
            call(
                victim.member(),
                new Endpoint("GET", "/api/households/{householdId}/chores/{choreId}/history"),
                ids,
                "{}"))
        .isEqualTo(200);
    assertThat(role(victim.householdId(), victim.owner().userId())).isEqualTo("OWNER");
    assertThat(role(victim.householdId(), victim.member().userId())).isEqualTo("MEMBER");
    assertVictimUntouched(victim);
  }

  @Test
  void aRemovedMemberLosesAccessOnTheSessionTheyAlreadyHave() throws Exception {
    Victim victim = victimHousehold();
    String household = "/api/households/" + victim.householdId();
    assertThat(status(victim.member(), get(household + "/my-chores"))).isEqualTo(200);

    assertThat(
            status(
                victim.owner(),
                post(household + "/members/" + victim.member().userId() + "/remove")
                    .contentType(APPLICATION_JSON)
                    .content("{}")))
        .isLessThan(300);

    for (String path :
        List.of(
            "/chores",
            "/chores/" + victim.ids().get("choreId") + "/history",
            "/my-chores",
            "/activity",
            "/board",
            "/members",
            "/invite-link",
            "/dashboard")) {
      assertThat(status(victim.member(), get(household + path)))
          .as("GET %s after removal", path)
          .isIn(403, 404);
    }
    assertThat(
            status(
                victim.member(),
                post(household + "/board/posts")
                    .contentType(APPLICATION_JSON)
                    .content("{\"type\":\"HEADS_UP\",\"title\":\"Still here?\"}")))
        .isIn(403, 404);
  }

  /** The owner of a household, so nothing but the missing age check can be what refuses them. */
  @Test
  void everyBusinessApiIsRefusedUntilTheAgeCheckIsPassed() throws Exception {
    Victim victim = victimHousehold();
    UUID owner = victim.owner().userId();
    for (String refusedAt : List.of("NULL", "NOW()")) {
      jdbc.update(
          "UPDATE users SET age_confirmed_at=NULL, age_refused_at=" + refusedAt + " WHERE id=?",
          owner);
      List<String> failures = new ArrayList<>();
      for (Endpoint endpoint : endpoints()) {
        // Signing in and out, accepting and deleting the account; and the anonymous beacons.
        if (endpoint.path().startsWith("/api/auth/")
            || endpoint.path().equals("/api/events")
            || endpoint.path().equals("/api/help-votes")
            || endpoint.path().equals("/api/csp-report")) {
          continue;
        }
        String path = endpoint.path();
        for (Map.Entry<String, String> id : victim.ids().entrySet()) {
          path = path.replace("{" + id.getKey() + "}", id.getValue());
        }
        path = path.replaceAll("\\{[^}]+}", owner.toString());
        var response =
            mockMvc
                .perform(
                    request(HttpMethod.valueOf(endpoint.method()), path)
                        .cookie(victim.owner().cookie())
                        .header(victim.owner().csrfHeader(), victim.owner().csrfToken())
                        .contentType(APPLICATION_JSON)
                        .content("{}"))
                .andReturn()
                .getResponse();
        if (response.getStatus() != 403
            || !response.getContentAsString().contains("LEGAL_ACCEPTANCE_REQUIRED")) {
          failures.add(endpoint.key() + " -> " + response.getStatus());
        }
      }
      assertThat(failures).as("business APIs open without the age check").isEmpty();
    }
  }

  @Test
  void insightsAreNotFoundForAnyoneOffTheAdminList() throws Exception {
    Session person = login("insights");
    for (String path : List.of("/api/insights/funnel", "/api/insights/csp", "/api/insights/help")) {
      assertThat(status(person, get(path))).as(path).isEqualTo(404);
      assertThat(mockMvc.perform(get(path)).andReturn().getResponse().getStatus()).isEqualTo(401);
    }
  }

  @Test
  void aRequestOverTheWriteLimitGets429() throws Exception {
    // The limits themselves are in WriteRateLimitsTest (with a test clock); this checks the 429.
    Session person = login("ratelimit");
    int last = 0;
    for (int i = 0; i < 12 && last != 429; i++) {
      last = status(person, post("/api/notifications/push-subscriptions/test"));
    }
    assertThat(last).isEqualTo(429);
  }

  // --- the victim household and its ids ---

  private record Victim(Session owner, Session member, UUID householdId, Map<String, String> ids) {}

  private Victim victimHousehold() throws Exception {
    Session owner = login("owner");
    Session member = login("member");
    UUID householdId = createHousehold(owner, "Victim Home");
    String base = "/api/households/" + householdId;
    String token =
        objectMapper.readTree(body(owner, get(base + "/invite-link"))).get("token").asText();
    assertThat(
            status(
                member,
                post("/api/household-links/join")
                    .contentType(APPLICATION_JSON)
                    .content("{\"token\":\"" + token + "\"}")))
        .isEqualTo(200);

    String today = LocalDate.now(ZoneOffset.UTC).toString();
    UUID choreId =
        idOf(
            body(
                owner,
                post(base + "/chores")
                    .contentType(APPLICATION_JSON)
                    .content(
                        choreJson("Dishes", today, owner.userId())
                            .replaceFirst("}$", ",\"steps\":[{\"text\":\"Rinse\"}]}"))));
    UUID listId =
        idOf(
            body(
                owner,
                post(base + "/board/lists")
                    .contentType(APPLICATION_JSON)
                    .content("{\"name\":\"Shop\"}")));
    UUID itemId =
        idOf(
            body(
                owner,
                post(base + "/board/lists/" + listId + "/items")
                    .contentType(APPLICATION_JSON)
                    .content("{\"name\":\"Milk\"}")));
    UUID postId =
        idOf(
            body(
                owner,
                post(base + "/board/posts")
                    .contentType(APPLICATION_JSON)
                    .content(
                        "{\"type\":\"HEADS_UP\",\"title\":\"Hello\",\"notifyMode\":\"NONE\"}")));
    UUID assignmentId =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=? ORDER BY due_at LIMIT 1",
            UUID.class,
            choreId);
    UUID categoryId =
        jdbc
            .query(
                "SELECT id FROM chore_categories WHERE household_id=? LIMIT 1",
                (rs, n) -> rs.getObject(1, UUID.class),
                householdId)
            .stream()
            .findFirst()
            .orElse(UUID.randomUUID());

    Map<String, String> ids = new LinkedHashMap<>();
    ids.put("householdId", householdId.toString());
    ids.put("choreId", choreId.toString());
    ids.put("assignmentId", assignmentId.toString());
    ids.put(
        "stepId",
        jdbc.queryForObject("SELECT id FROM chore_steps WHERE chore_id=?", UUID.class, choreId)
            .toString());
    ids.put("postId", postId.toString());
    ids.put("listId", listId.toString());
    ids.put("itemId", itemId.toString());
    ids.put("categoryId", categoryId.toString());
    ids.put("userId", member.userId().toString());
    ids.put("memberId", member.userId().toString());
    return new Victim(owner, member, householdId, ids);
  }

  private void assertVictimUntouched(Victim victim) {
    UUID household = victim.householdId();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM households WHERE id=? AND name='Victim Home'",
                Integer.class,
                household))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
                Integer.class,
                household))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT title FROM chores WHERE id=?::uuid",
                String.class,
                victim.ids().get("choreId")))
        .isEqualTo("Dishes");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chores WHERE household_id=?", Integer.class, household))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_step_ticks WHERE step_id=?::uuid",
                Integer.class,
                victim.ids().get("stepId")))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT notification_style FROM households WHERE id=?", String.class, household))
        .isEqualTo("NORMAL");
  }

  private static String choreJson(String title, String today, UUID assignee) {
    return "{\"title\":\""
        + title
        + "\",\"difficulty\":2,\"defaultPriority\":\"NORMAL\",\"schedule\":{"
        + "\"recurrenceRule\":\"FREQ=DAILY\",\"timezone\":\"UTC\",\"startsOn\":\""
        + today
        + "\",\"dueTime\":\"23:30\",\"assignmentStrategy\":\"FIXED\",\"fixedAssigneeUserId\":\""
        + assignee
        + "\"}}";
  }

  // --- endpoint discovery and calls ---

  private record Endpoint(String method, String path) {
    String key() {
      return method + " " + path;
    }
  }

  private List<Endpoint> endpoints() {
    TreeSet<String> keys = new TreeSet<>();
    for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
      Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
      for (String pattern : info.getPatternValues()) {
        if (!pattern.startsWith("/api/")) continue;
        for (RequestMethod method : methods) keys.add(method.name() + " " + pattern);
      }
    }
    List<Endpoint> endpoints = new ArrayList<>();
    for (String key : keys) {
      String[] parts = key.split(" ", 2);
      endpoints.add(new Endpoint(parts[0], parts[1]));
    }
    assertThat(endpoints).as("API endpoints discovered").hasSizeGreaterThan(120);
    return endpoints;
  }

  private int call(Session session, Endpoint endpoint, Map<String, String> ids, String json)
      throws Exception {
    String path = endpoint.path();
    for (Map.Entry<String, String> id : ids.entrySet()) {
      path = path.replace("{" + id.getKey() + "}", id.getValue());
    }
    path = path.replaceAll("\\{[^}]+}", UUID.randomUUID().toString());
    if (endpoint.path().endsWith("/calendar")) {
      String today = LocalDate.now(ZoneOffset.UTC).toString();
      path += "?from=" + today + "&to=" + today;
    }
    return status(
        session,
        request(HttpMethod.valueOf(endpoint.method()), path)
            .contentType(APPLICATION_JSON)
            .content(json));
  }

  private int status(Session session, MockHttpServletRequestBuilder builder) throws Exception {
    return mockMvc
        .perform(builder.cookie(session.cookie()).header(session.csrfHeader(), session.csrfToken()))
        .andReturn()
        .getResponse()
        .getStatus();
  }

  private String body(Session session, MockHttpServletRequestBuilder builder) throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                builder.cookie(session.cookie()).header(session.csrfHeader(), session.csrfToken()))
            .andReturn();
    assertThat(result.getResponse().getStatus())
        .as(result.getRequest().getRequestURI())
        .isLessThan(300);
    return result.getResponse().getContentAsString();
  }

  /** The created resource's id: top level, or inside a wrapper such as {"item": {...}}. */
  private UUID idOf(String json) throws Exception {
    var node = objectMapper.readTree(json);
    if (node.has("id")) return UUID.fromString(node.get("id").asText());
    for (var field : node.properties()) {
      if (field.getValue().has("id")) return UUID.fromString(field.getValue().get("id").asText());
    }
    throw new AssertionError("No id in " + json);
  }

  // --- people ---

  private record Session(Cookie cookie, String csrfHeader, String csrfToken, UUID userId) {}

  private UUID createHousehold(Session session, String name) throws Exception {
    return idOf(
        body(
            session,
            post("/api/households")
                .contentType(APPLICATION_JSON)
                .content("{\"name\":\"" + name + "\",\"timezone\":\"UTC\"}")));
  }

  private Session login(String label) throws Exception {
    String email =
        EMAIL_PREFIX + label.toLowerCase(Locale.ROOT) + "-" + UUID.randomUUID() + "@example.com";
    // Generated per run: no credential-like literals in the source.
    String secret = "Pw-" + UUID.randomUUID();
    authService.register(new RegisterRequest("Test " + label, email, secret));
    User user = userRepository.findByEmailIgnoreCase(email).orElseThrow();
    MvcResult csrfResult = mockMvc.perform(get("/api/auth/csrf")).andReturn();
    CsrfResponse csrf = readCsrf(csrfResult);
    MvcResult loginResult =
        mockMvc
            .perform(
                post("/api/auth/login")
                    .cookie(csrfResult.getResponse().getCookie("SESSION"))
                    .header(csrf.headerName(), csrf.token())
                    .contentType(APPLICATION_JSON)
                    .content(
                        objectMapper.writeValueAsString(
                            Map.of("email", email, "password", secret))))
            .andReturn();
    assertThat(loginResult.getResponse().getStatus()).isEqualTo(200);
    Cookie cookie = loginResult.getResponse().getCookie("SESSION");
    CsrfResponse fresh =
        readCsrf(mockMvc.perform(get("/api/auth/csrf").cookie(cookie)).andReturn());
    return new Session(cookie, fresh.headerName(), fresh.token(), user.getId());
  }

  private CsrfResponse readCsrf(MvcResult result) throws Exception {
    return objectMapper.readValue(result.getResponse().getContentAsString(), CsrfResponse.class);
  }

  private String role(UUID householdId, UUID userId) {
    return jdbc.queryForObject(
        "SELECT role FROM household_memberships WHERE household_id=? AND user_id=?",
        String.class,
        householdId,
        userId);
  }

  private void clearData() {
    String users = "SELECT id FROM users WHERE email LIKE '" + EMAIL_PREFIX + "%@example.com'";
    String households = "SELECT id FROM households WHERE created_by_user_id IN (" + users + ")";
    jdbc.update(
        "DELETE FROM notifications WHERE recipient_user_id IN ("
            + users
            + ") OR event_id IN (SELECT id FROM notification_events WHERE household_id IN ("
            + households
            + ") OR actor_user_id IN ("
            + users
            + "))");
    jdbc.update(
        "DELETE FROM notification_events WHERE household_id IN ("
            + households
            + ") OR actor_user_id IN ("
            + users
            + ")");
    jdbc.update("DELETE FROM notification_preferences WHERE user_id IN (" + users + ")");
    jdbc.update("DELETE FROM activity_events WHERE household_id IN (" + households + ")");
    for (String table :
        List.of(
            "board_posts",
            "board_lists",
            "board_list_item_names",
            "progress_events",
            "weekly_results",
            "member_progress",
            "household_weeks",
            "household_progress",
            "chore_completions",
            "chore_assignment_assignees",
            "chore_assignments",
            "chore_schedules",
            "chores",
            "chore_categories")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id IN (" + households + ")");
    }
    jdbc.update(
        "DELETE FROM household_memberships WHERE household_id IN ("
            + households
            + ") OR user_id IN ("
            + users
            + ")");
    jdbc.update("DELETE FROM households WHERE id IN (" + households + ")");
    jdbc.update("DELETE FROM users WHERE email LIKE '" + EMAIL_PREFIX + "%@example.com'");
  }
}
