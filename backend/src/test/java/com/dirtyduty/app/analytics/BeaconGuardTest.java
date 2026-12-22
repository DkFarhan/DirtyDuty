package com.dirtyduty.app.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class BeaconGuardTest {

  @Test
  void eachAddressGetsItsLimitPerMinute() {
    AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2030-01-01T10:00:05Z"));
    Clock clock =
        new Clock() {
          @Override
          public ZoneOffset getZone() {
            return ZoneOffset.UTC;
          }

          @Override
          public Clock withZone(java.time.ZoneId zone) {
            return this;
          }

          @Override
          public Instant instant() {
            return now.get();
          }
        };
    BeaconGuard guard = new BeaconGuard(3, clock);
    for (int i = 0; i < 3; i++) assertThat(guard.allow("10.0.0.1")).isTrue();
    assertThat(guard.allow("10.0.0.1")).isFalse();
    assertThat(guard.allow("10.0.0.2")).isTrue();

    now.set(Instant.parse("2030-01-01T10:01:00Z"));
    assertThat(guard.allow("10.0.0.1")).isTrue();
  }

  @Test
  void obviousBotsAndMissingAgentsAreDropped() {
    assertThat(BeaconGuard.isBot(null)).isTrue();
    assertThat(BeaconGuard.isBot(" ")).isTrue();
    assertThat(BeaconGuard.isBot("Mozilla/5.0 (compatible; bingbot/2.0)")).isTrue();
    assertThat(BeaconGuard.isBot("curl/8.4.0")).isTrue();
    assertThat(BeaconGuard.isBot("Mozilla/5.0 (X11; Linux x86_64) HeadlessChrome/120.0")).isTrue();
    assertThat(
            BeaconGuard.isBot(
                "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/605.1.15 Safari/605.1"))
        .isFalse();
  }
}
