package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.repository.UserRepository;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.Session;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/**
 * B2: confirming a password reset holds one database connection at a time, in order: the rate
 * limiter (its own REQUIRES_NEW transaction), a read-only check of the link, signing out the
 * account's sessions (Spring Session's own transaction), the reset transaction, then signing out
 * once more. Nothing runs inside a transaction that would need a second pooled connection.
 */
class PasswordResetConfirmConnectionTest {
  private final List<String> calls = new ArrayList<>();
  private boolean inResetTransaction;

  /** Records when a transaction is open, and whether it is the read-only check. */
  private final PlatformTransactionManager transactions =
      new PlatformTransactionManager() {
        @Override
        public TransactionStatus getTransaction(TransactionDefinition definition) {
          inResetTransaction = true;
          calls.add(definition.isReadOnly() ? "begin read-only" : "begin");
          return new SimpleTransactionStatus(true);
        }

        @Override
        public void commit(TransactionStatus status) {
          inResetTransaction = false;
          calls.add("commit");
        }

        @Override
        public void rollback(TransactionStatus status) {
          inResetTransaction = false;
          calls.add("rollback");
        }
      };

  @Test
  @SuppressWarnings("unchecked")
  void eachStepRunsOnItsOwnAndSessionsAreSignedOutBeforeAndAfterTheReset() {
    UUID userId = UUID.randomUUID();
    String email = "reset-" + userId + "@example.test";
    User user = mock(User.class);
    when(user.getAccountStatus()).thenReturn(AccountStatus.ACTIVE);
    when(user.getEmail()).thenReturn(email);

    UserRepository users = mock(UserRepository.class);
    when(users.findById(userId)).thenReturn(Optional.of(user));
    when(users.findByIdForUpdate(userId)).thenReturn(Optional.of(user));
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    when(jdbc.queryForObject(anyString(), eq(UUID.class), any(Object[].class)))
        .thenAnswer(
            invocation -> {
              calls.add("query in tx=" + inResetTransaction);
              return userId;
            });
    PasswordEncoder encoder = mock(PasswordEncoder.class);
    when(encoder.encode(anyString())).thenReturn("encoded");

    PersistentAuthRateLimiter limiter = mock(PersistentAuthRateLimiter.class);
    when(limiter.allow(anyString(), anyString(), anyInt(), any(Duration.class)))
        .thenAnswer(
            invocation -> {
              calls.add("limiter in tx=" + inResetTransaction);
              return true;
            });
    FindByIndexNameSessionRepository<Session> sessions =
        mock(FindByIndexNameSessionRepository.class);
    when(sessions.findByPrincipalName(email))
        .thenAnswer(
            invocation -> {
              calls.add("sign-out in tx=" + inResetTransaction);
              return Map.of();
            });

    PasswordResetService service =
        new PasswordResetService(
            users,
            jdbc,
            encoder,
            mock(ApplicationEventPublisher.class),
            limiter,
            mock(PasswordLoginProtectionService.class),
            mock(SignedOutDevices.class),
            sessions,
            transactions,
            true,
            false,
            Duration.ofMinutes(30),
            3,
            5,
            10);

    // Generated per run: no credential-like literals in the source.
    String token = "t".repeat(11) + UUID.randomUUID().toString().replace("-", "");
    String newSecret = "Pw-" + UUID.randomUUID();
    assertThat(service.confirm(token, newSecret, "203.0.113.7")).isTrue();

    assertThat(calls)
        .containsExactly(
            "limiter in tx=false",
            "begin read-only",
            "query in tx=true",
            "commit",
            "sign-out in tx=false",
            "begin",
            "query in tx=true",
            "query in tx=true",
            "commit",
            "sign-out in tx=false");
  }
}
