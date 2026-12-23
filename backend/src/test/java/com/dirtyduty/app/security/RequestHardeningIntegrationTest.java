package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.dirtyduty.app.analytics.CspReports;
import com.dirtyduty.app.notification.WebPushClient;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** The CSP report collector, the request body cap and safe error responses. */
@SpringBootTest
@AutoConfigureMockMvc
class RequestHardeningIntegrationTest {
  @Autowired private MockMvc mockMvc;
  @Autowired private CspReports cspReports;
  @MockitoBean private WebPushClient webPushClient;

  private static final String LEGACY_REPORT =
      """
      {"csp-report":{"document-uri":"https://dirtyduty.app/join/secret-token?x=1",
        "effective-directive":"script-src-elem","violated-directive":"script-src-elem",
        "blocked-uri":"https://cdn.evil.example/x.js?q=1","script-sample":"alert(1)"}}
      """;

  @Test
  void cspReportsAreAcceptedWithoutSessionOrCsrfAndKeepOnlyCoarseFields() throws Exception {
    long before = cspReports.summary().total();
    for (MediaType type :
        new MediaType[] {
          MediaType.parseMediaType("application/csp-report"), MediaType.APPLICATION_JSON
        }) {
      mockMvc
          .perform(
              post("/api/csp-report")
                  .with(remote("203.0.113.7"))
                  .contentType(type)
                  .content(LEGACY_REPORT))
          .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(204));
    }
    mockMvc
        .perform(
            post("/api/csp-report")
                .with(remote("203.0.113.8"))
                .contentType(MediaType.parseMediaType("application/reports+json"))
                .content(
                    """
                    [{"type":"csp-violation","url":"https://dirtyduty.app/",
                      "body":{"documentURL":"https://dirtyduty.app/?screen=board",
                        "effectiveDirective":"style-src-elem","blockedURL":"inline"}}]
                    """))
        .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(204));

    CspReports.Summary summary = cspReports.summary();
    assertThat(summary.total()).isEqualTo(before + 3);
    assertThat(summary.reportOnly()).isTrue();
    assertThat(summary.violations())
        .anySatisfy(
            v -> {
              assertThat(v.directive()).isEqualTo("script-src-elem");
              assertThat(v.blockedHost()).isEqualTo("cdn.evil.example");
              // The path only: never the query string or a token-looking id beyond the path.
              assertThat(v.documentPath()).isEqualTo("/join/secret-token");
            })
        .anySatisfy(
            v -> {
              assertThat(v.directive()).isEqualTo("style-src-elem");
              assertThat(v.blockedHost()).isEqualTo("inline");
            });
    assertThat(summary.toString()).doesNotContain("alert(1)", "q=1", "x=1", "203.0.113");
  }

  @Test
  void cspReportsAreRateLimitedPerAddressAndSizeCapped() throws Exception {
    // The limit is a fixed one-minute window: start well inside a minute so the loop can't span
    // two.
    while (System.currentTimeMillis() % 60_000 > 50_000) Thread.sleep(500);
    long before = cspReports.summary().total();
    for (int i = 0; i < 30; i++) {
      mockMvc.perform(
          post("/api/csp-report")
              .with(remote("198.51.100.9"))
              .contentType(APPLICATION_JSON)
              .content(LEGACY_REPORT));
    }
    assertThat(cspReports.summary().total() - before).isEqualTo(20);

    String huge = "{\"csp-report\":{\"blocked-uri\":\"" + "a".repeat(9000) + "\"}}";
    long beforeHuge = cspReports.summary().total();
    mockMvc
        .perform(
            post("/api/csp-report")
                .with(remote("198.51.100.10"))
                .contentType(APPLICATION_JSON)
                .content(huge))
        .andExpect(r -> assertThat(r.getResponse().getStatus()).isEqualTo(204));
    assertThat(cspReports.summary().total()).isEqualTo(beforeHuge);
  }

  @Test
  void oversizedApiBodiesAreRefusedWith413BeforeAnythingReadsThem() throws Exception {
    String body =
        "{\"email\":\"a@example.com\",\"pad\":\""
            + "x".repeat(RequestBodyLimitFilter.MAX_BYTES)
            + "\"}";
    MvcResult result =
        mockMvc
            .perform(post("/api/auth/login").contentType(APPLICATION_JSON).content(body))
            .andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(413);
  }

  @Test
  void malformedJsonIsA400WithoutParserDetails() throws Exception {
    MvcResult csrf = mockMvc.perform(get("/api/auth/csrf")).andReturn();
    String token =
        csrf.getResponse().getContentAsString().replaceAll(".*\"token\":\"([^\"]+)\".*", "$1");
    String header =
        csrf.getResponse().getContentAsString().replaceAll(".*\"headerName\":\"([^\"]+)\".*", "$1");
    MvcResult result =
        mockMvc
            .perform(
                post("/api/auth/register")
                    .cookie(csrf.getResponse().getCookie("SESSION"))
                    .header(header, token)
                    .contentType(APPLICATION_JSON)
                    .content("{\"email\": [unterminated"))
            .andReturn();
    assertThat(result.getResponse().getStatus()).isEqualTo(400);
    assertThat(result.getResponse().getContentAsString())
        .doesNotContain("Exception", "jackson", "at [Source", "line:");
  }

  private static org.springframework.test.web.servlet.request.RequestPostProcessor remote(
      String address) {
    return request -> {
      request.setRemoteAddr(address);
      return request;
    };
  }
}
