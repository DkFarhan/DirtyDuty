package com.dirtyduty.app.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.service.AuthService;
import jakarta.servlet.http.Cookie;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/** C2 over HTTP: the beacon's validation and the Insights access rule. */
@SpringBootTest(
    properties = {
      "app.frontend.origins=http://localhost:3000",
      "app.insights.admin-emails= C2-Admin@Example.test , c2-admin-unverified@example.test"
    })
@AutoConfigureMockMvc
class InsightsAndBeaconHttpTest {
  private static final String ORIGIN = "http://localhost:3000";
  private static final String BROWSER =
      "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148";

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private JsonMapper jsonMapper;
  @MockitoBean private WebPushClient webPushClient;

  @Test
  void aValidVisitIsRecordedWithoutACsrfTokenOrCookie() throws Exception {
    UUID anon = UUID.randomUUID();
    beacon(Map.of("name", "visit", "anonId", anon.toString(), "device", "mobile", "x", 1))
        .andExpect(status().isNoContent());
    assertThat(
            jdbc.queryForList(
                "SELECT user_id, props::text AS props FROM product_events"
                    + " WHERE anon_id=? AND name='visit'",
                anon))
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.get("user_id")).isNull();
              assertThat(row.get("props").toString()).isEqualTo("{\"device\": \"mobile\"}");
            });
  }

  @Test
  void invalidBotAndForeignBeaconsAre204AndRecordNothing() throws Exception {
    UUID anon = UUID.randomUUID();
    String id = anon.toString();
    beacon(Map.of("name", "chore_done", "anonId", id)).andExpect(status().isNoContent());
    // Over the 1 KiB limit: read no further than the limit, and dropped.
    beacon(Map.of("name", "visit", "anonId", id, "x", "a".repeat(2000)))
        .andExpect(status().isNoContent());
    beacon(Map.of("name", "visit", "anonId", "not-a-uuid")).andExpect(status().isNoContent());
    beacon(Map.of("name", "visit", "anonId", id, "device", "fridge"))
        .andExpect(status().isNoContent());
    beacon(Map.of("name", "visit", "anonId", id, "standalone", "yes"))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            post("/api/events")
                .header("Origin", ORIGIN)
                .header("User-Agent", BROWSER)
                .contentType(APPLICATION_JSON)
                .content("{not json"))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            post("/api/events")
                .header("Origin", ORIGIN)
                .header("User-Agent", "Mozilla/5.0 (compatible; Googlebot/2.1)")
                .contentType(APPLICATION_JSON)
                .content(body(Map.of("name", "visit", "anonId", id))))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            post("/api/events")
                .header("Origin", "https://evil.example")
                .header("User-Agent", BROWSER)
                .contentType(APPLICATION_JSON)
                .content(body(Map.of("name", "visit", "anonId", id))))
        // CORS turns another site away before the controller.
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            post("/api/events")
                .header("User-Agent", BROWSER)
                .contentType(APPLICATION_JSON)
                .content(body(Map.of("name", "visit", "anonId", id))))
        // No Origin at all (not a browser page of ours): dropped.
        .andExpect(status().isNoContent());
    assertThat(countFor(anon)).isZero();
  }

  @Test
  void linkUserNeedsASignedInPersonAndLinksOnce() throws Exception {
    UUID anon = UUID.randomUUID();
    beacon(Map.of("name", "auth_start", "anonId", anon.toString()))
        .andExpect(status().isNoContent());
    beacon(Map.of("name", "link_user", "anonId", anon.toString()))
        .andExpect(status().isNoContent());
    assertThat(links(anon)).isZero();

    Session session = signIn("linker", false);
    for (int i = 0; i < 2; i++) {
      mockMvc
          .perform(
              withBrowser(post("/api/events"))
                  .cookie(session.cookie())
                  .contentType(APPLICATION_JSON)
                  .content(body(Map.of("name", "link_user", "anonId", anon.toString()))))
          .andExpect(status().isNoContent());
    }
    assertThat(links(anon)).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT user_id FROM product_events WHERE anon_id=? AND name='link_user'",
                UUID.class,
                anon))
        .isEqualTo(session.userId());
  }

  @Test
  void insightsIsOnlyForAVerifiedAdminEmailAndMeSaysSo() throws Exception {
    Session stranger = signIn("stranger", false);
    mockMvc
        .perform(get("/api/insights/funnel").cookie(stranger.cookie()))
        .andExpect(status().isNotFound());
    mockMvc
        .perform(get("/api/auth/me").cookie(stranger.cookie()))
        .andExpect(jsonPath("$.insightsAdmin").value(false));

    Session unverified = signInAs("c2-admin-unverified@example.test", false);
    mockMvc
        .perform(get("/api/insights/funnel").cookie(unverified.cookie()))
        .andExpect(status().isNotFound());
    mockMvc
        .perform(get("/api/auth/me").cookie(unverified.cookie()))
        .andExpect(jsonPath("$.insightsAdmin").value(false));

    Session admin = signInAs("c2-admin@example.test", true);
    mockMvc
        .perform(get("/api/auth/me").cookie(admin.cookie()))
        .andExpect(jsonPath("$.insightsAdmin").value(true));
    mockMvc
        .perform(
            get("/api/insights/funnel?days=7&method=google&path=joined").cookie(admin.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.days").value(7))
        .andExpect(jsonPath("$.method").value("GOOGLE"))
        .andExpect(jsonPath("$.steps.length()").value(7))
        .andExpect(jsonPath("$.daily.length()").value(8));
    mockMvc
        .perform(get("/api/insights/funnel?days=14").cookie(admin.cookie()))
        .andExpect(status().isBadRequest());
    mockMvc.perform(get("/api/insights/funnel")).andExpect(status().isUnauthorized());
  }

  @Test
  void meRecordsAppActiveOncePerDay() throws Exception {
    Session session = signIn("me-active", false);
    for (int i = 0; i < 3; i++) {
      mockMvc.perform(get("/api/auth/me").cookie(session.cookie())).andExpect(status().isOk());
    }
    // One row per UTC day (two only if the loads straddle midnight UTC).
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) - COUNT(DISTINCT (occurred_at AT TIME ZONE 'UTC')::date)"
                    + " FROM product_events WHERE user_id=? AND name='app_active'",
                Long.class,
                session.userId()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM product_events WHERE user_id=? AND name='app_active'",
                Long.class,
                session.userId()))
        .isBetween(1L, 2L);
  }

  // --- helpers -------------------------------------------------------------------------------

  private record Session(Cookie cookie, UUID userId) {}

  private org.springframework.test.web.servlet.ResultActions beacon(Map<String, ?> fields)
      throws Exception {
    return mockMvc.perform(
        withBrowser(post("/api/events")).contentType(APPLICATION_JSON).content(body(fields)));
  }

  private static MockHttpServletRequestBuilder withBrowser(MockHttpServletRequestBuilder builder) {
    return builder
        .header("Origin", ORIGIN)
        .header("User-Agent", BROWSER)
        .with(
            request -> {
              // Each request from its own address: the per-IP limit never leaks between tests.
              request.setRemoteAddr("10.42." + (int) (Math.random() * 255) + ".1");
              return request;
            });
  }

  private String body(Map<String, ?> fields) {
    return jsonMapper.writeValueAsString(fields);
  }

  private long countFor(UUID anon) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM product_events WHERE anon_id=?", Long.class, anon);
  }

  private long links(UUID anon) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM product_events WHERE anon_id=? AND name='link_user'",
        Long.class,
        anon);
  }

  private Session signIn(String prefix, boolean verified) throws Exception {
    return signInAs("c2-http-" + prefix + "-" + UUID.randomUUID() + "@example.test", verified);
  }

  private Session signInAs(String email, boolean verified) throws Exception {
    // Generated per run: no credential-like literals in the source.
    String secret = "Pw-" + UUID.randomUUID();
    jdbc.update(
        "UPDATE users SET email='gone-' || id || '@deleted.local' WHERE lower(email)=?", email);
    UUID userId = authService.register(new RegisterRequest("C2 Person", email, secret)).userId();
    if (verified) {
      jdbc.update("UPDATE users SET email_verified_at=NOW() WHERE id=?", userId);
    }
    MvcResult csrfResult = mockMvc.perform(get("/api/auth/csrf")).andReturn();
    CsrfResponse csrf =
        jsonMapper.readValue(csrfResult.getResponse().getContentAsString(), CsrfResponse.class);
    MvcResult login =
        mockMvc
            .perform(
                post("/api/auth/login")
                    .cookie(csrfResult.getResponse().getCookie("SESSION"))
                    .header(csrf.headerName(), csrf.token())
                    .contentType(APPLICATION_JSON)
                    .content(body(Map.of("email", email, "password", secret))))
            .andExpect(status().isOk())
            .andReturn();
    return new Session(login.getResponse().getCookie("SESSION"), userId);
  }
}
