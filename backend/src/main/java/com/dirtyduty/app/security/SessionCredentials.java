package com.dirtyduty.app.security;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.stereotype.Component;

/**
 * Signs a session in and stamps it with the credentials version the sign-in saw. {@link
 * CredentialsVersionFilter} refuses a session whose stamp is no longer the user's current version,
 * so a password change signs out every other session even if deleting them fails. Every sign-in
 * goes through here, which also gives the session its full timeout (signed-out sessions are short).
 */
@Component
public class SessionCredentials {
  /** Session attribute: the user's credentials version when this session was signed in. */
  public static final String VERSION_ATTRIBUTE = "dirtyduty.auth.credentialsVersion";

  private final int signedInTimeoutSeconds;

  public SessionCredentials(@Value("${spring.session.timeout:30d}") Duration signedInTimeout) {
    this.signedInTimeoutSeconds = Math.toIntExact(signedInTimeout.toSeconds());
  }

  /**
   * Saves the authentication in the session (call after the session-fixation strategy) and stamps
   * it. The authentication's principal must come from {@link CustomUserDetailsService}; the session
   * keeps a plain {@link User} instead, so its serialized form stays as before.
   */
  public void signIn(
      Authentication authentication,
      SecurityContextRepository contextRepository,
      HttpServletRequest request,
      HttpServletResponse response) {
    if (!(authentication.getPrincipal() instanceof CredentialsVersionedUser principal)) {
      throw new IllegalStateException("Sign-in without a credentials version");
    }
    User plain =
        new User(
            principal.getUsername(),
            "",
            principal.isEnabled(),
            principal.isAccountNonExpired(),
            principal.isCredentialsNonExpired(),
            principal.isAccountNonLocked(),
            principal.getAuthorities());
    UsernamePasswordAuthenticationToken stored =
        UsernamePasswordAuthenticationToken.authenticated(plain, null, plain.getAuthorities());
    stored.setDetails(authentication.getDetails());

    HttpSession session = request.getSession(true);
    session.setMaxInactiveInterval(signedInTimeoutSeconds);
    session.setAttribute(VERSION_ATTRIBUTE, principal.getCredentialsVersion());
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(stored);
    SecurityContextHolder.setContext(context);
    contextRepository.saveContext(context, request, response);
  }

  /** The session's stamp; a session signed in before stamps existed counts as version 0. */
  public static long stampedVersion(Object attribute) {
    return attribute instanceof Long version ? version : 0L;
  }
}
