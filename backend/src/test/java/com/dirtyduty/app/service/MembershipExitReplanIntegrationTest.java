package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.household.AwayPeriodRequest;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.IntervalUnit;
import com.dirtyduty.app.entity.enums.ScheduleKind;
import com.dirtyduty.app.exception.ChoreEditConflictException;
import com.dirtyduty.app.notification.WebPushClient;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * A member leaving, being removed or deleting their account (PR A1): their chores carry on with the
 * people still in them at once, a chore only they did "needs someone", and people are told what
 * changed. Also ownership transfer and away-cover notices, and edit conflicts. Real PostgreSQL; the
 * scheduling clock is pinned to Wednesday, March 3, 2027 in Halifax.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class MembershipExitReplanIntegrationTest {
  private static final LocalTime NINE_PM = LocalTime.of(21, 0);
  private static final LocalDate WED = LocalDate.of(2027, 3, 3);
  private static final LocalDate THU = WED.plusDays(1);

  /** The three ways out of a household; each must do the same to the chores. */
  enum Exit {
    LEAVE,
    REMOVE,
    DELETE
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ChoreService choreService;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private AwayModeService awayModeService;
  @Autowired private HouseholdService householdService;
  @Autowired private HouseholdSettingsService settingsService;
  @Autowired private AuthService authService;
  @Autowired private AwayPeriods awayPeriods;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID owner;
  private UUID ana;
  private UUID ben;
  private int joined;

  @BeforeEach
  void setUp() {
    pin(WED.atTime(14, 0).atOffset(ZoneOffset.UTC));
    owner = createUser("Oli");
    ana = createUser("Ana");
    ben = createUser("Ben");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id)"
            + " VALUES (?, 'Maple Street', 'America/Halifax', ?)",
        householdId,
        owner);
    addMember(owner, "OWNER");
    addMember(ana, "ADMIN");
    addMember(ben, "MEMBER");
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

  // ---- (a) A rotation carries on with the others, with no gaps ----------------------------------

  @ParameterizedTest
  @EnumSource(Exit.class)
  void aDailyRotationOfThreeCarriesOnWithTheOtherTwoTakingTurnsAndNoGaps(Exit exit) {
    UUID dishes = daily("Dishes", AssignmentStrategy.ROUND_ROBIN, List.of(owner, ana, ben), 1);
    assertThat(plan(dishes, WED, WED.plusDays(20)).values().stream().flatMap(List::stream))
        .contains(ben);

    exit(exit);

    assertThat(participants(dishes)).containsExactly(owner, ana);
    Map<LocalDate, List<UUID>> plan = plan(dishes, WED, WED.plusDays(20));
    // Every day still has someone: none of Ben's days was left cancelled.
    assertThat(plan).hasSize(21);
    assertThat(plan.values()).allSatisfy(people -> assertThat(people).hasSize(1));
    List<UUID> order = plan.values().stream().map(List::getFirst).toList();
    assertThat(order).doesNotContain(ben);
    // The two who are left alternate: nobody has two days in a row.
    for (int i = 1; i < order.size(); i++) {
      assertThat(order.get(i)).as("day %d", i).isNotEqualTo(order.get(i - 1));
    }
    assertThat(needsSomeone(dishes)).isFalse();
    assertThat(scheduleActive(dishes)).isTrue();
  }

  @ParameterizedTest
  @EnumSource(
      value = AssignmentStrategy.class,
      names = {"RANDOM", "BALANCED"})
  void aTurnForTwoGetsASecondPersonAgainAndTheOneWhoWasInItKeepsIt(AssignmentStrategy strategy) {
    UUID cy = createUser("Cy");
    addMember(cy, "MEMBER");
    UUID bins = daily("Bins", strategy, List.of(owner, ana, ben, cy), 2);
    Map<LocalDate, List<UUID>> before = plan(bins, WED, WED.plusDays(20));
    assertThat(before.values().stream().flatMap(List::stream)).contains(ben);

    exit(Exit.LEAVE);

    Map<LocalDate, List<UUID>> after = plan(bins, WED, WED.plusDays(20));
    assertThat(after).hasSize(21);
    before.forEach(
        (day, people) -> {
          List<UUID> stayed = people.stream().filter(person -> !person.equals(ben)).toList();
          assertThat(after.get(day)).hasSize(2).doesNotContain(ben).containsAll(stayed);
        });
  }

  @ParameterizedTest
  @EnumSource(
      value = AssignmentStrategy.class,
      names = {"RANDOM", "BALANCED"})
  void nobodyIsAddedToATurnThatIsAlreadyLateWhenItsSecondPersonLeaves(AssignmentStrategy strategy) {
    UUID cy = createUser("Cy");
    addMember(cy, "MEMBER");
    UUID bins = daily("Bins", strategy, List.of(owner, ana, ben, cy), 2);
    // Two of the turns Ben shares: one was due this morning, one was late before it was moved.
    List<LocalDate> shared =
        plan(bins, WED, WED.plusDays(20)).entrySet().stream()
            .filter(turn -> turn.getValue().contains(ben))
            .map(Map.Entry::getKey)
            .limit(3)
            .toList();
    OffsetDateTime thisMorning = WED.atTime(12, 0).atOffset(ZoneOffset.UTC);
    jdbc.update(
        "UPDATE chore_assignments SET due_at=? WHERE chore_id=? AND scheduled_for=?",
        thisMorning,
        bins,
        shared.get(0));
    jdbc.update(
        """
        UPDATE chore_assignments
        SET metadata=metadata || jsonb_build_object('lateDueAt', CAST(? AS text))
        WHERE chore_id=? AND scheduled_for=?
        """,
        thisMorning.toString(),
        bins,
        shared.get(1));

    exit(Exit.LEAVE);

    assertThat(people(bins, shared.get(0))).hasSize(1).doesNotContain(ben);
    assertThat(people(bins, shared.get(1))).hasSize(1).doesNotContain(ben);
    assertThat(people(bins, shared.get(2))).hasSize(2).doesNotContain(ben);
  }

  // ---- (b) A chore only the leaver did needs someone --------------------------------------------

  @ParameterizedTest
  @EnumSource(Exit.class)
  void aChoreOnlyTheLeaverDidNeedsSomeoneUntilSomeoneIsChosen(Exit exit) {
    UUID bins = daily("Take out the bins", AssignmentStrategy.FIXED, List.of(ben), 1);
    long version = version(bins);

    exit(exit);

    assertThat(needsSomeone(bins)).isTrue();
    assertThat(scheduleActive(bins)).isFalse();
    assertThat(version(bins)).isGreaterThan(version);
    assertThat(choreService.getChore(householdId, bins, auth(owner)).schedule().needsSomeone())
        .isTrue();
    // Its upcoming turns stay cancelled while it waits.
    assertThat(plan(bins, WED, WED.plusDays(20))).isEmpty();
    assertThat(
            jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM chore_assignments
                WHERE chore_id=? AND scheduled_for>=? AND status='CANCELLED'
                  AND cancelled_by_membership_exit
                """,
                Integer.class,
                bins,
                WED))
        .isPositive();
    // Owners and admins hear once (not whoever removed Ben).
    List<UUID> told = exit == Exit.REMOVE ? List.of(ana) : List.of(owner, ana);
    assertThat(notices(MembershipNotices.NEEDS_SOMEONE))
        .containsExactlyInAnyOrderElementsOf(
            told.stream()
                .map(
                    id ->
                        id
                            + ": Take out the bins needs someone now that "
                            + name(exit)
                            + " has left.")
                .toList());

    // Choosing someone clears it and brings the cancelled turns back, every day.
    choreService.updateChore(
        householdId,
        bins,
        request(
            "Take out the bins", schedule("FREQ=DAILY", AssignmentStrategy.FIXED, List.of(ana), 1)),
        auth(owner));
    assertThat(needsSomeone(bins)).isFalse();
    assertThat(scheduleActive(bins)).isTrue();
    Map<LocalDate, List<UUID>> plan = plan(bins, WED, WED.plusDays(20));
    assertThat(plan).hasSize(21);
    assertThat(plan.values()).allSatisfy(people -> assertThat(people).containsExactly(ana));
  }

  @Test
  void aTurnHandedToSomeoneElseIsCancelledTooWhenTheChoreNeedsSomeone() {
    UUID bins = daily("Take out the bins", AssignmentStrategy.FIXED, List.of(ben), 1);
    UUID dishes = daily("Dishes", AssignmentStrategy.ROUND_ROBIN, List.of(owner, ana), 1);
    // Thursday's bins turn was handed to Ana by hand: Ben isn't on it any more.
    UUID anasTurn =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=? AND planned_for=?",
            UUID.class,
            bins,
            THU);
    occurrenceService.reassign(householdId, anasTurn, List.of(ana), auth(owner));
    assertThat(people(bins, THU)).containsExactly(ana);
    Map<LocalDate, List<UUID>> dishesBefore = plan(dishes, WED, WED.plusDays(20));

    exit(Exit.LEAVE);

    assertThat(needsSomeone(bins)).isTrue();
    // Nothing of it is left to do: Ana's turn is cancelled with the others, by the exit (so
    // choosing someone brings it back), and can't be completed.
    assertThat(plan(bins, WED, WED.plusDays(20))).isEmpty();
    assertThat(
            jdbc.queryForObject(
                "SELECT status || ' ' || cancelled_by_membership_exit FROM chore_assignments"
                    + " WHERE id=?",
                String.class,
                anasTurn))
        .isEqualTo("CANCELLED true");
    assertThatThrownBy(() -> occurrenceService.complete(householdId, anasTurn, auth(ana)))
        .isInstanceOf(com.dirtyduty.app.exception.InvalidHouseholdException.class)
        .hasMessage(OccurrenceService.CANCELLED_TURN_MESSAGE);
    // A chore Ben wasn't in is untouched.
    assertThat(plan(dishes, WED, WED.plusDays(20))).isEqualTo(dishesBefore);
    assertThat(needsSomeone(dishes)).isFalse();

    // Choosing someone brings Thursday back with the rest.
    choreService.updateChore(
        householdId,
        bins,
        request(
            "Take out the bins", schedule("FREQ=DAILY", AssignmentStrategy.FIXED, List.of(ana), 1)),
        auth(owner));
    assertThat(people(bins, THU)).containsExactly(ana);
  }

  // ---- (c) "Everyone" chores carry on without them ----------------------------------------------

  @ParameterizedTest
  @EnumSource(Exit.class)
  void everyoneChoresCarryOnWithoutThem(Exit exit) {
    UUID shared =
        choreService
            .createChore(
                householdId,
                request(
                    "Sweep",
                    schedule("FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, List.of(), 1),
                    true),
                auth(owner))
            .id();
    UUID together = daily("Deep clean", AssignmentStrategy.FIXED, List.of(owner, ana, ben), 3);
    assertThat(people(together, THU)).containsExactlyInAnyOrder(owner, ana, ben);

    exit(exit);

    assertThat(participants(shared)).containsExactly(owner, ana);
    Map<LocalDate, List<UUID>> sweep = plan(shared, WED, WED.plusDays(20));
    assertThat(sweep).hasSize(21);
    assertThat(sweep.values().stream().flatMap(List::stream)).doesNotContain(ben);
    assertThat(needsSomeone(shared)).isFalse();

    // Done together: the two who are left still do it together, every day.
    Map<LocalDate, List<UUID>> clean = plan(together, WED, WED.plusDays(20));
    assertThat(clean).hasSize(21);
    assertThat(clean.values())
        .allSatisfy(people -> assertThat(people).containsExactlyInAnyOrder(owner, ana));
    assertThat(needsSomeone(together)).isFalse();
    assertThat(scheduleActive(together)).isTrue();
  }

  // ---- Notifications
  // -----------------------------------------------------------------------------

  @ParameterizedTest
  @EnumSource(Exit.class)
  void theHouseholdHearsSomeoneLeftButNotWhoeverDidIt(Exit exit) {
    exit(exit);
    List<UUID> told = exit == Exit.REMOVE ? List.of(ana) : List.of(owner, ana);
    assertThat(notices(MembershipNotices.MEMBER_LEFT))
        .containsExactlyInAnyOrderElementsOf(
            told.stream()
                .map(id -> id + ": " + name(exit) + " is no longer in Maple Street.")
                .toList());
  }

  @Test
  void peopleWhoseNextTurnMovedAreToldOnceWithEveryChoreThatMoved() {
    UUID dishes = daily("Dishes", AssignmentStrategy.ROUND_ROBIN, List.of(owner, ana, ben), 1);
    UUID bins = daily("Bins", AssignmentStrategy.ROUND_ROBIN, List.of(owner, ana, ben), 1);
    pin(THU.atTime(14, 0).atOffset(ZoneOffset.UTC));
    occurrenceService.generateHousehold(householdId);
    Map<UUID, LocalDate> dishesBefore = nextTurns(dishes);
    Map<UUID, LocalDate> binsBefore = nextTurns(bins);

    exit(Exit.LEAVE);

    Map<UUID, LocalDate> dishesAfter = nextTurns(dishes);
    Map<UUID, LocalDate> binsAfter = nextTurns(bins);
    for (UUID member : List.of(owner, ana)) {
      List<String> moved = new ArrayList<>();
      if (!dishesAfter.get(member).equals(dishesBefore.get(member))) moved.add("Dishes");
      if (!binsAfter.get(member).equals(binsBefore.get(member))) moved.add("Bins");
      List<String> sent = notices(MembershipNotices.TURN_MOVED, member);
      if (moved.isEmpty()) {
        assertThat(sent).isEmpty();
      } else {
        // One notification for everything that moved.
        assertThat(sent).hasSize(1);
        assertThat(sent.getFirst())
            .startsWith(moved.size() == 1 ? "Your next " + moved.getFirst() : "Your next turns");
      }
    }
    // Leaving moved someone's next turn here (Ben had Friday).
    assertThat(notices(MembershipNotices.TURN_MOVED)).isNotEmpty();
    assertThat(notices(MembershipNotices.TURN_MOVED, ben)).isEmpty();
  }

  @Test
  void anOwnershipTransferTellsTheNewOwnerAndTheOthersButNotTheOldOwner() {
    householdService.transferOwnership(householdId, ana, auth(owner));
    assertThat(notices(MembershipNotices.NEW_OWNER))
        .containsExactly(ana + ": You're now the owner of Maple Street.");
    assertThat(notices(MembershipNotices.OWNER_CHANGED))
        .containsExactly(ben + ": Ana is now the owner of Maple Street.");
  }

  @Test
  void whoeverCoversAnAwayMembersTurnIsTold() {
    UUID dishes = daily("Dishes", AssignmentStrategy.ROUND_ROBIN, List.of(owner, ana, ben), 1);
    LocalDate bensDay =
        plan(dishes, THU, THU.plusDays(6)).entrySet().stream()
            .filter(entry -> entry.getValue().contains(ben))
            .map(Map.Entry::getKey)
            .findFirst()
            .orElseThrow();

    awayModeService.set(
        householdId, ben, new AwayPeriodRequest(bensDay, bensDay, false, false), auth(ben));

    UUID coverer = people(dishes, bensDay).getFirst();
    assertThat(coverer).isNotEqualTo(ben);
    List<String> sent = notices(MembershipNotices.COVERING, coverer);
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst())
        .isEqualTo(
            "You're covering Dishes "
                + MembershipNotices.onDay(bensDay, WED)
                + " while Ben is away.");
    assertThat(notices(MembershipNotices.COVERING, ben)).isEmpty();
    // The held push is checked against the turn's real day and who it is covered for.
    assertThat(coveringRefs(coverer))
        .contains("\"day\": \"" + bensDay + "\"")
        .contains("\"awayFrom\": \"" + ben + "\"");
  }

  // ---- Edit conflicts
  // ----------------------------------------------------------------------------

  @Test
  void aStaleVersionIsRefusedAndOverwritesNothing() {
    UUID dishes = daily("Dishes", AssignmentStrategy.ROUND_ROBIN, List.of(owner, ana), 1);
    long opened = version(dishes);
    // The owner saves first...
    choreService.updateChore(
        householdId,
        dishes,
        new ChoreRequest(
            "Wash the dishes",
            null,
            null,
            null,
            null,
            null,
            false,
            schedule("FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, List.of(owner, ana), 1),
            null,
            null,
            opened),
        auth(owner));
    assertThat(version(dishes)).isGreaterThan(opened);

    // ...then the admin saves the form they opened before that.
    assertThatThrownBy(
            () ->
                choreService.updateChore(
                    householdId,
                    dishes,
                    new ChoreRequest(
                        "Do the dishes",
                        null,
                        null,
                        null,
                        null,
                        null,
                        false,
                        schedule(
                            "FREQ=DAILY", AssignmentStrategy.ROUND_ROBIN, List.of(owner, ana), 1),
                        null,
                        null,
                        opened),
                    auth(ana)))
        .isInstanceOf(ChoreEditConflictException.class);
    assertThat(title(dishes)).isEqualTo("Wash the dishes");

    assertThat(title(dishes)).isEqualTo("Wash the dishes");
  }

  // ---- A1.1 edge cases
  // ---------------------------------------------------------------------------

  /** Item 6: a reminder already shown in the app can still have a push retry waiting. */
  @Test
  void aChoreWithNobodyLeftAlsoCancelsAPushRetryForAReminderAlreadyShown() {
    UUID bins = daily("Take out the bins", AssignmentStrategy.FIXED, List.of(ben), 1);
    UUID turn =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=? AND planned_for=?",
            UUID.class,
            bins,
            THU);
    // Handed to Ana, who stays (Ben's own notifications go with him anyway).
    occurrenceService.reassign(householdId, turn, List.of(ana), auth(owner));
    UUID shown = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO notifications
            (id, recipient_user_id, type, category, title, message, reference_type, reference_id,
             status, deduplication_key)
        VALUES (?, ?, 'CHORE_DUE_SOON', 'CHORE_REMINDER', 'Chore coming up', 'Bins is due soon.',
                'CHORE_ASSIGNMENT', ?, 'SENT', ?)
        """,
        shown,
        ana,
        turn,
        "test-due-soon-" + shown);
    jdbc.update(
        "INSERT INTO notification_deliveries (notification_id, channel, status, attempts)"
            + " VALUES (?, 'WEB_PUSH', 'FAILED', 1)",
        shown);

    exit(Exit.LEAVE);

    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM notification_deliveries WHERE notification_id=?",
                String.class,
                shown))
        .isEqualTo("CANCELLED");
    // The in-app row was already shown: it stays as history.
    assertThat(
            jdbc.queryForObject("SELECT status FROM notifications WHERE id=?", String.class, shown))
        .isEqualTo("SENT");
  }

  /** Item 2: a moved turn (planned for a day now past) comes back when someone is chosen. */
  @Test
  void choosingSomeoneBringsBackATurnThatHadBeenMovedFromADayNowPast() {
    UUID bins =
        choreService
            .createChore(
                householdId,
                request(
                    "Take out the bins",
                    schedule("FREQ=WEEKLY;BYDAY=WE", AssignmentStrategy.FIXED, List.of(ben), 1)),
                auth(owner))
            .id();
    UUID moved =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=? AND planned_for=?",
            UUID.class,
            bins,
            WED);
    LocalDate friday = WED.plusDays(2);
    occurrenceService.move(householdId, moved, friday, null, auth(owner));
    // Thursday: Wednesday's turn, moved to Friday, is still to come.
    pin(THU.atTime(14, 0).atOffset(ZoneOffset.UTC));

    exit(Exit.LEAVE);
    assertThat(statusOf(moved)).isEqualTo("CANCELLED true");

    choreService.updateChore(
        householdId,
        bins,
        request(
            "Take out the bins",
            schedule("FREQ=WEEKLY;BYDAY=WE", AssignmentStrategy.FIXED, List.of(ana), 1)),
        auth(owner));

    assertThat(statusOf(moved)).isEqualTo("PENDING false");
    assertThat(
            jdbc.queryForObject(
                "SELECT scheduled_for FROM chore_assignments WHERE id=?", LocalDate.class, moved))
        .isEqualTo(friday);
    assertThat(
            jdbc.queryForList(
                "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=?",
                UUID.class,
                moved))
        .containsExactly(ana);
  }

  /** An overdue turn of a repeating chore is closed, not done, and counts against nobody. */
  @ParameterizedTest
  @EnumSource(Exit.class)
  void anOverdueTurnOfARepeatingChoreIsClosedWhenItsPersonLeaves(Exit exit) {
    UUID dishes = daily("Dishes", AssignmentStrategy.ROUND_ROBIN, List.of(ben, ana), 1);
    UUID floors = daily("Floors", AssignmentStrategy.ROUND_ROBIN, List.of(ben, ana), 2);
    UUID overdue = turnPlannedFor(dishes, WED);
    UUID shared = turnPlannedFor(floors, WED);
    assertThat(people(dishes, WED)).containsExactly(ben);
    pin(THU.atTime(14, 0).atOffset(ZoneOffset.UTC));

    exit(exit);

    assertThat(statusOf(overdue)).isEqualTo("CANCELLED true");
    // Whoever shared a turn keeps it.
    assertThat(statusOf(shared)).isEqualTo("PENDING false");
    assertThat(people(floors, WED)).containsExactly(ana);
    assertThat(people(dishes, THU)).containsExactly(ana);
    assertThat(occurrenceService.dashboard(householdId, auth(ana)).overdue())
        .extracting(turn -> turn.id())
        .containsExactly(shared);
    assertThat(occurrenceService.myChores(householdId, "UPCOMING", auth(ana)))
        .extracting(turn -> turn.id())
        .doesNotContain(overdue);
    assertThat(activity("TURN_SKIPPED")).containsExactly("Dishes CLOSED_AT_EXIT");
    // Neither the hourly pass nor an edit opens it again.
    occurrenceService.generateHousehold(householdId);
    assertThat(statusOf(overdue)).isEqualTo("CANCELLED true");
  }

  @Test
  void aTurnOverdueSinceThisMorningIsClosedTooAndNobodyIsLateForIt() {
    UUID dishes = daily("Dishes", AssignmentStrategy.ROUND_ROBIN, List.of(ben, ana), 1);
    UUID overdue = turnPlannedFor(dishes, WED);
    // 11 PM in Halifax, two hours after it was due.
    pin(THU.atTime(3, 0).atOffset(ZoneOffset.UTC));
    exit(Exit.LEAVE);
    assertThat(statusOf(overdue)).isEqualTo("CANCELLED true");
    occurrenceService.generateHousehold(householdId);
    assertThat(statusOf(overdue)).isEqualTo("CANCELLED true");
  }

  @ParameterizedTest
  @EnumSource(Exit.class)
  void anOverdueOneTimeChoreGoesToSomeoneElseDueTomorrow(Exit exit) {
    UUID parcel =
        choreService
            .createChore(
                householdId,
                request(
                    "Return the parcel",
                    oneOff(WED, AssignmentStrategy.ROUND_ROBIN, List.of(ben, ana))),
                auth(owner))
            .id();
    UUID errand =
        choreService
            .createChore(
                householdId,
                request("Fix the lamp", oneOff(WED, AssignmentStrategy.FIXED, List.of(ben))),
                auth(owner))
            .id();
    UUID turn = turnPlannedFor(parcel, WED);
    // Ana had it first and handed it to Ben: it is news to Ana all the same.
    occurrenceService.reassign(householdId, turn, List.of(ana), auth(owner));
    occurrenceService.reassign(householdId, turn, List.of(ben), auth(owner));
    jdbc.update("DELETE FROM notification_events WHERE household_id=?", householdId);
    pin(WED.plusDays(3).atTime(14, 0).atOffset(ZoneOffset.UTC));
    LocalDate tomorrow = WED.plusDays(4);

    exit(exit);

    assertThat(statusOf(turn)).isEqualTo("PENDING false");
    assertThat(people(parcel, tomorrow)).containsExactly(ana);
    assertThat(
            jdbc.queryForObject(
                "SELECT due_at FROM chore_assignments WHERE id=?", OffsetDateTime.class, turn))
        .isEqualTo(
            tomorrow
                .atTime(NINE_PM)
                .atZone(java.time.ZoneId.of("America/Halifax"))
                .toInstant()
                .atOffset(ZoneOffset.UTC));
    assertThat(notices("CHORE_ASSIGNED", ana)).hasSize(1);
    assertThat(activity("TURN_REASSIGNED")).contains("Return the parcel MEMBER_LEFT");
    assertThat(occurrenceService.dashboard(householdId, auth(ana)).overdue()).isEmpty();
    // Only Ben did this one: it needs someone, and is there for whoever is chosen.
    assertThat(needsSomeone(errand)).isTrue();
    assertThat(statusOf(turnPlannedFor(errand, tomorrow))).isEqualTo("CANCELLED true");
  }

  /** An "After it's done" chore goes on with the others, who aren't late for it. */
  @Test
  void anOverdueAfterItsDoneChoreIsClosedAndDueTomorrowForTheNextPerson() {
    UUID vacuum =
        choreService
            .createChore(
                householdId,
                request(
                    "Vacuum",
                    new ChoreScheduleRequest(
                        null,
                        null,
                        WED,
                        null,
                        NINE_PM,
                        AssignmentStrategy.ROUND_ROBIN,
                        null,
                        List.of(ben, ana),
                        1,
                        ScheduleKind.AFTER_COMPLETION,
                        3,
                        IntervalUnit.DAY,
                        null,
                        null)),
                auth(owner))
            .id();
    UUID overdue = turnPlannedFor(vacuum, WED);
    pin(WED.plusDays(3).atTime(14, 0).atOffset(ZoneOffset.UTC));
    exit(Exit.LEAVE);
    assertThat(statusOf(overdue)).isEqualTo("CANCELLED true");
    assertThat(people(vacuum, WED.plusDays(4))).containsExactly(ana);
    assertThat(statusOf(turnPlannedFor(vacuum, WED.plusDays(4)))).isEqualTo("PENDING false");
  }

  /** What Activity says about a type of change: the chore and why. */
  private List<String> activity(String type) {
    return jdbc.queryForList(
        "SELECT (metadata->>'title') || ' ' || COALESCE(metadata->>'reason', '-')"
            + " FROM activity_events WHERE household_id=? AND event_type=?",
        String.class,
        householdId,
        type);
  }

  /** Item 3: the exit re-plan leaves a turn moved to a day already past (overdue) alone. */
  @Test
  void theExitReplanLeavesAnOverdueMovedTurnWithItsPeople() {
    UUID dishes =
        choreService
            .createChore(
                householdId,
                request(
                    "Dishes",
                    schedule(
                        "FREQ=WEEKLY;BYDAY=WE",
                        AssignmentStrategy.ROUND_ROBIN,
                        List.of(owner, ana, ben),
                        1)),
                auth(owner))
            .id();
    // A turn of someone who stays, moved two days earlier; the next day it is overdue.
    LocalDate planned =
        java.util.stream.Stream.of(WED.plusWeeks(1), WED.plusWeeks(2), WED.plusWeeks(3))
            .filter(day -> !people(dishes, day).contains(ben))
            .findFirst()
            .orElseThrow();
    UUID turn =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=? AND planned_for=?",
            UUID.class,
            dishes,
            planned);
    occurrenceService.move(householdId, turn, planned.minusDays(2), null, auth(owner));
    List<UUID> before = people(dishes, planned);
    Object updatedBefore =
        jdbc.queryForObject(
            "SELECT updated_at FROM chore_assignments WHERE id=?", Object.class, turn);
    pin(planned.minusDays(1).atTime(14, 0).atOffset(ZoneOffset.UTC));

    exit(Exit.LEAVE);

    assertThat(people(dishes, planned)).isEqualTo(before);
    assertThat(statusOf(turn)).isEqualTo("PENDING false");
    assertThat(
            jdbc.queryForObject(
                "SELECT updated_at FROM chore_assignments WHERE id=?", Object.class, turn))
        .isEqualTo(updatedBefore);
  }

  /**
   * Item 4: Ana's one-off turn was handed to Ben and Ana is away on its day; Ben leaves. It waits
   * for Ana instead of staying cancelled, and is hers again when her away time ends.
   */
  @Test
  void aOneOffTurnWhosePersonIsAwayComesBackWhenTheirAwayTimeEnds() {
    LocalDate friday = WED.plusDays(2);
    UUID errand =
        choreService
            .createChore(
                householdId,
                request(
                    "Return the parcel", oneOff(friday, AssignmentStrategy.FIXED, List.of(ana))),
                auth(owner))
            .id();
    UUID turn =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=?", UUID.class, errand);
    occurrenceService.reassign(householdId, turn, List.of(ben), auth(owner));
    awayModeService.set(
        householdId, ana, new AwayPeriodRequest(friday, friday, false, false), auth(ana));

    exit(Exit.LEAVE);

    // Not cancelled: waiting for Ana (skipped for away mode, nobody on it).
    assertThat(
            jdbc.queryForObject(
                "SELECT status || ' ' || away_paused || ' ' || cancelled_by_membership_exit"
                    + " FROM chore_assignments WHERE id=?",
                String.class,
                turn))
        .isEqualTo("SKIPPED true false");

    awayModeService.endNow(householdId, ana, auth(ana));

    assertThat(statusOf(turn)).isEqualTo("PENDING false");
    assertThat(people(errand, friday)).containsExactly(ana);
  }

  /** Item 1: a chore with no schedule has an edit version too. */
  @Test
  void aStaleEditOfAChoreWithNoScheduleIsRefused() {
    UUID note =
        choreService.createChore(householdId, request("Water the plants", null), auth(owner)).id();
    long opened = version(note);
    choreService.updateChore(householdId, note, edit("Water the ferns", opened), auth(owner));
    assertThat(version(note)).isEqualTo(opened + 1);

    assertThatThrownBy(
            () ->
                choreService.updateChore(
                    householdId, note, edit("Water the cactus", opened), auth(ana)))
        .isInstanceOf(ChoreEditConflictException.class);
    assertThat(title(note)).isEqualTo("Water the ferns");
  }

  /** Item 5: the read gives the chore's fields and its version from the same row. */
  @Test
  void aChoreIsReadWithTheVersionOfTheFieldsItShows() {
    UUID note =
        choreService.createChore(householdId, request("Water the plants", null), auth(owner)).id();
    choreService.updateChore(householdId, note, edit("Water the ferns", 0L), auth(owner));

    var read = choreService.getChore(householdId, note, auth(owner));

    assertThat(read.title()).isEqualTo("Water the ferns");
    assertThat(read.version()).isEqualTo(version(note)).isEqualTo(1L);
    // A form built from it saves; one built before the edit doesn't.
    choreService.updateChore(householdId, note, edit("Water the palms", read.version()), auth(ana));
    assertThatThrownBy(
            () ->
                choreService.updateChore(
                    householdId, note, edit("Water the cactus", 0L), auth(ana)))
        .isInstanceOf(ChoreEditConflictException.class);
  }

  /** Item 7: turn-moved and covering notices aren't delivered on someone's away days. */
  @Test
  void turnMovedAndCoveringNoticesAreHeldOnAwayDays() {
    LocalDate friday = WED.plusDays(2);
    jdbc.update(
        "INSERT INTO member_away_periods (household_id, user_id, starts_on, ends_on)"
            + " VALUES (?, ?, ?, ?)",
        householdId,
        ana,
        friday,
        friday);
    OffsetDateTime fridayNoon = friday.atTime(16, 0).atOffset(ZoneOffset.UTC);
    OffsetDateTime thursdayNoon = THU.atTime(16, 0).atOffset(ZoneOffset.UTC);
    for (String type : List.of(MembershipNotices.TURN_MOVED, MembershipNotices.COVERING)) {
      assertThat(awayPeriods.suppresses(type, "HOUSEHOLD", householdId, ana, fridayNoon)).isTrue();
      assertThat(awayPeriods.suppresses(type, "HOUSEHOLD", householdId, ana, thursdayNoon))
          .isFalse();
      assertThat(awayPeriods.suppresses(type, "HOUSEHOLD", householdId, ben, fridayNoon)).isFalse();
    }
  }

  /** Item 9: "Ana is now the owner" stops naming Ana once she leaves. */
  @Test
  void anOwnershipNoticeStopsNamingTheFormerOwnerOnceTheyLeave() {
    householdService.transferOwnership(householdId, ana, auth(owner));
    householdService.transferOwnership(householdId, owner, auth(ana));
    assertThat(notices(MembershipNotices.OWNER_CHANGED, ben))
        .contains("Ana is now the owner of Maple Street.");

    settingsService.leave(householdId, null, auth(ana));

    assertThat(notices(MembershipNotices.OWNER_CHANGED, ben))
        .contains(MemberNames.FORMER_MEMBER + " is now the owner of Maple Street.")
        .doesNotContain("Ana is now the owner of Maple Street.");
  }

  /** Item 10: a When-needed open copy created earlier counts as a turn someone now covers. */
  @Test
  void whoeverCoversAWhenNeededTurnCreatedEarlierIsTold() {
    UUID shopping =
        choreService
            .createChore(
                householdId, request("Buy groceries", whenNeeded(List.of(ana, ben))), auth(owner))
            .id();
    UUID holder =
        jdbc.queryForObject(
            """
            SELECT aa.user_id FROM chore_assignments a
            JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id
            WHERE a.chore_id=? AND a.status='PENDING'
            """,
            UUID.class,
            shopping);
    UUID other = holder.equals(ana) ? ben : ana;
    // Two days on, the open copy's day has passed; its holder goes away today.
    LocalDate friday = WED.plusDays(2);
    pin(friday.atTime(14, 0).atOffset(ZoneOffset.UTC));

    awayModeService.set(
        householdId, holder, new AwayPeriodRequest(friday, friday, false, false), auth(holder));

    List<String> sent = notices(MembershipNotices.COVERING, other);
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst()).startsWith("You're covering Buy groceries today while ");
    // An open copy's "today" is only how the message reads: no day to hold the push to.
    assertThat(coveringRefs(other))
        .doesNotContain("\"day\"")
        .contains("\"awayFrom\": \"" + holder + "\"");
  }

  private String coveringRefs(UUID recipient) {
    return jdbc.queryForObject(
        """
        SELECT e.chore_refs::text FROM notifications n
        JOIN notification_events e ON e.id=n.event_id
        WHERE e.household_id=? AND n.type='CHORE_COVERING' AND n.recipient_user_id=?
        """,
        String.class,
        householdId,
        recipient);
  }

  /**
   * CodeRabbit 3: a moved turn brought back while its new person is away on the day it moved to
   * waits for them, and is theirs again when their away time ends.
   */
  @Test
  void aRevivedMovedTurnPausedForAwayResumesWhenTheAwayTimeEnds() {
    UUID bins =
        choreService
            .createChore(
                householdId,
                request(
                    "Take out the bins",
                    schedule("FREQ=WEEKLY;BYDAY=WE", AssignmentStrategy.FIXED, List.of(ben), 1)),
                auth(owner))
            .id();
    UUID moved =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=? AND planned_for=?",
            UUID.class,
            bins,
            WED);
    LocalDate friday = WED.plusDays(2);
    occurrenceService.move(householdId, moved, friday, null, auth(owner));
    pin(THU.atTime(14, 0).atOffset(ZoneOffset.UTC));
    exit(Exit.LEAVE);
    awayModeService.set(
        householdId, ana, new AwayPeriodRequest(friday, friday, false, false), auth(ana));

    choreService.updateChore(
        householdId,
        bins,
        request(
            "Take out the bins",
            schedule("FREQ=WEEKLY;BYDAY=WE", AssignmentStrategy.FIXED, List.of(ana), 1)),
        auth(owner));
    assertThat(
            jdbc.queryForObject(
                "SELECT status || ' ' || away_paused FROM chore_assignments WHERE id=?",
                String.class,
                moved))
        .isEqualTo("SKIPPED true");

    awayModeService.endNow(householdId, ana, auth(ana));

    assertThat(statusOf(moved)).isEqualTo("PENDING false");
    assertThat(
            jdbc.queryForList(
                "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=?",
                UUID.class,
                moved))
        .containsExactly(ana);
  }

  /**
   * CodeRabbit (PR 112): a paused moved turn doesn't come back onto a day another turn of the chore
   * now holds; it stays paused. On a free day it comes back (the test above).
   */
  @Test
  void aPausedMovedTurnStaysPausedWhenItsDayIsTakenByTheTimeItCouldComeBack() {
    UUID bins = binsMovedToFridayThenPaused(List.of(ana));
    UUID moved = turnPlannedFor(bins, WED);
    UUID nextWeek = turnPlannedFor(bins, WED.plusDays(7));
    LocalDate friday = WED.plusDays(2);
    occurrenceService.move(householdId, nextWeek, friday, null, auth(owner));

    awayModeService.endNow(householdId, ana, auth(ana));

    assertThat(pausedState(moved)).isEqualTo("SKIPPED true");
    assertThat(
            jdbc.queryForList(
                "SELECT id FROM chore_assignments WHERE chore_id=? AND scheduled_for=?"
                    + " AND status='PENDING'",
                UUID.class,
                bins,
                friday))
        .containsExactly(nextWeek);
  }

  /**
   * The day's own turn, cancelled while the chore was paused, comes back with the chore; a paused
   * moved turn on that day stays paused rather than share it.
   */
  @Test
  void aPausedMovedTurnStaysPausedWhenTheDaysOwnTurnComesBackWithTheChore() {
    UUID bins = binsMovedToFridayThenPaused(List.of(ana));
    UUID moved = turnPlannedFor(bins, WED);
    LocalDate friday = WED.plusDays(2);
    choreService.updateChore(
        householdId,
        bins,
        request(
            "Take out the bins",
            schedule("FREQ=WEEKLY;BYDAY=WE,FR", AssignmentStrategy.FIXED, List.of(ana), 1)),
        auth(owner));
    UUID fridays = turnPlannedFor(bins, friday);
    choreService.pauseChore(householdId, bins, auth(owner));
    awayModeService.endNow(householdId, ana, auth(ana));

    choreService.activateChore(householdId, bins, auth(owner));

    assertThat(pausedState(moved)).isEqualTo("SKIPPED true");
    assertThat(
            jdbc.queryForList(
                "SELECT id FROM chore_assignments WHERE chore_id=? AND scheduled_for=?"
                    + " AND status='PENDING'",
                UUID.class,
                bins,
                friday))
        .containsExactly(fridays);
  }

  /**
   * CodeRabbit (PR 112): ending one member's away time can bring back a moved turn covered for
   * someone still away; whoever covers it hears it.
   */
  @Test
  void aMovedTurnBroughtBackAsACoverForSomeoneStillAwayTellsTheCoverer() {
    UUID bins = binsMovedToFridayThenPaused(List.of(ana, owner));
    UUID moved = turnPlannedFor(bins, WED);

    awayModeService.deleteUpcoming(householdId, owner, auth(ana));

    assertThat(pausedState(moved)).isEqualTo("PENDING false");
    assertThat(
            jdbc.queryForObject(
                "SELECT away_from_user_id FROM chore_assignments WHERE id=?", UUID.class, moved))
        .isEqualTo(ana);
    List<String> sent = notices(MembershipNotices.COVERING, owner);
    assertThat(sent).hasSize(1);
    assertThat(sent.getFirst())
        .startsWith("You're covering Take out the bins ")
        .endsWith(" while Ana is away.");
  }

  /**
   * Wednesday's bins turn (Ben's) is moved to Friday; on Thursday Ben leaves, and {@code people}
   * (all away on Friday) take the chore over, so the moved turn comes back paused.
   */
  private UUID binsMovedToFridayThenPaused(List<UUID> people) {
    UUID bins =
        choreService
            .createChore(
                householdId,
                request(
                    "Take out the bins",
                    schedule("FREQ=WEEKLY;BYDAY=WE", AssignmentStrategy.FIXED, List.of(ben), 1)),
                auth(owner))
            .id();
    LocalDate friday = WED.plusDays(2);
    occurrenceService.move(householdId, turnPlannedFor(bins, WED), friday, null, auth(owner));
    pin(THU.atTime(14, 0).atOffset(ZoneOffset.UTC));
    exit(Exit.LEAVE);
    for (UUID person : people) {
      awayModeService.set(
          householdId, person, new AwayPeriodRequest(friday, friday, false, false), auth(person));
    }
    choreService.updateChore(
        householdId,
        bins,
        request(
            "Take out the bins",
            schedule("FREQ=WEEKLY;BYDAY=WE", AssignmentStrategy.FIXED, people, people.size())),
        auth(owner));
    assertThat(pausedState(turnPlannedFor(bins, WED))).isEqualTo("SKIPPED true");
    return bins;
  }

  /** "STATUS away_paused" of a turn. */
  private String pausedState(UUID assignment) {
    return jdbc.queryForObject(
        "SELECT status || ' ' || away_paused FROM chore_assignments WHERE id=?",
        String.class,
        assignment);
  }

  private UUID turnPlannedFor(UUID chore, LocalDate day) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=? AND planned_for=?",
        UUID.class,
        chore,
        day);
  }

  private String statusOf(UUID assignment) {
    return jdbc.queryForObject(
        "SELECT status || ' ' || cancelled_by_membership_exit FROM chore_assignments WHERE id=?",
        String.class,
        assignment);
  }

  private static ChoreRequest edit(String title, Long version) {
    return new ChoreRequest(title, null, null, null, null, null, false, null, null, null, version);
  }

  private static ChoreScheduleRequest oneOff(
      LocalDate day, AssignmentStrategy strategy, List<UUID> people) {
    return new ChoreScheduleRequest(
        "FREQ=ONCE",
        null,
        day,
        null,
        NINE_PM,
        strategy,
        null,
        people,
        1,
        ScheduleKind.CALENDAR,
        null,
        null,
        null,
        null,
        false,
        null);
  }

  private static ChoreScheduleRequest whenNeeded(List<UUID> people) {
    return new ChoreScheduleRequest(
        null,
        null,
        null,
        null,
        null,
        AssignmentStrategy.ROUND_ROBIN,
        null,
        people,
        1,
        ScheduleKind.AS_NEEDED,
        null,
        null,
        false,
        null,
        false,
        null);
  }

  // ---- Helpers
  // -----------------------------------------------------------------------------------

  /** How notices name Ben: never by name once his account is deleted. */
  private static String name(Exit exit) {
    return exit == Exit.DELETE ? MemberNames.FORMER_MEMBER : "Ben";
  }

  private void exit(Exit exit) {
    switch (exit) {
      case LEAVE -> settingsService.leave(householdId, null, auth(ben));
      case REMOVE -> householdService.removeMember(householdId, ben, auth(owner));
      case DELETE -> {
        String email = email(ben);
        // Ben signs in with Google (no password), recently re-authenticated.
        authService.deleteAccount(email, null, email, true);
      }
    }
  }

  private void pin(OffsetDateTime at) {
    occurrenceService.useClock(Clock.fixed(at.toInstant(), ZoneOffset.UTC));
    awayModeService.useClock(Clock.fixed(at.toInstant(), ZoneOffset.UTC));
  }

  private UUID daily(String title, AssignmentStrategy strategy, List<UUID> people, int needed) {
    return choreService
        .createChore(
            householdId,
            request(title, schedule("FREQ=DAILY", strategy, people, needed)),
            auth(owner))
        .id();
  }

  private static ChoreScheduleRequest schedule(
      String rule, AssignmentStrategy strategy, List<UUID> people, int needed) {
    return schedule(rule, strategy, people, needed, false);
  }

  private static ChoreScheduleRequest schedule(
      String rule, AssignmentStrategy strategy, List<UUID> people, int needed, boolean everyone) {
    return new ChoreScheduleRequest(
        rule,
        null,
        WED,
        null,
        NINE_PM,
        strategy,
        null,
        people,
        needed,
        ScheduleKind.CALENDAR,
        null,
        null,
        null,
        null,
        everyone,
        null);
  }

  private static ChoreRequest request(String title, ChoreScheduleRequest schedule) {
    return new ChoreRequest(title, null, null, null, null, null, false, schedule);
  }

  private static ChoreRequest request(
      String title, ChoreScheduleRequest schedule, boolean everyone) {
    ChoreScheduleRequest withEveryone =
        new ChoreScheduleRequest(
            schedule.recurrenceRule(),
            schedule.timezone(),
            schedule.startsOn(),
            schedule.endsOn(),
            schedule.dueTime(),
            schedule.assignmentStrategy(),
            schedule.fixedAssigneeUserId(),
            schedule.participantUserIds(),
            schedule.peopleNeeded(),
            schedule.kind(),
            schedule.intervalCount(),
            schedule.intervalUnit(),
            schedule.backstopEnabled(),
            schedule.backstopDays(),
            everyone,
            schedule.rotationWeeks());
    return request(title, withEveryone);
  }

  private List<UUID> participants(UUID chore) {
    return jdbc.queryForList(
        """
        SELECT value::uuid FROM chore_schedules s,
               jsonb_array_elements_text(s.strategy_config->'participantUserIds')
               WITH ORDINALITY AS p(value, position)
        WHERE s.chore_id=? ORDER BY position
        """,
        UUID.class,
        chore);
  }

  private List<UUID> people(UUID chore, LocalDate day) {
    return jdbc.queryForList(
        "SELECT aa.user_id FROM chore_assignment_assignees aa"
            + " JOIN chore_assignments a ON a.id=aa.assignment_id"
            + " WHERE a.chore_id=? AND a.planned_for=? AND a.status NOT IN ('CANCELLED','SKIPPED')"
            + " ORDER BY aa.user_id",
        UUID.class,
        chore,
        day);
  }

  /** Each day's people from {@code from} to {@code until} (inclusive), skipping cancelled days. */
  private Map<LocalDate, List<UUID>> plan(UUID chore, LocalDate from, LocalDate until) {
    Map<LocalDate, List<UUID>> plan = new TreeMap<>();
    for (LocalDate day = from; !day.isAfter(until); day = day.plusDays(1)) {
      List<UUID> people = people(chore, day);
      if (!people.isEmpty()) {
        plan.put(day, people);
      }
    }
    return plan;
  }

  /** Each member's next pending turn of the chore, from Thursday. */
  private Map<UUID, LocalDate> nextTurns(UUID chore) {
    Map<UUID, LocalDate> next = new java.util.HashMap<>();
    jdbc.query(
        """
        SELECT aa.user_id, MIN(a.scheduled_for) AS day
        FROM chore_assignments a JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id
        WHERE a.chore_id=? AND a.status='PENDING' AND a.scheduled_for>=?
        GROUP BY aa.user_id
        """,
        rs -> {
          next.put(rs.getObject("user_id", UUID.class), rs.getObject("day", LocalDate.class));
        },
        chore,
        THU);
    return next;
  }

  /** "recipient: message" for each in-app notification of {@code type} in the household. */
  private List<String> notices(String type) {
    return jdbc.queryForList(
        """
        SELECT n.recipient_user_id || ': ' || n.message FROM notifications n
        JOIN notification_events e ON e.id=n.event_id
        WHERE e.household_id=? AND n.type=? ORDER BY n.recipient_user_id
        """,
        String.class,
        householdId,
        type);
  }

  private List<String> notices(String type, UUID recipient) {
    return jdbc.queryForList(
        """
        SELECT n.message FROM notifications n
        JOIN notification_events e ON e.id=n.event_id
        WHERE e.household_id=? AND n.type=? AND n.recipient_user_id=?
        """,
        String.class,
        householdId,
        type,
        recipient);
  }

  private boolean needsSomeone(UUID chore) {
    return jdbc.queryForObject(
        "SELECT needs_someone FROM chore_schedules WHERE chore_id=?", Boolean.class, chore);
  }

  private boolean scheduleActive(UUID chore) {
    return jdbc.queryForObject(
        "SELECT is_active FROM chore_schedules WHERE chore_id=?", Boolean.class, chore);
  }

  private long version(UUID chore) {
    return jdbc.queryForObject("SELECT version FROM chores WHERE id=?", Long.class, chore);
  }

  private String title(UUID chore) {
    return jdbc.queryForObject("SELECT title FROM chores WHERE id=?", String.class, chore);
  }

  private UUID createUser(String name) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    // No password: these people sign in with Google, so deleting an account needs none.
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, NULL, ?)",
        id,
        "exit-" + name.toLowerCase() + "-" + id + "@example.test",
        name);
    return id;
  }

  /** Members join one minute apart, in the order they are added. */
  private void addMember(UUID userId, String role) {
    jdbc.update(
        """
        INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
        VALUES (?, ?, ?, 'ACTIVE', TIMESTAMPTZ '2027-01-01 00:00:00+00' + ? * INTERVAL '1 minute')
        """,
        householdId,
        userId,
        role,
        joined++);
  }

  private String email(UUID userId) {
    return jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
  }

  private Authentication auth(UUID userId) {
    return new UsernamePasswordAuthenticationToken(email(userId), null);
  }
}
