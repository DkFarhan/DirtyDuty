package com.dirtyduty.app.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class CspReportsTest {
  /** A clock the test moves by hand. */
  static final class TestClock extends Clock {
    long millis = 1_800_000_000_000L; // the start of a minute

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis);
    }
  }

  @Test
  void eachAddressGetsTwentyReportsAMinute() {
    TestClock clock = new TestClock();
    CspReports reports = new CspReports(clock);
    for (int i = 0; i < 20; i++) assertThat(reports.allow("203.0.113.1")).isTrue();
    assertThat(reports.allow("203.0.113.1")).isFalse();
    assertThat(reports.allow("203.0.113.2")).isTrue();

    clock.millis += 60_000;
    assertThat(reports.allow("203.0.113.1")).isTrue();
  }

  @Test
  void countsReportsByDirectiveHostAndPath() {
    CspReports reports = new CspReports(new TestClock());
    reports.record("script-src-elem", "https://cdn.example/x.js?q=1", "https://app/join/a?b=c");
    reports.record("script-src-elem", "https://cdn.example/y.js", "https://app/join/a");
    var summary = reports.summary();
    assertThat(summary.total()).isEqualTo(2);
    assertThat(summary.violations())
        .singleElement()
        .satisfies(
            v -> {
              assertThat(v.blockedHost()).isEqualTo("cdn.example");
              assertThat(v.documentPath()).isEqualTo("/join/a");
              assertThat(v.count()).isEqualTo(2);
            });
  }
}
