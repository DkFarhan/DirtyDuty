package com.dirtyduty.app.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;

/**
 * Session-backed CSRF tokens, where only GET /api/auth/csrf may start a session for one. Any other
 * request without a session is checked against a token it can't have (and so refused) without
 * storing anything.
 */
public class CsrfEndpointTokenRepository implements CsrfTokenRepository {
  static final String PATH = "/api/auth/csrf";

  private final HttpSessionCsrfTokenRepository delegate = new HttpSessionCsrfTokenRepository();

  @Override
  public CsrfToken generateToken(HttpServletRequest request) {
    return delegate.generateToken(request);
  }

  @Override
  public void saveToken(CsrfToken token, HttpServletRequest request, HttpServletResponse response) {
    if (token != null
        && request.getSession(false) == null
        && !("GET".equals(request.getMethod()) && PATH.equals(RequestPaths.of(request)))) {
      return;
    }
    delegate.saveToken(token, request, response);
  }

  @Override
  public CsrfToken loadToken(HttpServletRequest request) {
    return delegate.loadToken(request);
  }
}
