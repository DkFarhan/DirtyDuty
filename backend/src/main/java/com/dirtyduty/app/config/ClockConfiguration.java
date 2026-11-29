package com.dirtyduty.app.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The system clock in UTC, injected where "now" matters so tests can replace it. */
@Configuration
public class ClockConfiguration {
  @Bean
  public Clock clock() {
    return Clock.systemUTC();
  }
}
