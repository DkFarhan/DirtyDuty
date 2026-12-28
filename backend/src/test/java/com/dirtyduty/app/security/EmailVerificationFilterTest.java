package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.dirtyduty.app.service.EmailVerificationService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import tools.jackson.databind.json.JsonMapper;

class EmailVerificationFilterTest {
  private final EmailVerificationService verification =
      org.mockito.Mockito.mock(EmailVerificationService.class);
  private final EmailVerificationFilter filter =
      new EmailVerificationFilter(verification, JsonMapper.builder().build());

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void blocksBusinessApiRequestsForAuthenticatedUnverifiedUsers() throws Exception {
    when(verification.isVerified("pending@example.com")).thenReturn(false);
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                "pending@example.com", null, java.util.List.of()));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/households");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = org.mockito.Mockito.mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(response.getContentAsString()).contains("EMAIL_VERIFICATION_REQUIRED");
    verify(verification).isVerified("pending@example.com");
    verifyNoInteractions(chain);
  }

  @Test
  void matchesTheDecodedPathSoAnEncodedApiPathIsBlockedToo() throws Exception {
    when(verification.isVerified("pending@example.com")).thenReturn(false);
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                "pending@example.com", null, java.util.List.of()));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/%61pi/households");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = org.mockito.Mockito.mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    assertThat(response.getStatus()).isEqualTo(403);
    assertThat(response.getContentAsString()).contains("EMAIL_VERIFICATION_REQUIRED");
    verifyNoInteractions(chain);

    // The exemptions match the decoded path as well.
    MockHttpServletRequest exempt = new MockHttpServletRequest("GET", "/%61pi/auth/me");
    MockHttpServletResponse exemptResponse = new MockHttpServletResponse();
    filter.doFilter(exempt, exemptResponse, chain);
    verify(chain).doFilter(exempt, exemptResponse);
  }

  @ParameterizedTest
  @ValueSource(strings = {"/api/auth/me", "/api/auth/session"})
  void keepsSessionAndVerificationRoutesAvailableBeforeVerification(String path) throws Exception {
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                "pending@example.com", null, java.util.List.of()));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", path);
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = org.mockito.Mockito.mock(FilterChain.class);

    filter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
    verifyNoInteractions(verification);
  }

  @Test
  void disabledVerificationDoesNotBlockAnUnverifiedExistingAccount() throws Exception {
    EmailVerificationService disabledVerification =
        new EmailVerificationService(
            org.mockito.Mockito.mock(org.springframework.jdbc.core.JdbcTemplate.class),
            org.mockito.Mockito.mock(com.dirtyduty.app.repository.UserRepository.class),
            org.mockito.Mockito.mock(com.dirtyduty.app.service.EmailVerificationMailer.class),
            org.mockito.Mockito.mock(
                org.springframework.security.crypto.password.PasswordEncoder.class),
            org.mockito.Mockito.mock(
                org.springframework.transaction.PlatformTransactionManager.class),
            org.mockito.Mockito.mock(org.springframework.context.ApplicationEventPublisher.class),
            "",
            false);
    EmailVerificationFilter disabledFilter =
        new EmailVerificationFilter(disabledVerification, JsonMapper.builder().build());
    SecurityContextHolder.getContext()
        .setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(
                "legacy@example.com", null, java.util.List.of()));
    MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/households");
    MockHttpServletResponse response = new MockHttpServletResponse();
    FilterChain chain = org.mockito.Mockito.mock(FilterChain.class);

    disabledFilter.doFilter(request, response, chain);

    verify(chain).doFilter(request, response);
    assertThat(response.getStatus()).isEqualTo(200);
  }
}
