package com.dirtyduty.app.controller;

import com.dirtyduty.app.analytics.InsightsAccess;
import com.dirtyduty.app.analytics.ProductEvents;
import com.dirtyduty.app.config.AuthFeatureConfiguration;
import com.dirtyduty.app.dto.auth.AuthProvidersResponse;
import com.dirtyduty.app.dto.auth.ChangePasswordRequest;
import com.dirtyduty.app.dto.auth.CompleteEmailVerificationRecoveryRequest;
import com.dirtyduty.app.dto.auth.CorrectPendingEmailRequest;
import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.DeleteAccountRequest;
import com.dirtyduty.app.dto.auth.EmailVerificationStatusResponse;
import com.dirtyduty.app.dto.auth.GoogleLinkRequest;
import com.dirtyduty.app.dto.auth.LegalAcceptanceRequest;
import com.dirtyduty.app.dto.auth.LegalAcceptanceResponse;
import com.dirtyduty.app.dto.auth.LoginRequest;
import com.dirtyduty.app.dto.auth.LoginResponse;
import com.dirtyduty.app.dto.auth.PasswordResetCheckRequest;
import com.dirtyduty.app.dto.auth.PasswordResetConfirmRequest;
import com.dirtyduty.app.dto.auth.PasswordResetRequest;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.dto.auth.RegisterResponse;
import com.dirtyduty.app.dto.auth.VerifyEmailRequest;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.exception.AgeRequirementException;
import com.dirtyduty.app.exception.PasswordResetRateLimitedException;
import com.dirtyduty.app.exception.PasswordResetSamePasswordException;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.security.ClientIps;
import com.dirtyduty.app.security.CredentialsVersionedUser;
import com.dirtyduty.app.security.SecurityEvents;
import com.dirtyduty.app.security.SessionCredentials;
import com.dirtyduty.app.service.AccountRecoveryService;
import com.dirtyduty.app.service.AuthService;
import com.dirtyduty.app.service.EmailVerificationService;
import com.dirtyduty.app.service.GoogleIdentityService;
import com.dirtyduty.app.service.LegalAcceptanceService;
import com.dirtyduty.app.service.PasswordLoginProtectionService;
import com.dirtyduty.app.service.PasswordResetService;
import com.dirtyduty.app.service.RecentReauthenticationService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.userdetails.UserDetails;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

  private final AuthService authService;
  private final AuthenticationManager authenticationManager;
  private final SecurityContextRepository securityContextRepository;
  private final SessionAuthenticationStrategy sessionAuthenticationStrategy;
  private final UserRepository userRepository;
  private final GoogleIdentityService googleIdentityService;
  private final PasswordResetService passwordResetService;
  private final AccountRecoveryService accountRecoveryService;
  private final AuthFeatureConfiguration authFeatures;
  private final RecentReauthenticationService recentReauthenticationService;
  private final LegalAcceptanceService legalAcceptanceService;
  private final PasswordLoginProtectionService loginProtection;
  private final EmailVerificationService emailVerificationService;
  private final ProductEvents productEvents;
  private final InsightsAccess insightsAccess;
  private final java.time.Clock clock;
  private final SessionCredentials sessionCredentials;
  private final UserDetailsService userDetailsService;

  public AuthController(
      AuthService authService,
      AuthenticationManager authenticationManager,
      SecurityContextRepository securityContextRepository,
      SessionAuthenticationStrategy sessionAuthenticationStrategy,
      UserRepository userRepository,
      GoogleIdentityService googleIdentityService,
      PasswordResetService passwordResetService,
      AccountRecoveryService accountRecoveryService,
      AuthFeatureConfiguration authFeatures,
      RecentReauthenticationService recentReauthenticationService,
      LegalAcceptanceService legalAcceptanceService,
      PasswordLoginProtectionService loginProtection,
      EmailVerificationService emailVerificationService,
      ProductEvents productEvents,
      InsightsAccess insightsAccess,
      java.time.Clock clock,
      SessionCredentials sessionCredentials,
      UserDetailsService userDetailsService) {
    this.authService = authService;
    this.authenticationManager = authenticationManager;
    this.securityContextRepository = securityContextRepository;
    this.sessionAuthenticationStrategy = sessionAuthenticationStrategy;
    this.userRepository = userRepository;
    this.googleIdentityService = googleIdentityService;
    this.passwordResetService = passwordResetService;
    this.accountRecoveryService = accountRecoveryService;
    this.authFeatures = authFeatures;
    this.recentReauthenticationService = recentReauthenticationService;
    this.legalAcceptanceService = legalAcceptanceService;
    this.loginProtection = loginProtection;
    this.emailVerificationService = emailVerificationService;
    this.productEvents = productEvents;
    this.insightsAccess = insightsAccess;
    this.clock = clock;
    this.sessionCredentials = sessionCredentials;
    this.userDetailsService = userDetailsService;
  }

  @PostMapping("/register")
  public ResponseEntity<RegisterResponse> register(
      @Valid @RequestBody RegisterRequest request,
      HttpServletRequest httpRequest,
      HttpServletResponse httpResponse) {
    RegisterResponse response = authService.register(request, ClientIps.of(httpRequest));
    String deliveryState = null;
    if (emailVerificationService.isEnabled()) {
      deliveryState = emailVerificationService.sendReservedInitial(response.userId());
    }
    establishSession(
        // A new account starts at version 0, and every later password change raises it.
        justSetPassword(
            request.email().trim().toLowerCase(Locale.ROOT),
            details -> details.getCredentialsVersion() == 0),
        httpRequest,
        httpResponse);
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            new RegisterResponse(
                response.userId(), response.displayName(), response.email(), false, deliveryState));
  }

  @GetMapping("/csrf")
  public CsrfResponse csrf(CsrfToken csrfToken) {
    return new CsrfResponse(csrfToken.getToken(), csrfToken.getHeaderName());
  }

  /** Accepts the current terms and, while it is still needed, answers the age question. */
  @PostMapping("/legal-acceptance")
  public LegalAcceptanceResponse acceptLegalDocuments(
      @Valid @RequestBody LegalAcceptanceRequest request,
      Authentication authentication,
      HttpServletRequest httpRequest) {
    // accept() has committed by now, whichever way it went.
    return switch (legalAcceptanceService.accept(
        authentication.getName(), request.userId(), request.bornIn())) {
      case LegalAcceptanceService.Result.Accepted accepted -> accepted.response();
      case LegalAcceptanceService.Result.Locked locked ->
          throw new AgeRequirementException(AgeRequirementException.ACCOUNT_LOCKED);
      case LegalAcceptanceService.Result.OtherAccount other ->
          throw new ResponseStatusException(
              HttpStatus.CONFLICT, "You are signed in to a different account now.");
      case LegalAcceptanceService.Result.Deleted deleted -> {
        signOut(httpRequest);
        throw new AgeRequirementException(AgeRequirementException.NOT_ALLOWED);
      }
    };
  }

  private static void signOut(HttpServletRequest httpRequest) {
    SecurityContextHolder.clearContext();
    if (httpRequest.getSession(false) != null) {
      httpRequest.getSession(false).invalidate();
    }
  }

  @GetMapping("/providers")
  public AuthProvidersResponse providers() {
    return new AuthProvidersResponse(
        authFeatures.googleEnabled(),
        authFeatures.passwordResetEnabled(),
        authFeatures.emailVerificationEnabled());
  }

  @GetMapping("/email-verification/status")
  public EmailVerificationStatusResponse emailVerificationStatus(Authentication authentication) {
    return emailVerificationService.status(authentication.getName());
  }

  @PostMapping("/email-verification/resend")
  public EmailVerificationStatusResponse resendVerificationCode(
      Authentication authentication, HttpServletRequest request) {
    emailVerificationService.resend(authentication.getName(), ClientIps.of(request));
    return emailVerificationService.status(authentication.getName());
  }

  @PostMapping("/email-verification/verify")
  public ResponseEntity<Void> verifyEmail(
      @Valid @RequestBody VerifyEmailRequest request,
      Authentication authentication,
      HttpServletRequest httpRequest) {
    if (!emailVerificationService.verify(
        authentication.getName(), request.code(), ClientIps.of(httpRequest))) {
      throw new com.dirtyduty.app.exception.EmailVerificationInvalidCodeException();
    }
    // verify() has committed by now.
    userRepository
        .findByEmailIgnoreCase(authentication.getName())
        .ifPresent(user -> productEvents.emailVerified(user.getId()));
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/email-verification/correct-email")
  public ResponseEntity<Void> correctPendingEmail(
      @Valid @RequestBody CorrectPendingEmailRequest request,
      Authentication authentication,
      HttpServletRequest httpRequest) {
    authenticatePassword(authentication.getName(), request.password(), ClientIps.of(httpRequest));
    emailVerificationService.correctPendingEmail(authentication.getName(), request.email());
    SecurityContextHolder.clearContext();
    if (httpRequest.getSession(false) != null) httpRequest.getSession(false).invalidate();
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/email-verification/recovery/complete")
  public ResponseEntity<?> completeEmailVerificationRecovery(
      @Valid @RequestBody CompleteEmailVerificationRecoveryRequest request,
      HttpServletRequest httpRequest,
      HttpServletResponse httpResponse) {
    User user;
    try {
      user =
          emailVerificationService.completeRecovery(
              request.email(), request.code(), request.newPassword(), ClientIps.of(httpRequest));
    } catch (PasswordResetSamePasswordException exception) {
      return ResponseEntity.badRequest().body(java.util.Map.of("message", exception.getMessage()));
    }
    // Recovery verified the mailbox; completeRecovery() has committed by now.
    productEvents.emailVerified(user.getId());
    String savedHash = user.getPasswordHash();
    establishSession(
        justSetPassword(
            user.getEmail(), details -> Objects.equals(savedHash, details.getPassword())),
        httpRequest,
        httpResponse);
    return ResponseEntity.ok(loginResponse(user));
  }

  @PostMapping("/password-reset/request")
  public ResponseEntity<java.util.Map<String, String>> requestPasswordReset(
      @Valid @RequestBody PasswordResetRequest request, HttpServletRequest httpRequest) {
    String message =
        accountRecoveryService.requestInstructions(request.email(), ClientIps.of(httpRequest));
    return ResponseEntity.ok(java.util.Map.of("message", message));
  }

  /**
   * Whether a reset link still works, so the page can say so before asking for a new password.
   * Answers only {valid: true|false}; the token travels in the body and is never logged.
   */
  @PostMapping("/password-reset/check")
  public ResponseEntity<java.util.Map<String, Boolean>> checkPasswordReset(
      @RequestBody PasswordResetCheckRequest request, HttpServletRequest httpRequest) {
    Boolean valid = passwordResetService.check(request.token(), ClientIps.of(httpRequest));
    if (valid == null) {
      return ResponseEntity.status(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS).build();
    }
    return ResponseEntity.ok(java.util.Map.of("valid", valid));
  }

  @PostMapping("/password-reset/confirm")
  public ResponseEntity<java.util.Map<String, String>> confirmPasswordReset(
      @Valid @RequestBody PasswordResetConfirmRequest request, HttpServletRequest httpRequest) {
    boolean changed;
    try {
      changed =
          passwordResetService.confirm(
              request.token(), request.newPassword(), ClientIps.of(httpRequest));
    } catch (PasswordResetSamePasswordException exception) {
      return ResponseEntity.badRequest().body(java.util.Map.of("message", exception.getMessage()));
    } catch (PasswordResetRateLimitedException exception) {
      // Not "invalid or expired": the link may still work once the window passes.
      return ResponseEntity.status(HttpStatus.TOO_MANY_REQUESTS)
          .body(java.util.Map.of("message", exception.getMessage()));
    }
    if (!changed) {
      return ResponseEntity.badRequest()
          .body(java.util.Map.of("message", "This reset link is invalid or expired."));
    }
    return ResponseEntity.ok(java.util.Map.of("message", "Password changed successfully."));
  }

  @PostMapping("/google/link")
  public ResponseEntity<Void> linkGoogleAccount(
      @Valid @RequestBody GoogleLinkRequest request,
      HttpServletRequest httpRequest,
      HttpServletResponse httpResponse) {
    var session = httpRequest.getSession(false);
    if (session == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    Object subject = session.getAttribute(GoogleIdentityService.PENDING_SUBJECT);
    Object email = session.getAttribute(GoogleIdentityService.PENDING_EMAIL);
    Object created = session.getAttribute(GoogleIdentityService.PENDING_CREATED);
    if (!(subject instanceof String providerSubject)
        || !(email instanceof String verifiedEmail)
        || !(created instanceof Long createdAt)
        || Instant.now().toEpochMilli() - createdAt > 10 * 60 * 1000) {
      clearPendingLink(session);
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    }

    try {
      Authentication authentication =
          authenticatePassword(verifiedEmail, request.password(), ClientIps.of(httpRequest));
      googleIdentityService.linkToPasswordAccount(providerSubject, verifiedEmail);
      sessionAuthenticationStrategy.onAuthentication(authentication, httpRequest, httpResponse);
      session.removeAttribute(GoogleIdentityService.PENDING_SUBJECT);
      session.removeAttribute(GoogleIdentityService.PENDING_EMAIL);
      session.removeAttribute(GoogleIdentityService.PENDING_CREATED);
      session.setAttribute(
          GoogleIdentityService.REAUTHENTICATION_TIME, Instant.now().toEpochMilli());
      sessionCredentials.signIn(
          authentication, securityContextRepository, httpRequest, httpResponse);
      return ResponseEntity.noContent().build();
    } catch (BadCredentialsException exception) {
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Unable to link Google account.");
    } catch (DataIntegrityViolationException exception) {
      throw new ResponseStatusException(HttpStatus.CONFLICT, "Unable to link Google account.");
    }
  }

  @GetMapping("/google/reauthenticate")
  public ResponseEntity<Void> reauthenticateWithGoogle(
      Authentication authentication,
      HttpServletRequest request,
      @RequestParam(defaultValue = "privacy-security") String returnTo) {
    if (!authFeatures.googleEnabled()) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    }
    if (!GoogleIdentityService.isReauthReturnScreen(returnTo)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
    var session = request.getSession(true);
    session.removeAttribute(GoogleIdentityService.REAUTHENTICATION_TIME);
    session.setAttribute(GoogleIdentityService.OAUTH_INTENT, true);
    session.setAttribute(GoogleIdentityService.PENDING_EMAIL, authentication.getName());
    session.setAttribute(GoogleIdentityService.REAUTH_RETURN_SCREEN, returnTo);
    return ResponseEntity.status(HttpStatus.FOUND)
        .header("Location", "/api/auth/oauth2/authorization/google")
        .build();
  }

  @PostMapping("/login")
  public LoginResponse login(
      @Valid @RequestBody LoginRequest request,
      HttpServletRequest httpRequest,
      HttpServletResponse httpResponse) {
    String normalizedEmail = request.email().trim().toLowerCase(Locale.ROOT);
    Authentication authentication =
        authenticatePassword(normalizedEmail, request.password(), ClientIps.of(httpRequest));

    establishSession(authentication, httpRequest, httpResponse);

    User user =
        userRepository
            .findByEmailIgnoreCase(normalizedEmail)
            .orElseThrow(() -> new IllegalStateException("Authenticated user is unavailable"));
    SecurityEvents.loginSucceeded(user.getId());
    return loginResponse(user);
  }

  /**
   * Signed in as someone whose password this request has just saved. Checking it again would only
   * hash it twice, and could be refused as busy after the change had already been made.
   *
   * @param stillSaved whether the account still has that password; if it was replaced meanwhile,
   *     the answer is as for a wrong password
   */
  private Authentication justSetPassword(
      String email, Predicate<CredentialsVersionedUser> stillSaved) {
    UserDetails details = userDetailsService.loadUserByUsername(email);
    if (!(details instanceof CredentialsVersionedUser user) || !stillSaved.test(user)) {
      throw new BadCredentialsException("The password was replaced meanwhile.");
    }
    return UsernamePasswordAuthenticationToken.authenticated(
        details, null, details.getAuthorities());
  }

  private void establishSession(
      Authentication authentication,
      HttpServletRequest httpRequest,
      HttpServletResponse httpResponse) {
    sessionAuthenticationStrategy.onAuthentication(authentication, httpRequest, httpResponse);
    sessionCredentials.signIn(authentication, securityContextRepository, httpRequest, httpResponse);
  }

  private Authentication authenticatePassword(String email, String password, String sourceIp) {
    return loginProtection.attempt(
        email,
        sourceIp,
        () ->
            authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(email, password)));
  }

  @GetMapping("/me")
  public LoginResponse me(Authentication authentication, HttpServletRequest request) {
    User user =
        userRepository
            .findByEmailIgnoreCase(authentication.getName())
            .orElseThrow(() -> new IllegalStateException("Authenticated user is unavailable"));
    recordActive(user, request);
    return loginResponse(user);
  }

  /**
   * Whether anyone is signed in, for a server deciding what "/" shows: 204, or the same 401 as
   * {@link #me} from the filters. Unlike {@link #me} it isn't an app load, so it records nothing.
   */
  @GetMapping("/session")
  public ResponseEntity<Void> session() {
    return ResponseEntity.noContent().build();
  }

  static final String ACTIVE_DAY_ATTRIBUTE = "dd.productEvents.activeDay";

  /**
   * Usage analytics: an authenticated app load counts as active once per UTC day. The session
   * remembers the day it was recorded (and when "came back after a week" is next due), so most
   * loads cost nothing.
   */
  private void recordActive(User user, HttpServletRequest request) {
    var session = request.getSession(false);
    Instant now = clock.instant();
    java.time.LocalDate today = now.atOffset(java.time.ZoneOffset.UTC).toLocalDate();
    if (session != null
        && session.getAttribute(ACTIVE_DAY_ATTRIBUTE) instanceof String cached
        && covers(cached, user.getId(), now, today)) {
      return;
    }
    ProductEvents.ActiveDay recorded = productEvents.active(user.getId());
    if (recorded != null && session != null) {
      // Keyed by the person: a session can outlive a sign-in as someone else.
      String value =
          user.getId()
              + "|"
              + recorded.day()
              + "|"
              + (recorded.returnSettled()
                  ? "settled"
                  : String.valueOf(recorded.returnDueAt().toEpochMilli()));
      session.setAttribute(ACTIVE_DAY_ATTRIBUTE, value);
    }
  }

  private static boolean covers(
      String cached, UUID userId, Instant now, java.time.LocalDate today) {
    try {
      String[] parts = cached.split("\\|", 3);
      if (!UUID.fromString(parts[0]).equals(userId)) return false;
      java.time.LocalDate day = java.time.LocalDate.parse(parts[1]);
      boolean settled = parts[2].equals("settled");
      Instant due = settled ? null : Instant.ofEpochMilli(Long.parseLong(parts[2]));
      return new ProductEvents.ActiveDay(day, settled, due).coversNow(now, today);
    } catch (RuntimeException exception) {
      return false;
    }
  }

  private LoginResponse loginResponse(User user) {
    List<String> providers = new ArrayList<>();
    if (user.getPasswordHash() != null) providers.add("PASSWORD");
    if (googleIdentityService.hasGoogleIdentity(user.getId())) providers.add("GOOGLE");
    boolean reviewDue = legalAcceptanceService.isAcceptanceRequired(user);
    return new LoginResponse(
        user.getId(),
        user.getDisplayName(),
        user.getEmail(),
        user.getEmailVerifiedAt() != null,
        user.getPasswordHash() != null,
        List.copyOf(providers),
        reviewDue,
        legalAcceptanceService.isAgeConfirmationRequired(user),
        user.getAgeRefusedAt() != null,
        user.getLegalAcceptedAt() == null,
        reviewDue ? authService.ownedHouseholds(user.getId()) : List.of(),
        !user.isDisplayNamePersonalizationCompleted(),
        insightsAccess.isAdmin(user));
  }

  private void clearPendingLink(jakarta.servlet.http.HttpSession session) {
    session.removeAttribute(GoogleIdentityService.PENDING_SUBJECT);
    session.removeAttribute(GoogleIdentityService.PENDING_EMAIL);
    session.removeAttribute(GoogleIdentityService.PENDING_CREATED);
  }

  @PostMapping("/change-password")
  public ResponseEntity<Void> changePassword(
      @Valid @RequestBody ChangePasswordRequest request,
      Authentication authentication,
      HttpServletRequest httpRequest) {
    authService.changePassword(
        authentication.getName(),
        request.currentPassword(),
        request.newPassword(),
        ClientIps.of(httpRequest));
    return ResponseEntity.noContent().build();
  }

  /** Signs out every other session of this account; this one stays signed in. */
  @PostMapping("/sign-out-others")
  public ResponseEntity<Void> signOutOtherDevices(
      Authentication authentication, HttpServletRequest httpRequest) {
    var session = httpRequest.getSession(false);
    if (session == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
    authService.signOutOtherDevices(authentication.getName(), session.getId());
    return ResponseEntity.noContent().build();
  }

  @PostMapping("/delete-account")
  public ResponseEntity<Void> deleteAccount(
      @Valid @RequestBody DeleteAccountRequest request,
      Authentication authentication,
      HttpServletRequest httpRequest) {
    boolean recent = recentReauthenticationService.consume(httpRequest);
    authService.deleteAccount(
        authentication.getName(),
        request.password(),
        request.email(),
        recent,
        ClientIps.of(httpRequest));
    signOut(httpRequest);
    return ResponseEntity.noContent().build();
  }
}
