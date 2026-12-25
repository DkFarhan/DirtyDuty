package com.dirtyduty.app.service;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * Deletes existing accounts 30 days after the age check refused them, through the normal account
 * deletion, so their households stay consistent. An account that owns a household is left alone:
 * the operator is emailed about those (see OpsAlerts).
 */
@Service
public class RefusedAccountService {
  public static final Duration KEPT = Duration.ofDays(30);

  private final JdbcTemplate jdbc;
  private final AuthService authService;
  private final Clock clock;

  public RefusedAccountService(JdbcTemplate jdbc, AuthService authService, Clock clock) {
    this.jdbc = jdbc;
    this.authService = authService;
    this.clock = clock;
  }

  /**
   * Returns how many were deleted. Each is its own transaction; one that fails is tried again the
   * next night, and the first failure is thrown once the rest are done.
   */
  public int deleteDue() {
    OffsetDateTime refusedBy =
        OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC).minus(KEPT);
    List<UUID> due =
        jdbc.queryForList(
            """
            SELECT u.id FROM users u
            WHERE u.account_status='ACTIVE' AND u.age_refused_at <= ?
              AND NOT EXISTS (SELECT 1 FROM household_memberships m
                              WHERE m.user_id=u.id AND m.status='ACTIVE' AND m.role='OWNER')
            ORDER BY u.id
            """,
            UUID.class,
            refusedBy);
    int deleted = 0;
    RuntimeException failure = null;
    for (UUID userId : due) {
      try {
        if (authService.deleteRefusedAccount(userId, refusedBy)) deleted++;
      } catch (RuntimeException exception) {
        if (failure == null) failure = exception;
      }
    }
    if (failure != null) throw failure;
    return deleted;
  }
}
