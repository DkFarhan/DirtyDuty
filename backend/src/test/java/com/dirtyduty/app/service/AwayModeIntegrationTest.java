package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.board.BoardPostRequest;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.chore.HouseholdMemberStatsResponse;
import com.dirtyduty.app.dto.household.AwayPeriodRequest;
import com.dirtyduty.app.dto.household.AwayPreviewResponse;
import com.dirtyduty.app.dto.household.AwayStatusResponse;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.IntervalUnit;
import com.dirtyduty.app.entity.enums.ScheduleKind;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.ProgressWeeks;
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
import java.util.function.Function;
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
 * Away mode (E10) on real PostgreSQL: who does what while a member is away, coming back level,
 * re-planning, notifications, week stats, permissions, validation and the Board heads-up. Dates are
 * relative to today in the household's zone (UTC); generation reads the system clock, so the pinned
 * clocks are taken from it.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class AwayModeIntegrationTest {
  private static final LocalTime EIGHT_PM = LocalTime.of(20, 0);

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ChoreService choreService;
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

  // ---- Rotation
  // ----------------------------------------------------------------------------------

  @Test
  void aRotationSkipsTheAwayMemberAndTheyComeBackLevelNotBehind() {
    UUID chore = calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana, ben), 1);
    away(ana, ana, today, today.plusDays(3));
    LocalDate back = today.plusDays(4);

    for (int day = 0; day <= 3; day++) {
      UUID occurrence = occurrenceOn(chore, today.plusDays(day));
      assertThat(assignees(occurrence)).containsExactly(ben);
    }
    // Two of those days would have been Ana's: Ben covers them, and the card can say so. The other
    // two are his own.
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_assignments WHERE chore_id=? AND away_from_user_id=?",
                Integer.class,
                chore,
                ana))
        .isEqualTo(2);
    // Back level, not behind: the four missed turns are written off, so the two alternate again
    // instead of Ana doing the next four in a row.
    List<UUID> afterReturn =
        List.of(
            assignees(occurrenceOn(chore, back)).getFirst(),
            assignees(occurrenceOn(chore, back.plusDays(1))).getFirst());
    assertThat(afterReturn).containsExactlyInAnyOrder(ana, ben);

    // On the return day the hourly pass stores the same credit; nothing planned moves.
    Map<LocalDate, List<UUID>> planned = plan(chore);
    awayModeService.useClock(
        Clock.fixed(back.atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    awayModeService.maintain(householdId);
    assertThat(offsetOf(chore, ana)).isEqualTo(4);
    assertThat(plan(chore)).isEqualTo(planned);
    assertThat(
            jdbc.queryForObject(
                "SELECT levelled_at IS NOT NULL FROM member_away_periods WHERE user_id=?",
                Boolean.class,
                ana))
        .isTrue();
  }

  @Test
  void whoeverCoversAnAwayHousematesTurnCanCompleteItAndTheAwayOneCant() {
    UUID chore = calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana, ben), 1);
    away(ana, ana, today, today.plusDays(3));
    UUID covered =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=? AND away_from_user_id=? "
                + "ORDER BY scheduled_for LIMIT 1",
            UUID.class,
            chore,
            ana);

    assertThat(occurrenceService.occurrence(householdId, covered, auth(ben)).canComplete())
        .isTrue();
    assertThat(occurrenceService.occurrence(householdId, covered, auth(ana)).canComplete())
        .isFalse();
    assertThatThrownBy(() -> occurrenceService.complete(householdId, covered, auth(ana)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    occurrenceService.complete(householdId, covered, auth(ben));
    assertThat(status(covered)).isEqualTo("COMPLETED");
  }

  @Test
  void levellingRaisesTheStandingAndNeverLowersIt() {
    AwayPeriods.Period period =
        new AwayPeriods.Period(UUID.randomUUID(), ana, today, today.plusDays(2), false);
    List<UUID> people = List.of(ana, ben, cy);
    assertThat(
            OccurrenceService.levelCredit(
                period, List.of(period), people, Map.of(ana, 1, ben, 5, cy, 4)))
        .isEqualTo(3);
    // Already ahead of the others: never lowered.
    assertThat(
            OccurrenceService.levelCredit(
                period, List.of(period), people, Map.of(ana, 9, ben, 5, cy, 4)))
        .isZero();
  }

  // ---- Fixed chores
  // ------------------------------------------------------------------------------

  @Test
  void aFixedChoreIsPausedWhileItsPersonIsAwayAndResumesWhenTheDatesChange() {
    UUID chore = calendar("Plants", AssignmentStrategy.FIXED, ana, List.of(ana), 1);
    away(ana, ana, today, today.plusDays(1));

    UUID paused = occurrenceOn(chore, today);
    assertThat(status(paused)).isEqualTo("SKIPPED");
    assertThat(column(paused, "away_paused", Boolean.class)).isTrue();
    assertThat(assignees(paused)).isEmpty();
    assertThat(status(occurrenceOn(chore, today.plusDays(2)))).isEqualTo("PENDING");
    // Paused days don't show in Upcoming.
    assertThat(
            occurrenceService.dashboard(householdId, auth(ana)).today().stream()
                .map(assignment -> assignment.id())
                .toList())
        .doesNotContain(paused);

    awayModeService.update(
        householdId,
        ana,
        new AwayPeriodRequest(today.plusDays(1), today.plusDays(1), false, null),
        auth(ana));
    assertThat(status(paused)).isEqualTo("PENDING");
    assertThat(column(paused, "away_paused", Boolean.class)).isFalse();
    assertThat(assignees(paused)).containsExactly(ana);
    assertThat(status(occurrenceOn(chore, today.plusDays(1)))).isEqualTo("SKIPPED");
  }

  @Test
  void aFixedGroupCarriesOnWithoutTheAwayMemberAndPausesWhenNobodyIsLeft() {
    UUID chore = calendar("Dishes", AssignmentStrategy.FIXED, ana, List.of(ana, ben), 2);
    away(ana, ana, today.plusDays(1), today.plusDays(1));
    UUID occurrence = occurrenceOn(chore, today.plusDays(1));
    assertThat(assignees(occurrence)).containsExactly(ben);
    assertThat(column(occurrence, "away_from_user_id", UUID.class)).isEqualTo(ana);
    assertThat(occurrenceService.occurrence(householdId, occurrence, auth(ben)).awayFrom().userId())
        .isEqualTo(ana);

    // An admin sets Ben away too: nobody is left, so it waits.
    away(ben, owner, today.plusDays(1), today.plusDays(1));
    assertThat(status(occurrence)).isEqualTo("SKIPPED");
    assertThat(assignees(occurrence)).isEmpty();
    assertThat(assignees(occurrenceOn(chore, today.plusDays(2))))
        .containsExactlyInAnyOrder(ana, ben);
  }

  @Test
  void coveredTurnsCreditEveryAwayMemberOfAFixedGroupPastTheGenerationHorizon() {
    // Generated 30 days ahead: the away days straddle the horizon (stored, then projected).
    calendar("Dishes", AssignmentStrategy.FIXED, ana, List.of(ana, ben, cy), 3);
    away(ana, ana, today.plusDays(26), today.plusDays(33));
    away(ben, ben, today.plusDays(26), today.plusDays(33));

    // Cy covers both on all 8 days; each of them is credited, not only the first away.
    assertThat(awayModeService.status(householdId, ana, auth(ana)).coveredTurns()).isEqualTo(8);
    assertThat(awayModeService.status(householdId, ben, auth(ben)).coveredTurns()).isEqualTo(8);

    // The whole group away: the chore is skipped, and nobody covers anything.
    away(cy, cy, today.plusDays(26), today.plusDays(33));
    assertThat(awayModeService.status(householdId, ana, auth(ana)).coveredTurns()).isZero();
    assertThat(awayModeService.status(householdId, cy, auth(cy)).coveredTurns()).isZero();
  }

  @Test
  void coveredTurnsCountRotationTurnsWhollyBeyondTheGenerationHorizon() {
    calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana, ben), 1);
    away(ana, ana, today.plusDays(60), today.plusDays(69));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_assignments WHERE household_id=? AND scheduled_for>?",
                Integer.class,
                householdId,
                today.plusDays(59)))
        .isZero();

    // Nothing is stored that far ahead, yet every other day of the ten is hers.
    assertThat(awayModeService.status(householdId, ana, auth(ana)).coveredTurns()).isEqualTo(5);
    assertThat(awayModeService.status(householdId, ben, auth(ben)).coveredTurns()).isZero();
  }

  /** Only a turn that would have been Ana's is a cover, also among those planned while away. */
  @Test
  void onlyTheAwayMembersOwnTurnsAreCovered() {
    UUID turns = calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana, ben, cy), 1);
    UUID balanced = calendar("Pans", AssignmentStrategy.BALANCED, null, List.of(ana, ben, cy), 1);
    Map<UUID, Map<LocalDate, List<UUID>>> before =
        List.of(turns, balanced).stream()
            .collect(java.util.stream.Collectors.toMap(chore -> chore, this::plan));
    away(ana, ana, today, today.plusDays(50));

    before.forEach(
        (chore, plan) -> {
          plan.values().removeIf(people -> !people.contains(ana));
          assertThat(coveredTurns(chore).keySet()).isEqualTo(plan.keySet());
        });

    // Ten days on: what is planned meanwhile goes on as if Ana were there, every third turn hers.
    useClocks(now.plusDays(10));
    occurrenceService.generateHousehold(householdId);
    LocalDate first = before.get(turns).keySet().iterator().next();
    for (int day = 30; day < 40; day++) {
      LocalDate date = today.plusDays(day);
      boolean hers = first.until(date, java.time.temporal.ChronoUnit.DAYS) % 3 == 0;
      UUID occurrence = occurrenceOn(turns, date);
      assertThat(column(occurrence, "away_from_user_id", UUID.class))
          .as("day %d", day)
          .isEqualTo(hers ? ana : null);
    }
    long balancedCovers =
        coveredTurns(balanced).keySet().stream()
            .filter(date -> !date.isBefore(today.plusDays(30)))
            .count();
    assertThat(balancedCovers).isBetween(2L, 5L);
    // Whoever covers keeps the turn, labelled or not.
    Map<LocalDate, List<UUID>> planned = plan(turns);
    occurrenceService.generateHousehold(householdId);
    assertThat(plan(turns)).isEqualTo(planned);
  }

  /** A draw made while Ana is away was never hers. */
  @Test
  void aRandomTurnIsACoverOnlyWhenItWasDrawnBefore() {
    UUID random = calendar("Lawn", AssignmentStrategy.RANDOM, null, List.of(ana, ben, cy), 1);
    Map<LocalDate, List<UUID>> hers = plan(random);
    hers.values().removeIf(people -> !people.contains(ana));
    away(ana, ana, today, today.plusDays(50));
    assertThat(coveredTurns(random).keySet()).isEqualTo(hers.keySet());
    useClocks(now.plusDays(10));
    occurrenceService.generateHousehold(householdId);
    assertThat(coveredTurns(random).keySet()).allMatch(day -> hers.containsKey(day));
  }

  @Test
  void anOpenCopyMadeWhileSomeoneIsAwayIsACoverOnlyInTheirTurn() {
    UUID chore = whenNeeded("Recycling", List.of(ana, ben, cy));
    UUID holder = assignees(openOf(chore)).getFirst();
    away(holder, holder, today, today.plusDays(20));
    List<Boolean> covers = new ArrayList<>();
    for (int turn = 0; turn < 7; turn++) {
      covers.add(holder.equals(column(openOf(chore), "away_from_user_id", UUID.class)));
      completeOpenTurn(chore, now.plusHours(turn + 1));
    }
    assertThat(covers).containsExactly(true, false, false, true, false, false, true);
  }

  // ---- Open copies
  // -------------------------------------------------------------------------------

  @Test
  void aWhenNeededTurnPassesOnWithoutAPush() {
    UUID chore = whenNeeded("Recycling", List.of(ana, ben));
    UUID open = openOf(chore);
    UUID holder = assignees(open).getFirst();
    UUID other = holder.equals(ana) ? ben : ana;

    away(holder, holder, today, today.plusDays(2));

    assertThat(assignees(open)).containsExactly(other);
    assertThat(column(open, "away_from_user_id", UUID.class)).isEqualTo(holder);
    // The new holder hears in-app only; nothing goes to a push.
    assertThat(
            jdbc.queryForObject(
                """
                    SELECT COUNT(*) FROM notifications
                    WHERE reference_id=? AND recipient_user_id=? AND type='CHORE_TURN'
                    """,
                Integer.class,
                open,
                other))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                """
                    SELECT COUNT(*) FROM notification_deliveries d
                    JOIN notifications n ON n.id=d.notification_id
                    WHERE n.reference_id=? AND d.channel='WEB_PUSH'
                    """,
                Integer.class,
                open))
        .isZero();

    // Back early: the turn stays with whoever has it, and the card stops saying they're away.
    awayModeService.endNow(householdId, holder, auth(holder));
    assertThat(assignees(open)).containsExactly(other);
    assertThat(column(open, "away_from_user_id", UUID.class)).isNull();
  }

  @Test
  void afterLevellingOnReturnTheNextWhenNeededTurnsNeverGoToTheSamePersonTwiceInARow() {
    // Ben is first in rotation order, so the old order-only tie-break gave him two in a row.
    UUID chore = whenNeeded("Recycling", List.of(ben, ana, cy));
    assertThat(assignees(openOf(chore))).containsExactly(ben);
    away(ben, ben, today, today.plusDays(2));
    OffsetDateTime at = now;
    for (int i = 0; i < 3; i++) {
      at = completeOpenTurn(chore, at.plusHours(1));
    }
    LocalDate back = today.plusDays(3);
    at = back.atTime(10, 0).atOffset(ZoneOffset.UTC);
    useClocks(at);
    awayModeService.maintain(householdId);
    assertThat(offsetOf(chore, ben)).isEqualTo(1);

    List<UUID> turns = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      turns.add(assignees(openOf(chore)).getFirst());
      at = completeOpenTurn(chore, at.plusHours(1));
    }
    for (int i = 1; i < turns.size(); i++) {
      assertThat(turns.get(i)).as("turn %d", i).isNotEqualTo(turns.get(i - 1));
    }
    assertThat(java.util.Collections.frequency(turns, ben))
        .as("Ben's turns in %s", turns)
        .isEqualTo(2);
    assertThat(java.util.Collections.frequency(turns, ana))
        .as("Ana's turns in %s", turns)
        .isEqualTo(2);
    assertThat(java.util.Collections.frequency(turns, cy))
        .as("Cy's turns in %s", turns)
        .isEqualTo(2);
  }

  @Test
  void whoeverJustCoveredATurnDoesntGetTheNextOneOnATie() {
    OffsetDateTime justNow = now;
    // Ana (first in order) just covered someone's turn and is now level with Ben, who did his
    // last turn two days ago: Ben goes next.
    assertThat(
            OccurrenceService.pickTurn(
                List.of(ana, ben, cy),
                Map.of(ana, 2, ben, 1, cy, 3),
                Map.of(ben, 1),
                Map.of(ana, justNow, ben, justNow.minusDays(2), cy, justNow.minusDays(1))))
        .isEqualTo(ben);
    // Never completed counts as longest ago.
    assertThat(
            OccurrenceService.pickTurn(
                List.of(ana, ben), Map.of(ana, 1), Map.of(ben, 1), Map.of(ana, justNow)))
        .isEqualTo(ben);
    // Equal on both: rotation order.
    assertThat(
            OccurrenceService.pickTurn(
                List.of(ana, ben),
                Map.of(ana, 1, ben, 1),
                Map.of(),
                Map.of(ana, justNow, ben, justNow)))
        .isEqualTo(ana);
    assertThat(OccurrenceService.pickTurn(List.of(ana, ben), Map.of(), Map.of(), Map.of()))
        .isEqualTo(ana);

    // End to end: Ben covers Ana's turn, Ana does the next one, and on the tie it's Ben's again,
    // not Ana's.
    UUID chore = whenNeeded("Towels", List.of(ana, ben));
    UUID first = openOf(chore);
    assertThat(assignees(first)).containsExactly(ana);
    useClocks(now.plusHours(1));
    occurrenceService.complete(householdId, first, auth(ben));
    assertThat(assignees(openOf(chore))).containsExactly(ana);
    completeOpenTurn(chore, now.plusHours(2));
    assertThat(assignees(openOf(chore))).containsExactly(ben);
  }

  /** Has the open copy's holder complete it at {@code at}; returns {@code at}. */
  private OffsetDateTime completeOpenTurn(UUID chore, OffsetDateTime at) {
    useClocks(at);
    UUID open = openOf(chore);
    occurrenceService.complete(householdId, open, auth(assignees(open).getFirst()));
    return at;
  }

  private void useClocks(OffsetDateTime at) {
    occurrenceService.useClock(Clock.fixed(at.toInstant(), ZoneOffset.UTC));
    awayModeService.useClock(Clock.fixed(at.toInstant(), ZoneOffset.UTC));
  }

  @Test
  void anAfterItsDoneChoreForOnlyThemWaitsForTheReturnDayAndEndingEarlyPutsItBack() {
    UUID chore = afterChore("Vacuum", ana, today.plusDays(1));
    UUID open = openOf(chore);
    OffsetDateTime planned = today.plusDays(1).atTime(EIGHT_PM).atOffset(ZoneOffset.UTC);
    assertThat(column(open, "due_at", OffsetDateTime.class)).isEqualTo(planned);

    away(ana, ana, today, today.plusDays(2));
    assertThat(column(open, "due_at", OffsetDateTime.class))
        .isEqualTo(today.plusDays(3).atTime(EIGHT_PM).atOffset(ZoneOffset.UTC));
    assertThat(assignees(open)).containsExactly(ana);

    // "I'm back now" on the first day removes the period and re-plans at once.
    awayModeService.endNow(householdId, ana, auth(ana));
    assertThat(column(open, "due_at", OffsetDateTime.class)).isEqualTo(planned);
    assertThat(column(open, "scheduled_for", LocalDate.class)).isEqualTo(today.plusDays(1));
  }

  @Test
  void withEveryoneAwayAnAfterItsDoneChoreWaitsForWhoeverIsBackFirst() {
    for (AssignmentStrategy strategy :
        List.of(
            AssignmentStrategy.ROUND_ROBIN,
            AssignmentStrategy.BALANCED,
            AssignmentStrategy.RANDOM)) {
      useClocks(now);
      UUID chore = afterChore("Vacuum " + strategy, strategy, List.of(ana, ben, cy), day(1));
      away(ana, ana, day(0), day(9));
      away(cy, cy, day(1), day(9));
      away(ben, ben, day(0), day(5));
      UUID open = openOf(chore);
      assertWaitsFor(open, ben, day(6));
      // It stays there however often someone looks, also when it is a draw.
      for (int visit = 0; visit < 5; visit++) {
        occurrenceService.generateHousehold(householdId);
        assertWaitsFor(open, ben, day(6));
      }

      // Cy will be back sooner: it is Cy's at once, and Ben's again when Cy isn't after all.
      change(cy, day(1), day(3));
      assertWaitsFor(open, cy, day(4));
      change(cy, day(1), day(9));
      assertWaitsFor(open, ben, day(6));

      // Ana is back today already.
      useClocks(now.plusDays(3));
      awayModeService.endNow(householdId, ana, auth(ana));
      assertWaitsFor(open, ana, day(3));

      jdbc.update("DELETE FROM member_away_periods WHERE household_id=?", householdId);
      choreService.pauseChore(householdId, chore, auth(owner));
    }
  }

  /** On the return day it is due then, not late since the day it was planned for. */
  @Test
  void theDeadlineThatWaitedStaysOnTheReturnDay() {
    UUID chore = afterChore("Vacuum", ana, today.plusDays(1));
    away(ana, ana, day(0), day(3));
    UUID open = openOf(chore);
    assertWaitsFor(open, ana, day(4));
    for (int after = 4; after <= 6; after++) {
      useClocks(now.plusDays(after));
      awayModeService.maintain(householdId);
      occurrenceService.generateHousehold(householdId);
      assertWaitsFor(open, ana, day(4));
    }
  }

  /** Overdue already when they leave: it waits for the return, however often someone looks. */
  @Test
  void anOverdueDeadlineWaitsForTheReturnDayToo() {
    UUID chore = afterChore("Vacuum", ana, day(0));
    UUID open = openOf(chore);
    useClocks(now.plusDays(2));
    away(ana, ana, day(2), day(9));
    for (int visit = 0; visit < 3; visit++) {
      assertWaitsFor(open, ana, day(10));
      occurrenceService.generateHousehold(householdId);
    }
    useClocks(now.plusDays(4));
    occurrenceService.generateHousehold(householdId);
    assertWaitsFor(open, ana, day(10));
    awayModeService.endNow(householdId, ana, auth(ana));
    occurrenceService.generateHousehold(householdId);
    assertWaitsFor(open, ana, day(4));
  }

  private LocalDate day(int days) {
    return today.plusDays(days);
  }

  private void assertWaitsFor(UUID open, UUID person, LocalDate day) {
    assertThat(assignees(open)).containsExactly(person);
    assertThat(column(open, "due_at", OffsetDateTime.class))
        .isEqualTo(day.atTime(EIGHT_PM).atOffset(ZoneOffset.UTC));
    assertThat(column(open, "scheduled_for", LocalDate.class)).isEqualTo(day);
  }

  @Test
  void aReminderOnTheirAfterItsDoneChoreDoesntStopItWaitingForTheReturnDay() {
    UUID chore = afterChore("Vacuum", ana, today.plusDays(1));
    UUID open = openOf(chore);
    OffsetDateTime planned = today.plusDays(1).atTime(EIGHT_PM).atOffset(ZoneOffset.UTC);
    // A housemate reminded Ana: on a scheduled chore that is only the reminder's cooldown.
    jdbc.update(
        "UPDATE chore_assignments SET flagged_at=?, flagged_by_user_id=? WHERE id=?",
        planned.minusHours(6),
        ben,
        open);

    away(ana, ana, today, today.plusDays(2));

    assertThat(column(open, "due_at", OffsetDateTime.class))
        .isEqualTo(today.plusDays(3).atTime(EIGHT_PM).atOffset(ZoneOffset.UTC));
  }

  // ---- Overrides, ending early, editing
  // ----------------------------------------------------------

  @Test
  void manualOverridesAndCompletedOccurrencesAreLeftAlone() {
    UUID chore = calendar("Floors", AssignmentStrategy.FIXED, ben, List.of(ben), 1);
    UUID overridden = occurrenceOn(chore, today.plusDays(1));
    occurrenceService.reassign(householdId, overridden, List.of(ana), auth(owner));
    UUID mine = calendar("Bath", AssignmentStrategy.FIXED, ana, List.of(ana), 1);
    UUID completed = occurrenceOn(mine, today);
    jdbc.update(
        "INSERT INTO chore_completions (household_id, assignment_id, completed_by_user_id, "
            + "completed_at, attempt_number, effort_points) VALUES (?, ?, ?, ?, 1, 1)",
        householdId,
        completed,
        ana,
        now);
    TestCompletionCredits.creditCompleters(jdbc, householdId);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", completed);

    away(ana, ana, today, today.plusDays(2));

    assertThat(status(overridden)).isEqualTo("PENDING");
    assertThat(assignees(overridden)).containsExactly(ana);
    assertThat(status(completed)).isEqualTo("COMPLETED");
    assertThat(assignees(completed)).containsExactly(ana);
    assertThat(status(occurrenceOn(mine, today.plusDays(1)))).isEqualTo("SKIPPED");
  }

  @Test
  void endingEarlyResumesTheRestAndBringsThemLevelAtOnce() {
    UUID plants = calendar("Plants", AssignmentStrategy.FIXED, ana, List.of(ana), 1);
    UUID bins = calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana, ben), 1);
    // Away since two days ago (set back then), until the end of the week.
    jdbc.update(
        """
            INSERT INTO member_away_periods (household_id, user_id, starts_on, ends_on)
            VALUES (?, ?, ?, ?)
            """,
        householdId,
        ana,
        today.minusDays(2),
        today.plusDays(4));
    occurrenceService.replanForAway(householdId, null);
    assertThat(status(occurrenceOn(plants, today.plusDays(1)))).isEqualTo("SKIPPED");

    AwayStatusResponse status = awayModeService.endNow(householdId, ana, auth(ana));

    assertThat(status.period()).isNull();
    assertThat(
            jdbc.queryForObject(
                "SELECT ends_on FROM member_away_periods WHERE user_id=?", LocalDate.class, ana))
        .isEqualTo(today.minusDays(1));
    assertThat(status(occurrenceOn(plants, today))).isEqualTo("PENDING");
    assertThat(status(occurrenceOn(plants, today.plusDays(1)))).isEqualTo("PENDING");
    assertThat(assignees(occurrenceOn(plants, today.plusDays(1)))).containsExactly(ana);
    // Ben keeps the three days he has; level after them, the two alternate.
    for (int day = 0; day <= 2; day++) {
      assertThat(assignees(occurrenceOn(bins, today.plusDays(day)))).containsExactly(ben);
    }
    assertThat(
            List.of(
                assignees(occurrenceOn(bins, today.plusDays(3))).getFirst(),
                assignees(occurrenceOn(bins, today.plusDays(4))).getFirst()))
        .containsExactlyInAnyOrder(ana, ben);
  }

  @Test
  void editingTheDatesRePlansAndRunningItAgainChangesNothing() {
    UUID chore = calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana, ben, cy), 1);
    away(ana, ana, today.plusDays(1), today.plusDays(6));
    awayModeService.update(
        householdId,
        ana,
        new AwayPeriodRequest(today.plusDays(1), today.plusDays(2), false, null),
        auth(ana));
    Map<LocalDate, List<UUID>> once = plan(chore);
    for (int day = 1; day <= 2; day++) {
      assertThat(once.get(today.plusDays(day))).doesNotContain(ana);
    }

    awayModeService.update(
        householdId,
        ana,
        new AwayPeriodRequest(today.plusDays(1), today.plusDays(2), false, null),
        auth(ana));
    occurrenceService.generateHousehold(householdId);
    assertThat(plan(chore)).isEqualTo(once);
  }

  @Test
  void turnsBeforeTheAwayDaysKeepTheirPeopleWhenDatesAreSetChangedAndCancelled() {
    UUID chore = calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana, ben, cy), 1);
    // One turn swapped by hand leaves the counts uneven, so picking again from today would move
    // the turns right after it.
    UUID tomorrows = occurrenceOn(chore, today.plusDays(1));
    occurrenceService.reassign(
        householdId, tomorrows, assignees(occurrenceOn(chore, today)), auth(owner));
    Map<LocalDate, List<UUID>> before = plan(chore);

    away(ana, ana, today.plusDays(9), today.plusDays(12));
    assertKeptBefore(chore, before, today.plusDays(9));
    assertThat(turnsOf(chore, ana, today.plusDays(9), today.plusDays(12))).isZero();

    // Moved earlier: from the new first day.
    change(ana, today.plusDays(6), today.plusDays(12));
    assertKeptBefore(chore, before, today.plusDays(6));
    assertThat(turnsOf(chore, ana, today.plusDays(6), today.plusDays(12))).isZero();
    Map<LocalDate, List<UUID>> away = plan(chore);

    // Moved later: from the old first day, whose turns are theirs again.
    change(ana, today.plusDays(10), today.plusDays(12));
    assertKeptBefore(chore, away, today.plusDays(6));
    assertThat(turnsOf(chore, ana, today.plusDays(6), today.plusDays(9))).isPositive();
    assertThat(turnsOf(chore, ana, today.plusDays(10), today.plusDays(12))).isZero();

    // Cancelled before it starts: from what would have been the first day.
    away = plan(chore);
    awayModeService.endNow(householdId, ana, auth(ana));
    assertKeptBefore(chore, away, today.plusDays(10));
    assertThat(turnsOf(chore, ana, today.plusDays(10), today.plusDays(12))).isPositive();
    away(ana, ana, today.plusDays(10), today.plusDays(12));
    awayModeService.deleteUpcoming(householdId, ana, auth(ana));
    assertKeptBefore(chore, away, today.plusDays(10));

    // The scenario bites: picking again from today does move earlier turns.
    occurrenceService.replanForAway(householdId, null);
    assertThat(days(plan(chore), today.plusDays(6))).isNotEqualTo(days(away, today.plusDays(6)));
  }

  @Test
  void anEarlierCoverKeepsItsPersonWhenSomeoneElseGoesAwayLater() {
    UUID chore = calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana, ben, cy), 1);
    // One turn swapped by hand: uneven counts, so who covers is a real choice.
    occurrenceService.reassign(
        householdId,
        occurrenceOn(chore, today.plusDays(1)),
        assignees(occurrenceOn(chore, today)),
        auth(owner));
    away(ben, ben, today.plusDays(2), today.plusDays(5));
    Map<LocalDate, List<UUID>> before = plan(chore);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_assignments WHERE chore_id=?"
                    + " AND away_from_user_id IS NOT NULL",
                Long.class,
                chore))
        .isPositive();

    away(cy, cy, today.plusDays(9), today.plusDays(12));
    assertKeptBefore(chore, before, today.plusDays(9));
    change(cy, today.plusDays(7), today.plusDays(12));
    assertKeptBefore(chore, before, today.plusDays(7));
    Map<LocalDate, List<UUID>> planned = plan(chore);
    awayModeService.deleteUpcoming(householdId, cy, auth(cy));
    assertKeptBefore(chore, planned, today.plusDays(7));
  }

  @Test
  void whoeverCoversATurnKeepsItWhenTheOtherIsBackEarlyOrAnEarlierTurnIsSwapped() {
    for (AssignmentStrategy strategy :
        List.of(AssignmentStrategy.ROUND_ROBIN, AssignmentStrategy.BALANCED)) {
      UUID chore = calendar("Bins " + strategy, strategy, null, List.of(ana, ben, cy), 1);
      away(ana, ana, today, today.plusDays(12));
      Map<LocalDate, List<UUID>> covered = coveredTurns(chore);
      assertThat(covered).hasSizeGreaterThan(2);

      // An earlier turn swapped by hand leaves the counts uneven: generation picks no cover again.
      UUID tomorrows = occurrenceOn(chore, today.plusDays(1));
      UUID other = assignees(tomorrows).getFirst().equals(ben) ? cy : ben;
      occurrenceService.reassign(householdId, tomorrows, List.of(other), auth(owner));
      covered.remove(today.plusDays(1));
      occurrenceService.generateHousehold(householdId);
      assertKeeps(chore, covered);
      List<UUID> next = plan(chore).get(today.plusDays(2));

      // Whoever covers goes away for that day too: someone else has to, for that one only.
      LocalDate day =
          covered.keySet().stream().filter(today.plusDays(3)::isBefore).findFirst().orElseThrow();
      UUID coverer = covered.get(day).getFirst();
      away(coverer, coverer, day, day);
      assertThat(assignees(occurrenceOn(chore, day))).doesNotContain(coverer).hasSize(1);
      covered.remove(day);
      assertKeeps(chore, covered);
      awayModeService.deleteUpcoming(householdId, coverer, auth(coverer));
      assertKeeps(chore, covered);

      // Ana is back early, two days later: three days stay, the ones after them include Ana.
      useClocks(now.plusDays(2));
      covered.keySet().removeIf(date -> date.isAfter(today.plusDays(4)));
      awayModeService.endNow(householdId, ana, auth(ana));
      assertKeeps(chore, covered);
      occurrenceService.generateHousehold(householdId);
      assertKeeps(chore, covered);
      assertThat(plan(chore)).containsEntry(today.plusDays(2), next);
      assertThat(turnsOf(chore, ana, today.plusDays(5), today.plusDays(10))).isBetween(1L, 3L);

      // Later dates of Ana's, set and taken back, have nothing to do with that turn.
      away(ana, ana, today.plusDays(15), today.plusDays(16));
      awayModeService.deleteUpcoming(householdId, ana, auth(ana));
      assertKeeps(chore, covered);

      jdbc.update("DELETE FROM member_away_periods WHERE household_id=?", householdId);
      useClocks(now);
    }
  }

  @Test
  void aCoveredTurnForTwoIsFilledAgainWhenOneOfThemLeavesTheHome() {
    UUID dee = createUser("Dee");
    addMember(dee, "MEMBER");
    UUID chore =
        calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana, ben, cy, dee), 2);
    away(ana, ana, today.plusDays(1), today.plusDays(12));
    Map<LocalDate, List<UUID>> covered = coveredTurns(chore);
    assertThat(covered.values()).anyMatch(people -> people.contains(cy));

    settingsService.leave(householdId, null, auth(cy));

    for (LocalDate day : covered.keySet()) {
      assertThat(assignees(occurrenceOn(chore, day))).containsExactlyInAnyOrder(ben, dee);
    }
  }

  @Test
  void aTurnForTwoIsForTwoAgainWhenTheOtherIsBackEarly() {
    for (AssignmentStrategy strategy :
        List.of(
            AssignmentStrategy.ROUND_ROBIN,
            AssignmentStrategy.BALANCED,
            AssignmentStrategy.RANDOM)) {
      UUID chore = calendar("Bins " + strategy, strategy, null, List.of(ana, ben), 2);
      away(ana, ana, today, today.plusDays(12));
      assertThat(assignees(occurrenceOn(chore, today.plusDays(6)))).containsExactly(ben);
      occurrenceService.generateHousehold(householdId);
      assertThat(assignees(occurrenceOn(chore, today.plusDays(6)))).containsExactly(ben);

      useClocks(now.plusDays(2));
      awayModeService.endNow(householdId, ana, auth(ana));

      for (int day = 3; day <= 12; day++) {
        assertThat(assignees(occurrenceOn(chore, today.plusDays(day))))
            .as("%s, day %d", strategy, day)
            .containsExactlyInAnyOrder(ana, ben);
      }
      jdbc.update("DELETE FROM member_away_periods WHERE household_id=?", householdId);
      useClocks(now);
    }
  }

  @Test
  void aTurnMovedToAnotherDayKeepsItsPersonWhenTheyAreAwayOnTheOldDayOnly() {
    UUID chore = calendar("Bins", AssignmentStrategy.ROUND_ROBIN, null, List.of(ana), 1);
    // Every week from the day after tomorrow, so that the turn can move to a free day.
    LocalDate old = today.plusDays(2);
    jdbc.update(
        "DELETE FROM chore_assignment_assignees WHERE assignment_id IN"
            + " (SELECT id FROM chore_assignments WHERE chore_id=? AND scheduled_for<>?)",
        chore,
        old);
    jdbc.update("DELETE FROM chore_assignments WHERE chore_id=? AND scheduled_for<>?", chore, old);
    jdbc.update(
        "UPDATE chore_schedules SET recurrence_rule=?, starts_on=? WHERE chore_id=?",
        "FREQ=WEEKLY;BYDAY=" + old.getDayOfWeek().name().substring(0, 2),
        old,
        chore);
    UUID turn = occurrenceOn(chore, old);
    occurrenceService.move(householdId, turn, today.plusDays(4), null, auth(owner));

    away(ana, ana, today.plusDays(1), old);

    assertThat(status(turn)).isEqualTo("PENDING");
    assertThat(assignees(turn)).containsExactly(ana);
  }

  /** The people of each turn that is covered for someone. */
  private Map<LocalDate, List<UUID>> coveredTurns(UUID chore) {
    Map<LocalDate, List<UUID>> covered = plan(chore);
    covered
        .keySet()
        .removeIf(day -> column(occurrenceOn(chore, day), "away_from_user_id", UUID.class) == null);
    return covered;
  }

  private void assertKeeps(UUID chore, Map<LocalDate, List<UUID>> turns) {
    assertThat(plan(chore)).containsAllEntriesOf(turns);
  }

  private void change(UUID member, LocalDate from, LocalDate until) {
    awayModeService.update(
        householdId, member, new AwayPeriodRequest(from, until, false, null), auth(member));
  }

  /** Days before {@code day} are as in {@code before}, and a visit has nothing to write. */
  private void assertKeptBefore(UUID chore, Map<LocalDate, List<UUID>> before, LocalDate day) {
    assertThat(days(plan(chore), day)).isEqualTo(days(before, day));
    String written = "SELECT id || ' ' || xmin FROM chore_assignments WHERE chore_id=? ORDER BY 1";
    List<String> rows = jdbc.queryForList(written, String.class, chore);
    occurrenceService.generateHousehold(householdId);
    assertThat(jdbc.queryForList(written, String.class, chore)).isEqualTo(rows);
  }

  private static Map<LocalDate, List<UUID>> days(Map<LocalDate, List<UUID>> plan, LocalDate until) {
    return ((java.util.TreeMap<LocalDate, List<UUID>>) plan).headMap(until);
  }

  private long turnsOf(UUID chore, UUID person, LocalDate from, LocalDate until) {
    return plan(chore).entrySet().stream()
        .filter(turn -> !turn.getKey().isBefore(from) && !turn.getKey().isAfter(until))
        .filter(turn -> turn.getValue().contains(person))
        .count();
  }

  // ---- Notifications and stats
  // -------------------------------------------------------------------

  @Test
  void anAwayMemberGetsNoChoreRemindersButBoardPostsStillReachThem() {
    UUID chore = calendar("Floors", AssignmentStrategy.FIXED, ben, List.of(ben), 1);
    UUID kept = occurrenceOn(chore, today.plusDays(1));
    occurrenceService.reassign(householdId, kept, List.of(ana), auth(owner));
    notificationScheduler.run();
    assertThat(liveReminders(kept, ana)).isPositive();

    away(ana, ana, today.plusDays(1), today.plusDays(1));
    assertThat(liveReminders(kept, ana)).isZero();
    notificationScheduler.run();
    assertThat(liveReminders(kept, ana)).isZero();
    // Ben's own days still get theirs.
    assertThat(liveReminders(occurrenceOn(chore, today.plusDays(2)), ben)).isPositive();

    boardPostService.create(
        householdId,
        new BoardPostRequest("HEADS_UP", "Water off", null, null, null, null, false, null, null),
        auth(ben));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE recipient_user_id=? AND type='BOARD_POST_NEW'",
                Integer.class,
                ana))
        .isEqualTo(1);
  }

  @Test
  void weekStatsDontCountAwayDaysForTheAwayMemberAndPausedOnesForNobody() {
    pinMidWeek();
    UUID mine = calendar("Bath", AssignmentStrategy.FIXED, ana, List.of(ana), 1);
    UUID floors = calendar("Floors", AssignmentStrategy.FIXED, ben, List.of(ben), 1);
    UUID kept = occurrenceOn(floors, today);
    occurrenceService.reassign(householdId, kept, List.of(ana), auth(owner));
    long anaBefore = stats().get(ana).assignedThisWeek();

    away(ana, ana, today, today);

    // Today's Bath is paused, and Floors (kept on Ana by hand) isn't hers on an away day.
    assertThat(status(occurrenceOn(mine, today))).isEqualTo("SKIPPED");
    assertThat(stats().get(ana).assignedThisWeek()).isEqualTo(anaBefore - 2);
    assertThat(stats().get(ben).assignedThisWeek())
        .isEqualTo(
            jdbc.queryForObject(
                """
                    SELECT COUNT(*) FROM chore_assignments a
                    JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id AND aa.user_id=?
                    WHERE a.household_id=? AND a.status='PENDING'
                      AND a.scheduled_for>=date_trunc('week', ?::date)::date
                      AND a.scheduled_for<date_trunc('week', ?::date)::date + 7
                    """,
                Long.class,
                ben,
                householdId,
                today,
                today));
  }

  // ---- Permissions and validation
  // ----------------------------------------------------------------

  @Test
  void membersSetTheirOwnAdminsSetAnyonesOthersAreRefused() {
    away(ana, ana, today.plusDays(5), today.plusDays(6));
    away(ben, owner, today.plusDays(5), today.plusDays(6));
    AwayPeriodRequest dates =
        new AwayPeriodRequest(today.plusDays(5), today.plusDays(6), false, false);
    assertThatThrownBy(() -> awayModeService.set(householdId, cy, dates, auth(ana)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    assertThatThrownBy(() -> awayModeService.status(householdId, ana, auth(outsider)))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThatThrownBy(() -> awayModeService.set(householdId, outsider, dates, auth(owner)))
        .isInstanceOf(ResourceNotFoundException.class);
    assertThat(awayModeService.status(householdId, ben, auth(ben)).period().status())
        .isEqualTo("UPCOMING");
  }

  @Test
  void datesMustStartTodayOrLaterLastAtMost90DaysAndNotOverlap() {
    assertRejected(
        new AwayPeriodRequest(today.minusDays(1), today.plusDays(1), false, false),
        "Away mode can't start in the past.");
    assertRejected(
        new AwayPeriodRequest(today, today.plusDays(91), false, false),
        "Away mode can last up to 90 days.");
    assertRejected(
        new AwayPeriodRequest(today.plusDays(2), today.plusDays(1), false, false),
        "The end date can't be before the start date.");
    AwayPreviewResponse longest =
        awayModeService.preview(
            householdId, ana, new AwayPeriodRequest(today, null, true, null), auth(ana));
    assertThat(longest.endsOn()).isEqualTo(today.plusDays(90));

    away(ana, ana, today.plusDays(10), today.plusDays(12));
    assertRejected(
        new AwayPeriodRequest(today.plusDays(1), today.plusDays(2), false, false),
        "There are already away dates set. Change those instead.");
  }

  // ---- Ending reminder and the Board
  // -------------------------------------------------------------

  @Test
  void untilImBackRemindsThePersonTheDayBeforeItEndsOnce() {
    awayModeService.set(
        householdId, ana, new AwayPeriodRequest(today, null, true, false), auth(ana));
    LocalDate endsOn = today.plusDays(90);
    awayModeService.useClock(
        Clock.fixed(endsOn.minusDays(1).atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    awayModeService.maintain(householdId);
    awayModeService.maintain(householdId);

    List<Map<String, Object>> reminders =
        jdbc.queryForList(
            "SELECT title, status FROM notifications WHERE recipient_user_id=? AND type=?",
            ana,
            AwayModeService.ENDING_REMINDER);
    assertThat(reminders).hasSize(1);
    assertThat(reminders.getFirst().get("title")).isEqualTo("Your away mode ends tomorrow");
  }

  @Test
  void theBoardHeadsUpIsPostedWithoutNotifyingAnyone() {
    away(ana, ana, today.plusDays(1), today.plusDays(3), true);
    Map<String, Object> post =
        jdbc.queryForMap(
            """
                SELECT p.author_user_id, p.title, p.details, p.notify_mode, p.active_until, p.type
                FROM board_posts p JOIN member_away_periods w ON w.board_post_id=p.id
                WHERE w.user_id=?
                """,
            ana);
    assertThat(post.get("author_user_id")).isEqualTo(ana);
    assertThat((String) post.get("title")).startsWith("Ana is away ");
    assertThat((String) post.get("details")).endsWith("Their turns are covered.");
    assertThat(post.get("notify_mode")).isEqualTo("NONE");
    assertThat(post.get("type")).isEqualTo("HEADS_UP");
    assertThat(((java.sql.Date) post.get("active_until")).toLocalDate())
        .isEqualTo(today.plusDays(3));
    assertThat(
            jdbc.queryForObject(
                """
                    SELECT COUNT(*) FROM notifications n JOIN notification_events e ON e.id=n.event_id
                    WHERE e.household_id=? AND n.type LIKE 'BOARD_%'
                    """,
                Integer.class, householdId))
        .isZero();

    // Set by an admin for someone else: the admin is the author, the title names the member.
    away(ben, owner, today.plusDays(1), today.plusDays(1), true);
    Map<String, Object> forBen =
        jdbc.queryForMap(
            """
                SELECT p.author_user_id, p.title FROM board_posts p
                JOIN member_away_periods w ON w.board_post_id=p.id WHERE w.user_id=?
                """,
            ben);
    assertThat(forBen.get("author_user_id")).isEqualTo(owner);
    assertThat((String) forBen.get("title")).startsWith("Ben is away ");
  }

  // ---- Helpers
  // -----------------------------------------------------------------------------------

  private void assertRejected(AwayPeriodRequest request, String message) {
    assertThatThrownBy(() -> awayModeService.set(householdId, ana, request, auth(ana)))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage(message);
  }

  /**
   * Wednesday noon of this week. A week closes on Monday at noon, so until then the open week is
   * still last week's, whatever day the calendar shows.
   */
  private void pinMidWeek() {
    today = ProgressWeeks.mondayOf(today).plusDays(2);
    now = today.atTime(LocalTime.NOON).atOffset(ZoneOffset.UTC);
    occurrenceService.useClock(Clock.fixed(now.toInstant(), ZoneOffset.UTC));
    awayModeService.useClock(Clock.fixed(now.toInstant(), ZoneOffset.UTC));
  }

  private void away(UUID member, UUID actor, LocalDate from, LocalDate until) {
    away(member, actor, from, until, false);
  }

  private void away(UUID member, UUID actor, LocalDate from, LocalDate until, boolean post) {
    awayModeService.set(
        householdId, member, new AwayPeriodRequest(from, until, false, post), auth(actor));
  }

  private UUID calendar(
      String title,
      AssignmentStrategy strategy,
      UUID fixed,
      List<UUID> participants,
      int peopleNeeded) {
    ChoreScheduleRequest schedule =
        new ChoreScheduleRequest(
            "FREQ=DAILY", null, today, null, EIGHT_PM, strategy, fixed, participants, peopleNeeded);
    return choreService
        .createChore(
            householdId,
            new ChoreRequest(title, null, null, null, null, null, false, schedule),
            auth(owner))
        .id();
  }

  private UUID whenNeeded(String title, List<UUID> participants) {
    ChoreScheduleRequest schedule =
        new ChoreScheduleRequest(
            null,
            null,
            null,
            null,
            null,
            AssignmentStrategy.ROUND_ROBIN,
            null,
            participants,
            1,
            ScheduleKind.AS_NEEDED,
            null,
            null,
            true,
            2);
    return choreService
        .createChore(
            householdId,
            new ChoreRequest(title, null, null, null, null, null, false, schedule),
            auth(owner))
        .id();
  }

  private UUID afterChore(String title, UUID person, LocalDate firstDue) {
    return afterChore(title, AssignmentStrategy.FIXED, List.of(person), firstDue);
  }

  private UUID afterChore(
      String title, AssignmentStrategy strategy, List<UUID> people, LocalDate firstDue) {
    ChoreScheduleRequest schedule =
        new ChoreScheduleRequest(
            null,
            null,
            firstDue,
            null,
            EIGHT_PM,
            strategy,
            strategy == AssignmentStrategy.FIXED ? people.getFirst() : null,
            people,
            1,
            ScheduleKind.AFTER_COMPLETION,
            3,
            IntervalUnit.DAY,
            null,
            null);
    return choreService
        .createChore(
            householdId,
            new ChoreRequest(title, null, null, null, null, null, false, schedule),
            auth(owner))
        .id();
  }

  private UUID occurrenceOn(UUID chore, LocalDate day) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=? AND planned_for=?",
        UUID.class,
        chore,
        day);
  }

  private UUID openOf(UUID chore) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=? AND status IN ('PENDING','SUBMITTED')",
        UUID.class,
        chore);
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

  private int offsetOf(UUID chore, UUID user) {
    Integer offset =
        jdbc.queryForObject(
            """
                SELECT (s.strategy_config->'turnOffsets'->>?)::int FROM chore_schedules s
                WHERE s.chore_id=?
                """,
            Integer.class,
            user.toString(),
            chore);
    return offset == null ? 0 : offset;
  }

  private int liveReminders(UUID occurrence, UUID user) {
    return jdbc.queryForObject(
        """
            SELECT COUNT(*) FROM notifications
            WHERE reference_id=? AND recipient_user_id=? AND status<>'CANCELLED'
              AND type IN ('CHORE_DUE_SOON','CHORE_DUE_NOW','CHORE_OVERDUE')
            """,
        Integer.class,
        occurrence,
        user);
  }

  private String status(UUID occurrence) {
    return column(occurrence, "status", String.class);
  }

  private <T> T column(UUID occurrence, String name, Class<T> type) {
    return jdbc.queryForObject(
        "SELECT " + name + " FROM chore_assignments WHERE id=?", type, occurrence);
  }

  private Map<UUID, HouseholdMemberStatsResponse> stats() {
    return occurrenceService.members(householdId, auth(owner)).stream()
        .collect(Collectors.toMap(HouseholdMemberStatsResponse::userId, Function.identity()));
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
