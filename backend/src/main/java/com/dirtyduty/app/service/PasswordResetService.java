package com.dirtyduty.app.service;

import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.exception.PasswordResetRateLimitedException;
import com.dirtyduty.app.exception.PasswordResetSamePasswordException;
import com.dirtyduty.app.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PasswordResetService {
  private static final Logger log = LoggerFactory.getLogger(PasswordResetService.class);
  private static final SecureRandom SECURE_RANDOM = new SecureRandom();
  private static final Duration RATE_WINDOW = Duration.ofMinutes(15);
  private static final Duration DAY = Duration.ofDays(1);

  /** Links one address may ask for in a day, for one account. */
  private static final int DAILY_LIMIT_PER_ADDRESS = 10;

  private static final String GENERIC_RESPONSE =
      "If your account is eligible for recovery, we'll send instructions to your email.";

  private final UserRepository userRepository;
  private final JdbcTemplate jdbc;
  private final PasswordEncoder passwordEncoder;
  private final ApplicationEventPublisher events;
  private final PersistentAuthRateLimiter rateLimiter;
  private final PasswordLoginProtectionService loginProtection;
  private final SignedOutDevices signedOutDevices;
  private final FindByIndexNameSessionRepository<? extends Session> sessions;
  private final boolean enabled;
  private final boolean emailVerificationEnabled;
  private final Duration ttl;
  private final int emailLimit;
  private final int ipLimit;
  private final int confirmIpLimit;
  private final TransactionTemplate transaction;
  private final TransactionTemplate readOnly;

  public PasswordResetService(
      UserRepository userRepository,
      JdbcTemplate jdbc,
      PasswordEncoder passwordEncoder,
      ApplicationEventPublisher events,
      PersistentAuthRateLimiter rateLimiter,
      PasswordLoginProtectionService loginProtection,
      SignedOutDevices signedOutDevices,
      FindByIndexNameSessionRepository<? extends Session> sessions,
      PlatformTransactionManager transactionManager,
      @Value("${app.auth.password-reset.enabled:false}") boolean enabled,
      @Value("${app.auth.email-verification.enabled:false}") boolean emailVerificationEnabled,
      @Value("${app.auth.password-reset.token-ttl:30m}") Duration ttl,
      @Value("${app.auth.password-reset.request-email-limit:3}") int emailLimit,
      @Value("${app.auth.password-reset.request-ip-limit:5}") int ipLimit,
      @Value("${app.auth.password-reset.confirm-ip-limit:10}") int confirmIpLimit) {
    this.userRepository = userRepository;
    this.jdbc = jdbc;
    this.passwordEncoder = passwordEncoder;
    this.events = events;
    this.rateLimiter = rateLimiter;
    this.loginProtection = loginProtection;
    this.signedOutDevices = signedOutDevices;
    this.sessions = sessions;
    this.enabled = enabled;
    this.emailVerificationEnabled = emailVerificationEnabled;
    this.ttl = ttl;
    this.emailLimit = emailLimit;
    this.ipLimit = ipLimit;
    this.confirmIpLimit = confirmIpLimit;
    this.transaction = new TransactionTemplate(transactionManager);
    this.readOnly = new TransactionTemplate(transactionManager);
    this.readOnly.setReadOnly(true);
  }

  /** The limiter counts in transactions of its own, before this one takes a connection. */
  public String request(String submittedEmail, String sourceIp) {
    if (!enabled) return GENERIC_RESPONSE;
    String email = submittedEmail == null ? "" : submittedEmail.trim().toLowerCase(Locale.ROOT);
    boolean ipAllowed = rateLimiter.allow("RESET_IP", sourceIp, ipLimit, RATE_WINDOW);
    boolean emailAllowed = rateLimiter.allow("RESET_EMAIL", email, emailLimit, RATE_WINDOW);
    // By the day, counted for the account and the address together.
    boolean pairAllowed =
        ipAllowed
            && emailAllowed
            && rateLimiter.allow(
                "RESET_EMAIL_IP_DAILY", email + "|" + sourceIp, DAILY_LIMIT_PER_ADDRESS, DAY);
    if (!ipAllowed || !emailAllowed || !pairAllowed || email.isBlank()) {
      return GENERIC_RESPONSE;
    }
    transaction.executeWithoutResult(status -> issueToken(email));
    return GENERIC_RESPONSE;
  }

  private void issueToken(String email) {
    User user = userRepository.findByEmailIgnoreCaseForUpdate(email).orElse(null);
    if (user == null
        || user.getAccountStatus() != AccountStatus.ACTIVE
        || (emailVerificationEnabled && user.getEmailVerifiedAt() == null)) {
      return;
    }

    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    jdbc.update(
        "UPDATE password_reset_token SET used_at = ? WHERE user_id = ? AND used_at IS NULL",
        now,
        user.getId());
    byte[] bytes = new byte[32];
    SECURE_RANDOM.nextBytes(bytes);
    String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    jdbc.update(
        """
        INSERT INTO password_reset_token(user_id, token_hash, created_at, expires_at)
        VALUES (?, ?, ?, ?)
        """,
        user.getId(),
        tokenHash(token),
        now,
        now.plus(ttl));

    events.publishEvent(
        new PasswordResetEmailRequestedEvent(user.getEmail(), token, ttl, tokenHash(token)));
  }

  /**
   * Whether a reset link can still be used, without using it up. Same lookup (by hash) and the same
   * per-IP limit as {@link #confirm}, so it can't be used to probe tokens any faster than confirm.
   *
   * <p>No transaction: it is one SELECT, and the limiter's own REQUIRES_NEW transaction mustn't
   * hold a second pooled connection on an unauthenticated endpoint.
   *
   * @return null when the caller is rate limited, otherwise whether the token is usable
   */
  public Boolean check(String token, String sourceIp) {
    if (!enabled || token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
      return false;
    }
    if (!rateLimiter.allow("RESET_CONFIRM_IP", sourceIp, confirmIpLimit, RATE_WINDOW)) {
      return null;
    }
    Integer usable =
        jdbc.queryForObject(
            """
            SELECT COUNT(*)
            FROM password_reset_token t
            JOIN users u ON u.id = t.user_id
            WHERE t.token_hash = ?
              AND t.used_at IS NULL
              AND t.expires_at > NOW()
              AND u.account_status = 'ACTIVE'
              AND (? = FALSE OR u.email_verified_at IS NOT NULL)
            """,
            Integer.class,
            tokenHash(token),
            emailVerificationEnabled);
    return usable != null && usable > 0;
  }

  /**
   * Fails safe, one database connection at a time on this unauthenticated endpoint:
   *
   * <ol>
   *   <li>the rate limiter commits its own short transaction;
   *   <li>the link is checked read-only (usable, active account, verified email when required, not
   *       the current password); an invalid link changes nothing;
   *   <li>the account's sessions are signed out (Spring Session's own transaction). If that fails
   *       it throws: nothing else has changed and the link still works, so the person can retry;
   *   <li>the reset transaction checks the link again under the row lock (it may have been used
   *       meanwhile), sets the password, bumps the credentials version and uses up the account's
   *       links. If it no longer validates, the person has only been signed out, which is safe;
   *   <li>after it commits, sessions are signed out once more, best effort, for anyone who signed
   *       in between 3 and 4. A failure there is logged; the password stays changed, and such a
   *       session is still refused on its next request because its credentials version is stale.
   * </ol>
   *
   * <p>A link for an account whose email is no longer verified is used up (as before) and changes
   * nothing else.
   *
   * @return whether the password was changed (false: the link is invalid or expired)
   * @throws PasswordResetRateLimitedException when this address is rate limited; the link isn't
   *     looked at, so it may still be good
   */
  public boolean confirm(String token, String newPassword, String sourceIp) {
    if (!enabled || token == null || !token.matches("[A-Za-z0-9_-]{43}")) {
      return false;
    }
    if (!rateLimiter.allow("RESET_CONFIRM_IP", sourceIp, confirmIpLimit, RATE_WINDOW)) {
      throw new PasswordResetRateLimitedException();
    }
    if (newPassword == null || newPassword.length() < 12 || newPassword.length() > 128) {
      return false;
    }
    Reset reset = tryReset(token, newPassword);
    // The password was changed between the look and the lock: compare with the new one, once.
    if (reset == Reset.PASSWORD_CHANGED_MEANWHILE) reset = tryReset(token, newPassword);
    return reset == Reset.DONE;
  }

  private enum Reset {
    DONE,
    INVALID_LINK,
    PASSWORD_CHANGED_MEANWHILE
  }

  private Reset tryReset(String token, String newPassword) {
    LinkCheck check = readOnly.execute(status -> checkLink(token));
    if (check == null) {
      return Reset.INVALID_LINK;
    }
    if (check.unverified()) {
      transaction.executeWithoutResult(status -> useUpLink(token, check.userId()));
      return Reset.INVALID_LINK;
    }
    // Outside the transactions: hashing shouldn't hold a pooled connection.
    if (check.passwordHash() != null
        && passwordEncoder.matches(newPassword, check.passwordHash())) {
      throw new PasswordResetSamePasswordException();
    }
    String newHash = passwordEncoder.encode(newPassword);
    invalidateSessions(check.email());
    Reset reset =
        transaction.execute(status -> resetPassword(token, newHash, check.passwordHash()));
    if (reset != Reset.DONE) {
      return reset;
    }
    try {
      invalidateSessions(check.email());
    } catch (RuntimeException exception) {
      // No email or link here: sessions were already signed out before the change.
      log.warn(
          "Signing out sessions again after a password reset failed ({}); the password was"
              + " changed and earlier sessions were signed out before it.",
          exception.getClass().getSimpleName());
    }
    return Reset.DONE;
  }

  /** What the read-only check found: the account to sign out, or an unverified one. */
  private record LinkCheck(UUID userId, String email, String passwordHash, boolean unverified) {}

  /**
   * The checks the reset makes, without locking or changing anything (the same-password check runs
   * after it, outside the transaction). Null: invalid link.
   */
  private LinkCheck checkLink(String token) {
    UUID userId;
    try {
      userId =
          jdbc.queryForObject(
              """
              SELECT user_id
              FROM password_reset_token
              WHERE token_hash = ?
                AND used_at IS NULL
                AND expires_at > NOW()
              """,
              UUID.class,
              tokenHash(token));
    } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
      return null;
    }
    User user =
        userRepository
            .findById(userId)
            .filter(found -> found.getAccountStatus() == AccountStatus.ACTIVE)
            .orElse(null);
    if (user == null) {
      return null;
    }
    if (emailVerificationEnabled && user.getEmailVerifiedAt() == null) {
      return new LinkCheck(userId, null, null, true);
    }
    return new LinkCheck(userId, user.getEmail(), user.getPasswordHash(), false);
  }

  private void useUpLink(String token, UUID userId) {
    jdbc.update(
        """
        UPDATE password_reset_token
        SET used_at = NOW()
        WHERE token_hash = ? AND user_id = ? AND used_at IS NULL
        """,
        tokenHash(token),
        userId);
  }

  /**
   * The reset itself, in the caller's transaction. {@code comparedHash} is the password hash the
   * new password was already found to differ from.
   */
  private Reset resetPassword(String token, String newHash, String comparedHash) {
    UUID userId;
    try {
      userId =
          jdbc.queryForObject(
              """
              SELECT user_id
              FROM password_reset_token
              WHERE token_hash = ?
                AND used_at IS NULL
                AND expires_at > NOW()
              """,
              UUID.class,
              tokenHash(token));
    } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
      return Reset.INVALID_LINK;
    }

    User user =
        userRepository
            .findByIdForUpdate(userId)
            .filter(found -> found.getAccountStatus() == AccountStatus.ACTIVE)
            .orElse(null);
    if (user == null) return Reset.INVALID_LINK;
    if (emailVerificationEnabled && user.getEmailVerifiedAt() == null) {
      useUpLink(token, userId);
      return Reset.INVALID_LINK;
    }

    if (!Objects.equals(user.getPasswordHash(), comparedHash)) {
      return Reset.PASSWORD_CHANGED_MEANWHILE;
    }

    try {
      jdbc.queryForObject(
          """
          UPDATE password_reset_token
          SET used_at = NOW()
          WHERE token_hash = ?
            AND user_id = ?
            AND used_at IS NULL
            AND expires_at > NOW()
          RETURNING user_id
          """,
          UUID.class,
          tokenHash(token),
          userId);
    } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
      return Reset.INVALID_LINK;
    }

    user.setPasswordHash(newHash);
    userRepository.saveAndFlush(user);
    // Signs out every session stamped before this commits, even if the sign-outs in confirm fail.
    userRepository.bumpCredentialsVersion(userId);
    loginProtection.clearAccountFailures(user.getEmail());
    signedOutDevices.pausePushes(userId);
    jdbc.update(
        "UPDATE password_reset_token SET used_at = COALESCE(used_at, NOW()) WHERE user_id = ?",
        userId);
    events.publishEvent(
        new AccountSecurityNotice(user.getEmail(), AccountSecurityNotice.Kind.PASSWORD_RESET));
    return Reset.DONE;
  }

  public String genericResponse() {
    return GENERIC_RESPONSE;
  }

  private void invalidateSessions(String principalName) {
    sessions.findByPrincipalName(principalName).keySet().forEach(sessions::deleteById);
  }

  private String tokenHash(String token) {
    try {
      return java.util.HexFormat.of()
          .formatHex(
              MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.NoSuchAlgorithmException exception) {
      throw new IllegalStateException("SHA-256 is unavailable.", exception);
    }
  }
}
