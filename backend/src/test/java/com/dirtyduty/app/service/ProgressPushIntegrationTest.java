package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.when;

import com.dirtyduty.app.dto.notification.NotificationPreferencesRequest;
import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.notification.NotificationEventService;
import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.notification.QuietHoursRelease;
import com.dirtyduty.app.notification.QuietHoursService;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.ops.OpsSignalReadings;
import com.dirtyduty.app.ops.OpsSignals;
import com.dirtyduty.app.progress.ProgressPushService;
import com.dirtyduty.app.progress.ProgressService;
import com.dirtyduty.app.progress.ProgressWeeks;
import com.dirtyduty.app.progress.WeekCloseService;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * Progress's opt-in pushes end to end on UTC households: the Monday recap after a week close and
 * the Saturday streak-at-risk push, each once a week, through the notification engine (quiet hours,
 * delivery) with its send-time checks.
 *
 * <p>The notification tables use the database's clock, so the service's clock stays near real time:
 * the recap tests run "now" (with the freshness window widened, so any weekday works), the
 * streak-at-risk tests on Saturday evening of the week open now (never before it closes).
 */
// Its own context (clock, push keys, scheduler delays) that no other class shares: closed after
// the class so its connections don't stay held for the rest of the suite.
@DirtiesContext
@SpringBootTest(
    properties = {
      "app.progress.pushes.recap-fresh-hours=200",
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000"
    })
class ProgressPushIntegrationTest {
  private static final ZoneId UTC = ZoneOffset.UTC;
  private static final SettableClock CLOCK = new SettableClock();

  /** A clock the tests move; Progress's services read it, the notification tables don't. */
  static final class SettableClock extends Clock {
    private volatile Instant now = Instant.now();

    void set(Instant instant) {
      now = instant;
    }

    @Override
    public ZoneId getZone() {
      return UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return now;
    }
  }

  @TestConfiguration
  static class Clocks {
    @Bean
    @Primary
    Clock settableClock() {
      return CLOCK;
    }
  }

  /** Web Push needs keys to send at all; generated, the client is mocked anyway. */
  @DynamicPropertySource
  static void webPushKeys(DynamicPropertyRegistry registry) {
    registry.add("app.notifications.web-push.public-key", () -> UUID.randomUUID().toString());
    registry.add("app.notifications.web-push.private-key", () -> UUID.randomUUID().toString());
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ProgressPushService pushes;
  @Autowired private WeekCloseService weekCloseService;
  @Autowired private ProgressService progressService;
  @Autowired private QuietHoursService quietHours;
  @Autowired private QuietHoursRelease release;
  @Autowired private NotificationScheduler scheduler;
  @Autowired private NotificationService notificationService;
  @MockitoBean private WebPushClient webPushClient;
  @MockitoSpyBean private NotificationEventService events;

  private final List<UUID> userIds = new ArrayList<>();
  private final List<UUID> householdIds = new ArrayList<>();

  @BeforeEach
  void setUp() throws Exception {
    when(webPushClient.send(
            anyString(), anyString(), anyString(), anyString(), anyString(), anyString(), any()))
        .thenReturn(201);
    at(Instant.now());
  }

  @AfterEach
  void cleanUp() {
    quietHours.useClock(null);
    CLOCK.set(Instant.now());
    for (UUID id : householdIds) {
      jdbc.update(
          "DELETE FROM notifications WHERE event_id IN"
              + " (SELECT id FROM notification_events WHERE household_id=?)",
          id);
      jdbc.update("DELETE FROM notification_events WHERE household_id=?", id);
      jdbc.update("DELETE FROM member_away_periods WHERE household_id=?", id);
      jdbc.update("DELETE FROM chore_completions WHERE household_id=?", id);
      jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", id);
      jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", id);
      jdbc.update("DELETE FROM chores WHERE household_id=?", id);
      // Memberships cascade to results, member progress and the ledger; the household to its
      // weeks, house progress and push sends.
      jdbc.update("DELETE FROM household_memberships WHERE household_id=?", id);
      jdbc.update("DELETE FROM households WHERE id=?", id);
    }
    for (UUID id : userIds) {
      jdbc.update("DELETE FROM notification_push_digests WHERE recipient_user_id=?", id);
      jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", id);
      jdbc.update("DELETE FROM users WHERE id=?", id);
    }
    householdIds.clear();
    userIds.clear();
  }

  // ---- Settings --------------------------------------------------------------------------------

  @Test
  void bothSwitchesStartOffPersistAndAreLeftAloneByOlderClients() {
    UUID ana = user("Ana", false, false);
    // Someone who never saved preferences at all: off too.
    jdbc.update("DELETE FROM notification_preferences WHERE user_id=?", ana);
    assertThat(notificationService.preferences(auth(ana)).weeklyRecapPushEnabled()).isFalse();
    assertThat(notificationService.preferences(auth(ana)).streakRiskPushEnabled()).isFalse();

    notificationService.updatePreferences(preferences(true, null, true), auth(ana));
    assertThat(notificationService.preferences(auth(ana)).weeklyRecapPushEnabled()).isTrue();
    assertThat(notificationService.preferences(auth(ana)).streakRiskPushEnabled()).isTrue();
    // An older client sends neither: both stay as they are.
    notificationService.updatePreferences(preferences(null, null, null), auth(ana));
    assertThat(notificationService.preferences(auth(ana)).weeklyRecapPushEnabled()).isTrue();
    notificationService.updatePreferences(preferences(false, null, null), auth(ana));
    assertThat(notificationService.preferences(auth(ana)).weeklyRecapPushEnabled()).isFalse();
    assertThat(notificationService.preferences(auth(ana)).streakRiskPushEnabled()).isTrue();
  }

  private static NotificationPreferencesRequest preferences(
      Boolean recap, Boolean thanks, Boolean streakRisk) {
    return new NotificationPreferencesRequest(
        true,
        true,
        true,
        true,
        true,
        null,
        null,
        false,
        null,
        false,
        true,
        true,
        thanks,
        recap,
        streakRisk);
  }

  // ---- Monday recap ----------------------------------------------------------------------------

  @Test
  void theRecapGoesOnceWithTheClosedWeeksNumbersToOptedInPeopleWhoDidSomething() {
    UUID ana = user("Ana", true, false);
    UUID ben = user("Ben", true, false);
    UUID cal = user("Cal", false, false);
    UUID dee = user("Dee", true, false);
    UUID house = household("The Flat", ana, ben, cal, dee);
    LocalDate week = ProgressWeeks.latestClosedWeek(CLOCK.instant(), UTC);
    result(house, ben, week, 8, 8, 210, 1);
    result(house, ana, week, 7, 6, 140, 2);
    result(house, cal, week, 5, 5, 90, 3);
    // Nothing counted and no points: no recap, even opted in.
    result(house, dee, week, 0, 0, 0, 4);
    // Ben was away the whole week (two back-to-back periods): none for him.
    away(house, ben, week.minusDays(2), week.plusDays(3));
    away(house, ben, week.plusDays(4), week.plusDays(8));

    assertThat(pushes.recapAfterClose(house, week)).isEqualTo(1);
    // A catch-up run (or a second close attempt) for the same week sends nothing more.
    assertThat(pushes.recapAfterClose(house, week)).isZero();

    List<Map<String, Object>> sent = notifications(ProgressPushService.RECAP_TYPE);
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst())
        .containsEntry("recipient_user_id", ana)
        .containsEntry("title", "Your week in The Flat")
        .containsEntry("message", "140 points · #2 of 4 · 6 of 7 chores done.");
    assertThat(pushesSent()).isEqualTo(1);
    assertThat(lastPushPayload())
        .contains("140 points · #2 of 4 · 6 of 7 chores done.")
        .contains("/?screen=progress");
  }

  @Test
  void aRecapOrStreakPushThatCannotBeWrittenIsNotedAsAJobFailure() {
    UUID ana = user("Ana", true, true);
    UUID house = household("The Flat", ana);
    LocalDate week = ProgressWeeks.latestClosedWeek(CLOCK.instant(), UTC);
    result(house, ana, week, 7, 6, 140, 1);
    doThrow(new IllegalStateException("publish")).when(events).publish(any());

    int failures = OpsSignalReadings.failures(OpsSignals.Job.WEEK_CLOSE);
    assertThat(pushes.recapAfterClose(house, week)).isZero();
    assertThat(OpsSignalReadings.failures(OpsSignals.Job.WEEK_CLOSE)).isEqualTo(failures + 1);

    LocalDate riskWeek = riskWeek();
    streak(house, ana, 4, 0);
    chore(house, ana, riskWeek.plusDays(6));
    done(house, chore(house, ana, riskWeek.plusDays(1)), ana, morning(riskWeek.plusDays(1)));
    closedThrough(house, riskWeek.minusWeeks(1));
    at(riskWeek.plusDays(5).atTime(19, 0).toInstant(ZoneOffset.UTC));
    assertThat(pushes.sendStreakRisks()).isZero();
    assertThat(OpsSignalReadings.failures(OpsSignals.Job.WEEK_CLOSE)).isEqualTo(failures + 2);
  }

  @Test
  void aSoloRecapHasNoPlaceAndNoneGoesWithProgressOffOrForAnOlderWeek() {
    UUID solo = user("Sol", true, false);
    UUID home = household("Studio", solo);
    LocalDate week = ProgressWeeks.latestClosedWeek(CLOCK.instant(), UTC);
    result(home, solo, week.minusWeeks(1), 2, 2, 20, 1);
    result(home, solo, week, 3, 3, 30, 1);

    // History closed in a backfill gets no recap: only the latest closed week does.
    assertThat(pushes.recapAfterClose(home, week.minusWeeks(1))).isZero();
    jdbc.update("UPDATE households SET progress_enabled=FALSE WHERE id=?", home);
    assertThat(pushes.recapAfterClose(home, week)).isZero();
    jdbc.update("UPDATE households SET progress_enabled=TRUE WHERE id=?", home);
    assertThat(pushes.recapAfterClose(home, week)).isEqualTo(1);

    assertThat(notifications(ProgressPushService.RECAP_TYPE).getFirst())
        .containsEntry("title", "Your week in Studio")
        .containsEntry("message", "30 points · 3 of 3 chores done.");
  }

  @Test
  void theRecapWaitsForTheEndOfQuietHours() {
    UUID ana = user("Ana", true, false);
    UUID house = household("The Flat", ana);
    LocalDate week = ProgressWeeks.latestClosedWeek(CLOCK.instant(), UTC);
    result(house, ana, week, 4, 4, 60, 1);
    LocalTime now =
        LocalTime.ofInstant(CLOCK.instant(), UTC)
            .truncatedTo(java.time.temporal.ChronoUnit.MINUTES);
    quietHoursAround(ana, now);

    assertThat(pushes.recapAfterClose(house, week)).isEqualTo(1);
    Map<String, Object> delivery = pushDelivery(ProgressPushService.RECAP_TYPE, ana);
    assertThat(delivery.get("quiet_held_until")).isNotNull();
    assertThat(pushesSent()).isZero();
    // The in-app entry is there right away, as for every push held overnight.
    assertThat(notifications(ProgressPushService.RECAP_TYPE).getFirst())
        .containsEntry("status", "SENT");
  }

  @Test
  void aCatchUpCloseOfSeveralWeeksSendsOneRecapForTheLatestOnly() {
    UUID ana = user("Ana", true, false);
    UUID ben = user("Ben", false, false);
    UUID house = household("The Flat", ana, ben);
    LocalDate week = ProgressWeeks.latestClosedWeek(CLOCK.instant(), UTC);
    UUID older = chore(house, ana, week.minusWeeks(1).plusDays(2));
    done(house, older, ana, week.minusWeeks(1).plusDays(2).atTime(9, 0).atOffset(ZoneOffset.UTC));
    UUID latest = chore(house, ana, week.plusDays(2));
    done(house, latest, ana, week.plusDays(2).atTime(9, 0).atOffset(ZoneOffset.UTC));
    chore(house, ana, week.plusDays(3));

    assertThat(weekCloseService.closeDueWeeks(house, 10)).isGreaterThanOrEqualTo(2);
    // The scheduler's sweep after the close: once, however often it runs (a restart between the
    // close and the push only delays it).
    assertThat(pushes.sendRecaps()).isEqualTo(1);
    assertThat(weekCloseService.closeDueWeeks(house, 10)).isZero();
    assertThat(pushes.sendRecaps()).isZero();

    List<Map<String, Object>> sends =
        jdbc.queryForList(
            "SELECT user_id, week_start FROM progress_push_sends WHERE household_id=?", house);
    assertThat(sends).hasSize(1);
    assertThat(sends.getFirst()).containsEntry("user_id", ana);
    assertThat(((java.sql.Date) sends.getFirst().get("week_start")).toLocalDate()).isEqualTo(week);
    Map<String, Object> stored =
        jdbc.queryForMap(
            "SELECT points, rank, done, counted FROM weekly_results"
                + " WHERE household_id=? AND user_id=? AND week_start=?",
            house,
            ana,
            week);
    assertThat(notifications(ProgressPushService.RECAP_TYPE))
        .singleElement()
        .extracting(row -> row.get("message"))
        .isEqualTo(
            "%s points · #%s of 2 · 1 of 2 chores done."
                .formatted(stored.get("points"), stored.get("rank")));
  }

  // ---- Streak at risk --------------------------------------------------------------------------

  @Test
  void theStreakPushUsesTheBannersRuleAndGoesOnceFromSaturdayEvening() {
    UUID ana = user("Ana", false, true);
    UUID ben = user("Ben", false, true);
    UUID cal = user("Cal", false, true);
    UUID dee = user("Dee", false, false);
    UUID eve = user("Eve", false, true);
    UUID house = household("The Flat", ana, ben, cal, dee, eve);
    LocalDate week = riskWeek();
    // Ana: a 4-week streak, no shield, 2 of 4 done. Ben: same, but a shield covers the week.
    // Cal: away today. Dee: at risk but never opted in. Eve: nothing left to do.
    streak(house, ana, 4, 0);
    streak(house, ben, 3, 1);
    streak(house, cal, 5, 0);
    streak(house, dee, 2, 0);
    streak(house, eve, 6, 0);
    for (UUID member : List.of(ana, ben, cal, dee)) {
      done(house, chore(house, member, week.plusDays(1)), member, morning(week.plusDays(1)));
      done(house, chore(house, member, week.plusDays(2)), member, morning(week.plusDays(2)));
      chore(house, member, week.plusDays(5));
      chore(house, member, week.plusDays(6));
    }
    done(house, chore(house, eve, week.plusDays(1)), eve, morning(week.plusDays(1)));
    away(house, cal, week.plusDays(5), week.plusDays(6));

    // Last week's close hasn't run yet: the stored streaks may be out of date, so nothing goes.
    at(week.plusDays(5).atTime(19, 0).toInstant(ZoneOffset.UTC));
    assertThat(pushes.sendStreakRisks()).isZero();
    closedThrough(house, week.minusWeeks(1));

    // Saturday 17:59: not yet.
    at(week.plusDays(5).atTime(17, 59).toInstant(ZoneOffset.UTC));
    assertThat(pushes.sendStreakRisks()).isZero();

    at(week.plusDays(5).atTime(19, 0).toInstant(ZoneOffset.UTC));
    // The banner's inputs for Ana, from /me: the same week, counts and streak.
    ProgressMeResponse me = progressService.me(house, auth(ana));
    assertThat(me.risk().counted() - me.risk().done()).isEqualTo(2);
    assertThat(me.streak().current()).isEqualTo(4);
    assertThat(me.streak().shields()).isZero();

    assertThat(pushes.sendStreakRisks()).isEqualTo(1);
    assertThat(pushes.sendStreakRisks()).isZero();
    List<Map<String, Object>> sent = notifications(ProgressPushService.STREAK_RISK_TYPE);
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst())
        .containsEntry("recipient_user_id", ana)
        .containsEntry("title", "Your 4-week streak is at risk")
        .containsEntry("message", "2 chores left to keep your 4-week streak.");
    assertThat(pushesSent()).isEqualTo(1);
    // The alert names its own notification, so tapping it reads only that one.
    assertThat(lastPushPayload())
        .containsPattern("/\\?screen=my-chores&notificationId=[0-9a-f-]{36}\"");

    // Progress switched off: nobody else gets one (a new member at risk, for instance).
    jdbc.update("UPDATE member_progress SET shields=0 WHERE user_id=?", ben);
    jdbc.update("UPDATE households SET progress_enabled=FALSE WHERE id=?", house);
    assertThat(pushes.sendStreakRisks()).isZero();
  }

  @Test
  void aStreakPushHeldOvernightIsDroppedIfTheChoresGetDoneAndRewordedIfNot() {
    UUID ana = user("Ana", false, true);
    UUID ben = user("Ben", false, true);
    UUID house = household("The Flat", ana, ben);
    LocalDate week = riskWeek();
    streak(house, ana, 4, 0);
    streak(house, ben, 1, 0);
    List<UUID> anaLeft =
        List.of(chore(house, ana, week.plusDays(6)), chore(house, ana, week.plusDays(6)));
    UUID benFirst = chore(house, ben, week.plusDays(6));
    chore(house, ben, week.plusDays(6));
    quietHours(ana, "18:00", "08:00");
    quietHours(ben, "18:00", "08:00");
    closedThrough(house, week.minusWeeks(1));

    at(week.plusDays(5).atTime(19, 0).toInstant(ZoneOffset.UTC));
    assertThat(pushes.sendStreakRisks()).isEqualTo(2);
    assertThat(pushDelivery(ProgressPushService.STREAK_RISK_TYPE, ana).get("quiet_held_until"))
        .isNotNull();
    assertThat(pushesSent()).isZero();

    // Overnight Ana finishes both; Ben does one of his two.
    for (UUID chore : anaLeft) {
      done(house, chore, ana, week.plusDays(5).atTime(21, 0).atOffset(ZoneOffset.UTC));
    }
    done(house, benFirst, ben, week.plusDays(5).atTime(21, 0).atOffset(ZoneOffset.UTC));

    at(week.plusDays(6).atTime(8, 0).toInstant(ZoneOffset.UTC));
    release.releaseDue(List.of(ana, ben));
    assertThat(pushDelivery(ProgressPushService.STREAK_RISK_TYPE, ana))
        .containsEntry("status", "CANCELLED");
    Map<String, Object> bens = pushDelivery(ProgressPushService.STREAK_RISK_TYPE, ben);
    assertThat(bens.get("status")).isNotEqualTo("CANCELLED");
    assertThat(bens.get("quiet_held_until")).isNull();
    // The retry pass sends what was released, worded from what's left now, not last night.
    scheduler.run();
    assertThat(pushesSent()).isEqualTo(1);
    assertThat(lastPushPayload()).contains("1 chore left to keep your 1-week streak.");
    assertThat(
            notifications(ProgressPushService.STREAK_RISK_TYPE).stream()
                .filter(row -> ben.equals(row.get("recipient_user_id"))))
        .singleElement()
        .extracting(row -> row.get("message"))
        .isEqualTo("1 chore left to keep your 1-week streak.");
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private void at(Instant instant) {
    CLOCK.set(instant);
    quietHours.useClock(Clock.fixed(instant, UTC));
  }

  /**
   * The week open now, or the next one in the last minutes before its close (the notifications'
   * expiry is checked against the real clock, so a week about to close could expire mid-test).
   */
  private static LocalDate riskWeek() {
    Instant now = Instant.now();
    LocalDate week = ProgressWeeks.openWeek(now, UTC);
    return ProgressWeeks.closesAt(week, UTC).isBefore(now.plus(java.time.Duration.ofMinutes(10)))
        ? week.plusWeeks(1)
        : week;
  }

  /** The household's weeks closed up to {@code week}, as the weekly close leaves them. */
  private void closedThrough(UUID household, LocalDate week) {
    jdbc.update(
        """
            INSERT INTO household_progress (household_id, last_closed_week) VALUES (?, ?)
            ON CONFLICT (household_id) DO UPDATE SET last_closed_week=EXCLUDED.last_closed_week
            """,
        household,
        week);
  }

  private static OffsetDateTime morning(LocalDate day) {
    return day.atTime(9, 0).atOffset(ZoneOffset.UTC);
  }

  private List<Map<String, Object>> notifications(String type) {
    List<Object> args = new ArrayList<>(List.of(type));
    args.addAll(userIds);
    return jdbc.queryForList(
        "SELECT recipient_user_id, title, message, status FROM notifications WHERE type=?"
            + " AND recipient_user_id IN ("
            + String.join(",", userIds.stream().map(id -> "?").toList())
            + ") ORDER BY created_at",
        args.toArray());
  }

  private Map<String, Object> pushDelivery(String type, UUID recipient) {
    return jdbc.queryForMap(
        """
            SELECT d.status, d.quiet_held_until FROM notification_deliveries d
            JOIN notifications n ON n.id=d.notification_id
            WHERE n.type=? AND n.recipient_user_id=? AND d.channel='WEB_PUSH'
            """,
        type,
        recipient);
  }

  private int pushesSent() {
    return (int)
        mockingDetails(webPushClient).getInvocations().stream()
            .filter(invocation -> invocation.getMethod().getName().equals("send"))
            .count();
  }

  private String lastPushPayload() {
    return mockingDetails(webPushClient).getInvocations().stream()
        .filter(invocation -> invocation.getMethod().getName().equals("send"))
        .reduce((first, second) -> second)
        .map(invocation -> new String((byte[]) invocation.getArgument(6), StandardCharsets.UTF_8))
        .orElse("");
  }

  /** A user with push on and the two Progress pushes as given; no quiet hours. */
  private UUID user(String name, boolean recap, boolean streakRisk) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "progress-push-" + id + "@example.test",
        UUID.randomUUID().toString(),
        name);
    jdbc.update(
        """
            INSERT INTO notification_preferences
                (user_id, push_enabled, weekly_recap_push_enabled, streak_risk_push_enabled)
            VALUES (?, TRUE, ?, ?)
            """,
        id,
        recap,
        streakRisk);
    jdbc.update(
        """
            INSERT INTO push_subscriptions (user_id, endpoint, public_key, auth_secret)
            VALUES (?, ?, ?, ?)
            """,
        id,
        "https://push.example.test/" + id,
        UUID.randomUUID().toString(),
        UUID.randomUUID().toString());
    clearInvocations(webPushClient);
    return id;
  }

  private UUID household(String name, UUID owner, UUID... members) {
    UUID id = UUID.randomUUID();
    householdIds.add(id);
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled)"
            + " VALUES (?, ?, 'UTC', ?, TRUE)",
        id,
        name,
        owner);
    member(id, owner, "OWNER");
    for (UUID member : members) {
      member(id, member, "MEMBER");
    }
    return id;
  }

  private void member(UUID household, UUID userId, String role) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, ?, 'ACTIVE', NOW() - INTERVAL '120 days')
            """,
        household,
        userId,
        role);
  }

  private void result(
      UUID household, UUID userId, LocalDate week, int counted, int done, int points, int rank) {
    // The week's household row first (results reference it).
    jdbc.update(
        """
            INSERT INTO household_weeks
                (household_id, week_start, closes_at, due_count, done_count, on_time_count,
                 perfect, outcome, house_streak_after, active_members)
            VALUES (?, ?, ?, 0, 0, 0, FALSE, 'FROZEN', 0, 1)
            ON CONFLICT (household_id, week_start) DO NOTHING
            """,
        household,
        week,
        ProgressWeeks.closesAt(week, UTC).atOffset(ZoneOffset.UTC));
    jdbc.update(
        """
            INSERT INTO weekly_results
                (household_id, user_id, week_start, counted, done, on_time, unfinished, outcome,
                 points, rank, streak_after, shields_after)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 1, 0)
            """,
        household,
        userId,
        week,
        counted,
        done,
        done,
        counted - done,
        counted == 0 ? "FROZEN" : counted == done ? "CLEAN" : "MISSED",
        points,
        rank);
  }

  private void streak(UUID household, UUID userId, int current, int shields) {
    jdbc.update(
        """
            INSERT INTO member_progress (household_id, user_id, current_streak, best_streak, shields)
            VALUES (?, ?, ?, ?, ?)
            """,
        household,
        userId,
        current,
        current,
        shields);
  }

  private void away(UUID household, UUID userId, LocalDate from, LocalDate to) {
    jdbc.update(
        "INSERT INTO member_away_periods (household_id, user_id, starts_on, ends_on)"
            + " VALUES (?, ?, ?, ?)",
        household,
        userId,
        from,
        to);
  }

  private void quietHours(UUID userId, String start, String end) {
    jdbc.update(
        """
            UPDATE notification_preferences
            SET quiet_hours_enabled=TRUE, quiet_hours_start=?::time, quiet_hours_end=?::time
            WHERE user_id=?
            """,
        start,
        end,
        userId);
  }

  /** Quiet hours from an hour before {@code now} to an hour after (household time, UTC). */
  private void quietHoursAround(UUID userId, LocalTime now) {
    quietHours(userId, now.minusHours(1).toString(), now.plusHours(1).toString());
  }

  /** A one-off chore for {@code assignee}, due at 18:00 UTC on {@code day}. */
  private UUID chore(UUID household, UUID assignee, LocalDate day) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id) "
            + "VALUES (?, ?, 'Chore', 2, ?)",
        chore,
        household,
        assignee);
    UUID occurrence = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
                 due_at, status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', 'Chore', 'NORMAL', 2)
            """,
        occurrence,
        household,
        chore,
        assignee,
        day,
        day,
        day.atTime(18, 0).atOffset(ZoneOffset.UTC));
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id) "
            + "VALUES (?, ?, ?)",
        household,
        occurrence,
        assignee);
    return occurrence;
  }

  private void done(UUID household, UUID occurrence, UUID by, OffsetDateTime at) {
    jdbc.update(
        """
            INSERT INTO chore_completions
                (id, household_id, assignment_id, completed_by_user_id, completed_at, effort_points)
            SELECT ?, ?, a.id, ?, ?, a.difficulty_snapshot FROM chore_assignments a WHERE a.id=?
            """,
        UUID.randomUUID(),
        household,
        by,
        at,
        occurrence);
    TestCompletionCredits.creditCompleters(jdbc, household);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", occurrence);
  }

  private UsernamePasswordAuthenticationToken auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
