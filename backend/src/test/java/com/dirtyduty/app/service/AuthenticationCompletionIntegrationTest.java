package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest(
    properties = {
      "app.auth.password-reset.enabled=true",
      "app.auth.password-reset.rate-limit-hmac-secret=local-test-only-hmac-secret-minimum-32",
      "app.auth.password-reset.request-email-limit=3",
      "app.auth.password-reset.request-ip-limit=5",
      "app.auth.password-reset.confirm-ip-limit=10",
      "app.auth.email-verification.enabled=true",
      "app.auth.email-verification.delivery-enabled=true",
      "app.base-url=https://dirtyduty.test",
      "spring.mail.host=localhost",
      "spring.mail.username=test-user",
      "spring.mail.password=test-password",
      "MAIL_FROM_ADDRESS=reset@dirtyduty.test",
      "MAIL_STARTTLS_ENABLED=true",
      "MAIL_STARTTLS_REQUIRED=true",
      "MAIL_TLS_VERIFY_SERVER_IDENTITY=true"
    })
@ActiveProfiles("ci")
@AutoConfigureMockMvc
class AuthenticationCompletionIntegrationTest {
  private final List<User> testUsers = new ArrayList<>();

  @Autowired private PasswordResetService passwordResetService;

  @Autowired private AccountRecoveryService accountRecoveryService;

  @Autowired private EmailVerificationService emailVerificationService;

  @Autowired private PasswordLoginProtectionService loginProtection;

  @Autowired private GoogleIdentityService googleIdentityService;

  @Autowired private UserRepository userRepository;

  @Autowired private JdbcTemplate jdbc;

  @Autowired private PasswordEncoder passwordEncoder;

  @Autowired private AuthService authService;

  @Autowired private MockMvc mockMvc;

  @Autowired private JavaMailSenderImpl mailSender;

  private final ObjectMapper objectMapper = new ObjectMapper();

  @MockitoBean private PasswordResetMailer mailer;

  @MockitoBean private EmailVerificationMailer emailVerificationMailer;

  /** The real session store; a test can make one sign-out fail. */
  @MockitoSpyBean private JdbcIndexedSessionRepository sessionRepository;

  @Test
  void unifiedRecoveryRoutesOnlyToTheEligibleAccountFlow() {
    String generic = passwordResetService.genericResponse();
    String unknownResponse =
        accountRecoveryService.requestInstructions(
            "unknown-" + UUID.randomUUID() + "@example.com", uniqueTestIp());
    assertThat(unknownResponse).isEqualTo(generic);

    User verified = createUser("unified-verified");
    assertThat(accountRecoveryService.requestInstructions(verified.getEmail(), uniqueTestIp()))
        .isEqualTo(generic);
    verify(mailer, org.mockito.Mockito.timeout(2000))
        .sendReset(eq(verified.getEmail()), any(String.class), any(Duration.class));

    String pendingIp = uniqueTestIp();
    var registration =
        authService.register(
            new RegisterRequest(
                "Pending Registration",
                "unified-pending-" + UUID.randomUUID() + "@example.com",
                "OriginalPassword123!"),
            pendingIp);
    User pending = userRepository.findById(registration.userId()).orElseThrow();
    testUsers.add(pending);
    String existingDisplayName = pending.getDisplayName();
    emailVerificationService.sendReservedInitial(pending.getId());
    var codeCaptor = org.mockito.ArgumentCaptor.forClass(String.class);
    verify(emailVerificationMailer, org.mockito.Mockito.timeout(2000))
        .sendVerificationCode(eq(pending.getEmail()), codeCaptor.capture());
    assertThat(accountRecoveryService.requestInstructions(pending.getEmail(), uniqueTestIp()))
        .isEqualTo(generic);
    verify(emailVerificationMailer)
        .sendVerificationCode(eq(pending.getEmail()), eq(codeCaptor.getValue()));

    emailVerificationService.completeRecovery(
        pending.getEmail(), codeCaptor.getValue(), "RecoveredPassword123!", uniqueTestIp());
    User recovered = userRepository.findById(pending.getId()).orElseThrow();
    assertThat(recovered.getEmailVerifiedAt()).isNotNull();
    assertThat(recovered.getDisplayName()).isEqualTo(existingDisplayName);
    assertThat(passwordEncoder.matches("RecoveredPassword123!", recovered.getPasswordHash()))
        .isTrue();

    User protectedPending = createUser("unified-protected");
    protectedPending.setEmailVerifiedAt(null);
    userRepository.saveAndFlush(protectedPending);
    jdbc.update(
        "INSERT INTO households(id, name, timezone, created_by_user_id) VALUES (?, 'Protected', 'UTC', ?)",
        UUID.randomUUID(),
        protectedPending.getId());
    assertThat(
            accountRecoveryService.requestInstructions(protectedPending.getEmail(), uniqueTestIp()))
        .isEqualTo(generic);
    verify(emailVerificationMailer, org.mockito.Mockito.never())
        .sendVerificationCode(eq(protectedPending.getEmail()), any(String.class));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM password_reset_token WHERE user_id = ?",
                Integer.class,
                protectedPending.getId()))
        .isZero();
  }

  @AfterEach
  void cleanUp() {
    org.mockito.Mockito.reset(sessionRepository);
    for (User user : testUsers) {
      jdbc.update("DELETE FROM household_memberships WHERE user_id = ?", user.getId());
      jdbc.update("DELETE FROM households WHERE created_by_user_id = ?", user.getId());
      userRepository.findById(user.getId()).ifPresent(userRepository::delete);
      jdbc.update("DELETE FROM spring_session WHERE principal_name = ?", user.getEmail());
    }
    testUsers.clear();
  }

  @Test
  void resetTokensAreHashedSingleUseAndInvalidateExistingSessions() throws Exception {
    User user = createUser("reset");
    String token = issueResetToken(user);
    String tokenHash =
        HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(token.getBytes(StandardCharsets.UTF_8)));

    assertThat(
            jdbc.queryForObject(
                "SELECT token_hash FROM password_reset_token WHERE user_id = ?",
                String.class,
                user.getId()))
        .isEqualTo(tokenHash)
        .isNotEqualTo(token);

    String sessionId = UUID.randomUUID().toString();
    long now = System.currentTimeMillis();
    jdbc.update(
        """
        INSERT INTO spring_session(
            primary_id, session_id, creation_time, last_access_time,
            max_inactive_interval, expiry_time, principal_name
        ) VALUES (?, ?, ?, ?, ?, ?, ?)
        """,
        sessionId,
        sessionId,
        now,
        now,
        3600,
        now + 3_600_000,
        user.getEmail());
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM spring_session WHERE principal_name = ?",
                Integer.class,
                user.getEmail()))
        .isEqualTo(1);

    String sourceIp = uniqueTestIp();
    assertThat(passwordResetService.confirm(token, "NewStrongPassword123!", sourceIp)).isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM auth_login_failure WHERE scope = 'ACCOUNT' AND subject_hash = ?",
                Integer.class,
                hmac("ACCOUNT", user.getEmail())))
        .isZero();
    assertThat(
            passwordEncoder.matches(
                "NewStrongPassword123!",
                userRepository.findById(user.getId()).orElseThrow().getPasswordHash()))
        .isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM spring_session WHERE principal_name = ?",
                Integer.class,
                user.getEmail()))
        .isZero();
    assertThat(passwordResetService.confirm(token, "AnotherStrongPassword123!", sourceIp))
        .isFalse();
  }

  @Test
  void checkingAResetLinkDoesNotUseItAndReportsOnlyValidOrInvalid() throws Exception {
    User user = createUser("reset-check");
    String token = issueResetToken(user);

    assertThat(checkResetLink(token)).isEqualTo("{\"valid\":true}");
    assertThat(checkResetLink(token)).isEqualTo("{\"valid\":true}");
    assertThat(
            jdbc.queryForObject(
                "SELECT used_at FROM password_reset_token WHERE user_id = ?",
                java.time.OffsetDateTime.class,
                user.getId()))
        .isNull();

    // Generated per run: no credential-like literals in the source.
    String newSecret = "Pw-" + UUID.randomUUID();
    assertThat(passwordResetService.confirm(token, newSecret, uniqueTestIp())).isTrue();
    assertThat(checkResetLink(token)).isEqualTo("{\"valid\":false}");

    byte[] randomBytes = new byte[32];
    new java.security.SecureRandom().nextBytes(randomBytes);
    String unknown = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(randomBytes);
    assertThat(checkResetLink(unknown)).isEqualTo("{\"valid\":false}");
    assertThat(checkResetLink("not-a-token")).isEqualTo("{\"valid\":false}");

    User expiredUser = createUser("reset-check-expired");
    String expired = issueResetToken(expiredUser);
    jdbc.update(
        "UPDATE password_reset_token SET created_at = NOW() - INTERVAL '2 hours',"
            + " expires_at = NOW() - INTERVAL '1 hour' WHERE user_id = ?",
        expiredUser.getId());
    assertThat(checkResetLink(expired)).isEqualTo("{\"valid\":false}");
  }

  @Test
  void checkingResetLinksSharesTheConfirmRateLimit() throws Exception {
    User user = createUser("reset-check-limit");
    String token = issueResetToken(user);
    String sourceIp = uniqueTestIp();
    assertThat(passwordResetService.check(token, sourceIp)).isTrue();
    // Fill this address's RESET_CONFIRM_IP bucket for this window and the next, so a window
    // boundary passing mid-test can't reset the count.
    String subject = rateLimitSubject(sourceIp);
    jdbc.update(
        """
        INSERT INTO auth_rate_limit_bucket(scope, subject_hash, window_start, request_count)
        SELECT scope, subject_hash, window_start + 900, 1000
        FROM auth_rate_limit_bucket WHERE scope = 'RESET_CONFIRM_IP' AND subject_hash = ?
        ON CONFLICT (scope, subject_hash, window_start) DO NOTHING
        """,
        subject);
    int filled =
        jdbc.update(
            "UPDATE auth_rate_limit_bucket SET request_count = 1000"
                + " WHERE scope = 'RESET_CONFIRM_IP' AND subject_hash = ?",
            subject);
    assertThat(filled).isEqualTo(2);
    assertThat(passwordResetService.check(token, sourceIp)).isNull();
    // The same bucket as confirm: the link can't be redeemed from that address either, and that
    // is told apart from a bad link (429, not 400) because the link is still good.
    org.junit.jupiter.api.Assertions.assertThrows(
        com.dirtyduty.app.exception.PasswordResetRateLimitedException.class,
        () -> passwordResetService.confirm(token, "Pw-" + UUID.randomUUID(), sourceIp));
    MvcResult csrf = csrf(null);
    mockMvc
        .perform(
            post("/api/auth/password-reset/confirm")
                .cookie(csrf.getResponse().getCookie("SESSION"))
                .header("X-CSRF-TOKEN", readCsrf(csrf).token())
                .with(
                    request -> {
                      request.setRemoteAddr(sourceIp);
                      return request;
                    })
                .contentType(APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        java.util.Map.of(
                            "token", token, "newPassword", "Pw-" + UUID.randomUUID()))))
        .andExpect(status().isTooManyRequests());
    assertThat(
            jdbc.queryForObject(
                "SELECT used_at IS NULL FROM password_reset_token WHERE user_id = ?",
                Boolean.class,
                user.getId()))
        .isTrue();
    assertThat(passwordResetService.check(token, uniqueTestIp())).isTrue();
  }

  @Test
  void resetTokenExpirationIsEnforced() {
    User user = createUser("expired");
    String token = issueResetToken(user);
    jdbc.update(
        """
        UPDATE password_reset_token
        SET created_at = NOW() - INTERVAL '2 hours',
            expires_at = NOW() - INTERVAL '1 hour'
        WHERE user_id = ?
        """,
        user.getId());

    assertThat(passwordResetService.confirm(token, "NewStrongPassword123!", uniqueTestIp()))
        .isFalse();
  }

  @Test
  void previouslyIssuedResetTokenCannotBeRedeemedAfterAccountBecomesUnverified() {
    User user = createUser("reset-unverified");
    String token = issueResetToken(user);
    String originalPasswordHash = user.getPasswordHash();
    user.setEmailVerifiedAt(null);
    userRepository.saveAndFlush(user);

    assertThat(passwordResetService.confirm(token, "NewStrongPassword123!", uniqueTestIp()))
        .isFalse();
    assertThat(userRepository.findById(user.getId()).orElseThrow().getPasswordHash())
        .isEqualTo(originalPasswordHash);
    assertThat(
            jdbc.queryForObject(
                "SELECT used_at FROM password_reset_token WHERE user_id = ?",
                java.time.OffsetDateTime.class,
                user.getId()))
        .isNotNull();
  }

  @Test
  void aSignOutFailureBeforeTheResetChangesNothingAndTheLinkStillWorks() {
    User user = createUser("reset-signout-first");
    String token = issueResetToken(user);
    String sessionId = signedInSession(user);
    String originalPasswordHash = user.getPasswordHash();
    org.mockito.Mockito.doThrow(new DataAccessResourceFailureException("session store down"))
        .when(sessionRepository)
        .findByPrincipalName(user.getEmail());

    // Generated per run: no credential-like literals in the source.
    String newSecret = "Pw-" + UUID.randomUUID();
    assertThatThrownBy(() -> passwordResetService.confirm(token, newSecret, uniqueTestIp()))
        .isInstanceOf(DataAccessResourceFailureException.class);

    // Nothing changed: same password, the link unused and still usable, the session still there.
    assertThat(userRepository.findById(user.getId()).orElseThrow().getPasswordHash())
        .isEqualTo(originalPasswordHash);
    assertThat(
            jdbc.queryForObject(
                "SELECT used_at FROM password_reset_token WHERE user_id = ?",
                java.time.OffsetDateTime.class,
                user.getId()))
        .isNull();
    assertThat(passwordResetService.check(token, uniqueTestIp())).isTrue();
    assertThat(sessionRepository.findById(sessionId)).isNotNull();

    // Retrying once the store is back works, and signs the old session out.
    org.mockito.Mockito.reset(sessionRepository);
    assertThat(passwordResetService.confirm(token, newSecret, uniqueTestIp())).isTrue();
    assertThat(
            passwordEncoder.matches(
                newSecret, userRepository.findById(user.getId()).orElseThrow().getPasswordHash()))
        .isTrue();
    assertThat(sessionRepository.findById(sessionId)).isNull();
  }

  @Test
  void aSignOutFailureAfterTheResetIsOnlyLoggedAndEarlierSessionsAreAlreadyGone() {
    User user = createUser("reset-signout-after");
    String token = issueResetToken(user);
    String sessionId = signedInSession(user);
    // The first sign-out (before the reset) works; the one after it commits fails.
    org.mockito.Mockito.doCallRealMethod()
        .doThrow(new DataAccessResourceFailureException("session store down"))
        .when(sessionRepository)
        .findByPrincipalName(user.getEmail());

    String newSecret = "Pw-" + UUID.randomUUID();
    assertThat(passwordResetService.confirm(token, newSecret, uniqueTestIp())).isTrue();

    assertThat(
            passwordEncoder.matches(
                newSecret, userRepository.findById(user.getId()).orElseThrow().getPasswordHash()))
        .isTrue();
    assertThat(sessionRepository.findById(sessionId)).isNull();
    assertThat(passwordResetService.check(token, uniqueTestIp())).isFalse();
  }

  @Test
  void resetRejectsCurrentPasswordWithoutConsumingTokenAndAllowsDifferentPasswordRetry() {
    User user = createUser("same-password");
    String token = issueResetToken(user);

    assertThatThrownBy(
            () -> passwordResetService.confirm(token, "OldStrongPassword123!", uniqueTestIp()))
        .isInstanceOf(com.dirtyduty.app.exception.PasswordResetSamePasswordException.class)
        .hasMessage("Your new password must be different from your current password.");
    assertThat(
            jdbc.queryForObject(
                "SELECT used_at FROM password_reset_token WHERE user_id = ?",
                java.time.OffsetDateTime.class,
                user.getId()))
        .isNull();

    assertThat(passwordResetService.confirm(token, "NewStrongPassword123!", uniqueTestIp()))
        .isTrue();
    assertThat(
            passwordEncoder.matches(
                "NewStrongPassword123!",
                userRepository.findById(user.getId()).orElseThrow().getPasswordHash()))
        .isTrue();
  }

  @Test
  void resetEndpointReturnsSafeDistinctSamePasswordValidationAndLeavesTokenUsable()
      throws Exception {
    User user = createUser("same-password-http");
    String token = issueResetToken(user);
    MvcResult csrf = csrf(null);
    mockMvc
        .perform(
            post("/api/auth/password-reset/confirm")
                .cookie(csrf.getResponse().getCookie("SESSION"))
                .header("X-CSRF-TOKEN", readCsrf(csrf).token())
                .contentType(APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        java.util.Map.of("token", token, "newPassword", "OldStrongPassword123!"))))
        .andExpect(status().isBadRequest())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.message")
                .value("Your new password must be different from your current password."));

    assertThat(passwordResetService.confirm(token, "NewStrongPassword123!", uniqueTestIp()))
        .isTrue();
  }

  @Test
  void resetRequestsHaveGenericResponsesAndPersistentEmailRateLimits() {
    User user = createUser("limited");
    String generic = passwordResetService.request("missing@example.com", uniqueTestIp());
    String sourceIp = uniqueTestIp();
    assertThat(passwordResetService.request(user.getEmail(), sourceIp)).isEqualTo(generic);
    assertThat(passwordResetService.request(user.getEmail(), sourceIp)).isEqualTo(generic);
    assertThat(passwordResetService.request(user.getEmail(), sourceIp)).isEqualTo(generic);
    assertThat(passwordResetService.request(user.getEmail(), sourceIp)).isEqualTo(generic);

    verify(mailer, org.mockito.Mockito.timeout(2000).times(3))
        .sendReset(eq(user.getEmail()), any(String.class), any(Duration.class));
  }

  @Test
  void passwordResetDoesNotOfferMailboxOnlyRecoveryForUnverifiedHouseholdAccounts() {
    User user = createUser("legacy-unverified-household");
    user.setEmailVerifiedAt(null);
    userRepository.saveAndFlush(user);
    jdbc.update(
        "INSERT INTO households(id, name, timezone, created_by_user_id) VALUES (?, 'Legacy home', 'UTC', ?)",
        UUID.randomUUID(),
        user.getId());

    String response = passwordResetService.request(user.getEmail(), uniqueTestIp());

    assertThat(response).isEqualTo(passwordResetService.genericResponse());
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM password_reset_token WHERE user_id = ?",
                Integer.class,
                user.getId()))
        .isZero();
    verify(mailer, org.mockito.Mockito.never())
        .sendReset(eq(user.getEmail()), any(String.class), any(Duration.class));
  }

  @Test
  void passwordRecoveryRemainsAvailableDuringLoginCooldown() {
    User user = createUser("login-cooldown-recovery");
    String sourceIp = uniqueTestIp();
    for (int attempt = 0; attempt < 5; attempt++) {
      loginProtection.recordFailure(user.getEmail(), sourceIp);
    }
    assertThat(passwordResetService.request(user.getEmail(), sourceIp))
        .isEqualTo(passwordResetService.genericResponse());
    verify(mailer, org.mockito.Mockito.timeout(2000))
        .sendReset(eq(user.getEmail()), any(String.class), any(Duration.class));
  }

  @Test
  void resetInvalidatesExistingSessionAndOnlyTheNewPasswordCanSignIn() throws Exception {
    User user = createUser("session-reset");
    Cookie sessionA = login(user.getEmail(), "OldStrongPassword123!");
    String token = issueResetToken(user);

    MvcResult resetCsrf = csrf(sessionA);
    mockMvc
        .perform(
            post("/api/auth/password-reset/confirm")
                .cookie(sessionA)
                .header("X-CSRF-TOKEN", readCsrf(resetCsrf).token())
                .contentType(APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        java.util.Map.of("token", token, "newPassword", "NewStrongPassword123!"))))
        .andExpect(status().isOk());

    mockMvc.perform(get("/api/auth/me").cookie(sessionA)).andExpect(status().isUnauthorized());

    String oldPasswordResponse = attemptLogin(user.getEmail(), "OldStrongPassword123!");
    assertThat(oldPasswordResponse).contains("Invalid email or password");
    Cookie newSession = login(user.getEmail(), "NewStrongPassword123!");
    mockMvc
        .perform(get("/api/auth/me").cookie(newSession))
        .andExpect(status().isOk())
        .andExpect(
            org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                    "$.hasPassword")
                .value(true));
  }

  @Test
  void googleOnlyUserCanSetFirstPasswordWithoutLosingGoogleIdentity() throws Exception {
    var identity =
        googleIdentityService.authenticateVerifiedIdentity(
            "google-reset-" + UUID.randomUUID(),
            "google-reset-" + UUID.randomUUID() + "@example.com",
            "Google Reset User",
            true);
    User user = identity.user();
    testUsers.add(user);
    assertThat(user.getPasswordHash()).isNull();

    String token = issueResetToken(user);
    assertThat(passwordResetService.confirm(token, "NewStrongPassword123!", uniqueTestIp()))
        .isTrue();
    assertThat(googleIdentityService.hasGoogleIdentity(user.getId())).isTrue();

    Cookie session = login(user.getEmail(), "NewStrongPassword123!");
    MvcResult me =
        mockMvc
            .perform(get("/api/auth/me").cookie(session))
            .andExpect(status().isOk())
            .andExpect(
                org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath(
                        "$.hasPassword")
                    .value(true))
            .andReturn();
    assertThat(me.getResponse().getContentAsString())
        .contains("\"authProviders\":[\"PASSWORD\",\"GOOGLE\"]");
    var repeated =
        googleIdentityService.authenticateVerifiedIdentity(
            jdbc.queryForObject(
                "SELECT provider_subject FROM external_auth_identity WHERE user_id = ?",
                String.class,
                user.getId()),
            user.getEmail(),
            "Google Reset User",
            true);
    assertThat(repeated.user().getId()).isEqualTo(user.getId());
  }

  @Test
  void deletingGoogleOnlyAccountRequiresRecentReauthenticationAndRemovesAuthArtifacts() {
    var identity =
        googleIdentityService.authenticateVerifiedIdentity(
            "google-delete-" + UUID.randomUUID(),
            "google-delete-" + UUID.randomUUID() + "@example.com",
            "Google Delete User",
            true);
    User user = identity.user();
    testUsers.add(user);
    issueResetToken(user);

    assertThatThrownBy(
            () -> authService.deleteAccount(user.getEmail(), null, user.getEmail(), false))
        .isInstanceOf(com.dirtyduty.app.exception.InvalidCredentialsException.class)
        .hasMessageContaining("Recent Google reauthentication");
    authService.deleteAccount(user.getEmail(), null, user.getEmail(), true);

    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM external_auth_identity WHERE user_id = ?",
                Integer.class,
                user.getId()))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM password_reset_token WHERE user_id = ?",
                Integer.class,
                user.getId()))
        .isZero();
    assertThat(userRepository.findById(user.getId()).orElseThrow().getAccountStatus())
        .isEqualTo(AccountStatus.DELETED);
  }

  @Test
  void javaMailSenderRequiresStartTlsAndHostnameVerification() {
    assertThat(mailSender.getJavaMailProperties().getProperty("mail.smtp.starttls.enable"))
        .isEqualTo("true");
    assertThat(mailSender.getJavaMailProperties().getProperty("mail.smtp.starttls.required"))
        .isEqualTo("true");
    assertThat(mailSender.getJavaMailProperties().getProperty("mail.smtp.ssl.checkserveridentity"))
        .isEqualTo("true");
  }

  @Test
  void googleIdentityRequiresVerifiedEmailAndUsesStableSubjectMapping() {
    assertThatThrownBy(
            () ->
                googleIdentityService.authenticateVerifiedIdentity(
                    "google-subject-unverified", "unverified@example.com", "Unverified", false))
        .isInstanceOf(BadCredentialsException.class);

    var first =
        googleIdentityService.authenticateVerifiedIdentity(
            "google-subject-" + UUID.randomUUID(),
            "google-" + UUID.randomUUID() + "@example.com",
            "Google User",
            true);
    testUsers.add(first.user());
    assertThat(first.user().getPasswordHash()).isNull();
    assertThat(googleIdentityService.hasGoogleIdentity(first.user().getId())).isTrue();
    var repeated =
        googleIdentityService.authenticateVerifiedIdentity(
            jdbc.queryForObject(
                "SELECT provider_subject FROM external_auth_identity WHERE user_id = ?",
                String.class,
                first.user().getId()),
            first.user().getEmail(),
            "Changed Name",
            true);
    assertThat(repeated.user().getId()).isEqualTo(first.user().getId());
  }

  @Test
  void googleIdentityRequiresExplicitPasswordAccountLinkingForExistingEmail() {
    User user = createUser("link");
    var result =
        googleIdentityService.authenticateVerifiedIdentity(
            "google-link-" + UUID.randomUUID(), user.getEmail(), "Linked User", true);

    assertThat(result.type()).isEqualTo(GoogleIdentityService.ResultType.LINK_REQUIRED);
    assertThat(googleIdentityService.hasGoogleIdentity(user.getId())).isFalse();
    googleIdentityService.linkToPasswordAccount(
        "google-link-linked-" + UUID.randomUUID(), user.getEmail());
    assertThat(googleIdentityService.hasGoogleIdentity(user.getId())).isTrue();
    assertThat(userRepository.findById(user.getId()).orElseThrow().getEmailVerifiedAt())
        .isNotNull();
  }

  private User createUser(String prefix) {
    User user = new User();
    user.setEmail(prefix + "-" + UUID.randomUUID() + "@example.com");
    user.setDisplayName("Test User");
    user.setPasswordHash(passwordEncoder.encode("OldStrongPassword123!"));
    user.setTimezone("UTC");
    user.setAccountStatus(AccountStatus.ACTIVE);
    user.setEmailVerifiedAt(java.time.OffsetDateTime.now(java.time.ZoneOffset.UTC));
    testUsers.add(userRepository.saveAndFlush(user));
    return testUsers.get(testUsers.size() - 1);
  }

  /** A saved session signed in as {@code user}; returns its id. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  private String signedInSession(User user) {
    // Through the public interface: the store's own session class isn't accessible here.
    FindByIndexNameSessionRepository store = sessionRepository;
    org.springframework.session.Session session = store.createSession();
    session.setAttribute(
        FindByIndexNameSessionRepository.PRINCIPAL_NAME_INDEX_NAME, user.getEmail());
    store.save(session);
    assertThat(sessionRepository.findById(session.getId())).isNotNull();
    return session.getId();
  }

  private String issueResetToken(User user) {
    passwordResetService.request(user.getEmail(), uniqueTestIp());
    var token = org.mockito.ArgumentCaptor.forClass(String.class);
    verify(mailer, org.mockito.Mockito.timeout(2000))
        .sendReset(eq(user.getEmail()), token.capture(), any(Duration.class));
    return token.getValue();
  }

  private String checkResetLink(String token) throws Exception {
    MvcResult csrf = csrf(null);
    return mockMvc
        .perform(
            post("/api/auth/password-reset/check")
                .cookie(csrf.getResponse().getCookie("SESSION"))
                .header("X-CSRF-TOKEN", readCsrf(csrf).token())
                .with(
                    request -> {
                      request.setRemoteAddr(uniqueTestIp());
                      return request;
                    })
                .contentType(APPLICATION_JSON)
                .content(objectMapper.writeValueAsString(java.util.Map.of("token", token))))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getContentAsString();
  }

  private Cookie login(String email, String password) throws Exception {
    MvcResult csrf = csrf(null);
    MvcResult result =
        mockMvc
            .perform(
                post("/api/auth/login")
                    .cookie(csrf.getResponse().getCookie("SESSION"))
                    .header("X-CSRF-TOKEN", readCsrf(csrf).token())
                    .contentType(APPLICATION_JSON)
                    .content(
                        objectMapper.writeValueAsString(
                            java.util.Map.of("email", email, "password", password))))
            .andExpect(status().isOk())
            .andReturn();
    return result.getResponse().getCookie("SESSION");
  }

  private String attemptLogin(String email, String password) throws Exception {
    MvcResult csrf = csrf(null);
    MvcResult result =
        mockMvc
            .perform(
                post("/api/auth/login")
                    .cookie(csrf.getResponse().getCookie("SESSION"))
                    .header("X-CSRF-TOKEN", readCsrf(csrf).token())
                    .contentType(APPLICATION_JSON)
                    .content(
                        objectMapper.writeValueAsString(
                            java.util.Map.of("email", email, "password", password))))
            .andExpect(status().isUnauthorized())
            .andReturn();
    return result.getResponse().getContentAsString();
  }

  private MvcResult csrf(Cookie session) throws Exception {
    var request = get("/api/auth/csrf");
    if (session != null) request.cookie(session);
    return mockMvc.perform(request).andExpect(status().isOk()).andReturn();
  }

  private CsrfResponse readCsrf(MvcResult result) throws Exception {
    return objectMapper.readValue(result.getResponse().getContentAsString(), CsrfResponse.class);
  }

  private String uniqueTestIp() {
    int first = UUID.randomUUID().hashCode() & 0xff;
    int second = UUID.randomUUID().hashCode() & 0xff;
    return "198.51." + first + "." + second;
  }

  /** The limiter's key for an identifier: HMAC-SHA256 of the identifier alone. */
  private String rateLimitSubject(String identifier) {
    try {
      var mac = javax.crypto.Mac.getInstance("HmacSHA256");
      mac.init(
          new javax.crypto.spec.SecretKeySpec(
              "local-test-only-hmac-secret-minimum-32".getBytes(StandardCharsets.UTF_8),
              "HmacSHA256"));
      return HexFormat.of().formatHex(mac.doFinal(identifier.getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.GeneralSecurityException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private String hmac(String scope, String identifier) {
    try {
      var mac = javax.crypto.Mac.getInstance("HmacSHA256");
      mac.init(
          new javax.crypto.spec.SecretKeySpec(
              "local-test-only-hmac-secret-minimum-32".getBytes(StandardCharsets.UTF_8),
              "HmacSHA256"));
      return HexFormat.of()
          .formatHex(mac.doFinal((scope + ":" + identifier).getBytes(StandardCharsets.UTF_8)));
    } catch (java.security.GeneralSecurityException exception) {
      throw new IllegalStateException(exception);
    }
  }
}
