package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.auth.BirthMonth;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.repository.UserRepository;
import jakarta.persistence.EntityManager;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.security.core.AuthenticationException;

class LegalAcceptanceServiceTest {
  private final LegalAcceptanceService service =
      new LegalAcceptanceService(
          Mockito.mock(UserRepository.class),
          new AgeCheck(Clock.systemUTC()),
          Mockito.mock(UnfinishedAccountService.class),
          Mockito.mock(EntityManager.class),
          Clock.systemUTC());

  @Test
  void legacyAndOutdatedAcceptancesRequireRenewal() {
    User user = new User();
    assertThat(service.isAcceptanceRequired(user)).isTrue();

    user.setTermsAcceptedVersion(LegalDocumentVersions.TERMS);
    user.setPrivacyPolicyAcceptedVersion(LegalDocumentVersions.PRIVACY_POLICY);
    user.setLegalAcceptedAt(OffsetDateTime.now());
    user.setAgeConfirmedAt(OffsetDateTime.now());
    assertThat(service.isAcceptanceRequired(user)).isFalse();

    user.setTermsAcceptedVersion("2025-01-01");
    assertThat(service.isAcceptanceRequired(user)).isTrue();
  }

  @Test
  void theReviewIsDueUntilTheAgeCheckIsPassedEvenWithCurrentTerms() {
    User user = new User();
    service.acceptForRegistration(user);
    assertThat(service.isAcceptanceRequired(user)).isFalse();
    user.setAgeConfirmedAt(null);
    assertThat(service.isAcceptanceRequired(user)).isTrue();
  }

  @Test
  void registrationAcceptanceStampsOnlyServerControlledCurrentVersions() {
    User user = new User();
    service.acceptForRegistration(user);

    assertThat(user.getTermsAcceptedVersion()).isEqualTo(LegalDocumentVersions.TERMS);
    assertThat(user.getPrivacyPolicyAcceptedVersion())
        .isEqualTo(LegalDocumentVersions.PRIVACY_POLICY);
    assertThat(user.getLegalAcceptedAt()).isNotNull();
    assertThat(user.getLegalAcceptedAt().getOffset()).isEqualTo(java.time.ZoneOffset.UTC);
    assertThat(user.getAgeConfirmedAt()).isEqualTo(user.getLegalAcceptedAt());
    assertThat(user.getAgeRefusedAt()).isNull();
  }

  @Test
  void anAnswerForAnAccountThatIsAlreadyGoneIsTheSameRefusalOrSignsThemOut() {
    int year = java.time.Year.now(java.time.ZoneOffset.UTC).getValue();
    assertThat(service.accept("gone@example.com", UUID.randomUUID(), new BirthMonth(1, year - 5)))
        .isInstanceOf(LegalAcceptanceService.Result.Deleted.class);
    assertThatThrownBy(
            () ->
                service.accept("gone@example.com", UUID.randomUUID(), new BirthMonth(1, year - 30)))
        .isInstanceOf(AuthenticationException.class);
  }
}
