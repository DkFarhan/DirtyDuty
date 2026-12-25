package com.dirtyduty.app.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dirtyduty.app.ops.OpsSignals.Event;
import com.dirtyduty.app.ops.OpsSignals.Job;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

class OpsAlertsTest {
  private static final String OWNER = "owner@example.test";
  private static final OpsAlertSettings SETTINGS =
      new OpsAlertSettings("", 80, 90, 5, 5, 5, 5, 5, 4);

  private Instant now = Instant.parse("2026-01-02T03:04:00Z");
  private final Clock clock =
      new Clock() {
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
          return now;
        }
      };
  private final OpsSignals signals = new OpsSignals(clock);
  private final OpsAlertMailer mailer = mock(OpsAlertMailer.class);
  private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
  private OpsAlerts.Disk disk = new OpsAlerts.Disk(10, 90);

  /** Subject and text of every email that went out. */
  private final List<String> sent = new ArrayList<>();

  private OpsAlerts alerts;

  @BeforeEach
  void setUp() {
    when(mailer.isConfigured()).thenReturn(true);
    when(jdbc.queryForObject(anyString(), eq(Long.class))).thenReturn(300L << 20);
    doAnswer(call -> sent.add(call.getArgument(1) + "\n" + call.getArgument(2)))
        .when(mailer)
        .send(anyString(), anyString(), anyString());
    alerts = alerts(SETTINGS, OWNER);
    jobsFinish();
  }

  @Test
  void nothingIsSentWhenAllIsWell() {
    disk = new OpsAlerts.Disk(79, 21);
    count(Event.LOGIN_FAILED, 4);
    alerts.run();
    assertThat(sent).isEmpty();
  }

  @Test
  void diskAlertsAt80AndAgainAt90Percent() {
    disk = new OpsAlerts.Disk(80, 20);
    alerts.run();
    alerts.run();
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst())
        .contains("filling up", "80% used", "Alert from: 80% used", "Database: 300 MB")
        .contains("2026-01-02 03:04 UTC (2026-01-01 23:04 America/Halifax)");

    disk = new OpsAlerts.Disk(90, 10);
    alerts.run();
    assertThat(sent).hasSize(2);
    assertThat(sent.getLast()).contains("almost full", "90% used");

    // Back under 90: that's no news.
    disk = new OpsAlerts.Disk(85, 15);
    alerts.run();
    assertThat(sent).hasSize(2);
  }

  @ParameterizedTest
  @CsvSource({
    "LOGIN_FAILED,wrong passwords",
    "LOGIN_THROTTLED,sign-ins held back",
    "RATE_LIMITED,over a rate limit",
    "ACCESS_DENIED,requests refused",
    "CSP_REPORT,content security policy"
  })
  void eachSecurityCountAlertsOnceAtItsThreshold(Event event, String words) {
    count(event, 4);
    alerts.run();
    assertThat(sent).isEmpty();
    count(event, 1);
    alerts.run();
    alerts.run();
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst()).contains(words, "5 in the last hour", "5 an hour");
  }

  @Test
  void onlyTheLastHourCounts() {
    count(Event.LOGIN_FAILED, 4);
    pass(Duration.ofMinutes(59));
    assertThat(signals.lastHour(Event.LOGIN_FAILED)).isEqualTo(4);
    pass(Duration.ofMinutes(1));
    count(Event.LOGIN_FAILED, 1);
    assertThat(signals.lastHour(Event.LOGIN_FAILED)).isEqualTo(1);
  }

  @Test
  void anAlertIsRepeatedOnlyAfterSixHours() {
    disk = new OpsAlerts.Disk(85, 15);
    alerts.run();
    pass(OpsAlerts.COOL_DOWN.minusMinutes(1));
    alerts.run();
    assertThat(sent).hasSize(1);
    pass(Duration.ofMinutes(1));
    alerts.run();
    assertThat(sent).hasSize(2);
  }

  @Test
  void aFailedJobIsReportedAndOneDuringTheCoolDownIsKeptForTheNextEmail() {
    fail(Job.WEEK_CLOSE);
    alerts.run();
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst())
        .contains("Weekly close", ": 1 (last: IllegalStateException)")
        .doesNotContain("person@example.test");

    fail(Job.ACCOUNT_RETENTION);
    alerts.run();
    assertThat(sent).hasSize(1);
    pass(OpsAlerts.COOL_DOWN);
    alerts.run();
    assertThat(sent).hasSize(2);
    assertThat(sent.getLast()).contains("Account cleanup").doesNotContain("Weekly close");
  }

  @Test
  void aFailureDuringTheEmailIsKeptForTheNextOne() {
    fail(Job.WEEK_CLOSE);
    doAnswer(
            call -> {
              fail(Job.WEEK_CLOSE);
              return sent.add(call.getArgument(2));
            })
        .when(mailer)
        .send(anyString(), anyString(), anyString());
    alerts.run();
    assertThat(sent).hasSize(1);
    assertThat(signals.status(Job.WEEK_CLOSE).failures()).isEqualTo(1);
  }

  @Test
  void eachRefusedAccountIsReportedOnceByIdAlone() {
    UUID first = UUID.randomUUID();
    UUID second = UUID.randomUUID();
    refused("age_refused_at > ? ORDER BY", first);
    Instant firstRefusal = now;
    alerts.run();
    alerts.run();
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst()).contains("refused by the age check", "account " + first);

    refusedAt(firstRefusal, "age_refused_at > ? ORDER BY", first, second);
    alerts.run();
    assertThat(sent).hasSize(1);
    pass(OpsAlerts.COOL_DOWN);
    alerts.run();
    assertThat(sent).hasSize(2);
    assertThat(sent.getLast()).contains(second.toString()).doesNotContain(first.toString());

    // Seven days before the end, once more, if they own a household.
    refused("m.role='OWNER'", first);
    alerts.run();
    pass(OpsAlerts.COOL_DOWN);
    alerts.run();
    assertThat(sent).hasSize(3);
    assertThat(sent.getLast()).contains("still owns a household", "account " + first);
  }

  @Test
  void aSecondRefusalAfterAnUndoIsReportedAgain() {
    UUID account = UUID.randomUUID();
    refused("age_refused_at > ? ORDER BY", account);
    alerts.run();
    pass(OpsAlerts.COOL_DOWN);
    refused("age_refused_at > ? ORDER BY", account);
    alerts.run();
    assertThat(sent).hasSize(2);
    assertThat(sent.getLast()).contains("account " + account);
  }

  private void refused(String query, UUID... accounts) {
    refusedAt(now, query, accounts);
  }

  @SuppressWarnings("unchecked")
  private void refusedAt(Instant at, String query, UUID... accounts) {
    when(jdbc.query(contains(query), any(RowMapper.class), any(Object[].class)))
        .thenReturn(Arrays.stream(accounts).map(id -> new OpsAlerts.Refusal(id, at)).toList());
  }

  @Test
  void aJobThatStopsFinishingIsReported() {
    signals.track(Job.NOTIFICATIONS, () -> {});
    now = now.plus(Duration.ofMinutes(15));
    alerts.run();
    assertThat(sent).isEmpty();
    now = now.plus(Duration.ofMinutes(1));
    alerts.run();
    alerts.run();
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst())
        .contains("Notification scheduler", "last finished 2026-01-02 03:04 UTC, limit 15 min")
        .doesNotContain("Weekly close");
  }

  @Test
  void pushesAlertWhenMoreThanHalfFailFromAMinimum() {
    count(Event.PUSH_FAILED, 3);
    alerts.run();
    count(Event.PUSH_SENT, 3);
    alerts.run();
    assertThat(sent).isEmpty();
    count(Event.PUSH_FAILED, 1);
    alerts.run();
    alerts.run();
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst()).contains("4 of 7 failed in the last hour");
  }

  @Test
  void aMailFailureNeverReachesTheSchedulerAndIsTriedAgainLater() {
    doThrow(new IllegalStateException("smtp")).when(mailer).send(any(), any(), any());
    disk = new OpsAlerts.Disk(85, 15);
    count(Event.LOGIN_FAILED, 5);
    assertThatCode(alerts::run).doesNotThrowAnyException();
    alerts.run();
    // One attempt, not one per alert and run.
    verify(mailer, times(1)).send(any(), any(), any());
    pass(OpsAlerts.RETRY_AFTER);
    alerts.run();
    verify(mailer, times(2)).send(any(), any(), any());
  }

  @Test
  void aCheckThatCannotBeReadLeavesTheOthersRunning() {
    alerts =
        new OpsAlerts(
            signals,
            SETTINGS,
            mailer,
            jdbc,
            clock,
            () -> {
              throw new IllegalStateException("no disk");
            },
            OWNER);
    count(Event.LOGIN_FAILED, 5);
    alerts.run();
    assertThat(sent).hasSize(1);
  }

  @Test
  void goesToItsOwnAddressesFirstAndIsOffWithoutAnyOrWithoutAMailServer() {
    disk = new OpsAlerts.Disk(95, 5);
    alerts(SETTINGS, " , ").run();
    verify(mailer, never()).send(any(), any(), any());

    alerts(new OpsAlertSettings("a@example.test, b@example.test", 80, 90, 5, 5, 5, 5, 5, 4), OWNER)
        .run();
    verify(mailer).send(eq("a@example.test"), any(), any());
    verify(mailer).send(eq("b@example.test"), any(), any());
    verify(mailer, never()).send(eq(OWNER), any(), any());

    when(mailer.isConfigured()).thenReturn(false);
    alerts(SETTINGS, OWNER).run();
    verify(mailer, never()).send(eq(OWNER), any(), any());
  }

  private OpsAlerts alerts(OpsAlertSettings settings, String adminEmails) {
    return new OpsAlerts(signals, settings, mailer, jdbc, clock, () -> disk, adminEmails);
  }

  private void count(Event event, int times) {
    for (int i = 0; i < times; i++) {
      signals.count(event);
    }
  }

  private void fail(Job job) {
    assertThatThrownBy(
            () ->
                signals.track(
                    job,
                    () -> {
                      throw new IllegalStateException("about person@example.test");
                    }))
        .isInstanceOf(IllegalStateException.class);
  }

  private void pass(Duration time) {
    now = now.plus(time);
    jobsFinish();
  }

  private void jobsFinish() {
    for (Job job : Job.values()) {
      signals.track(job, () -> {});
    }
  }
}
