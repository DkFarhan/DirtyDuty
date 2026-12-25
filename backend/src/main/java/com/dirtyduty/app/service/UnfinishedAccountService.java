package com.dirtyduty.app.service;

import com.dirtyduty.app.analytics.ProductEvents;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Removes accounts whose sign-up was never finished: no version of the terms was ever accepted, no
 * household was ever joined or created, and nothing else was done. Google makes the account before
 * the terms and the age question are shown, so someone can stop there. (Email sign-ups that never
 * verified are {@link EmailVerificationService}'s.)
 */
@Service
public class UnfinishedAccountService {
  static final Duration KEPT = Duration.ofDays(30);

  /** On the users row {@code u}. Any acceptance, however old, keeps the account. */
  private static final String UNFINISHED =
      """
      u.account_status='ACTIVE'
      AND u.legal_accepted_at IS NULL
      AND u.terms_accepted_version IS NULL
      AND u.privacy_policy_accepted_version IS NULL
      AND u.age_confirmed_at IS NULL
      AND u.age_refused_at IS NULL
      AND NOT EXISTS (SELECT 1 FROM household_memberships m WHERE m.user_id=u.id)
      AND NOT EXISTS (SELECT 1 FROM households h WHERE h.created_by_user_id=u.id)
      AND NOT EXISTS (SELECT 1 FROM notifications n WHERE n.recipient_user_id=u.id)
      AND NOT EXISTS (SELECT 1 FROM notification_events e
                      WHERE e.actor_user_id=u.id OR e.subject_user_id=u.id)
      AND NOT EXISTS (SELECT 1 FROM push_subscriptions p WHERE p.user_id=u.id)
      """;

  private static final String GOOGLE_ONLY =
      """
      u.password_hash IS NULL
      AND EXISTS (SELECT 1 FROM external_auth_identity x
                  WHERE x.user_id=u.id AND x.provider='GOOGLE')
      """;

  private final JdbcTemplate jdbc;
  private final ProductEvents productEvents;
  private final TransactionTemplate transactions;
  private final Clock clock;

  public UnfinishedAccountService(
      JdbcTemplate jdbc,
      ProductEvents productEvents,
      PlatformTransactionManager transactionManager,
      Clock clock) {
    this.jdbc = jdbc;
    this.productEvents = productEvents;
    this.transactions = new TransactionTemplate(transactionManager);
    this.clock = clock;
  }

  /**
   * Deletes the account completely, sessions included, if it is unfinished. The caller holds the
   * user row, so nobody can accept the terms meanwhile. False (and nothing changed) otherwise.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean deleteIfUnfinished(UUID userId) {
    Boolean unfinished =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM users u WHERE u.id=? AND " + UNFINISHED + ")",
            Boolean.class,
            userId);
    if (!Boolean.TRUE.equals(unfinished)) {
      return false;
    }
    // Sessions have no foreign key; the identity, preferences and codes go with the user row.
    jdbc.update(
        """
        DELETE FROM spring_session s USING users u
        WHERE u.id=? AND LOWER(s.principal_name)=LOWER(u.email)
        """,
        userId);
    productEvents.forgetUser(userId);
    jdbc.update("DELETE FROM users WHERE id=?", userId);
    return true;
  }

  /**
   * Nightly: unfinished Google accounts more than 30 days old, each in its own short transaction.
   * The row is locked first and everything is checked again under the lock, so someone finishing
   * right now either keeps the account or finds it gone. Returns how many were deleted; one that
   * fails is tried again the next night, and the first failure is thrown once the rest are done.
   */
  public int deleteAbandoned() {
    OffsetDateTime cutoff = OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
    OffsetDateTime createdBefore = cutoff.minus(KEPT);
    List<UUID> candidates =
        jdbc.queryForList(
            "SELECT u.id FROM users u WHERE u.created_at < ? AND "
                + GOOGLE_ONLY
                + " AND "
                + UNFINISHED
                + " ORDER BY u.id",
            UUID.class,
            createdBefore);
    int deleted = 0;
    RuntimeException failure = null;
    for (UUID userId : candidates) {
      try {
        if (deleteIfStillAbandoned(userId)) deleted++;
      } catch (RuntimeException exception) {
        if (failure == null) failure = exception;
      }
    }
    if (failure != null) throw failure;
    return deleted;
  }

  private boolean deleteIfStillAbandoned(UUID userId) {
    return Boolean.TRUE.equals(
        transactions.execute(
            status -> {
              List<UUID> locked =
                  jdbc.queryForList(
                      "SELECT u.id FROM users u WHERE u.id=? FOR UPDATE", UUID.class, userId);
              return !locked.isEmpty() && isGoogleOnly(userId) && deleteIfUnfinished(userId);
            }));
  }

  private boolean isGoogleOnly(UUID userId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM users u WHERE u.id=? AND " + GOOGLE_ONLY + ")",
            Boolean.class,
            userId));
  }
}
