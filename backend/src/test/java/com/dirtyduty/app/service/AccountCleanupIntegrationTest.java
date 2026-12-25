package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.repository.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

/** The nightly removal of unfinished Google sign-ups and of accounts the age check refused. */
@SpringBootTest
class AccountCleanupIntegrationTest {
  private static final Instant REFUSED = Instant.parse("2027-03-01T10:00:00Z");

  @Autowired private UnfinishedAccountService unfinished;
  @Autowired private AccountCleanupJob job;
  @Autowired private AuthService authService;
  @Autowired private GoogleIdentityService googleIdentityService;
  @Autowired private UserRepository users;
  @Autowired private JdbcTemplate jdbc;

  private final List<UUID> userIds = new ArrayList<>();
  private final List<UUID> householdIds = new ArrayList<>();

  @AfterEach
  void cleanUp() {
    for (UUID household : householdIds) {
      jdbc.update(
          "DELETE FROM notifications WHERE event_id IN "
              + "(SELECT id FROM notification_events WHERE household_id=?)",
          household);
      jdbc.update("DELETE FROM notification_events WHERE household_id=?", household);
      jdbc.update("DELETE FROM activity_events WHERE household_id=?", household);
      jdbc.update("DELETE FROM household_memberships WHERE household_id=?", household);
      jdbc.update("DELETE FROM households WHERE id=?", household);
    }
    for (UUID user : userIds) {
      jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", user);
      jdbc.update("DELETE FROM users WHERE id=?", user);
    }
  }

  // ---- Unfinished Google sign-ups ---------------------------------------------------------------

  @Test
  void onlyGoogleAccountsThatNeverAcceptedAnythingAreRemovedAfterThirtyDays() {
    User abandoned = googleUser(31);
    User recent = googleUser(29);
    User accepted = googleUser(400);
    // Any earlier version counts, whatever is left of it.
    jdbc.update("UPDATE users SET legal_accepted_at=created_at WHERE id=?", accepted.getId());
    User acceptedVersionOnly = googleUser(400);
    jdbc.update(
        "UPDATE users SET terms_accepted_version='2025-01-01' WHERE id=?",
        acceptedVersionOnly.getId());
    User refused = googleUser(400);
    jdbc.update("UPDATE users SET age_refused_at=NOW() WHERE id=?", refused.getId());
    User formerMember = googleUser(400);
    household(emailUser(), formerMember, "LEFT");
    User creator = googleUser(400);
    UUID created = household(emailUser(), null, null);
    jdbc.update("UPDATE households SET created_by_user_id=? WHERE id=?", creator.getId(), created);
    User notified = googleUser(400);
    jdbc.update(
        """
        INSERT INTO notifications (recipient_user_id, type, category, title, message,
                                   deduplication_key)
        VALUES (?, 'TEST', 'HOUSEHOLD', 'T', 'M', ?)
        """,
        notified.getId(),
        "cleanup-" + UUID.randomUUID());
    User password = emailUser();
    jdbc.update(
        """
        UPDATE users SET created_at=NOW() - INTERVAL '400 days', legal_accepted_at=NULL,
            terms_accepted_version=NULL, privacy_policy_accepted_version=NULL,
            age_confirmed_at=NULL
        WHERE id=?
        """,
        password.getId());
    jdbc.update(
        """
        INSERT INTO spring_session (primary_id, session_id, creation_time, last_access_time,
                                    max_inactive_interval, expiry_time, principal_name)
        VALUES (?, ?, 0, 0, 60, 60000, ?)
        """,
        UUID.randomUUID().toString(),
        UUID.randomUUID().toString(),
        abandoned.getEmail());

    assertThat(unfinished.deleteAbandoned()).isEqualTo(1);
    assertThat(unfinished.deleteAbandoned()).isZero();

    assertThat(users.findById(abandoned.getId())).isEmpty();
    assertThat(count("external_auth_identity WHERE user_id=?", abandoned.getId())).isZero();
    assertThat(count("notification_preferences WHERE user_id=?", abandoned.getId())).isZero();
    assertThat(count("spring_session WHERE principal_name=?", abandoned.getEmail())).isZero();
    for (User kept :
        List.of(
            recent,
            accepted,
            acceptedVersionOnly,
            refused,
            formerMember,
            creator,
            notified,
            password)) {
      assertThat(users.findById(kept.getId())).isPresent();
    }
  }

  // ---- Refused accounts -------------------------------------------------------------------------

  @Test
  void aRefusedAccountIsDeletedAtThirtyDaysAndNotBefore() {
    User owner = emailUser();
    User refused = refusedUser();
    UUID household = household(owner, refused, "ACTIVE");

    assertThat(refusedAccountsAfter(Duration.ofDays(29)).deleteDue()).isZero();
    assertThat(refusedAccountsAfter(Duration.ofDays(30).minusSeconds(1)).deleteDue()).isZero();
    assertThat(status(refused)).isEqualTo("ACTIVE");

    assertThat(refusedAccountsAfter(Duration.ofDays(30)).deleteDue()).isEqualTo(1);
    assertThat(refusedAccountsAfter(Duration.ofDays(31)).deleteDue()).isZero();

    User deleted = users.findById(refused.getId()).orElseThrow();
    assertThat(status(refused)).isEqualTo("DELETED");
    assertThat(deleted.getDisplayName()).isEqualTo("Deleted User");
    assertThat(deleted.getEmail()).isNotEqualTo(refused.getEmail());
    assertThat(deleted.getAgeRefusedAt()).isNull();
    // The normal deletion: out of the household, which goes on.
    assertThat(
            count(
                "household_memberships WHERE status='LEFT' AND user_id=? AND household_id=?",
                refused.getId(),
                household))
        .isEqualTo(1);
    assertThat(status(owner)).isEqualTo("ACTIVE");
  }

  @Test
  void aRefusedOwnerIsNeverDeletedAutomatically() {
    User owner = refusedUser();
    UUID household = household(owner, null, null);
    assertThat(refusedAccountsAfter(Duration.ofDays(400)).deleteDue()).isZero();
    // Nor when they became the owner after being picked.
    assertThat(authService.deleteRefusedAccount(owner.getId(), at(REFUSED))).isFalse();
    assertThat(status(owner)).isEqualTo("ACTIVE");
    assertThat(users.findById(owner.getId()).orElseThrow().getAgeRefusedAt()).isNotNull();
    assertThat(
            count(
                "household_memberships WHERE role='OWNER' AND status='ACTIVE' AND household_id=?",
                household))
        .isEqualTo(1);
  }

  @Test
  void anUndoneRefusalAndAnAcceptedAccountAreLeftAlone() {
    User undone = refusedUser();
    jdbc.update("UPDATE users SET age_refused_at=NULL WHERE id=?", undone.getId());
    User accepted = emailUser();
    jdbc.update(
        "UPDATE users SET created_at=NOW() - INTERVAL '400 days' WHERE id=?", accepted.getId());

    assertThat(authService.deleteRefusedAccount(undone.getId(), at(REFUSED))).isFalse();
    job.run();
    assertThat(refusedAccountsAfter(Duration.ofDays(400)).deleteDue()).isZero();

    assertThat(status(undone)).isEqualTo("ACTIVE");
    assertThat(status(accepted)).isEqualTo("ACTIVE");
  }

  @Test
  void twoRunsAtOnceDeleteARefusedAccountOnce() throws Exception {
    User refused = refusedUser();
    try (var executor = Executors.newFixedThreadPool(2)) {
      var first = executor.submit(() -> refusedAccountsAfter(Duration.ofDays(30)).deleteDue());
      var second = executor.submit(() -> refusedAccountsAfter(Duration.ofDays(30)).deleteDue());
      assertThat(first.get() + second.get()).isEqualTo(1);
    }
    assertThat(status(refused)).isEqualTo("DELETED");
  }

  // ---- What a deletion takes along --------------------------------------------------------------

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void deletingAnAccountRemovesItsVerificationRowAndAgeOutcome(boolean refused) {
    String secret = "Pw-" + UUID.randomUUID();
    User user = emailUser(secret);
    if (refused) {
      jdbc.update(
          "UPDATE users SET age_confirmed_at=NULL, age_refused_at=NOW() WHERE id=?", user.getId());
    }
    // Left behind when linking Google is what verified the address.
    jdbc.update(
        """
        INSERT INTO email_verification (user_id, email, code_hash, issued_at, expires_at,
                                        delivery_state)
        VALUES (?, ?, ?, NOW(), NOW() + INTERVAL '10 minutes', 'SENT')
        """,
        user.getId(),
        user.getEmail(),
        "a".repeat(64));

    authService.deleteAccount(user.getEmail(), secret, user.getEmail(), false);

    assertThat(count("email_verification WHERE user_id=?", user.getId())).isZero();
    User deleted = users.findById(user.getId()).orElseThrow();
    assertThat(deleted.getAgeConfirmedAt()).isNull();
    assertThat(deleted.getAgeRefusedAt()).isNull();
  }

  // ---- Helpers ----------------------------------------------------------------------------------

  private RefusedAccountService refusedAccountsAfter(Duration time) {
    return new RefusedAccountService(
        jdbc, authService, Clock.fixed(REFUSED.plus(time), ZoneOffset.UTC));
  }

  private static OffsetDateTime at(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }

  private User googleUser(int daysOld) {
    String email = "cleanup-" + UUID.randomUUID() + "@example.com";
    googleIdentityService.authenticateVerifiedIdentity(
        "subject-" + UUID.randomUUID(), email, "Google Person", true);
    User user = users.findByEmailIgnoreCase(email).orElseThrow();
    userIds.add(user.getId());
    jdbc.update(
        "UPDATE users SET created_at=NOW() - ? * INTERVAL '1 day' WHERE id=?",
        daysOld,
        user.getId());
    return user;
  }

  private User emailUser() {
    return emailUser("Pw-" + UUID.randomUUID());
  }

  private User emailUser(String secret) {
    String email = "cleanup-" + UUID.randomUUID() + "@example.com";
    userIds.add(authService.register(new RegisterRequest("Cleo Email", email, secret)).userId());
    jdbc.update("UPDATE users SET email_verified_at=NOW() WHERE email=?", email);
    return users.findByEmailIgnoreCase(email).orElseThrow();
  }

  private User refusedUser() {
    User user = emailUser();
    jdbc.update(
        "UPDATE users SET age_confirmed_at=NULL, age_refused_at=? WHERE id=?",
        at(REFUSED),
        user.getId());
    return user;
  }

  private UUID household(User owner, User other, String otherStatus) {
    UUID id = UUID.randomUUID();
    householdIds.add(id);
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id)"
            + " VALUES (?, 'Home', 'UTC', ?)",
        id,
        owner.getId());
    member(id, owner, "OWNER", "ACTIVE");
    if (other != null) member(id, other, "MEMBER", otherStatus);
    return id;
  }

  private void member(UUID household, User user, String role, String status) {
    jdbc.update(
        """
        INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
        VALUES (?, ?, ?, ?, NOW())
        """,
        household,
        user.getId(),
        role,
        status);
  }

  private String status(User user) {
    return jdbc.queryForObject(
        "SELECT account_status FROM users WHERE id=?", String.class, user.getId());
  }

  private long count(String fromWhere, Object... arguments) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM " + fromWhere, Long.class, arguments);
  }
}
