package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

class SignedOutRequestLimitFilterTest {
  private final Clock clock = Clock.fixed(Instant.ofEpochMilli(1_800_000_000_000L), ZoneOffset.UTC);
  private final SignedOutRequestLimitFilter filter =
      new SignedOutRequestLimitFilter(
          new SignedOutRequestLimits(2, 1, clock),
          JsonMapper.builder().build(),
          "https://dirtyduty.test");

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  private MockHttpServletResponse get(String path, String ip) throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
    request.setRemoteAddr(ip);
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(request, response, new MockFilterChain());
    return response;
  }

  @Test
  void csrfIsLimitedPerAddressForSignedOutCallersOnly() throws Exception {
    assertThat(get("/api/auth/csrf", "2001:db8::1").getStatus()).isEqualTo(200);
    assertThat(get("/api/auth/csrf", "2001:db8::2").getStatus()).isEqualTo(200);
    MockHttpServletResponse refused = get("/api/auth/csrf", "2001:db8::3");
    assertThat(refused.getStatus()).isEqualTo(429);
    assertThat(refused.getHeader("Retry-After")).isEqualTo("60");

    assertThat(get("/api/auth/csrf", "203.0.113.7").getStatus()).isEqualTo(200);
    assertThat(get("/api/auth/providers", "2001:db8::3").getStatus()).isEqualTo(200);
    SecurityContextHolder.getContext()
        .setAuthentication(UsernamePasswordAuthenticationToken.authenticated("ana", null, null));
    assertThat(get("/api/auth/csrf", "2001:db8::3").getStatus()).isEqualTo(200);
  }

  @Test
  void anOauthStartOverTheLimitGoesBackToTheApp() throws Exception {
    String start = SignedOutRequestLimitFilter.OAUTH_START_PATH + "/google";
    assertThat(get(start, "203.0.113.7").getStatus()).isEqualTo(200);
    assertThat(get(start, "203.0.113.7").getRedirectedUrl())
        .isEqualTo("https://dirtyduty.test/?auth=google-error");
    MockHttpServletRequest options = new MockHttpServletRequest("OPTIONS", start);
    options.setRemoteAddr("203.0.113.7");
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(options, response, new MockFilterChain());
    assertThat(response.getRedirectedUrl()).isNotNull();
  }
}
