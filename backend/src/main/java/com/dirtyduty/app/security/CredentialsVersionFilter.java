package com.dirtyduty.app.security;

import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.repository.UserSessionState;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Refuses a session signed in before the account's latest password change: every authenticated
 * request compares the session's stamp ({@link SessionCredentials}) with the user's current
 * credentials version. On a mismatch, or when the account is gone, the session is invalidated and
 * the request continues as anonymous, so it is answered exactly as for an expired session (401 on
 * an authenticated route).
 *
 * <p>This is the request's one user-row read: the result is left in {@link #STATE_ATTRIBUTE} for
 * {@link EmailVerificationFilter}. Registered before {@link LegalAcceptanceFilter}, so a stale
 * session never gets a 403 for something else first.
 */
public class CredentialsVersionFilter extends OncePerRequestFilter {
  /** Request attribute: the {@link UserSessionState} read for a session that passed. */
  public static final String STATE_ATTRIBUTE = CredentialsVersionFilter.class.getName() + ".state";

  private static final Logger log = LoggerFactory.getLogger(CredentialsVersionFilter.class);

  private final UserRepository users;

  private final SessionRepository<? extends Session> sessions;

  public CredentialsVersionFilter(
      UserRepository users, SessionRepository<? extends Session> sessions) {
    this.users = users;
    this.sessions = sessions;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
      throws ServletException, IOException {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    // Every authenticated request, not only paths that look like /api/: a raw-URI test is skipped
    // by an encoded path (/%61pi/...) that still reaches the controller. Fails closed.
    if (request.getMethod().equals("OPTIONS")
        || authentication == null
        || authentication instanceof AnonymousAuthenticationToken
        || !authentication.isAuthenticated()) {
      filterChain.doFilter(request, response);
      return;
    }

    Optional<UserSessionState> state = users.findSessionStateByEmail(authentication.getName());
    HttpSession session = request.getSession(false);
    long stamped =
        session == null
            ? 0L
            : SessionCredentials.stampedVersion(
                session.getAttribute(SessionCredentials.VERSION_ATTRIBUTE));
    if (state.isEmpty()
        || (state.get().credentialsVersion() != stamped
            && !restampedMeanwhile(session, authentication.getName()))) {
      signOut(request, session);
    } else {
      request.setAttribute(STATE_ATTRIBUTE, state.get());
    }
    filterChain.doFilter(request, response);
  }

  /**
   * "Sign out other devices" raises the version and re-stamps the session that asked, in one
   * transaction. A request of that same session that was loaded just before still carries the old
   * stamp, so a mismatch is checked again against the stored session. The two reads aren't one
   * snapshot (another re-stamp can land between them), hence a few tries.
   */
  private boolean restampedMeanwhile(HttpSession session, String email) {
    if (session == null) return false;
    for (int attempt = 0; attempt < 3; attempt++) {
      Session stored = sessions.findById(session.getId());
      if (stored == null) return false;
      long stamped =
          SessionCredentials.stampedVersion(
              stored.getAttribute(SessionCredentials.VERSION_ATTRIBUTE));
      Optional<UserSessionState> state = users.findSessionStateByEmail(email);
      if (state.isEmpty()) return false;
      if (state.get().credentialsVersion() == stamped) return true;
    }
    return false;
  }

  private void signOut(HttpServletRequest request, HttpSession session) {
    SecurityContextHolder.clearContext();
    if (session != null) {
      try {
        session.invalidate();
      } catch (IllegalStateException alreadyInvalidated) {
        // Nothing left to sign out.
      } catch (RuntimeException exception) {
        // The stamp stays stale, so the session is refused again on its next request.
        log.warn(
            "Invalidating a session with a stale credentials version failed ({}); it was refused.",
            exception.getClass().getSimpleName());
      }
    }
    // As AnonymousAuthenticationFilter would have left a request with no session.
    SecurityContext anonymous = SecurityContextHolder.createEmptyContext();
    anonymous.setAuthentication(
        new AnonymousAuthenticationToken(
            "credentials-version",
            "anonymousUser",
            AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
    SecurityContextHolder.setContext(anonymous);
  }
}
