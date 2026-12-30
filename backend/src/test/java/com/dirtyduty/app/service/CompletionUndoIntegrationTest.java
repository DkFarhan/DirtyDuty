package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.chore.AssignmentResponse;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.progress.ThanksRequest;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.ScheduleKind;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.BadgeService;
import com.dirtyduty.app.progress.ThanksService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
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
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Home clarity: who may do a housemate's chore (only a When needed job on their turn, a takeover
 * credited to the doer; never a scheduled chore), Undo (who, until when, everything it reverses,
 * repeat and concurrent presses) and "Needs doing" on a housemate's chore (only once overdue, every
 * assignee notified, the two-hour limit). The completion and Progress clocks are pinned to
 * Wednesday Nov 25 2026 15:00 UTC, in the open week of Nov 23; the household is on UTC.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.chores.generation.enabled=false",
      "app.progress.week-close.enabled=false"
    })
class CompletionUndoIntegrationTest {
  // Only hashed into the scratch database; nobody signs in with it.
  private static final String PASSWORD = UUID.randomUUID().toString();
  private static final Instant NOW = Instant.parse("2026-11-25T15:00:00Z");
  private static final LocalDate THIS_WEEK = LocalDate.parse("2026-11-23");

  @TestConfiguration
  static class FixedClock {
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private ChoreService choreService;
  @Autowired private ThanksService thanksService;
  @Autowired private PasswordEncoder passwordEncoder;
  @Autowired private BadgeService badgeService;
  @Autowired private PlatformTransactionManager transactionManager;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID alex;
  private UUID bea;
  private UUID cal;

  @BeforeEach
  void setUp() {
    occurrenceService.useClock(Clock.fixed(NOW, ZoneOffset.UTC));
    alex = createUser("Alex");
    bea = createUser("Bea");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled) "
            + "VALUES (?, 'Undo home', 'UTC', ?, TRUE)",
        householdId,
        alex);
    addMember(alex, "OWNER");
    addMember(bea, "MEMBER");
    cal = createUser("Cal");
    addMember(cal, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    occurrenceService.useClock(null);
    jdbc.update(
        "DELETE FROM notifications WHERE recipient_user_id = ANY(CAST(? AS uuid[]))",
        "{" + String.join(",", userIds.stream().map(UUID::toString).toList()) + "}");
    jdbc.update("DELETE FROM notification_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM activity_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM thanks WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update(
        "DELETE FROM recurring_chore_assignment_announcements WHERE schedule_id IN "
            + "(SELECT id FROM chore_schedules WHERE household_id=?)",
        householdId);
    jdbc.update("DELETE FROM chore_schedules WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM household_weeks WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID user : userIds) {
      jdbc.update("DELETE FROM thanks_push_days WHERE user_id=?", user);
      jdbc.update("DELETE FROM progress_seen WHERE user_id=?", user);
      jdbc.update("DELETE FROM progress_badge_seen WHERE user_id=?", user);
      jdbc.update("DELETE FROM badge_awards WHERE user_id=?", user);
      jdbc.update("DELETE FROM notification_preferences WHERE user_id=?", user);
      jdbc.update("DELETE FROM users WHERE id=?", user);
    }
    userIds.clear();
  }

  // ---- I did it on a housemate's chore ---------------------------------------------------------

  @Test
  void aHousematesScheduledChoreCanNotBeCompletedByAnyoneElseEvenOnceOverdue() {
    UUID today = occurrence("Laundry", NOW.plus(Duration.ofHours(3)), alex);
    UUID overdue = occurrence("Dishes", NOW.minus(Duration.ofDays(2)), alex);
    for (UUID chore : List.of(today, overdue)) {
      assertThat(view(chore, bea).canComplete()).isFalse();
      assertThatThrownBy(() -> complete(chore, bea))
          .isInstanceOf(HouseholdAccessDeniedException.class)
          .hasMessage("Only an assigned household member may complete this chore.");
      assertThat(column(chore, "status")).isEqualTo("PENDING");
    }
    assertThat(view(overdue, alex).canComplete()).isTrue();
  }

  @Test
  void doingAHousematesWhenNeededTurnCreditsTheDoer() {
    UUID bins = job("Bins");
    AssignmentResponse beaView = view(bins, bea);
    assertThat(beaView.turn().userId()).isEqualTo(alex);
    assertThat(beaView.canComplete()).isTrue();
    // A When needed job can be flagged any time, overdue or not.
    assertThat(beaView.actions().canFlag()).isTrue();

    complete(bins, bea);

    assertThat(column(bins, "status")).isEqualTo("COMPLETED");
    assertThat(
            jdbc.queryForObject(
                "SELECT completed_by_user_id FROM chore_completions WHERE assignment_id=?",
                UUID.class,
                bins))
        .isEqualTo(bea);
    // Bea gets the points, as a takeover; Alex gets nothing for it.
    assertThat(points(bea)).isEqualTo(20);
    assertThat(points(alex)).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT (details->>'wasAssigned')::boolean FROM progress_events "
                    + "WHERE user_id=? AND event_type='CHORE_COMPLETED'",
                Boolean.class,
                bea))
        .isFalse();
    assertThat(tiers(bea, "takeovers")).containsExactly(1);
    // It shows in Bea's Completed (she did it) and in Alex's (his turn, done for him), so he can
    // thank her; not in Cal's.
    for (UUID member : List.of(bea, alex)) {
      assertThat(occurrenceService.myChores(householdId, "COMPLETED", auth(member)))
          .extracting(AssignmentResponse::id)
          .contains(bins);
    }
    assertThat(occurrenceService.myChores(householdId, "COMPLETED", auth(cal)))
        .extracting(AssignmentResponse::id)
        .doesNotContain(bins);
  }

  @Test
  void theDashboardListsHousematesOverdueChoresFromEarlierDays() {
    UUID laundry = occurrence("Laundry", NOW.minus(Duration.ofDays(2)), alex);
    UUID mine = occurrence("Dishes", NOW.minus(Duration.ofDays(2)), bea);
    occurrence("Later", NOW.plus(Duration.ofHours(3)), alex);

    var dashboard = occurrenceService.dashboard(householdId, auth(bea));

    assertThat(dashboard.houseOverdue())
        .extracting(AssignmentResponse::id)
        .containsExactly(laundry);
    assertThat(dashboard.overdue()).extracting(AssignmentResponse::id).containsExactly(mine);
  }

  @Test
  void aHousematesChoreThatIsNotOverdueCanNotBeReminded() {
    // Due later today, and due in three days: neither is overdue yet.
    for (Instant due : List.of(NOW.plus(Duration.ofHours(3)), NOW.plus(Duration.ofDays(3)))) {
      UUID later = occurrence("Laundry", due, alex);
      assertThat(view(later, bea).actions().canFlag()).isFalse();
      assertThatThrownBy(() -> flag(later, bea))
          .isInstanceOf(InvalidHouseholdException.class)
          .hasMessage(OccurrenceService.REMIND_NOT_OVERDUE);
    }
  }

  // ---- Undo ------------------------------------------------------------------------------------

  @Test
  void undoReversesEveryProgressEffectOfTheCompletion() {
    UUID laundry = job("Laundry");
    // A Lend a hand quest that this one takeover finishes for Bea.
    UUID quest = quest(bea, "LEND_A_HAND", 1, 30);
    complete(laundry, bea);
    UUID completion =
        jdbc.queryForObject(
            "SELECT id FROM chore_completions WHERE assignment_id=?", UUID.class, laundry);
    thanksService.send(
        householdId, auth(alex), new ThanksRequest("COMPLETION", completion, "appreciated"));

    assertThat(column(quest, "status", "quests")).isEqualTo("DONE");
    assertThat(points(bea)).isEqualTo(20 + 30);
    assertThat(tiers(bea, "takeovers")).containsExactly(1);
    assertThat(thanksCount()).isEqualTo(1);
    AssignmentResponse done = view(laundry, bea);
    assertThat(done.actions().canUndo()).isTrue();
    assertThat(view(laundry, alex).actions().canUndo()).isFalse();

    AssignmentResponse undone = uncomplete(laundry, bea);

    assertThat(undone.status()).isEqualTo("PENDING");
    assertThat(undone.completedAt()).isNull();
    assertThat(column(laundry, "status")).isEqualTo("PENDING");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_completions WHERE assignment_id=?",
                Integer.class,
                laundry))
        .isZero();
    // Points, the quest and its payout, the medal and the thanks all go.
    assertThat(points(bea)).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM progress_events WHERE household_id=?",
                Integer.class,
                householdId))
        .isZero();
    assertThat(column(quest, "status", "quests")).isEqualTo("ACTIVE");
    assertThat(
            jdbc.queryForObject(
                "SELECT completed_at IS NULL AND seen_at IS NULL FROM quests WHERE id=?",
                Boolean.class,
                quest))
        .isTrue();
    assertThat(tiers(bea, "takeovers")).isEmpty();
    assertThat(thanksCount()).isZero();
    // Weekly progress is read live: the household's week no longer counts it.
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM progress_events WHERE user_id=? AND week_start=?",
                Integer.class,
                bea,
                THIS_WEEK))
        .isZero();

    // Done again, everything comes back once.
    complete(laundry, bea);
    assertThat(points(bea)).isEqualTo(20 + 30);
    assertThat(column(quest, "status", "quests")).isEqualTo("DONE");
    assertThat(tiers(bea, "takeovers")).containsExactly(1);
  }

  @Test
  void undoLeavesMedalsEarnedInAnotherHouseholdAlone() {
    // Bea's Backup Hero tier from a household that has since been deleted: its events are gone,
    // but the award stays (an award outlives its household).
    jdbc.update(
        """
            INSERT INTO badge_awards
              (user_id, badge_key, tier, earned_at, source_type, source_id, household_id)
            VALUES (?, 'takeovers', 2, NOW(), 'PROGRESS_EVENT', ?, ?)
            """,
        bea,
        UUID.randomUUID(),
        UUID.randomUUID());
    UUID laundry = job("Laundry");
    complete(laundry, bea);
    assertThat(tiers(bea, "takeovers")).containsExactly(1, 2);

    uncomplete(laundry, bea);

    assertThat(tiers(bea, "takeovers")).containsExactly(2);
  }

  @Test
  void onlyTheCompleterCanUndoAndOnlyUntilMidnight() {
    UUID dishes = occurrence("Dishes", NOW.plus(Duration.ofHours(3)), alex);
    complete(dishes, alex);

    assertThatThrownBy(() -> uncomplete(dishes, bea))
        .isInstanceOf(HouseholdAccessDeniedException.class)
        .hasMessage(OccurrenceService.UNDO_NOT_YOURS);
    assertThat(column(dishes, "status")).isEqualTo("COMPLETED");

    // 23:59 the same day still works.
    occurrenceService.useClock(Clock.fixed(Instant.parse("2026-11-25T23:59:00Z"), ZoneOffset.UTC));
    uncomplete(dishes, alex);
    occurrenceService.useClock(Clock.fixed(NOW, ZoneOffset.UTC));
    complete(dishes, alex);

    // From midnight it is too late.
    occurrenceService.useClock(Clock.fixed(Instant.parse("2026-11-26T00:00:00Z"), ZoneOffset.UTC));
    assertThatThrownBy(() -> uncomplete(dishes, alex))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage(OccurrenceService.UNDO_TOO_LATE);
    assertThat(column(dishes, "status")).isEqualTo("COMPLETED");
    assertThat(points(alex)).isEqualTo(20);
  }

  /** Open again it would belong to last week, whose results are in without it. */
  @Test
  void aWhenNeededJobDoneOnMondayMorningCannotBeUndoneOnceItsDeadlinesWeekHasClosed() {
    Instant mondayMorning = THIS_WEEK.atTime(9, 0).toInstant(ZoneOffset.UTC);
    UUID filter = occurrence("Filter", mondayMorning.minus(Duration.ofHours(15)), alex);
    jdbc.update("UPDATE chore_assignments SET kind_snapshot='AS_NEEDED' WHERE id=?", filter);
    occurrenceService.useClock(Clock.fixed(mondayMorning, ZoneOffset.UTC));
    complete(filter, alex);
    occurrenceService.useClock(
        Clock.fixed(mondayMorning.plus(Duration.ofHours(4)), ZoneOffset.UTC));
    jdbc.update(
        """
            INSERT INTO household_weeks
                (household_id, week_start, closes_at, due_count, done_count, on_time_count,
                 completion_rate, perfect, outcome, house_streak_after, active_members)
            VALUES (?, ?, ?, 0, 0, 0, NULL, FALSE, 'FROZEN', 0, 2)
            """,
        householdId,
        THIS_WEEK.minusWeeks(1),
        THIS_WEEK.atTime(12, 0).atOffset(ZoneOffset.UTC));

    assertThat(view(filter, alex).actions().canUndo()).isFalse();
    assertThatThrownBy(() -> uncomplete(filter, alex))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage(OccurrenceService.UNDO_WEEK_CLOSED);
  }

  @Test
  void undoIsRefusedOnceTheWeekItCountsForHasClosed() {
    UUID dishes = occurrence("Dishes", NOW.plus(Duration.ofHours(3)), alex);
    complete(dishes, alex);
    jdbc.update(
        """
            INSERT INTO household_weeks
                (household_id, week_start, closes_at, due_count, done_count, on_time_count,
                 completion_rate, perfect, outcome, house_streak_after, active_members)
            VALUES (?, ?, ?, 1, 1, 1, 1.0, TRUE, 'MET', 1, 2)
            """,
        householdId,
        THIS_WEEK,
        THIS_WEEK.plusDays(7).atTime(12, 0).atOffset(ZoneOffset.UTC));

    // Not offered either, though it is still the same day.
    assertThat(view(dishes, alex).actions().canUndo()).isFalse();
    assertThatThrownBy(() -> uncomplete(dishes, alex))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage(OccurrenceService.UNDO_WEEK_CLOSED);
    assertThat(points(alex)).isEqualTo(20);
  }

  @Test
  void undoIsIdempotentAndSafeUnderConcurrentPresses() throws Exception {
    UUID dishes = occurrence("Dishes", NOW.plus(Duration.ofHours(3)), alex);
    complete(dishes, alex);

    ExecutorService pool = Executors.newFixedThreadPool(4);
    List<Future<AssignmentResponse>> runs = new ArrayList<>();
    try {
      CountDownLatch start = new CountDownLatch(1);
      for (int i = 0; i < 4; i++) {
        runs.add(
            pool.submit(
                () -> {
                  start.await();
                  return uncomplete(dishes, alex);
                }));
      }
      start.countDown();
      for (Future<AssignmentResponse> run : runs) {
        assertThat(run.get(30, TimeUnit.SECONDS).status()).isEqualTo("PENDING");
      }
    } finally {
      runs.forEach(run -> run.cancel(true));
      pool.shutdownNow();
      assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
    }

    assertThat(column(dishes, "status")).isEqualTo("PENDING");
    assertThat(points(alex)).isZero();
    // A later press answers with the chore as it is.
    assertThat(uncomplete(dishes, alex).status()).isEqualTo("PENDING");
  }

  @Test
  void aMedalSyncWaitsForAReconcileOfTheSameUserToFinish() throws Exception {
    // The race the lock closes: a sync that read crossings before an undo committed must not
    // write them after the reconcile that follows the undo has run. Holding reconcile's
    // transaction open, a sync of the same user has to wait for it.
    TransactionTemplate tx = new TransactionTemplate(transactionManager);
    CountDownLatch reconciled = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> reconcile =
          pool.submit(
              () ->
                  tx.executeWithoutResult(
                      status -> {
                        badgeService.reconcile(bea, householdId);
                        reconciled.countDown();
                        try {
                          release.await(30, TimeUnit.SECONDS);
                        } catch (InterruptedException exception) {
                          Thread.currentThread().interrupt();
                        }
                      }));
      assertThat(reconciled.await(30, TimeUnit.SECONDS)).isTrue();
      Future<Integer> sync = pool.submit(() -> tx.execute(status -> badgeService.sync(bea)));

      assertThatThrownBy(() -> sync.get(1, TimeUnit.SECONDS)).isInstanceOf(TimeoutException.class);
      release.countDown();
      reconcile.get(30, TimeUnit.SECONDS);
      assertThat(sync.get(30, TimeUnit.SECONDS)).isZero();
    } finally {
      release.countDown();
      pool.shutdownNow();
      assertThat(pool.awaitTermination(30, TimeUnit.SECONDS)).isTrue();
    }
  }

  // ---- Remind ----------------------------------------------------------------------------------

  @Test
  void remindingAHousemateIsLimitedToOncePerTwoHoursPerChore() {
    UUID laundry = occurrence("Laundry", NOW.minus(Duration.ofHours(1)), alex);
    UUID own = occurrence("Dishes", NOW.minus(Duration.ofHours(1)), bea);
    assertThatThrownBy(() -> flag(own, bea))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage(OccurrenceService.REMIND_YOUR_OWN);

    AssignmentResponse reminded = flag(laundry, bea);
    assertThat(reminded.flag()).isNotNull();
    assertThat(reminded.flag().byUserId()).isEqualTo(bea);
    // The deadline stays put (only a When needed chore is brought forward).
    assertThat(reminded.dueAt()).isEqualTo(NOW.minus(Duration.ofHours(1)).atOffset(ZoneOffset.UTC));
    assertThat(
            jdbc.queryForObject(
                """
                    SELECT COUNT(*) FROM notifications n
                    JOIN notification_events e ON e.id=n.event_id
                    WHERE e.event_type='CHORE_NEEDS_DOING' AND n.recipient_user_id=?
                      AND n.reference_id=?
                    """,
                Integer.class,
                alex,
                laundry))
        .isPositive();

    assertThatThrownBy(() -> flag(laundry, bea)).isInstanceOf(DuplicateResourceException.class);

    // Two hours later it can be sent again.
    jdbc.update(
        "UPDATE chore_assignments SET flagged_at=flagged_at - INTERVAL '2 hours 1 minute' "
            + "WHERE id=?",
        laundry);
    assertThat(flag(laundry, bea).flag()).isNotNull();
  }

  @Test
  void needsDoingOnASharedChoreNotifiesEveryAssigneeButTheSender() {
    UUID bathroom = occurrence("Clean bathroom", NOW.minus(Duration.ofHours(1)), alex);
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id) "
            + "VALUES (?, ?, ?)",
        householdId,
        bathroom,
        cal);
    // An assignee has nobody to remind: it is theirs too.
    assertThatThrownBy(() -> flag(bathroom, cal))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage(OccurrenceService.REMIND_YOUR_OWN);
    assertThat(view(bathroom, bea).actions().canFlag()).isTrue();

    AssignmentResponse reminded = flag(bathroom, bea);

    assertThat(reminded.flag().byUserId()).isEqualTo(bea);
    assertThat(needsDoingRecipients(bathroom)).containsExactlyInAnyOrder(alex, cal);
    // One press is one reminder for the chore: the same two-hour limit for everyone.
    assertThatThrownBy(() -> flag(bathroom, bea)).isInstanceOf(DuplicateResourceException.class);
    assertThat(needsDoingRecipients(bathroom)).containsExactlyInAnyOrder(alex, cal);
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private AssignmentResponse complete(UUID occurrence, UUID user) {
    return occurrenceService.complete(householdId, occurrence, auth(user));
  }

  private AssignmentResponse uncomplete(UUID occurrence, UUID user) {
    return occurrenceService.uncomplete(householdId, occurrence, auth(user));
  }

  private AssignmentResponse flag(UUID occurrence, UUID user) {
    return occurrenceService.flag(householdId, occurrence, auth(user));
  }

  private List<UUID> needsDoingRecipients(UUID occurrence) {
    return jdbc.queryForList(
        """
            SELECT n.recipient_user_id FROM notifications n
            JOIN notification_events e ON e.id=n.event_id
            WHERE e.event_type='CHORE_NEEDS_DOING' AND n.reference_id=?
            """,
        UUID.class,
        occurrence);
  }

  /** A When needed job for Alex and Bea; its open copy, Alex's turn first. */
  private UUID job(String title) {
    UUID chore =
        choreService
            .createChore(
                householdId,
                new ChoreRequest(
                    title,
                    null,
                    null,
                    null,
                    2,
                    null,
                    false,
                    new ChoreScheduleRequest(
                        null,
                        null,
                        null,
                        null,
                        LocalTime.of(20, 0),
                        AssignmentStrategy.ROUND_ROBIN,
                        null,
                        List.of(alex, bea),
                        1,
                        ScheduleKind.AS_NEEDED,
                        null,
                        null,
                        true,
                        2),
                    List.of()),
                auth(alex))
            .id();
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=? AND status='PENDING'",
        UUID.class,
        chore);
  }

  private AssignmentResponse view(UUID occurrence, UUID user) {
    return occurrenceService.occurrence(householdId, occurrence, auth(user));
  }

  private String column(UUID occurrence, String name) {
    return column(occurrence, name, "chore_assignments");
  }

  private String column(UUID id, String name, String table) {
    return jdbc.queryForObject(
        "SELECT " + name + "::text FROM " + table + " WHERE id=?", String.class, id);
  }

  private int points(UUID user) {
    Integer sum =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(points), 0) FROM progress_events WHERE user_id=?",
            Integer.class,
            user);
    return sum == null ? 0 : sum;
  }

  private List<Integer> tiers(UUID user, String badge) {
    return jdbc.queryForList(
        "SELECT tier FROM badge_awards WHERE user_id=? AND badge_key=? ORDER BY tier",
        Integer.class,
        user,
        badge);
  }

  private int thanksCount() {
    Integer count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM thanks WHERE household_id=?", Integer.class, householdId);
    return count == null ? 0 : count;
  }

  private UUID quest(UUID user, String type, int target, int reward) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO quests
                (id, household_id, user_id, week_start, quest_type, target, reward, title, rule,
                 reason, status)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'Do the thing', 'Because.', 'ACTIVE')
            """,
        id,
        householdId,
        user,
        THIS_WEEK,
        type,
        target,
        reward,
        type + " quest");
    return id;
  }

  private UUID occurrence(String title, Instant due, UUID assignee) {
    OffsetDateTime dueAt = due.atOffset(ZoneOffset.UTC);
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id) "
            + "VALUES (?, ?, ?, 2, ?)",
        chore,
        householdId,
        title,
        alex);
    UUID occurrence = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
                 due_at, status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 'NORMAL', 2)
            """,
        occurrence,
        householdId,
        chore,
        assignee,
        dueAt.toLocalDate(),
        dueAt.toLocalDate(),
        dueAt,
        title);
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id) "
            + "VALUES (?, ?, ?)",
        householdId,
        occurrence,
        assignee);
    return occurrence;
  }

  private UUID createUser(String label) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "undo-" + label + "-" + id + "@example.test",
        passwordEncoder.encode(PASSWORD),
        label);
    return id;
  }

  private void addMember(UUID userId, String role) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, ?, 'ACTIVE', ?)
            """,
        householdId,
        userId,
        role,
        NOW.minusSeconds(86400L * 90).atOffset(ZoneOffset.UTC));
  }

  private Authentication auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
