package com.dirtyduty.app.service;

import com.dirtyduty.app.analytics.ProductEvents;
import com.dirtyduty.app.dto.auth.OwnedHouseholdResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.dto.auth.RegisterResponse;
import com.dirtyduty.app.entity.HouseholdMembership;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.entity.enums.HouseholdRole;
import com.dirtyduty.app.entity.enums.MembershipStatus;
import com.dirtyduty.app.exception.AccountDeletionConflictException;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.EmailVerificationRateLimitException;
import com.dirtyduty.app.exception.InvalidCredentialsException;
import com.dirtyduty.app.repository.HouseholdMembershipRepository;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.security.SessionCredentials;
import jakarta.persistence.EntityManager;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Consumer;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.core.serializer.support.DeserializingConverter;
import org.springframework.core.serializer.support.SerializingConverter;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

@Service
public class AuthService {
  private static final String WRONG_CURRENT_PASSWORD = "Current password is incorrect.";

  private final UserRepository userRepository;
  private final PasswordEncoder passwordEncoder;
  private final JdbcTemplate jdbcTemplate;
  private final HouseholdMembershipRepository membershipRepository;
  private final HouseholdSettingsService householdSettingsService;
  private final LegalAcceptanceService legalAcceptanceService;
  private final PasswordLoginProtectionService loginProtection;
  private final SignedOutDevices signedOutDevices;
  private final EmailVerificationService emailVerificationService;
  private final PersistentAuthRateLimiter rateLimiter;
  private final MembershipExitCleanupService membershipExitCleanupService;
  private final EntityManager entityManager;
  private final ProductEvents productEvents;
  private final PasswordRecheckService passwordRecheck;
  private final ApplicationEventPublisher events;
  private final TransactionTemplate transactions;

  public AuthService(
      UserRepository userRepository,
      PasswordEncoder passwordEncoder,
      JdbcTemplate jdbcTemplate,
      HouseholdMembershipRepository membershipRepository,
      HouseholdSettingsService householdSettingsService,
      LegalAcceptanceService legalAcceptanceService,
      PasswordLoginProtectionService loginProtection,
      SignedOutDevices signedOutDevices,
      EmailVerificationService emailVerificationService,
      PersistentAuthRateLimiter rateLimiter,
      MembershipExitCleanupService membershipExitCleanupService,
      EntityManager entityManager,
      ProductEvents productEvents,
      PasswordRecheckService passwordRecheck,
      ApplicationEventPublisher events,
      PlatformTransactionManager transactionManager) {
    this.userRepository = userRepository;
    this.passwordEncoder = passwordEncoder;
    this.jdbcTemplate = jdbcTemplate;
    this.membershipRepository = membershipRepository;
    this.householdSettingsService = householdSettingsService;
    this.legalAcceptanceService = legalAcceptanceService;
    this.loginProtection = loginProtection;
    this.signedOutDevices = signedOutDevices;
    this.emailVerificationService = emailVerificationService;
    this.rateLimiter = rateLimiter;
    this.membershipExitCleanupService = membershipExitCleanupService;
    this.entityManager = entityManager;
    this.productEvents = productEvents;
    this.passwordRecheck = passwordRecheck;
    this.events = events;
    this.transactions = new TransactionTemplate(transactionManager);
  }

  public RegisterResponse register(RegisterRequest request) {
    return register(request, "direct-service:" + request.email());
  }

  /** Hashes the password between transactions, so no pooled connection waits for it. */
  public RegisterResponse register(RegisterRequest request, String sourceIp) {
    // First: someone under 13 leaves no trace here, not even a rate-limit count.
    legalAcceptanceService.requireOldEnoughToRegister(request.bornIn());
    String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
    String normalizedDisplayName = request.displayName().trim();

    boolean emailHourlyAllowed =
        rateLimiter.allow("REGISTER_EMAIL_HOURLY", normalizedEmail, 5, Duration.ofHours(1));
    boolean emailDailyAllowed =
        rateLimiter.allow("REGISTER_EMAIL_DAILY", normalizedEmail, 10, Duration.ofDays(1));
    boolean ipHourlyAllowed =
        rateLimiter.allow("REGISTER_IP_HOURLY", sourceIp, 60, Duration.ofHours(1));
    boolean ipDailyAllowed =
        rateLimiter.allow("REGISTER_IP_DAILY", sourceIp, 200, Duration.ofDays(1));
    if (!emailHourlyAllowed || !emailDailyAllowed || !ipHourlyAllowed || !ipDailyAllowed) {
      throw new EmailVerificationRateLimitException();
    }

    emailVerificationService.reclaimExpiredForEmail(normalizedEmail);
    if (userRepository.existsByEmailIgnoreCase(normalizedEmail)) {
      throw new DuplicateResourceException("A user with this email already exists.");
    }
    emailVerificationService.reserveInitialDelivery(normalizedEmail);
    String passwordHash = passwordEncoder.encode(request.password());

    User user = new User();
    user.setDisplayName(normalizedDisplayName);
    user.setEmail(normalizedEmail);
    user.setPasswordHash(passwordHash);
    user.setTimezone("UTC");
    user.setAccountStatus(AccountStatus.ACTIVE);
    user.setEmailVerifiedAt(null);
    // Registration already asked "What should housemates call you?", so there is nothing to ask
    // again.
    user.setDisplayNamePersonalizationCompleted(true);
    legalAcceptanceService.acceptForRegistration(user);

    try {
      User savedUser =
          transactions.execute(
              status -> {
                User saved = userRepository.saveAndFlush(user);
                productEvents.accountCreated(saved.getId(), ProductEvents.METHOD_EMAIL);
                return saved;
              });
      return new RegisterResponse(
          savedUser.getId(), savedUser.getDisplayName(), savedUser.getEmail());
    } catch (DataIntegrityViolationException ex) {
      throw new DuplicateResourceException("A user with this email already exists.");
    }
  }

  public void changePassword(String email, String currentPassword, String newPassword) {
    changePassword(email, currentPassword, newPassword, "direct-service:" + email);
  }

  /**
   * The passwords are checked and hashed first, with no transaction open; the change itself then
   * only goes ahead if the account still has the password that was checked.
   */
  public void changePassword(
      String email, String currentPassword, String newPassword, String sourceIp) {
    User checked =
        userRepository
            .findByEmailIgnoreCase(email)
            .orElseThrow(() -> new InvalidCredentialsException("Your account could not be found."));
    requireActive(checked);
    requireNotLocked(checked);
    String checkedHash = checked.getPasswordHash();
    if (!passwordRecheck.matches(email, sourceIp, currentPassword, checkedHash)) {
      throw new InvalidCredentialsException(WRONG_CURRENT_PASSWORD);
    }
    if (newPassword == null || newPassword.length() < 12 || newPassword.length() > 128) {
      throw new InvalidCredentialsException("Password must be between 12 and 128 characters.");
    }
    // The current password was just checked, so this compares the two as typed.
    if (newPassword.equals(currentPassword)) {
      throw new InvalidCredentialsException(
          "New password must be different from your current password.");
    }
    String newHash = passwordEncoder.encode(newPassword);

    transactions.executeWithoutResult(
        status -> {
          User user =
              userRepository
                  .findByIdForUpdate(checked.getId())
                  .orElseThrow(
                      () -> new InvalidCredentialsException("Your account could not be found."));
          requireActive(user);
          requireNotLocked(user);
          if (!checkedHash.equals(user.getPasswordHash())) {
            throw new InvalidCredentialsException(WRONG_CURRENT_PASSWORD);
          }
          user.setPasswordHash(newHash);
          userRepository.saveAndFlush(user);
          // Signs out every session; the deletes below are cleanup.
          userRepository.bumpCredentialsVersion(user.getId());
          loginProtection.clearAccountFailures(user.getEmail());
          signedOutDevices.pausePushes(user.getId());
          invalidateAllSessionsForUser(email);
          events.publishEvent(
              new AccountSecurityNotice(
                  user.getEmail(), AccountSecurityNotice.Kind.PASSWORD_CHANGED));
        });
  }

  /**
   * Signs out every session of the account but this one. The version is raised and this session
   * re-stamped in one transaction, so no request ever finds one without the other (see
   * CredentialsVersionFilter). The stamp is written to the stored session directly: Spring Session
   * would save it in a separate transaction, after this one.
   *
   * <p>If this session's stored stamp is no longer current (e.g. the password has just changed), it
   * is itself signed out.
   */
  public void signOutOtherDevices(String email, String sessionId) {
    transactions.executeWithoutResult(
        status -> {
          User user =
              userRepository
                  .findByEmailIgnoreCaseForUpdate(email)
                  .filter(found -> found.getAccountStatus() == AccountStatus.ACTIVE)
                  .filter(found -> found.getCredentialsVersion() == storedStamp(sessionId))
                  .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED));
          byte[] newStamp = new SerializingConverter().convert(user.getCredentialsVersion() + 1);
          userRepository.bumpCredentialsVersion(user.getId());
          int stamped =
              jdbcTemplate.update(
                  """
                  INSERT INTO spring_session_attributes(
                      session_primary_id, attribute_name, attribute_bytes)
                  SELECT primary_id, ?, ? FROM spring_session WHERE session_id = ?
                  ON CONFLICT (session_primary_id, attribute_name)
                  DO UPDATE SET attribute_bytes = EXCLUDED.attribute_bytes
                  """,
                  SessionCredentials.VERSION_ATTRIBUTE,
                  newStamp,
                  sessionId);
          if (stamped == 0) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
          signedOutDevices.pausePushes(user.getId());
          // Attributes go with their session (ON DELETE CASCADE).
          jdbcTemplate.update(
              "DELETE FROM spring_session WHERE principal_name = ? AND session_id <> ?",
              email,
              sessionId);
        });
  }

  /** Read from the store: another request of this session may have re-stamped it meanwhile. */
  private long storedStamp(String sessionId) {
    return jdbcTemplate
        .query(
            """
            SELECT a.attribute_bytes FROM spring_session_attributes a
            JOIN spring_session s ON s.primary_id = a.session_primary_id
            WHERE s.session_id = ? AND a.attribute_name = ?
            """,
            (rs, row) ->
                SessionCredentials.stampedVersion(
                    new DeserializingConverter().convert(rs.getBytes(1))),
            sessionId,
            SessionCredentials.VERSION_ATTRIBUTE)
        .stream()
        .findFirst()
        .orElse(0L);
  }

  public void deleteAccount(
      String email, String password, String emailConfirmation, boolean recentlyReauthenticated) {
    deleteAccount(
        email, password, emailConfirmation, recentlyReauthenticated, "direct-service:" + email);
  }

  /** The password is checked first, before any household or user row is locked. */
  public void deleteAccount(
      String email,
      String password,
      String emailConfirmation,
      boolean recentlyReauthenticated,
      String sourceIp) {
    User checked =
        userRepository
            .findByEmailIgnoreCase(email)
            .orElseThrow(() -> new InvalidCredentialsException("Your account could not be found."));
    requireActive(checked);
    String checkedHash = checked.getPasswordHash();
    if (checkedHash == null) {
      if (!recentlyReauthenticated) {
        throw new InvalidCredentialsException("Recent Google reauthentication is required.");
      }
    } else if (!passwordRecheck.matches(email, sourceIp, password, checkedHash)) {
      throw new InvalidCredentialsException("Password is incorrect.");
    }
    String unusableHash = passwordEncoder.encode(UUID.randomUUID().toString());
    transactions.executeWithoutResult(
        status ->
            deleteLockedAccount(
                userRepository
                    .findByEmailIgnoreCase(email)
                    .orElseThrow(
                        () -> new InvalidCredentialsException("Your account could not be found.")),
                unusableHash,
                user -> {
                  requireActive(user);
                  // Changed since it was checked: what was checked no longer proves anything.
                  if (!Objects.equals(checkedHash, user.getPasswordHash())) {
                    throw new InvalidCredentialsException("Password is incorrect.");
                  }
                  if (emailConfirmation == null
                      || !user.getEmail()
                          .trim()
                          .toLowerCase(Locale.ROOT)
                          .equals(emailConfirmation.trim().toLowerCase(Locale.ROOT))) {
                    throw new InvalidCredentialsException(
                        "The email confirmation does not match your account.");
                  }
                }));
  }

  /**
   * Deletes an account refused by the age check on or before {@code refusedBy}, as if its owner had
   * deleted it. False, with nothing changed, if that no longer applies under the lock: the refusal
   * was undone, the account is already gone, or it owns a household, which is never deleted.
   */
  public boolean deleteRefusedAccount(UUID userId, OffsetDateTime refusedBy) {
    User found = userRepository.findById(userId).orElse(null);
    if (found == null || !isRefused(found, refusedBy)) {
      return false;
    }
    String unusableHash = passwordEncoder.encode(UUID.randomUUID().toString());
    try {
      transactions.executeWithoutResult(
          status ->
              deleteLockedAccount(
                  // Read again here: a run at the same time may have deleted it meanwhile.
                  userRepository.findById(userId).orElseThrow(NoLongerRefusedException::new),
                  unusableHash,
                  user -> {
                    if (!isRefused(user, refusedBy)) throw new NoLongerRefusedException();
                  }));
      return true;
    } catch (NoLongerRefusedException | AccountDeletionConflictException exception) {
      return false;
    }
  }

  /** The households they would have to hand on before their account can be deleted. */
  public List<OwnedHouseholdResponse> ownedHouseholds(UUID userId) {
    return jdbcTemplate.query(
        """
        SELECT h.id, h.name FROM household_memberships m
        JOIN households h ON h.id=m.household_id
        WHERE m.user_id=? AND m.status='ACTIVE' AND m.role='OWNER'
        ORDER BY h.name, h.id
        """,
        (rs, row) ->
            new OwnedHouseholdResponse(rs.getObject("id", UUID.class), rs.getString("name")),
        userId);
  }

  private static boolean isRefused(User user, OffsetDateTime refusedBy) {
    return user.getAccountStatus() == AccountStatus.ACTIVE
        && user.getAgeRefusedAt() != null
        && !user.getAgeRefusedAt().isAfter(refusedBy);
  }

  private static final class NoLongerRefusedException extends RuntimeException {}

  /** {@code allowed} throws if the deletion mustn't go ahead; it sees the locked, current row. */
  private void deleteLockedAccount(User user, String unusableHash, Consumer<User> allowed) {
    List<UUID> observedHouseholdIds =
        jdbcTemplate.query(
            """
            -- Former households too: old notices there name them, and are changed below. Held first,
            -- two former housemates deleting their accounts at once can't wait for each other.
            SELECT household_id FROM household_memberships
            WHERE user_id=?
            UNION
            -- Series they wrote go on after they leave; their household is locked first too, so
            -- un-naming the author keeps the household -> post -> series lock order.
            SELECT household_id FROM board_post_series
            WHERE author_user_id=? AND stopped_at IS NULL
            ORDER BY household_id
            """,
            (rs, row) -> rs.getObject("household_id", UUID.class),
            user.getId(),
            user.getId());
    List<UUID> lockedHouseholdIds =
        membershipExitCleanupService.lockExistingHouseholds(observedHouseholdIds);
    List<UUID> existingObservedHouseholdIds =
        observedHouseholdIds.stream().filter(lockedHouseholdIds::contains).toList();

    jdbcTemplate.query(
        "SELECT id FROM users WHERE id=? FOR NO KEY UPDATE",
        (rs, row) -> rs.getObject("id", UUID.class),
        user.getId());
    entityManager.refresh(user);
    allowed.accept(user);

    var activeMemberships =
        membershipRepository.findByUser_IdAndStatusForUpdate(user.getId(), MembershipStatus.ACTIVE);
    List<UUID> currentHouseholdIds =
        activeMemberships.stream().map(membership -> membership.getHousehold().getId()).toList();
    if (!lockedHouseholdIds.containsAll(currentHouseholdIds)
        || !existingObservedHouseholdIds.containsAll(currentHouseholdIds)) {
      throw new DuplicateResourceException(
          "Household membership changed while deleting the account. Please retry.");
    }
    var ownedHouseholds =
        activeMemberships.stream()
            .filter(membership -> membership.getRole() == HouseholdRole.OWNER)
            .map(
                membership ->
                    new OwnedHouseholdResponse(
                        membership.getHousehold().getId(), membership.getHousehold().getName()))
            .toList();
    if (!ownedHouseholds.isEmpty()) {
      throw new AccountDeletionConflictException(ownedHouseholds);
    }

    for (HouseholdMembership membership : activeMemberships) {
      householdSettingsService.leaveForAccountDeletion(membership);
    }

    // A deleted account never sees its last exit, and keeps no household name for it.
    membershipExitCleanupService.clearExit(user.getId());
    membershipExitCleanupService.forgetNameInNotifications(user.getId(), user.getDisplayName());
    invalidatePersonalData(user.getId(), user.getEmail());
    // Board posts stay for the household, without saying who wrote or fixed them.
    jdbcTemplate.update(
        "UPDATE board_posts SET author_user_id=NULL WHERE author_user_id=?", user.getId());
    jdbcTemplate.update(
        "UPDATE board_post_series SET author_user_id=NULL WHERE author_user_id=?", user.getId());
    jdbcTemplate.update(
        "UPDATE board_posts SET fixed_by_user_id=NULL WHERE fixed_by_user_id=?", user.getId());
    // List items stay too ("Former member"); their claims were released when the person left.
    jdbcTemplate.update(
        """
        UPDATE board_list_items SET
            added_by_user_id=CASE WHEN added_by_user_id=? THEN NULL ELSE added_by_user_id END,
            needed_today_by_user_id=
                CASE WHEN needed_today_by_user_id=? THEN NULL ELSE needed_today_by_user_id END,
            bought_by_user_id=CASE WHEN bought_by_user_id=? THEN NULL ELSE bought_by_user_id END,
            claimed_by_user_id=CASE WHEN claimed_by_user_id=? THEN NULL ELSE claimed_by_user_id END,
            claimed_at=CASE WHEN claimed_by_user_id=? THEN NULL ELSE claimed_at END
        WHERE ? IN (added_by_user_id, needed_today_by_user_id, bought_by_user_id, claimed_by_user_id)
        """,
        user.getId(),
        user.getId(),
        user.getId(),
        user.getId(),
        user.getId(),
        user.getId());
    jdbcTemplate.update(
        "UPDATE board_lists SET created_by_user_id=NULL WHERE created_by_user_id=?", user.getId());
    // Checklist ticks stay on their chores ("Former member"), without saying who ticked them.
    jdbcTemplate.update(
        "UPDATE chore_step_ticks SET ticked_by_user_id=NULL WHERE ticked_by_user_id=?",
        user.getId());
    // Usage analytics keep counting the events, no longer linked to the account or household.
    productEvents.forgetUser(user.getId());
    String deletedEmail = "deleted-" + UUID.randomUUID() + "@deleted.local";
    user.setEmail(deletedEmail);
    user.setDisplayName("Deleted User");
    user.setAvatarUrl(null);
    user.setTimezone("UTC");
    user.setPasswordHash(unusableHash);
    user.setAccountStatus(AccountStatus.DELETED);
    user.setEmailVerifiedAt(null);
    user.setAgeConfirmedAt(null);
    user.setAgeRefusedAt(null);
    userRepository.saveAndFlush(user);
    userRepository.bumpCredentialsVersion(user.getId());
  }

  /** An account refused by the age check can only be deleted or signed out of. */
  private void requireNotLocked(User user) {
    if (user.getAgeRefusedAt() != null) {
      throw new InvalidCredentialsException("Your account is locked.");
    }
  }

  private void requireActive(User user) {
    if (user.getAccountStatus() != AccountStatus.ACTIVE) {
      throw new InvalidCredentialsException("Your account is not active.");
    }
  }

  private void invalidatePersonalData(UUID userId, String email) {
    jdbcTemplate.update("DELETE FROM password_reset_token WHERE user_id = ?", userId);
    jdbcTemplate.update("DELETE FROM external_auth_identity WHERE user_id = ?", userId);
    // Still there, with the email address, when linking Google is what verified the account.
    jdbcTemplate.update("DELETE FROM email_verification WHERE user_id = ?", userId);
    // Account deletion already holds the user row. Match scheduler order from here: notification,
    // delivery, then push-subscription rows.
    jdbcTemplate.query(
        "SELECT id FROM notifications WHERE recipient_user_id=? ORDER BY id FOR UPDATE",
        (rs, row) -> rs.getObject("id", UUID.class),
        userId);
    jdbcTemplate.update(
        """
                UPDATE notification_deliveries
                SET status = 'CANCELLED'
                WHERE notification_id IN (
                    SELECT id FROM notifications WHERE recipient_user_id = ?
                ) AND status = 'PENDING'
                """,
        userId);
    jdbcTemplate.update("DELETE FROM notifications WHERE recipient_user_id = ?", userId);
    jdbcTemplate.update("DELETE FROM push_subscriptions WHERE user_id = ?", userId);
    jdbcTemplate.update("DELETE FROM notification_preferences WHERE user_id = ?", userId);
    // The user row stays, so nothing else takes away what the person sent last.
    jdbcTemplate.update("DELETE FROM sent_requests WHERE user_id = ?", userId);
    invalidateAllSessionsForUser(email);
  }

  private void invalidateAllSessionsForUser(String email) {
    jdbcTemplate.update(
        """
                DELETE FROM spring_session_attributes
                WHERE session_primary_id IN (
                    SELECT primary_id FROM spring_session WHERE principal_name = ?
                )
                """,
        email);
    jdbcTemplate.update("DELETE FROM spring_session WHERE principal_name = ?", email);
  }
}
