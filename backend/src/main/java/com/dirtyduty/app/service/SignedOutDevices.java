package com.dirtyduty.app.service;

import com.dirtyduty.app.security.SessionCredentials;
import java.util.List;
import java.util.UUID;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * Pushes stop with the sign-in. When an account's other sessions are ended (another password, "Sign
 * out other devices"), every browser's push subscription is paused. One that is still signed in, or
 * signs in again, resumes its own the next time it confirms it ({@link PushSubscriptionService}).
 */
@Component
public class SignedOutDevices {
  private final JdbcTemplate jdbc;

  public SignedOutDevices(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Under the user's row lock. Paused: not active, and not confirmed by its browser since. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void pausePushes(UUID userId) {
    // In the order in which push results are recorded.
    jdbc.query(
        "SELECT id FROM push_subscriptions WHERE user_id=? AND active ORDER BY id FOR NO KEY UPDATE",
        rs -> {},
        userId);
    jdbc.update(
        """
        UPDATE push_subscriptions SET active=FALSE, last_client_confirmed_at=NULL
        WHERE user_id=? AND active=TRUE
        """,
        userId);
  }

  /**
   * For a request that turns pushes on: its session is signed in until the change is saved. Takes
   * turns with a sign-out of the account's devices.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void requireStillSignedIn(UUID userId, String sessionId) {
    Long version =
        jdbc.queryForObject(
            "SELECT credentials_version FROM users WHERE id=? FOR SHARE", Long.class, userId);
    List<Long> stamp =
        jdbc.query(
            """
            SELECT a.attribute_bytes FROM spring_session s
            LEFT JOIN spring_session_attributes a
              ON a.session_primary_id=s.primary_id AND a.attribute_name=?
            WHERE s.session_id=?
            """,
            (rs, row) -> {
              byte[] stored = rs.getBytes(1);
              return SessionCredentials.stampedVersion(
                  stored == null ? null : new DeserializingConverter().convert(stored));
            },
            SessionCredentials.VERSION_ATTRIBUTE,
            sessionId);
    if (stamp.isEmpty() || !stamp.getFirst().equals(version)) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }
  }
}
