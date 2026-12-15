package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.profile.UpdateProfileRequest;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.service.AuthService;
import com.dirtyduty.app.service.EmailVerificationMailer;
import com.dirtyduty.app.service.PasswordResetEmailRequestedEvent;
import com.dirtyduty.app.service.PasswordResetMailer;
import com.dirtyduty.app.service.PasswordResetService;
import com.dirtyduty.app.service.ProfileService;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.session.FindByIndexNameSessionRepository;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.event.ApplicationEvents;
import org.springframework.test.context.event.RecordApplicationEvents;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/** A password change signs out every other session, even when deleting the sessions fails. */
@SpringBootTest(
    properties = {
      "app.auth.password-reset.enabled=true",
      "app.auth.password-reset.rate-limit-hmac-secret=local-test-only-hmac-secret-minimum-32",
      "app.auth.password-reset.confirm-ip-limit=10",
      "app.base-url=https://dirtyduty.test",
      // The mailer is mocked; no SMTP login, so no credential in the test.
      "spring.mail.host=localhost",
      "spring.mail.properties.mail.smtp.auth=false",
      "MAIL_FROM_ADDRESS=reset@dirtyduty.test",
      "MAIL_STARTTLS_ENABLED=true",
      "MAIL_STARTTLS_REQUIRED=true",
      "MAIL_TLS_VERIFY_SERVER_IDENTITY=true"
    })
@ActiveProfiles("ci")
@AutoConfigureMockMvc
@RecordApplicationEvents
class CredentialsVersionSessionIntegrationTest {
  private final List<User> testUsers = new ArrayList<>();
  private final ObjectMapper objectMapper = new ObjectMapper();

  @Autowired private MockMvc mockMvc;
  @Autowired private PasswordResetService passwordResetService;
  @Autowired private UserRepository userRepository;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private ProfileService profileService;
  @Autowired private AuthService authService;
  @Autowired private AuthenticationManager authenticationManager;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private ApplicationEvents applicationEvents;

  @MockitoBean private PasswordResetMailer mailer;
  @MockitoBean private EmailVerificationMailer emailVerificationMailer;

  /** The real session store; a test can make a sign-out fail. */
  @MockitoSpyBean private JdbcIndexedSessionRepository sessionRepository;

  @AfterEach
  void cleanUp() {
    Mockito.reset(sessionRepository);
    for (User user : testUsers) {
      userRepository.findById(user.getId()).ifPresent(userRepository::delete);
      jdbc.update("DELETE FROM spring_session WHERE principal_name = ?", user.getEmail());
    }
    testUsers.clear();
  }

  @Test
  void aSessionSignedInDuringAResetIsRefusedEvenWhenTheLaterSignOutFails() throws Exception {
    String oldSecret = generatedSecret();
    User user = createUser(oldSecret);
    String token = issueResetToken(user);
    long before = credentialsVersion(user);

    // The sign-out before the reset runs, then someone signs in with the old password (stamped
    // with the version before the reset); the sign-out after the reset commits fails.
    Cookie[] raced = new Cookie[1];
    Mockito.doAnswer(
            invocation -> {
              Object signedOut = invocation.callRealMethod();
              raced[0] = login(user.getEmail(), oldSecret);
              return signedOut;
            })
        .doThrow(new DataAccessResourceFailureException("session store down"))
        .when(sessionRepository)
        .findByPrincipalName(user.getEmail());

    String newSecret = generatedSecret();
    assertThat(passwordResetService.confirm(token, newSecret, uniqueTestIp())).isTrue();
    assertThat(credentialsVersion(user)).isEqualTo(before + 1);
    assertThat(sessionRepository.findById(sessionId(raced[0]))).isNotNull();

    mockMvc.perform(get("/api/auth/me").cookie(raced[0])).andExpect(status().isUnauthorized());
    assertThat(sessionRepository.findById(sessionId(raced[0]))).isNull();

    Cookie fresh = login(user.getEmail(), newSecret);
    mockMvc.perform(get("/api/auth/me").cookie(fresh)).andExpect(status().isOk());
  }

  @Test
  void anUnstampedSessionCountsAsVersionZeroUntilTheNextBump() throws Exception {
    User user = createUser(generatedSecret());
    Cookie unstamped = unstampedSession(user);

    mockMvc.perform(get("/api/auth/me").cookie(unstamped)).andExpect(status().isOk());

    jdbc.update(
        "UPDATE users SET credentials_version = credentials_version + 1 WHERE id = ?",
        user.getId());
    mockMvc.perform(get("/api/auth/me").cookie(unstamped)).andExpect(status().isUnauthorized());
    assertThat(sessionRepository.findById(sessionId(unstamped))).isNull();
  }

  @Test
  void changingThePasswordRefusesTheUsersOtherSessions() throws Exception {
    String oldSecret = generatedSecret();
    User user = createUser(oldSecret);
    Cookie current = login(user.getEmail(), oldSecret);
    Cookie other = login(user.getEmail(), oldSecret);
    // Hide the other session from the delete by principal name, as if deleting it failed.
    jdbc.update(
        "UPDATE spring_session SET principal_name = NULL WHERE session_id = ?", sessionId(other));

    MvcResult csrf = mockMvc.perform(get("/api/auth/csrf").cookie(current)).andReturn();
    CsrfResponse token =
        objectMapper.readValue(csrf.getResponse().getContentAsString(), CsrfResponse.class);
    mockMvc
        .perform(
            post("/api/auth/change-password")
                .cookie(current)
                .header(token.headerName(), token.token())
                .contentType(APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        Map.of("currentPassword", oldSecret, "newPassword", generatedSecret()))))
        .andExpect(status().isNoContent());
    assertThat(sessionRepository.findById(sessionId(other))).isNotNull();

    mockMvc.perform(get("/api/auth/me").cookie(other)).andExpect(status().isUnauthorized());
    assertThat(sessionRepository.findById(sessionId(other))).isNull();
  }

  @Test
  void aProfileSaveFromAReadBeforeAPasswordChangeKeepsTheNewPassword() {
    String oldSecret = generatedSecret();
    String newSecret = generatedSecret();
    User user = createUser(oldSecret);
    String newName = "Renamed " + UUID.randomUUID().toString().substring(0, 8);
    var authentication =
        UsernamePasswordAuthenticationToken.authenticated(user.getEmail(), null, List.of());
    OffsetDateTime[] afterPasswordChange = new OffsetDateTime[1];

    TransactionTemplate outer = new TransactionTemplate(transactionManager);
    TransactionTemplate inner = new TransactionTemplate(transactionManager);
    inner.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    outer.executeWithoutResult(
        status -> {
          // Read as ProfileService does (unlocked), before the password change.
          User stale = userRepository.findByEmailIgnoreCase(user.getEmail()).orElseThrow();
          assertThat(passwordEncoder.matches(oldSecret, stale.getPasswordHash())).isTrue();
          // The password change commits in between.
          inner.executeWithoutResult(
              changed -> authService.changePassword(user.getEmail(), oldSecret, newSecret));
          afterPasswordChange[0] = updatedAt(user);
          // The profile save reuses the stale entity from this transaction's persistence context.
          profileService.update(new UpdateProfileRequest(newName), authentication);
        });

    User stored = userRepository.findById(user.getId()).orElseThrow();
    assertThat(passwordEncoder.matches(newSecret, stored.getPasswordHash())).isTrue();
    assertThat(stored.getDisplayName()).isEqualTo(newName);
    // The profile save itself wrote updated_at (still set by @PreUpdate under @DynamicUpdate).
    assertThat(updatedAt(user)).isAfter(afterPasswordChange[0]);
    assertThat(credentialsVersion(user)).isEqualTo(1L);
    assertThatThrownBy(
            () ->
                authenticationManager.authenticate(
                    new UsernamePasswordAuthenticationToken(user.getEmail(), oldSecret)))
        .isInstanceOf(BadCredentialsException.class);
  }

  private OffsetDateTime updatedAt(User user) {
    return jdbc.queryForObject(
        "SELECT updated_at FROM users WHERE id = ?", OffsetDateTime.class, user.getId());
  }

  private User createUser(String secret) {
    User user = new User();
    user.setEmail("credentials-version-" + UUID.randomUUID() + "@example.com");
    user.setDisplayName("Test User");
    user.setPasswordHash(passwordEncoder.encode(secret));
    user.setTimezone("UTC");
    user.setAccountStatus(AccountStatus.ACTIVE);
    user.setEmailVerifiedAt(OffsetDateTime.now(ZoneOffset.UTC));
    User saved = userRepository.saveAndFlush(user);
    testUsers.add(saved);
    return saved;
  }

  private long credentialsVersion(User user) {
    return jdbc.queryForObject(
        "SELECT credentials_version FROM users WHERE id = ?", Long.class, user.getId());
  }

  /** A session signed in before stamps existed: a security context and no version attribute. */
  @SuppressWarnings({"rawtypes", "unchecked"})
  private Cookie unstampedSession(User user) {
    FindByIndexNameSessionRepository store = sessionRepository;
    org.springframework.session.Session session = store.createSession();
    var principal =
        new org.springframework.security.core.userdetails.User(
            user.getEmail(), "", AuthorityUtils.createAuthorityList("ROLE_USER"));
    session.setAttribute(
        HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY,
        new SecurityContextImpl(
            UsernamePasswordAuthenticationToken.authenticated(
                principal, null, principal.getAuthorities())));
    store.save(session);
    String encoded =
        Base64.getEncoder().encodeToString(session.getId().getBytes(StandardCharsets.UTF_8));
    return new Cookie("SESSION", encoded);
  }

  private String sessionId(Cookie cookie) {
    return new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
  }

  private Cookie login(String email, String secret) throws Exception {
    MvcResult csrf = mockMvc.perform(get("/api/auth/csrf")).andReturn();
    CsrfResponse token =
        objectMapper.readValue(csrf.getResponse().getContentAsString(), CsrfResponse.class);
    return mockMvc
        .perform(
            post("/api/auth/login")
                .cookie(csrf.getResponse().getCookie("SESSION"))
                .header(token.headerName(), token.token())
                .with(
                    request -> {
                      request.setRemoteAddr(uniqueTestIp());
                      return request;
                    })
                .contentType(APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(Map.of("email", email, "password", secret))))
        .andExpect(status().isOk())
        .andReturn()
        .getResponse()
        .getCookie("SESSION");
  }

  /**
   * The token from the event the request publishes on this thread: no waiting for the (mocked,
   * asynchronous) mail delivery.
   */
  private String issueResetToken(User user) {
    applicationEvents.clear();
    passwordResetService.request(user.getEmail(), uniqueTestIp());
    return applicationEvents.stream(PasswordResetEmailRequestedEvent.class)
        .filter(event -> event.email().equals(user.getEmail()))
        .map(PasswordResetEmailRequestedEvent::token)
        .reduce((first, second) -> second)
        .orElseThrow(() -> new AssertionError("No reset email was requested"));
  }

  /** Generated per run: no credential-like literals in the source. */
  private String generatedSecret() {
    return "Pw-" + UUID.randomUUID();
  }

  private String uniqueTestIp() {
    int first = UUID.randomUUID().hashCode() & 0xff;
    int second = UUID.randomUUID().hashCode() & 0xff;
    return "198.51." + first + "." + second;
  }
}
