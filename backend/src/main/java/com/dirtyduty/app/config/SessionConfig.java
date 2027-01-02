package com.dirtyduty.app.config;

import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.jdbc.JdbcIndexedSessionRepository;
import org.springframework.session.jdbc.PostgreSqlJdbcIndexedSessionRepositoryCustomizer;
import org.springframework.session.jdbc.config.annotation.web.http.EnableJdbcHttpSession;

/**
 * A new session starts with the short signed-out timeout; {@link
 * com.dirtyduty.app.security.SessionCredentials} gives it the full one when someone signs in. Each
 * stored session keeps its own timeout, so sessions already signed in are unaffected.
 */
@Configuration
@EnableJdbcHttpSession
public class SessionConfig {

  /** Two requests at once may add the same thing to their session: the later one stays. */
  @Bean
  PostgreSqlJdbcIndexedSessionRepositoryCustomizer sessionAttributesAtOnceCustomizer() {
    return new PostgreSqlJdbcIndexedSessionRepositoryCustomizer();
  }

  @Bean
  SessionRepositoryCustomizer<JdbcIndexedSessionRepository> sessionTimeoutCustomizer(
      @Value("${app.auth.signed-out-session-timeout:30m}") Duration signedOutTimeout) {
    return sessionRepository -> sessionRepository.setDefaultMaxInactiveInterval(signedOutTimeout);
  }
}
