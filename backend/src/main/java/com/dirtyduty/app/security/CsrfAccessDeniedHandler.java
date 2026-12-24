package com.dirtyduty.app.security;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Map;
import org.springframework.http.MediaType;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.security.web.access.AccessDeniedHandlerImpl;
import org.springframework.security.web.csrf.CsrfException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Marks a 403 for a missing or outdated CSRF token with a code, so the app can fetch a new token
 * and send the request once more (e.g. a sign-in page left open past its session).
 */
public class CsrfAccessDeniedHandler implements AccessDeniedHandler {
  public static final String CODE = "CSRF_TOKEN_INVALID";

  private final AccessDeniedHandler otherwise = new AccessDeniedHandlerImpl();
  private final JsonMapper jsonMapper;

  public CsrfAccessDeniedHandler(JsonMapper jsonMapper) {
    this.jsonMapper = jsonMapper;
  }

  @Override
  public void handle(
      HttpServletRequest request, HttpServletResponse response, AccessDeniedException exception)
      throws IOException, ServletException {
    if (!(exception instanceof CsrfException)) {
      otherwise.handle(request, response, exception);
      return;
    }
    response.setStatus(HttpServletResponse.SC_FORBIDDEN);
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    jsonMapper.writeValue(
        response.getOutputStream(),
        Map.of("status", HttpServletResponse.SC_FORBIDDEN, "error", "Forbidden", "code", CODE));
  }
}
