package com.dirtyduty.app.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;
import tools.jackson.databind.json.JsonMapper;

/**
 * Applies {@link SignedOutRequestLimits} before a session is started. Signed-in people already have
 * a session, so they aren't counted.
 */
public class SignedOutRequestLimitFilter extends OncePerRequestFilter {
  /** Everything Spring Security starts a Google sign-in for. */
  public static final String OAUTH_START_PATH = "/api/auth/oauth2/authorization";

  private final SignedOutRequestLimits limits;
  private final JsonMapper jsonMapper;
  private final String appBaseUrl;

  public SignedOutRequestLimitFilter(
      SignedOutRequestLimits limits, JsonMapper jsonMapper, String appBaseUrl) {
    this.limits = limits;
    this.jsonMapper = jsonMapper;
    this.appBaseUrl = appBaseUrl;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    String path = RequestPaths.of(request);
    boolean csrf = path.equals(CsrfEndpointTokenRepository.PATH);
    boolean oauthStart = path.startsWith(OAUTH_START_PATH + "/");
    if ((!csrf && !oauthStart) || request.getMethod().equals("OPTIONS") || isSignedIn()) {
      filterChain.doFilter(request, response);
      return;
    }
    String clientIp = ClientIps.of(request);
    if (csrf ? limits.allowCsrf(clientIp) : limits.allowOauthStart(clientIp)) {
      filterChain.doFilter(request, response);
      return;
    }
    SecurityEvents.rateLimited(csrf ? "csrf" : "oauth-start");
    if (oauthStart) {
      // A page load, not an API call: back to the app, which says sign-in didn't complete.
      response.sendRedirect(appBaseUrl + "/?auth=google-error");
      return;
    }
    response.setStatus(429);
    response.setHeader("Retry-After", "60");
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    jsonMapper.writeValue(
        response.getOutputStream(),
        Map.of(
            "status",
            429,
            "error",
            "Too Many Requests",
            "message",
            "Too many requests. Wait a minute and try again."));
  }

  private static boolean isSignedIn() {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    return authentication != null
        && authentication.isAuthenticated()
        && !(authentication instanceof AnonymousAuthenticationToken);
  }
}
