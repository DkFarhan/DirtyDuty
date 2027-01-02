package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.household.AwayPeriodRequest;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.IntervalUnit;
import com.dirtyduty.app.entity.enums.ScheduleKind;
import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.notification.WebPushClient;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Coming back early from away days: the next three days stay as they are, then everyone has the
 * turns they had before the dates were set. On real PostgreSQL, with a pinned clock.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class BackEarlyIntegrationTest {
  private static final LocalTime EIGHT_PM = LocalTime.of(20, 0);

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ChoreService choreService;
  @Autowired private EffortLedger effortLedger;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private AwayModeService awayModeService;
  @Autowired private HouseholdSettingsService settingsService;
  @Autowired private BoardPostService boardPostService;
  @Autowired private NotificationScheduler notificationScheduler;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID owner;
  private UUID ana;
  private UUID ben;
  private UUID cy;
  private UUID outsider;
  private LocalDate today;
  private OffsetDateTime now;

  @BeforeEach
  void setUp() {
    now = OffsetDateTime.ofInstant(Instant.now().truncatedTo(ChronoUnit.SECONDS), ZoneOffset.UTC);
    today = now.toLocalDate();
    occurrenceService.useClock(Clock.fixed(now.toInstant(), ZoneOffset.UTC));
    awayModeService.useClock(Clock.fixed(now.toInstant(), ZoneOffset.UTC));
    owner = createUser("Oli");
    ana = createUser("Ana");
    ben = createUser("Ben");
    cy = createUser("Cy");
    outsider = createUser("Out");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) VALUES (?, 'Away', 'UTC', ?)",
        householdId,
        owner);
    addMember(owner, "OWNER");
    addMember(ana, "MEMBER");
    addMember(ben, "MEMBER");
    addMember(cy, "MEMBER");
  }

  @AfterEach
  void cleanFixtures() {
    occurrenceService.useClock(null);
    awayModeService.useClock(null);
    String notificationIds =
        """
        SELECT n.id FROM notifications n
        WHERE (n.reference_type='CHORE_ASSIGNMENT'
               AND n.reference_id IN (SELECT id FROM chore_assignments WHERE household_id=?))
           OR n.event_id IN (SELECT id FROM notification_events WHERE household_id=?)
        """;
    jdbc.update(
        "DELETE FROM notification_push_delivery_targets WHERE notification_id IN ("
            + notificationIds
            + ")",
        householdId,
        householdId);
    jdbc.update(
        "DELETE FROM notification_deliveries WHERE notification_id IN (" + notificationIds + ")",
        householdId,
        householdId);
    jdbc.update(
        "DELETE FROM notifications WHERE id IN (" + notificationIds + ")",
        householdId,
        householdId);
    jdbc.update("DELETE FROM notification_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM activity_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM member_away_periods WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM board_posts WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update(
        "DELETE FROM recurring_chore_assignment_announcements WHERE schedule_id IN "
            + "(SELECT id FROM chore_schedules WHERE household_id=?)",
        householdId);
    jdbc.update("DELETE FROM chore_schedules WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID userId : userIds) {
      jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", userId);
      jdbc.update("DELETE FROM notification_preferences WHERE user_id=?", userId);
      jdbc.update("DELETE FROM users WHERE id=?", userId);
    }
    userIds.clear();
  }

  /** Maya's example: three weeks planned, back after three days. */
  @Test
  void theNextThreeDaysStayAndThenEveryoneHasTheirTurnsBack() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    String weekday = today.plusDays(5).getDayOfWeek().name().substring(0, 2);
    UUID weekly =
        chore(
            "Floors",
            "FREQ=WEEKLY;BYDAY=" + weekday,
            AssignmentStrategy.ROUND_ROBIN,
            1,
            ana,
            ben,
            cy);
    UUID monthly =
        chore(
            "Windows",
            "FREQ=MONTHLY;BYMONTHDAY=" + Math.min(28, today.plusDays(12).getDayOfMonth()),
            AssignmentStrategy.ROUND_ROBIN,
            1,
            ana,
            ben,
            cy);
    List<UUID> chores = List.of(daily, weekly, monthly);
    Map<UUID, Map<LocalDate, List<UUID>>> before = plans(chores);
    away(ana, today, today.plusDays(20));
    assertThat(turnsOf(daily, ana, today, today.plusDays(20))).isZero();
    at(3);
    awayModeService.maintain(householdId);
    Map<UUID, Map<LocalDate, List<UUID>>> during = plans(chores);

    awayModeService.endNow(householdId, ana, auth(ana));

    for (UUID chore : chores) {
      assertSame(chore, during.get(chore), today, today.plusDays(5));
      assertSame(chore, before.get(chore), today.plusDays(6), today.plusDays(30));
    }
    assertThat(remembered()).isZero();
    // Neither the hourly pass nor someone else's return moves anything again.
    Map<UUID, Map<LocalDate, List<UUID>>> after = plans(chores);
    occurrenceService.generateHousehold(householdId);
    occurrenceService.replanForAway(householdId, null);
    assertThat(plans(chores)).isEqualTo(after);
  }

  @Test
  void turnsPlannedOnlyWhileSomeoneWasAwayArePlannedWithThemAndWithoutExtraTurns() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    away(ana, today, today.plusDays(60));
    LocalDate had = today.plusDays(30);
    at(9);
    occurrenceService.generateHousehold(householdId);
    awayModeService.endNow(householdId, ana, auth(ana));

    // Days 31 to 39 were planned while Ana was away: a third of them each, no catching up.
    for (UUID person : List.of(ana, ben, cy)) {
      assertThat(turnsOf(daily, person, had.plusDays(1), had.plusDays(9))).isBetween(2L, 4L);
    }
    assertThat(turnsOf(daily, ana, had.plusDays(1), had.plusDays(9))).isLessThanOrEqualTo(3);
  }

  @Test
  void whenTwoAreAwayAndOneIsBackEarlyTheOthersCoversStay() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    Map<LocalDate, List<UUID>> before = plan(daily);
    away(ana, today, today.plusDays(20));
    away(ben, today, today.plusDays(10));
    assertThat(turnsOf(daily, cy, today, today.plusDays(10))).isEqualTo(11);

    awayModeService.endNow(householdId, ana, auth(ana));
    Map<LocalDate, List<UUID>> after = plan(daily);
    for (int day = 0; day <= 2; day++) {
      assertThat(after.get(today.plusDays(day))).containsExactly(cy);
    }
    for (int day = 3; day <= 30; day++) {
      LocalDate date = today.plusDays(day);
      if (day <= 10 && before.get(date).contains(ben)) {
        assertThat(after.get(date)).as("day %d", day).doesNotContain(ben).hasSize(1);
      } else {
        assertThat(after.get(date)).as("day %d", day).isEqualTo(before.get(date));
      }
    }

    // Ben is back early too: everything is as it was before either of them left.
    awayModeService.endNow(householdId, ben, auth(ben));
    assertSame(daily, before, today.plusDays(3), today.plusDays(30));
  }

  @Test
  void theOneWhoLeftLastIsBackFirstAndThePlanWithoutTheOtherIsBack() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    Map<LocalDate, List<UUID>> before = plan(daily);
    away(ana, today, today.plusDays(20));
    Map<LocalDate, List<UUID>> withoutAna = plan(daily);
    away(ben, today.plusDays(2), today.plusDays(10));
    awayModeService.endNow(householdId, ben, auth(ben));
    assertSame(daily, withoutAna, today.plusDays(3), today.plusDays(30));
    awayModeService.endNow(householdId, ana, auth(ana));
    assertSame(daily, before, today.plusDays(3), today.plusDays(30));
  }

  @Test
  void backEarlyTwiceAndExtendedFirstBothEndAsBefore() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    Map<LocalDate, List<UUID>> before = plan(daily);
    away(ana, today, today.plusDays(8));
    awayModeService.endNow(householdId, ana, auth(ana));
    away(ana, today.plusDays(1), today.plusDays(8));
    awayModeService.endNow(householdId, ana, auth(ana));
    assertSame(daily, before, today.plusDays(3), today.plusDays(30));

    away(ana, today.plusDays(1), today.plusDays(5));
    change(ana, today.plusDays(1), today.plusDays(18));
    at(2);
    awayModeService.endNow(householdId, ana, auth(ana));
    assertSame(daily, before, today.plusDays(5), today.plusDays(30));
  }

  /** A chore made while someone is away, for days they were to be back: those turns are a plan. */
  @Test
  void aChoreMadeWhileSomeoneIsAwayGoesBackToItsPlanAfterTheirDaysWereExtended() {
    UUID dee = createUser("Dee");
    addMember(dee, "MEMBER");
    away(dee, today, today.plusDays(2));
    UUID daily =
        chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, dee, cy);
    Map<LocalDate, List<UUID>> before = plan(daily);
    at(1);
    change(dee, today, today.plusDays(9));
    awayModeService.endNow(householdId, dee, auth(dee));
    assertSame(daily, before, today.plusDays(4), today.plusDays(28));
  }

  /** Both had today's turn and left it with those who cover it: neither gets one more for it. */
  @Test
  void twoWhoShareATurnBothKeepItCountedWhenBothAreBackEarly() {
    UUID daily =
        chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 2, ana, ben, cy, owner);
    assertThat(plan(daily).get(today)).containsExactlyInAnyOrder(ana, ben);
    away(ana, today, today.plusDays(10));
    away(ben, today, today.plusDays(10));
    awayModeService.endNow(householdId, ana, auth(ana));
    awayModeService.endNow(householdId, ben, auth(ben));

    assertThat(plan(daily).get(today)).containsExactlyInAnyOrder(cy, owner);
    AwayPlan kept =
        AwayPlan.parse(
            jdbc.queryForObject(
                "SELECT metadata->>'awayPlan' FROM chore_assignments WHERE id=?",
                String.class,
                occurrenceOn(daily, today)));
    assertThat(kept.credit()).containsExactlyInAnyOrder(ana, ben);
  }

  /** Ana's own chore waits for her: with her at home it would keep the other one with Ben. */
  @Test
  void aBalancedTurnIsNoCoverWhenAPausedChoreWouldHaveKeptThemBusy() {
    away(ana, today, today.plusDays(10));
    UUID paused = chore("Bins", "FREQ=DAILY", AssignmentStrategy.FIXED, 1, ana);
    UUID balanced = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.BALANCED, 1, ana, ben);

    for (int day = 0; day <= 10; day++) {
      LocalDate date = today.plusDays(day);
      assertThat(assignees(occurrenceOn(paused, date))).as("day " + day).isEmpty();
      assertThat(assignees(occurrenceOn(balanced, date))).as("day " + day).containsExactly(ben);
      assertThat(awayFrom(occurrenceOn(balanced, date))).as("day " + day).isNull();
    }
  }

  /** What Balanced counts as if nobody were away, for a fixed chore's turn moved by hand. */
  @Test
  void aMovedFixedTurnCountsForThePeopleSavedOnItAndForThoseMissingBecauseTheyAreAway() {
    UUID bins = chore("Bins", weekly(), AssignmentStrategy.FIXED, 1, ana);
    UUID windows = chore("Windows", weekly(), AssignmentStrategy.FIXED, 2, ben, cy);
    UUID mop = chore("Mop", weekly(), AssignmentStrategy.FIXED, 1, owner);
    away(cy, today, today.plusDays(10));
    move(occurrenceOn(bins, today), today.plusDays(2), ana);
    move(occurrenceOn(windows, today), today.plusDays(2), ben);
    assertThat(assignees(occurrenceOn(windows, today))).containsExactly(ben);

    // The day after, Bins goes to Oli: the moved turn stays with Ana.
    at(1);
    fixTo(bins, "Bins", owner);
    assertThat(assignees(occurrenceOn(bins, today))).containsExactly(ana);
    away(ana, today.plusDays(1), today.plusDays(10));

    assertThat(effortBy(today.plusDays(2), ana)).isEqualTo(1);
    assertThat(effortBy(today.plusDays(2), owner)).isZero();
    // Cy is only missing because of the away days.
    assertThat(effortBy(today.plusDays(2), ben)).isEqualTo(1);
    assertThat(effortBy(today.plusDays(2), cy)).isEqualTo(1);
    // On its own day, a turn follows the chore.
    assertThat(assignees(occurrenceOn(mop, today.plusDays(7)))).containsExactly(owner);
    assertThat(effortBy(today.plusDays(7), owner)).isEqualTo(2);
    assertThat(effortBy(today.plusDays(7), ana)).isEqualTo(1);
  }

  /** Whether the chore's new person can do a turn moved by hand depends on the day it is on now. */
  @Test
  void aMovedTurnGoesToTheChoresNewPersonUnlessTheyAreAwayOnItsNewDay() {
    UUID bins = chore("Bins", weekly(), AssignmentStrategy.FIXED, 1, ana);
    UUID mop = chore("Mop", weekly(), AssignmentStrategy.FIXED, 1, ana);
    LocalDate planned = today.plusDays(7);
    UUID binsTurn = occurrenceOn(bins, planned);
    UUID mopTurn = occurrenceOn(mop, planned);
    move(binsTurn, planned.plusDays(3), ana);
    move(mopTurn, planned.plusDays(3), ana);
    away(ben, planned, planned);
    away(cy, planned.plusDays(3), planned.plusDays(3));

    fixTo(bins, "Bins", ben);
    fixTo(mop, "Mop", cy);

    assertThat(assignees(binsTurn)).containsExactly(ben);
    assertThat(assignees(mopTurn)).containsExactly(ana);
    // Nothing more to change on the next visit, and the other turns are the new person's.
    occurrenceService.generateHousehold(householdId);
    assertThat(assignees(binsTurn)).containsExactly(ben);
    assertThat(assignees(mopTurn)).containsExactly(ana);
    assertThat(assignees(occurrenceOn(mop, planned.plusDays(7)))).containsExactly(cy);
    // Balanced counts it for whoever has it, on that day.
    assertThat(effortBy(planned.plusDays(3), ben)).isEqualTo(1);
    assertThat(effortBy(planned.plusDays(3), ana)).isEqualTo(1);
  }

  @Test
  void whoseAFixedTurnIsWithNobodyAway() {
    List<UUID> both = List.of(ana, ben);
    assertThat(EffortLedger.fixedWithNobodyAway(List.of(), both, true, p -> true)).isEqualTo(both);
    assertThat(EffortLedger.fixedWithNobodyAway(List.of(cy), both, false, p -> false))
        .isEqualTo(both);
    assertThat(EffortLedger.fixedWithNobodyAway(List.of(cy), both, true, p -> true))
        .containsExactly(cy);
    assertThat(EffortLedger.fixedWithNobodyAway(List.of(ana), both, true, ben::equals))
        .isEqualTo(both);
    assertThat(EffortLedger.fixedWithNobodyAway(List.of(ana), both, true, p -> false))
        .containsExactly(ana);
  }

  /** Once a week, on today's day of the week. */
  private String weekly() {
    return "FREQ=WEEKLY;BYDAY=" + today.getDayOfWeek().name().substring(0, 2);
  }

  private void move(UUID occurrence, LocalDate day, UUID by) {
    occurrenceService.move(householdId, occurrence, day, EIGHT_PM, auth(by));
  }

  private void fixTo(UUID chore, String title, UUID person) {
    choreService.updateChore(
        householdId,
        chore,
        new ChoreRequest(
            title,
            null,
            null,
            null,
            null,
            null,
            false,
            new ChoreScheduleRequest(
                weekly(),
                null,
                today,
                null,
                EIGHT_PM,
                AssignmentStrategy.FIXED,
                person,
                List.of(person),
                1)),
        auth(owner));
  }

  private long effortBy(LocalDate day, UUID person) {
    OffsetDateTime tomorrow = now.plusDays(1);
    return effortLedger
        .workloads(householdId, ZoneOffset.UTC, today.plusDays(1), tomorrow, true)
        .workload(person, day, null)
        .effort();
  }

  /** Somebody else's away days moved the turns first: only those Ana had by then are covers. */
  @Test
  void onlyTurnsTheyHadWhenTheirDatesWereSetAreCovers() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    away(ben, today, today.plusDays(4));
    Map<LocalDate, List<UUID>> before = plan(daily);
    away(ana, today.plusDays(1), today.plusDays(20));
    for (int day = 1; day <= 20; day++) {
      LocalDate date = today.plusDays(day);
      if (!before.get(date).contains(ana)) {
        assertThat(awayFrom(occurrenceOn(daily, date))).as("day " + day).isNotEqualTo(ana);
      }
    }
  }

  /** The chore's time was changed while its turns were paused: they come back with the new one. */
  @Test
  void pausedTurnsComeBackWithTheTimeTheChoreHasNow() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.FIXED, 1, ana);
    away(ana, today.plusDays(1), today.plusDays(10));
    choreService.updateChore(
        householdId,
        daily,
        new ChoreRequest(
            "Dishes",
            null,
            null,
            null,
            null,
            null,
            false,
            new ChoreScheduleRequest(
                "FREQ=DAILY",
                null,
                today,
                null,
                EIGHT_PM.minusHours(1),
                AssignmentStrategy.FIXED,
                ana,
                List.of(ana),
                1)),
        auth(owner));
    awayModeService.endNow(householdId, ana, auth(ana));
    assertThat(
            jdbc.queryForList(
                "SELECT DISTINCT (due_at AT TIME ZONE 'UTC')::time::text FROM chore_assignments"
                    + " WHERE chore_id=? AND planned_for>? AND status='PENDING'",
                String.class,
                daily,
                today))
        .containsExactly(EIGHT_PM.minusHours(1) + ":00");
  }

  /** Days that ended by themselves, and new ones set before the hourly pass has seen the end. */
  @Test
  void newAwayDaysSetRightAfterTheLastOnesAreRememberedOnTheirOwn() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.RANDOM, 1, ana, ben, cy);
    away(ana, today, today.plusDays(1));
    at(2);
    Map<LocalDate, List<UUID>> before = plan(daily);
    away(ana, today.plusDays(2), today.plusDays(15));
    awayModeService.maintain(householdId);
    awayModeService.endNow(householdId, ana, auth(ana));
    assertSame(daily, before, today.plusDays(5), today.plusDays(30));
  }

  @Test
  void shorteningCountsTheThreeDaysFromTheChange() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    Map<LocalDate, List<UUID>> before = plan(daily);
    away(ana, today, today.plusDays(20));
    Map<LocalDate, List<UUID>> during = plan(daily);
    at(1);
    change(ana, today, today.plusDays(9));
    // Still away until day 9: whoever covers keeps it. After it, as before.
    assertSame(daily, during, today, today.plusDays(9));
    assertSame(daily, before, today.plusDays(10), today.plusDays(30));

    change(ana, today, today.plusDays(2));
    assertSame(daily, during, today, today.plusDays(3));
    assertSame(daily, before, today.plusDays(4), today.plusDays(30));
  }

  @Test
  void movedDatesCoverTheNewDaysAndGiveTheOldOnesBack() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    Map<LocalDate, List<UUID>> before = plan(daily);
    away(ana, today.plusDays(5), today.plusDays(8));
    change(ana, today.plusDays(12), today.plusDays(15));
    assertSame(daily, before, today, today.plusDays(11));
    assertThat(turnsOf(daily, ana, today.plusDays(12), today.plusDays(15))).isZero();
    awayModeService.deleteUpcoming(householdId, ana, auth(ana));
    assertSame(daily, before, today, today.plusDays(30));
  }

  @Test
  void everyWayOfSharingGoesBackAlsoForTwoPeople() {
    Map<UUID, Map<LocalDate, List<UUID>>> before = new java.util.HashMap<>();
    for (AssignmentStrategy strategy : AssignmentStrategy.values()) {
      if (strategy == AssignmentStrategy.MANUAL) {
        continue;
      }
      for (int people = 1; people <= 2; people++) {
        UUID chore =
            strategy == AssignmentStrategy.FIXED
                ? chore(
                    "Fixed " + people,
                    "FREQ=DAILY",
                    strategy,
                    people,
                    people == 1 ? new UUID[] {ana} : new UUID[] {ana, ben})
                : chore(
                    strategy + " " + people, "FREQ=DAILY", strategy, people, ana, ben, cy, owner);
        before.put(chore, plan(chore));
      }
    }
    away(ana, today, today.plusDays(20));
    Map<UUID, Map<LocalDate, List<UUID>>> during = plans(before.keySet());
    at(2);
    awayModeService.endNow(householdId, ana, auth(ana));

    before.forEach(
        (chore, turns) -> {
          assertSame(chore, turns, today.plusDays(5), today.plusDays(30));
          for (int day = 2; day <= 4; day++) {
            List<UUID> kept = during.get(chore).get(today.plusDays(day));
            assertThat(plan(chore).get(today.plusDays(day))).containsAll(kept);
          }
        });
  }

  @Test
  void weekByWeekTheRestOfThePeriodIsTheirsAgain() {
    UUID chore = weekByWeek("Bathroom", ana, ben, cy);
    Map<LocalDate, List<UUID>> before = plan(chore);
    away(before.get(today).getFirst(), today, today.plusDays(20));
    Map<LocalDate, List<UUID>> during = plan(chore);
    awayModeService.endNow(householdId, before.get(today).getFirst(), auth(owner));
    assertSame(chore, during, today, today.plusDays(2));
    assertSame(chore, before, today.plusDays(3), today.plusDays(30));
  }

  /** Whoever covers a period hasn't the one before or after it, while somebody else is free. */
  @Test
  void aCoveredPeriodDoesntMakeTwoInARow() {
    UUID chore = weekByWeek("Bathroom", ana, ben, cy, owner);
    Map<LocalDate, List<UUID>> before = plan(chore);
    LocalDate second = RotationConfig.monday(today).plusWeeks(1);
    UUID holder = before.get(second).getFirst();
    UUID previous = before.get(second.minusDays(1)).getFirst();
    UUID next = before.get(second.plusWeeks(1)).getFirst();
    away(holder, second, second.plusDays(6));
    List<UUID> cover = plan(chore).get(second);
    assertThat(cover).doesNotContain(holder, previous, next).hasSize(1);
    for (int day = 0; day < 7; day++) {
      assertThat(plan(chore).get(second.plusDays(day))).isEqualTo(cover);
    }
    occurrenceService.generateHousehold(householdId);
    assertThat(plan(chore).get(second)).isEqualTo(cover);

    // The only one who has neither is away in the middle of it: the others share those days.
    awayModeService.deleteUpcoming(householdId, holder, auth(holder));
    away(cover.getFirst(), second.plusDays(3), second.plusDays(4));
    away(holder, second, second.plusDays(6));
    Map<LocalDate, List<UUID>> plan = plan(chore);
    assertThat(plan.get(second)).isEqualTo(cover);
    assertThat(plan.get(second.plusDays(3))).doesNotContain(holder, cover.getFirst()).hasSize(1);
    assertThat(plan.get(second.plusDays(4))).isEqualTo(plan.get(second.plusDays(3)));
  }

  @Test
  void withNobodyElseFreeTheSamePersonCoversThePeriod() {
    UUID chore = weekByWeek("Bathroom", ana, ben);
    LocalDate second = RotationConfig.monday(today).plusWeeks(1);
    UUID holder = plan(chore).get(second).getFirst();
    away(holder, second, second.plusDays(6));
    assertThat(plan(chore).get(second)).containsExactly(holder.equals(ana) ? ben : ana);
  }

  @Test
  void whatSomeoneChangedByHandOrStartedStays() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    Map<LocalDate, List<UUID>> before = plan(daily);
    List<LocalDate> hers =
        before.keySet().stream()
            .filter(day -> before.get(day).contains(ana) && day.isAfter(today.plusDays(3)))
            .limit(4)
            .toList();
    away(ana, today, today.plusDays(25));
    UUID handed = occurrenceOn(daily, hers.get(0));
    UUID by = assignees(handed).contains(ben) ? cy : ben;
    occurrenceService.reassign(householdId, handed, List.of(by), auth(owner));
    UUID step = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chore_steps (id, chore_id, position, text) VALUES (?, ?, 0, 'Rinse')",
        step,
        daily);
    UUID started = occurrenceOn(daily, hers.get(1));
    List<UUID> starter = assignees(started);
    jdbc.update(
        "INSERT INTO chore_step_ticks (occurrence_id, step_id, ticked_by_user_id) VALUES (?, ?, ?)",
        started,
        step,
        starter.getFirst());

    awayModeService.endNow(householdId, ana, auth(ana));

    assertThat(assignees(handed)).containsExactly(by);
    assertThat(assignees(started)).isEqualTo(starter);
    assertThat(plan(daily).get(hers.get(2))).containsExactly(ana);
    assertThat(plan(daily).get(hers.get(3))).containsExactly(ana);
  }

  /** Two of a fixed group are away and one of them leaves the home: the other one still returns. */
  @Test
  void aFixedGroupHasThemBackAlsoWhenSomeoneElseAwayLeft() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.FIXED, 3, cy, ben, ana);
    away(cy, today, today.plusDays(10));
    away(ana, today, today.plusDays(10));
    settingsService.leave(householdId, null, auth(cy));

    awayModeService.endNow(householdId, ana, auth(ana));

    for (int day = 1; day < 20; day++) {
      assertThat(plan(daily).get(today.plusDays(day))).containsExactlyInAnyOrder(ana, ben);
    }
  }

  /** In a fixed group nobody took over: whoever is back is one of them again, at once. */
  @Test
  void aStartedTurnOfAFixedGroupHasThemBackAtOnce() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.FIXED, 2, ana, ben);
    away(ana, today, today.plusDays(10));
    UUID step = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chore_steps (id, chore_id, position, text) VALUES (?, ?, 0, 'Rinse')",
        step,
        daily);
    UUID started = occurrenceOn(daily, today.plusDays(5));
    jdbc.update(
        "INSERT INTO chore_step_ticks (occurrence_id, step_id, ticked_by_user_id) VALUES (?, ?, ?)",
        started,
        step,
        ben);

    awayModeService.endNow(householdId, ana, auth(ana));

    assertThat(assignees(started)).containsExactlyInAnyOrder(ana, ben);
  }

  @Test
  void aTurnOfSomeoneWhoLeftTheHomeMeanwhileIsPlannedInTheNormalWay() {
    UUID daily = chore("Dishes", "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, ana, ben, cy);
    Map<LocalDate, List<UUID>> before = plan(daily);
    away(ana, today, today.plusDays(25));
    settingsService.leave(householdId, null, auth(cy));
    awayModeService.endNow(householdId, ana, auth(ana));

    Map<LocalDate, List<UUID>> after = plan(daily);
    for (int day = 3; day < 30; day++) {
      LocalDate date = today.plusDays(day);
      if (before.get(date).contains(ana)) {
        assertThat(after.get(date)).containsExactly(ana);
      } else {
        assertThat(after.get(date)).hasSize(1).doesNotContain(cy);
      }
    }
  }

  @Test
  void anOpenCopyGoesBackOnlyWhenItIsDueAfterTheThreeDays() {
    for (AssignmentStrategy strategy :
        List.of(
            AssignmentStrategy.ROUND_ROBIN,
            AssignmentStrategy.BALANCED,
            AssignmentStrategy.RANDOM)) {
      UUID soon = afterChore("Soon " + strategy, strategy, today.plusDays(2));
      UUID later = afterChore("Later " + strategy, strategy, today.plusDays(3));
      List<UUID> soonHad = assignees(occurrenceOn(soon, today.plusDays(2)));
      List<UUID> laterHad = assignees(occurrenceOn(later, today.plusDays(3)));
      for (List<UUID> had : List.of(soonHad, laterHad)) {
        UUID person = had.getFirst();
        away(person, today, today.plusDays(9));
        List<UUID> covering = assignees(occurrenceOn(soon, today.plusDays(2)));
        assertThat(covering).doesNotContain(person);
        assertThat(assignees(occurrenceOn(later, today.plusDays(3)))).doesNotContain(person);
        awayModeService.endNow(householdId, person, auth(person));
        assertThat(assignees(occurrenceOn(soon, today.plusDays(2)))).isEqualTo(covering);
        assertThat(assignees(occurrenceOn(later, today.plusDays(3)))).isEqualTo(laterHad);
      }
    }
  }

  @Test
  void aOneTimeChoreGoesBackToo() {
    UUID chore = chore("Shelf", "FREQ=ONCE", AssignmentStrategy.RANDOM, 1, ana, ben, cy);
    jdbc.update(
        "UPDATE chore_schedules SET starts_on=? WHERE chore_id=?", today.plusDays(6), chore);
    jdbc.update(
        "UPDATE chore_assignments SET scheduled_for=?, planned_for=?, due_at=? WHERE chore_id=?",
        today.plusDays(6),
        today.plusDays(6),
        today.plusDays(6).atTime(EIGHT_PM).atOffset(ZoneOffset.UTC),
        chore);
    UUID person = assignees(occurrenceOn(chore, today.plusDays(6))).getFirst();
    away(person, today, today.plusDays(10));
    assertThat(assignees(occurrenceOn(chore, today.plusDays(6)))).doesNotContain(person).hasSize(1);
    awayModeService.endNow(householdId, person, auth(person));
    assertThat(assignees(occurrenceOn(chore, today.plusDays(6)))).containsExactly(person);
  }

  // ---- Helpers
  // -----------------------------------------------------------------------------------

  private void at(int day) {
    java.time.Instant instant = now.plusDays(day).toInstant();
    occurrenceService.useClock(Clock.fixed(instant, ZoneOffset.UTC));
    awayModeService.useClock(Clock.fixed(instant, ZoneOffset.UTC));
  }

  private int remembered() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM chore_assignments WHERE household_id=?"
            + " AND jsonb_array_length(metadata->'awayPlan'->'before')>0",
        Integer.class,
        householdId);
  }

  private Map<UUID, Map<LocalDate, List<UUID>>> plans(java.util.Collection<UUID> chores) {
    return chores.stream().collect(Collectors.toMap(chore -> chore, this::plan));
  }

  private void assertSame(
      UUID chore, Map<LocalDate, List<UUID>> expected, LocalDate from, LocalDate until) {
    Map<LocalDate, List<UUID>> wanted = new java.util.TreeMap<>(expected);
    wanted.keySet().removeIf(day -> day.isBefore(from) || day.isAfter(until));
    Map<LocalDate, List<UUID>> actual = plan(chore);
    actual.keySet().retainAll(wanted.keySet());
    assertThat(actual).isEqualTo(wanted);
  }

  private void away(UUID member, LocalDate from, LocalDate until) {
    awayModeService.set(
        householdId, member, new AwayPeriodRequest(from, until, false, false), auth(member));
  }

  private UUID chore(
      String title, String rule, AssignmentStrategy strategy, int people, UUID... participants) {
    return create(
        title,
        new ChoreScheduleRequest(
            rule,
            null,
            today,
            null,
            EIGHT_PM,
            strategy,
            strategy == AssignmentStrategy.FIXED ? participants[0] : null,
            List.of(participants),
            people));
  }

  private UUID create(String title, ChoreScheduleRequest schedule) {
    return choreService
        .createChore(
            householdId,
            new ChoreRequest(title, null, null, null, null, null, false, schedule),
            auth(owner))
        .id();
  }

  private UUID weekByWeek(String title, UUID... participants) {
    UUID chore = chore(title, "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, 1, participants);
    jdbc.update(
        """
            UPDATE chore_schedules SET strategy_config=strategy_config
                || jsonb_build_object('rotationWeeks', 1, 'rotationStartsOn', ?::text)
            WHERE chore_id=?
            """,
        RotationConfig.monday(today).toString(),
        chore);
    jdbc.update(
        "DELETE FROM chore_assignment_assignees WHERE assignment_id IN"
            + " (SELECT id FROM chore_assignments WHERE chore_id=?)",
        chore);
    jdbc.update("DELETE FROM chore_assignments WHERE chore_id=?", chore);
    occurrenceService.generateHousehold(householdId);
    return chore;
  }

  private UUID afterChore(String title, AssignmentStrategy strategy, LocalDate firstDue) {
    return create(
        title,
        new ChoreScheduleRequest(
            null,
            null,
            firstDue,
            null,
            EIGHT_PM,
            strategy,
            null,
            List.of(ana, ben, cy),
            1,
            ScheduleKind.AFTER_COMPLETION,
            3,
            IntervalUnit.DAY,
            null,
            null));
  }

  private void change(UUID member, LocalDate from, LocalDate until) {
    awayModeService.update(
        householdId, member, new AwayPeriodRequest(from, until, false, null), auth(member));
  }

  private long turnsOf(UUID chore, UUID person, LocalDate from, LocalDate until) {
    return plan(chore).entrySet().stream()
        .filter(turn -> !turn.getKey().isBefore(from) && !turn.getKey().isAfter(until))
        .filter(turn -> turn.getValue().contains(person))
        .count();
  }

  private UUID occurrenceOn(UUID chore, LocalDate day) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=? AND planned_for=?",
        UUID.class,
        chore,
        day);
  }

  private UUID awayFrom(UUID occurrence) {
    return jdbc.queryForObject(
        "SELECT away_from_user_id FROM chore_assignments WHERE id=?", UUID.class, occurrence);
  }

  private List<UUID> assignees(UUID occurrence) {
    return jdbc.queryForList(
        "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=? ORDER BY user_id",
        UUID.class,
        occurrence);
  }

  /** Each pending day's people, in date order. */
  private Map<LocalDate, List<UUID>> plan(UUID chore) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            "SELECT id, planned_for FROM chore_assignments WHERE chore_id=? ORDER BY planned_for",
            chore);
    Map<LocalDate, List<UUID>> plan = new java.util.TreeMap<>();
    for (Map<String, Object> row : rows) {
      plan.put(
          ((java.sql.Date) row.get("planned_for")).toLocalDate(), assignees((UUID) row.get("id")));
    }
    return plan;
  }

  private UUID createUser(String name) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, 'test-hash', ?)",
        id,
        "away-" + name.toLowerCase() + "-" + id + "@example.test",
        name + " Away");
    return id;
  }

  private void addMember(UUID userId, String role) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, ?, 'ACTIVE', NOW())
            """,
        householdId,
        userId,
        role);
  }

  private Authentication auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
