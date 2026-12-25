package com.dirtyduty.app.service;

import com.dirtyduty.app.dto.auth.BirthMonth;
import com.dirtyduty.app.dto.auth.LegalAcceptanceResponse;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.exception.AgeRequirementException;
import com.dirtyduty.app.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.transaction.Transactional;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.security.authentication.InsufficientAuthenticationException;
import org.springframework.stereotype.Service;

/** Acceptance of the terms and the 13+ check, which are only ever saved together. */
@Service
public class LegalAcceptanceService {
  private final UserRepository userRepository;
  private final AgeCheck ageCheck;
  private final UnfinishedAccountService unfinishedAccounts;
  private final EntityManager entityManager;
  private final Clock clock;

  public LegalAcceptanceService(
      UserRepository userRepository,
      AgeCheck ageCheck,
      UnfinishedAccountService unfinishedAccounts,
      EntityManager entityManager,
      Clock clock) {
    this.userRepository = userRepository;
    this.ageCheck = ageCheck;
    this.unfinishedAccounts = unfinishedAccounts;
    this.entityManager = entityManager;
    this.clock = clock;
  }

  /** How an answer on the review screen ended. A refusal is saved, so it isn't an exception. */
  public sealed interface Result {
    record Accepted(LegalAcceptanceResponse response) implements Result {}

    /** Under 13 on an account that was only just made: it is gone. */
    record Deleted() implements Result {}

    /** Under 13 on an existing account, now or earlier: it is locked. */
    record Locked() implements Result {}

    /** The session belongs to another account than the one that answered: nothing is saved. */
    record OtherAccount() implements Result {}
  }

  /** The review screen is due: the terms changed, or the age question was never passed. */
  public boolean isAcceptanceRequired(User user) {
    return user.getLegalAcceptedAt() == null
        || isAgeConfirmationRequired(user)
        || !LegalDocumentVersions.TERMS.equals(user.getTermsAcceptedVersion())
        || !LegalDocumentVersions.PRIVACY_POLICY.equals(user.getPrivacyPolicyAcceptedVersion());
  }

  public boolean isAgeConfirmationRequired(User user) {
    return user.getAgeConfirmedAt() == null;
  }

  public boolean isAcceptanceRequiredForEmail(String email) {
    return userRepository.findByEmailIgnoreCase(email).map(this::isAcceptanceRequired).orElse(true);
  }

  /** Before anything about the person is stored, counted or looked up. */
  public void requireOldEnoughToRegister(BirthMonth bornIn) {
    if (!ageCheck.isOldEnough(bornIn)) {
      throw new AgeRequirementException(AgeRequirementException.NOT_ALLOWED);
    }
  }

  /** For someone {@link #requireOldEnoughToRegister} let through. */
  public void acceptForRegistration(User user) {
    stampCurrentVersions(user);
    user.setAgeConfirmedAt(user.getLegalAcceptedAt());
  }

  /**
   * Accepts the current versions, with the age answer when it is still needed. The user row is held
   * throughout, so of two answers sent at once the second finds the first one's result. {@code
   * userId} is the account that was asked.
   */
  @Transactional
  public Result accept(String email, UUID userId, BirthMonth bornIn) {
    User user =
        userRepository
            .findByEmailIgnoreCaseForUpdate(email)
            .filter(found -> found.getAccountStatus() == AccountStatus.ACTIVE)
            .orElse(null);
    if (user == null) {
      // Deleted since the request came in: by the same answer sent twice, or a clean-up.
      if (bornIn != null && !ageCheck.isOldEnough(bornIn)) return new Result.Deleted();
      throw new InsufficientAuthenticationException("This account no longer exists.");
    }
    if (!user.getId().equals(userId)) {
      return new Result.OtherAccount();
    }
    if (user.getAgeRefusedAt() != null) {
      return new Result.Locked();
    }
    if (isAgeConfirmationRequired(user)) {
      if (!ageCheck.isOldEnough(bornIn)) {
        return refuse(user);
      }
      user.setAgeConfirmedAt(now());
    }
    stampCurrentVersions(user);
    User savedUser = userRepository.saveAndFlush(user);
    return new Result.Accepted(
        new LegalAcceptanceResponse(
            savedUser.getTermsAcceptedVersion(),
            savedUser.getPrivacyPolicyAcceptedVersion(),
            savedUser.getLegalAcceptedAt()));
  }

  private Result refuse(User user) {
    if (unfinishedAccounts.deleteIfUnfinished(user.getId())) {
      entityManager.detach(user);
      return new Result.Deleted();
    }
    user.setAgeRefusedAt(now());
    userRepository.saveAndFlush(user);
    // Their devices stop getting household pushes too, which the locked screen can't hold back.
    entityManager
        .createNativeQuery("UPDATE push_subscriptions SET active=FALSE WHERE user_id=:user")
        .setParameter("user", user.getId())
        .executeUpdate();
    return new Result.Locked();
  }

  private void stampCurrentVersions(User user) {
    user.setTermsAcceptedVersion(LegalDocumentVersions.TERMS);
    user.setPrivacyPolicyAcceptedVersion(LegalDocumentVersions.PRIVACY_POLICY);
    user.setLegalAcceptedAt(now());
  }

  private OffsetDateTime now() {
    return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
  }
}
