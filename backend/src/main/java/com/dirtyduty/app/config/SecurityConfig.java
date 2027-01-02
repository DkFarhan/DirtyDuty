package com.dirtyduty.app.config;

import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.security.BoundedPasswordEncoder;
import com.dirtyduty.app.security.CredentialsVersionFilter;
import com.dirtyduty.app.security.CsrfAccessDeniedHandler;
import com.dirtyduty.app.security.CsrfEndpointTokenRepository;
import com.dirtyduty.app.security.CustomUserDetailsService;
import com.dirtyduty.app.security.EmailVerificationFilter;
import com.dirtyduty.app.security.GoogleAuthenticationFailureHandler;
import com.dirtyduty.app.security.GoogleAuthenticationSuccessHandler;
import com.dirtyduty.app.security.GoogleLoginPromptResolver;
import com.dirtyduty.app.security.LegalAcceptanceFilter;
import com.dirtyduty.app.security.NoStoreAuthorizedClientRepository;
import com.dirtyduty.app.security.PasswordHashingGate;
import com.dirtyduty.app.security.SignedOutRequestLimitFilter;
import com.dirtyduty.app.security.SignedOutRequestLimits;
import com.dirtyduty.app.service.EmailVerificationService;
import com.dirtyduty.app.service.LegalAcceptanceService;
import com.dirtyduty.app.service.SentRequests;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.ProviderManager;
import org.springframework.security.authentication.dao.DaoAuthenticationProvider;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizationRequestRedirectFilter;
import org.springframework.security.oauth2.client.web.OAuth2AuthorizedClientRepository;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.session.ChangeSessionIdAuthenticationStrategy;
import org.springframework.security.web.authentication.session.SessionAuthenticationStrategy;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfTokenRepository;
import org.springframework.security.web.savedrequest.NullRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import tools.jackson.databind.json.JsonMapper;

@Configuration
@EnableWebSecurity
public class SecurityConfig {

  @Bean
  public LegalAcceptanceFilter legalAcceptanceFilter(
      LegalAcceptanceService legalAcceptanceService, JsonMapper jsonMapper) {
    return new LegalAcceptanceFilter(legalAcceptanceService, jsonMapper);
  }

  @Bean
  public CredentialsVersionFilter credentialsVersionFilter(
      UserRepository userRepository, SessionRepository<? extends Session> sessions) {
    return new CredentialsVersionFilter(userRepository, sessions);
  }

  @Bean
  public EmailVerificationFilter emailVerificationFilter(
      EmailVerificationService emailVerificationService, JsonMapper jsonMapper) {
    return new EmailVerificationFilter(emailVerificationService, jsonMapper);
  }

  @Bean
  public SecurityFilterChain securityFilterChain(
      HttpSecurity http,
      SecurityContextRepository securityContextRepository,
      CsrfTokenRepository csrfTokenRepository,
      AuthenticationEntryPoint authenticationEntryPoint,
      ClientRegistrationRepository clientRegistrationRepository,
      GoogleAuthenticationSuccessHandler googleSuccessHandler,
      GoogleAuthenticationFailureHandler googleFailureHandler,
      CredentialsVersionFilter credentialsVersionFilter,
      LegalAcceptanceFilter legalAcceptanceFilter,
      EmailVerificationFilter emailVerificationFilter,
      SignedOutRequestLimits signedOutRequestLimits,
      AuthFeatureConfiguration authFeatures,
      JsonMapper jsonMapper)
      throws Exception {
    http.csrf(
            csrf ->
                csrf.csrfTokenRepository(csrfTokenRepository)
                    // The household link preview is anonymous and read-only (a name and a count,
                    // rate-limited): no state for a forged request to change, and it mustn't
                    // depend on a signed-out visitor's session having settled.
                    .ignoringRequestMatchers(
                        PathPatternRequestMatcher.withDefaults()
                            .matcher(HttpMethod.POST, "/api/household-links/preview"),
                        // The usage beacon: a token would need a session (a cookie) for every
                        // anonymous visitor. It checks the request's Origin instead.
                        PathPatternRequestMatcher.withDefaults()
                            .matcher(HttpMethod.POST, "/api/events"),
                        // Votes on the public help pages: the same, for the same reason.
                        PathPatternRequestMatcher.withDefaults()
                            .matcher(HttpMethod.POST, "/api/help-votes"),
                        // CSP violation reports: browsers send them with no cookie or token. The
                        // collector only bumps in-memory counters (size-capped, rate-limited).
                        PathPatternRequestMatcher.withDefaults()
                            .matcher(HttpMethod.POST, "/api/csp-report")))
        // Before anything that starts a session for someone signed out.
        .addFilterBefore(
            new SignedOutRequestLimitFilter(
                signedOutRequestLimits, jsonMapper, authFeatures.appBaseUrl()),
            OAuth2AuthorizationRequestRedirectFilter.class)
        // A JSON API: there is no page to return to after signing in, so nothing is remembered (the
        // default stores the refused request in a new session).
        .requestCache(cache -> cache.requestCache(new NullRequestCache()))
        // Same anchor, so these run in this order: a stale session is signed out before anything
        // else answers it.
        .addFilterBefore(
            credentialsVersionFilter,
            org.springframework.security.web.access.intercept.AuthorizationFilter.class)
        .addFilterBefore(
            legalAcceptanceFilter,
            org.springframework.security.web.access.intercept.AuthorizationFilter.class)
        .addFilterBefore(
            emailVerificationFilter,
            org.springframework.security.web.access.intercept.AuthorizationFilter.class)
        .cors(cors -> {})
        .securityContext(context -> context.securityContextRepository(securityContextRepository))
        .sessionManagement(
            session ->
                session
                    .sessionCreationPolicy(SessionCreationPolicy.IF_REQUIRED)
                    .sessionFixation(fixation -> fixation.changeSessionId()))
        .authorizeHttpRequests(
            auth ->
                auth.requestMatchers(HttpMethod.OPTIONS, "/**")
                    .permitAll()
                    .requestMatchers("/actuator/health")
                    .permitAll()
                    .requestMatchers("/api/auth/oauth2/**")
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/auth/providers")
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/auth/csrf")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/auth/password-reset/request")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/auth/password-reset/confirm")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/auth/password-reset/check")
                    .permitAll()
                    .requestMatchers(
                        HttpMethod.POST, "/api/auth/email-verification/recovery/complete")
                    .permitAll()
                    .requestMatchers("/api/auth/email-verification/**")
                    .authenticated()
                    .requestMatchers(HttpMethod.POST, "/api/auth/google/link")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/household-links/preview")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/events")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/help-votes")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/csp-report")
                    .permitAll()
                    // Error dispatches: without this, an exception inside a public endpoint (e.g.
                    // login) is re-dispatched to /error, which then answers a misleading 401.
                    // Error bodies carry no stack trace or exception details (server.error.*).
                    .requestMatchers("/error")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/auth/register")
                    .permitAll()
                    .requestMatchers(HttpMethod.POST, "/api/auth/login")
                    .permitAll()
                    .requestMatchers(HttpMethod.GET, "/api/auth/me", "/api/auth/session")
                    .authenticated()
                    .requestMatchers(HttpMethod.POST, "/api/auth/logout")
                    .authenticated()
                    .requestMatchers(HttpMethod.POST, "/api/auth/change-password")
                    .authenticated()
                    .requestMatchers(HttpMethod.POST, "/api/auth/delete-account")
                    .authenticated()
                    .anyRequest()
                    .authenticated())
        .exceptionHandling(
            exceptions ->
                exceptions
                    .authenticationEntryPoint(authenticationEntryPoint)
                    .accessDeniedHandler(new CsrfAccessDeniedHandler(jsonMapper)))
        .formLogin(AbstractHttpConfigurer::disable)
        .httpBasic(AbstractHttpConfigurer::disable)
        .oauth2Login(
            oauth ->
                oauth
                    .authorizationEndpoint(
                        endpoint ->
                            endpoint
                                .baseUri(SignedOutRequestLimitFilter.OAUTH_START_PATH)
                                .authorizationRequestResolver(
                                    new GoogleLoginPromptResolver(
                                        clientRegistrationRepository,
                                        SignedOutRequestLimitFilter.OAUTH_START_PATH)))
                    .redirectionEndpoint(
                        endpoint -> endpoint.baseUri("/api/auth/oauth2/callback/*"))
                    .authorizedClientRepository(new NoStoreAuthorizedClientRepository())
                    .successHandler(googleSuccessHandler)
                    .failureHandler(googleFailureHandler))
        .logout(
            logout ->
                logout
                    .logoutUrl("/api/auth/logout")
                    .invalidateHttpSession(true)
                    .clearAuthentication(true)
                    .deleteCookies("SESSION")
                    .logoutSuccessHandler(
                        (request, response, authentication) -> response.setStatus(204)));

    return http.build();
  }

  @Bean
  public AuthenticationManager authenticationManager(
      CustomUserDetailsService userDetailsService, PasswordEncoder passwordEncoder) {
    DaoAuthenticationProvider provider = new DaoAuthenticationProvider(userDetailsService);
    provider.setPasswordEncoder(passwordEncoder);
    return new ProviderManager(provider);
  }

  @Bean
  public SecurityContextRepository securityContextRepository() {
    return new HttpSessionSecurityContextRepository();
  }

  @Bean
  public OAuth2AuthorizedClientRepository oauth2AuthorizedClientRepository() {
    return new NoStoreAuthorizedClientRepository();
  }

  @Bean
  public SessionAuthenticationStrategy sessionAuthenticationStrategy() {
    return new ChangeSessionIdAuthenticationStrategy();
  }

  @Bean
  public CsrfTokenRepository csrfTokenRepository() {
    return new CsrfEndpointTokenRepository();
  }

  @Bean
  public AuthenticationEntryPoint authenticationEntryPoint(JsonMapper jsonMapper) {
    return (request, response, exception) -> {
      response.setStatus(401);
      response.setContentType(MediaType.APPLICATION_JSON_VALUE);
      jsonMapper.writeValue(
          response.getOutputStream(),
          Map.of(
              "status", 401,
              "error", "Unauthorized",
              "message", "Authentication required"));
    };
  }

  @Bean
  public CorsConfigurationSource corsConfigurationSource(
      @Value("${app.frontend.origins:http://localhost:3000}") String configuredOrigins) {
    CorsConfiguration configuration = new CorsConfiguration();
    configuration.setAllowedOrigins(
        java.util.Arrays.stream(configuredOrigins.split(","))
            .map(String::trim)
            .filter(origin -> !origin.isBlank())
            .toList());
    configuration.setAllowedMethods(
        java.util.List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
    configuration.setAllowedHeaders(
        java.util.List.of("Accept", "Content-Type", "X-CSRF-TOKEN", SentRequests.HEADER));
    configuration.setAllowCredentials(true);

    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    // Safari sends the page's policy reports from no origin ("null"). No cookies, nothing to read.
    CorsConfiguration reports = new CorsConfiguration();
    reports.setAllowedOrigins(
        java.util.stream.Stream.concat(
                configuration.getAllowedOrigins().stream(), java.util.stream.Stream.of("null"))
            .toList());
    reports.setAllowedMethods(java.util.List.of("POST"));
    reports.setAllowedHeaders(java.util.List.of("Content-Type"));
    source.registerCorsConfiguration("/api/csp-report", reports);
    // The first that matches counts, so this one is last.
    source.registerCorsConfiguration("/**", configuration);
    return source;
  }

  @Bean
  public CookieSerializer cookieSerializer(
      @Value("${app.security.session-cookie-secure:true}") boolean secureCookie,
      @Value("${server.servlet.session.cookie.max-age:365d}") Duration cookieMaxAge) {
    DefaultCookieSerializer serializer = new DefaultCookieSerializer();
    serializer.setCookieName("SESSION");
    serializer.setCookiePath("/");
    serializer.setUseHttpOnlyCookie(true);
    serializer.setCookieMaxAge(Math.toIntExact(cookieMaxAge.toSeconds()));
    serializer.setSameSite("Lax");
    serializer.setUseSecureCookie(secureCookie);
    return serializer;
  }

  @Bean
  public PasswordEncoder passwordEncoder(PasswordHashingGate gate) {
    Map<String, PasswordEncoder> encoders = new HashMap<>();
    encoders.put("bcrypt", new BCryptPasswordEncoder(12));
    encoders.put("argon2", new Argon2PasswordEncoder(16, 32, 1, 19456, 2));

    return new BoundedPasswordEncoder(new DelegatingPasswordEncoder("argon2", encoders), gate);
  }
}
