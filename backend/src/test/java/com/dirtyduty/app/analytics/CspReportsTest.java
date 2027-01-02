package com.dirtyduty.app.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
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
              assertThat(v.documentPath()).isEqualTo("/join/*");
              assertThat(v.count()).isEqualTo(2);
            });
  }

  @Test
  void aPagesAddressNeverShowsACode() {
    String code = UUID.randomUUID().toString().replace("-", "");
    assertThat(
            List.of(
                "https://app/join/" + code,
                "https://app/join/" + code + "/more",
                "https://app/join/abcdef",
                "https://app/JOIN/abcdef",
                "https://app/join%2Fabcdef",
                "https://app//join//abcdef"))
        .allSatisfy(
            page ->
                assertThat(CspReports.documentPath(page))
                    .doesNotContain(code)
                    .doesNotContain("abcdef")
                    .containsIgnoringCase("join/*"));
    assertThat(CspReports.documentPath("https://app/reset-password/" + code))
        .isEqualTo("/reset-password/*");
    assertThat(CspReports.documentPath("https://app/verify/123456")).isEqualTo("/verify/*");
    assertThat(CspReports.blockedHost("/join/" + code)).isEqualTo("(unknown)");

    assertThat(CspReports.documentPath("https://app/help/skip-a-chore?x=1"))
        .isEqualTo("/help/skip-a-chore");
    assertThat(CspReports.documentPath("https://app/")).isEqualTo("/");
    assertThat(CspReports.documentPath("https://app/service-worker.js"))
        .isEqualTo("/service-worker.js");
    assertThat(CspReports.blockedHost("wasm-eval")).isEqualTo("wasm-eval");
    assertThat(CspReports.blockedHost("data:image/png")).isEqualTo("data");
  }
}
