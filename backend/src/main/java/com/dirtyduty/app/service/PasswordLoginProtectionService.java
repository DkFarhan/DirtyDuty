package com.dirtyduty.app.service;

import com.dirtyduty.app.exception.LoginTemporarilyThrottledException;
import com.dirtyduty.app.security.ClientIps;
import com.dirtyduty.app.security.PasswordHashingGate;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Locale;
import java.util.function.Supplier;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class PasswordLoginProtectionService {
  private static final int MAX_CONSECUTIVE_FAILURES = 100;

  private final JdbcTemplate jdbc;
  private final byte[] secret;
  private final PasswordHashingGate hashingGate;
  private final TransactionTemplate transactions;

  public PasswordLoginProtectionService(
      JdbcTemplate jdbc,
      @Value("${app.auth.password-reset.rate-limit-hmac-secret:}") String secret,
      PasswordHashingGate hashingGate,
      PlatformTransactionManager transactionManager) {
    this.jdbc = jdbc;
    this.hashingGate = hashingGate;
    // Its own transaction even if the caller has one: a counted failure must outlive a rollback.
    this.transactions = new TransactionTemplate(transactionManager);
    this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.secret = secret.getBytes(StandardCharsets.UTF_8);
    if (this.secret.length < 32) {
      throw new IllegalStateException(
          "AUTH_RATE_LIMIT_HMAC_SECRET must be configured with at least 32 bytes.");
    }
  }

  /**
   * Checks a password for this account from this address, within the failure limits:
   *
   * <ol>
   *   <li>a turn to hash is taken first, so few attempts are ever in progress;
   *   <li>a short transaction refuses the attempt if either limit is reached, or else counts it as
   *       a failure up front. However many arrive together, no more get through than one by one;
   *   <li>the check runs with no transaction and no pooled connection held;
   *   <li>if the password was right, another short transaction clears the account's failures and
   *       takes back the one counted for the address.
   * </ol>
   *
   * <p>The check says a password was wrong with a {@link BadCredentialsException}: the failure then
   * stays counted. After any other exception no password was judged, so the count is taken back.
   *
   * @throws LoginTemporarilyThrottledException when a limit is reached; the check doesn't run
   */
  public <T> T attempt(String email, String sourceIp, Supplier<T> check) {
    return hashingGate.run(
        () -> {
          Reservation reservation = transactions.execute(status -> reserve(email, sourceIp));
          T result;
          try {
            result = check.get();
          } catch (BadCredentialsException wrongPassword) {
            try {
              transactions.executeWithoutResult(status -> keepCounted(reservation));
            } catch (RuntimeException exception) {
              wrongPassword.addSuppressed(exception);
            }
            throw wrongPassword;
          } catch (RuntimeException | Error notJudged) {
            try {
              transactions.executeWithoutResult(
                  status -> {
                    takeBack("ACCOUNT", reservation.accountHash(), reservation.account());
                    takeBack("IP", reservation.ipHash(), reservation.ip());
                  });
            } catch (RuntimeException exception) {
              notJudged.addSuppressed(exception);
            }
            throw notJudged;
          }
          transactions.executeWithoutResult(
              status -> {
                clearAccountFailures(email);
                takeBack("IP", reservation.ipHash(), reservation.ip());
              });
          return result;
        });
  }

  /** What counting one attempt wrote, so exactly that can be taken back. */
  private record Counted(OffsetDateTime windowStartedAt, OffsetDateTime cooldownUntil) {}

  private record Reservation(String accountHash, Counted account, String ipHash, Counted ip) {}

  private Reservation reserve(String email, String sourceIp) {
    long[] lockKeys = {
      admissionLockKey("ACCOUNT", normalizeEmail(email)),
      admissionLockKey("IP", ClientIps.key(sourceIp))
    };
    Arrays.sort(lockKeys);
    for (long lockKey : lockKeys) {
      jdbc.query(
          "SELECT pg_advisory_xact_lock(?)", (resultSet, rowNumber) -> Boolean.TRUE, lockKey);
    }
    assertAllowed(email, sourceIp);
    return countFailure(email, sourceIp);
  }

  /**
   * A right password on the same account may have cleared its failures while this wrong one was
   * still being checked: then this one is counted again.
   */
  private void keepCounted(Reservation reservation) {
    Integer stillThere =
        jdbc.queryForObject(
            """
            SELECT COUNT(*) FROM auth_login_failure
            WHERE scope = 'ACCOUNT' AND subject_hash = ? AND window_started_at = ?
            """,
            Integer.class,
            reservation.accountHash(),
            reservation.account().windowStartedAt());
    if (stillThere == null || stillThere == 0) {
      incrementScopeFailure("ACCOUNT", reservation.accountHash());
    }
  }

  /** Only in the window it was counted in: a cleared or new count never included it. */
  private void takeBack(String scope, String subjectHash, Counted counted) {
    jdbc.update(
        """
        UPDATE auth_login_failure SET
            consecutive_failure_count = GREATEST(consecutive_failure_count - 1, 0),
            window_failure_count = GREATEST(window_failure_count - 1, 0),
            cooldown_until = CASE
                WHEN cooldown_until = CAST(? AS TIMESTAMPTZ) THEN NULL
                ELSE cooldown_until
            END
        WHERE scope = ? AND subject_hash = ? AND window_started_at = ?
        """,
        counted.cooldownUntil(),
        scope,
        subjectHash,
        counted.windowStartedAt());
  }

  public void assertAllowed(String email, String sourceIp) {
    String accountHash = hash("ACCOUNT", normalizeEmail(email));
    String ipHash = hash("IP", ClientIps.key(sourceIp));
    Boolean blocked =
        jdbc.queryForObject(
            """
            SELECT EXISTS (
                SELECT 1
                FROM auth_login_failure
                WHERE cooldown_until > NOW()
                  AND ((scope = 'ACCOUNT' AND subject_hash = ?)
                    OR (scope = 'IP' AND subject_hash = ?))
            )
            """,
            Boolean.class,
            accountHash,
            ipHash);
    if (Boolean.TRUE.equals(blocked)) {
      throw new LoginTemporarilyThrottledException(
          "Too many sign-in attempts. Please wait and try again, or reset your password.");
    }
  }

  /** Counts one failure. */
  void recordFailure(String email, String sourceIp) {
    transactions.executeWithoutResult(status -> countFailure(email, sourceIp));
  }

  private Reservation countFailure(String email, String sourceIp) {
    String accountHash = hash("ACCOUNT", normalizeEmail(email));
    String ipHash = hash("IP", ClientIps.key(sourceIp));
    Counted account = incrementScopeFailure("ACCOUNT", accountHash);
    Counted ip = incrementScopeFailure("IP", ipHash);
    // Old rows of anyone, skipping any that another attempt is using.
    jdbc.update(
        """
        DELETE FROM auth_login_failure WHERE (scope, subject_hash) IN (
            SELECT scope, subject_hash FROM auth_login_failure
            WHERE updated_at < NOW() - INTERVAL '30 days'
            LIMIT 100 FOR UPDATE SKIP LOCKED)
        """);
    return new Reservation(accountHash, account, ipHash, ip);
  }

  public void clearAccountFailures(String email) {
    jdbc.update(
        "DELETE FROM auth_login_failure WHERE scope = 'ACCOUNT' AND subject_hash = ?",
        hash("ACCOUNT", normalizeEmail(email)));
  }

  private Counted incrementScopeFailure(String scope, String subjectHash) {
    return jdbc.queryForObject(
        """
        INSERT INTO auth_login_failure(
            scope, subject_hash, consecutive_failure_count, window_started_at,
            window_failure_count, last_failure_at, cooldown_until, updated_at
        ) VALUES (?, ?, 1, NOW(), 1, NOW(), NULL, NOW())
        ON CONFLICT (scope, subject_hash) DO UPDATE SET
            consecutive_failure_count = CASE
                WHEN auth_login_failure.last_failure_at < NOW() - INTERVAL '24 hours' THEN 1
                ELSE LEAST(auth_login_failure.consecutive_failure_count + 1, ?)
            END,
            window_started_at = CASE
                WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN NOW()
                ELSE auth_login_failure.window_started_at
            END,
            window_failure_count = CASE
                WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN 1
                ELSE auth_login_failure.window_failure_count + 1
            END,
            last_failure_at = NOW(),
            cooldown_until = CASE
                WHEN auth_login_failure.scope = 'ACCOUNT'
                  AND auth_login_failure.last_failure_at >= NOW() - INTERVAL '24 hours'
                  AND auth_login_failure.consecutive_failure_count >= ? - 1
                    THEN NOW() + INTERVAL '24 hours'
                WHEN auth_login_failure.scope = 'ACCOUNT'
                  AND (CASE
                    WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN 1
                    ELSE auth_login_failure.window_failure_count + 1
                  END) >= 20 THEN NOW() + INTERVAL '15 minutes'
                WHEN auth_login_failure.scope = 'ACCOUNT'
                  AND (CASE
                    WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN 1
                    ELSE auth_login_failure.window_failure_count + 1
                  END) >= 15 THEN NOW() + INTERVAL '5 minutes'
                WHEN auth_login_failure.scope = 'ACCOUNT'
                  AND (CASE
                    WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN 1
                    ELSE auth_login_failure.window_failure_count + 1
                  END) >= 10 THEN NOW() + INTERVAL '2 minutes'
                WHEN auth_login_failure.scope = 'ACCOUNT'
                  AND (CASE
                    WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN 1
                    ELSE auth_login_failure.window_failure_count + 1
                  END) >= 5 THEN NOW() + INTERVAL '30 seconds'
                WHEN auth_login_failure.scope = 'IP'
                  AND (CASE
                    WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN 1
                    ELSE auth_login_failure.window_failure_count + 1
                  END) >= 250 THEN NOW() + INTERVAL '15 minutes'
                WHEN auth_login_failure.scope = 'IP'
                  AND (CASE
                    WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN 1
                    ELSE auth_login_failure.window_failure_count + 1
                  END) >= 160 THEN NOW() + INTERVAL '5 minutes'
                WHEN auth_login_failure.scope = 'IP'
                  AND (CASE
                    WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN 1
                    ELSE auth_login_failure.window_failure_count + 1
                  END) >= 100 THEN NOW() + INTERVAL '2 minutes'
                WHEN auth_login_failure.scope = 'IP'
                  AND (CASE
                    WHEN auth_login_failure.window_started_at < NOW() - INTERVAL '15 minutes' THEN 1
                    ELSE auth_login_failure.window_failure_count + 1
                  END) >= 60 THEN NOW() + INTERVAL '30 seconds'
                ELSE NULL
            END,
            updated_at = NOW()
        RETURNING window_started_at, cooldown_until
        """,
        (rs, row) ->
            new Counted(
                rs.getObject("window_started_at", OffsetDateTime.class),
                rs.getObject("cooldown_until", OffsetDateTime.class)),
        scope,
        subjectHash,
        MAX_CONSECUTIVE_FAILURES,
        MAX_CONSECUTIVE_FAILURES);
  }

  private String normalizeEmail(String email) {
    return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
  }

  private String hash(String scope, String value) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      return HexFormat.of()
          .formatHex(mac.doFinal((scope + ":" + value).getBytes(StandardCharsets.UTF_8)));
    } catch (GeneralSecurityException exception) {
      throw new IllegalStateException("Unable to hash authentication rate-limit key.", exception);
    }
  }

  private long admissionLockKey(String scope, String value) {
    return Long.parseUnsignedLong(hash("ADMISSION_" + scope, value).substring(0, 16), 16);
  }
}
