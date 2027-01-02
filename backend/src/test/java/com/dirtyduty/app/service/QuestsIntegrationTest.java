package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.progress.ProgressMomentsResponse;
import com.dirtyduty.app.dto.progress.ProgressQuestsResponse;
import com.dirtyduty.app.dto.progress.ProgressRecapResponse;
import com.dirtyduty.app.dto.progress.ThanksRequest;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.BadgeService;
import com.dirtyduty.app.progress.MonthSnapshotReader;
import com.dirtyduty.app.progress.ProgressMomentsService;
import com.dirtyduty.app.progress.ProgressScoringService;
import com.dirtyduty.app.progress.ProgressService;
import com.dirtyduty.app.progress.ProgressStoriesService;
import com.dirtyduty.app.progress.QuestService;
import com.dirtyduty.app.progress.ThanksService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.Consumer;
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
import org.springframework.transaction.ConfigurableTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionExecution;
import org.springframework.transaction.TransactionExecutionListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Weekly quests end to end. The clock is pinned to Wednesday Nov 25 2026 15:00 UTC: the open week
 * is Nov 23 and last week (Nov 16) closed on Monday Nov 23 at noon.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.chores.generation.enabled=false",
      "app.progress.week-close.enabled=false"
    })
class QuestsIntegrationTest {
  private static final String PASSWORD = "quests-test-pw-1";
  private static final Instant NOW = Instant.parse("2026-11-25T15:00:00Z");
  private static final LocalDate THIS_WEEK = LocalDate.parse("2026-11-23");
  private static final LocalDate LAST_WEEK = LocalDate.parse("2026-11-16");

  /** What the services' clock says; a test may move it. */
  private static final AtomicReference<Instant> TIME = new AtomicReference<>(NOW);

  @TestConfiguration
  static class SetClock {
    @Bean
    @Primary
    Clock setClock() {
      return new Clock() {
        @Override
        public ZoneId getZone() {
          return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return Clock.fixed(instant(), zone);
        }

        @Override
        public Instant instant() {
          return TIME.get();
        }
      };
    }
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private QuestService questService;
  @Autowired private ProgressScoringService scoringService;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private ThanksService thanksService;
  @Autowired private ProgressService progressService;
  @Autowired private ProgressMomentsService momentsService;
  @Autowired private ProgressStoriesService storiesService;
  @Autowired private BadgeService badgeService;
  @Autowired private MonthSnapshotReader monthSnapshots;
  @Autowired private PasswordEncoder passwordEncoder;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID alex;
  private UUID bea;

  @BeforeEach
  void setUp() {
    occurrenceService.useClock(Clock.fixed(NOW, ZoneOffset.UTC));
    alex = createUser("Alex");
    bea = createUser("Bea");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled) "
            + "VALUES (?, 'Quest home', 'UTC', ?, TRUE)",
        householdId,
        alex);
    addMember(alex, "OWNER");
    addMember(bea, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    TIME.set(NOW);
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
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM household_weeks WHERE household_id=?", householdId);
    // Memberships cascade to the ledger, weekly results and member_progress; the household to
    // quests.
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

  @Test
  void lazyGenerationMakesOneSetOfQuestsUnderConcurrentFirstReads() throws Exception {
    occurrence("Wash the dishes", at(1, 18), alex);
    occurrence("Vacuum the floor", at(2, 18), alex);
    occurrence("Take out the trash", at(3, 18), alex);
    occurrence("Clean the bathroom", at(4, 18), alex);
    occurrence("Water plants", at(2, 9), bea);

    ExecutorService pool = Executors.newFixedThreadPool(6);
    CountDownLatch start = new CountDownLatch(1);
    List<Future<?>> runs = new ArrayList<>();
    for (int i = 0; i < 6; i++) {
      runs.add(
          pool.submit(
              () -> {
                start.await();
                questService.ensureQuietly(householdId, alex);
                return null;
              }));
    }
    start.countDown();
    for (Future<?> run : runs) {
      run.get();
    }
    pool.shutdown();

    List<String> types =
        jdbc.queryForList(
            "SELECT quest_type FROM quests WHERE household_id=? AND user_id=? AND week_start=?",
            String.class,
            householdId,
            alex,
            THIS_WEEK);
    // 4 chores → 2 quests, never the same type twice.
    assertThat(types).hasSize(2).doesNotHaveDuplicates();

    ProgressQuestsResponse card = questService.quests(householdId, auth(alex));
    assertThat(card.week()).isEqualTo(THIS_WEEK);
    assertThat(card.quests()).hasSize(2);
    assertThat(card.summary().total()).isEqualTo(2);
    assertThat(card.summary().done()).isZero();
    assertThat(card.nudge()).isNotNull();
    assertThat(card.medal().name()).isEqualTo("Go-Getter");
    assertThat(card.medal().target()).isEqualTo(5);
  }

  @Test
  void aCompletionAdvancesTheQuestWhichPaysOnceAndOnlyTowardTheLevel() {
    UUID first = occurrence("Wash the dishes", at(1, 18), alex);
    UUID second = occurrence("Fold laundry", at(2, 18), alex);
    UUID quest = quest(alex, THIS_WEEK, "CLEAN_SWEEP", 2, 20, "ACTIVE");

    occurrenceService.complete(householdId, first, auth(alex));
    ProgressQuestsResponse.Quest halfway = only(questService.quests(householdId, auth(alex)));
    assertThat(halfway.progress()).isEqualTo(1);
    assertThat(halfway.status()).isEqualTo("ACTIVE");

    occurrenceService.complete(householdId, second, auth(alex));
    assertThat(status(quest)).isEqualTo("DONE");
    questService.settleQuietly(householdId, alex);
    assertThat(
            jdbc.queryForList(
                "SELECT points FROM progress_events WHERE source_type='QUEST' AND source_id=?",
                Integer.class,
                quest))
        .containsExactly(20);
    ProgressQuestsResponse card = questService.quests(householdId, auth(alex));
    assertThat(card.summary().pointsEarned()).isEqualTo(20);
    assertThat(card.nudge()).isNull();

    // Two on-time effort-2 chores: 40 points this week and in the ranking; the quest's 20 only
    // in the total.
    var me = progressService.me(householdId, auth(alex));
    assertThat(me.totalPoints()).isEqualTo(60);
    assertThat(me.thisWeek().points()).isEqualTo(40);
    var ranking = progressService.household(householdId, auth(alex)).ranking();
    assertThat(
            ranking.stream()
                .filter(r -> r.userId().equals(alex))
                .findFirst()
                .orElseThrow()
                .points())
        .isEqualTo(40);
    assertThat(
            monthSnapshots.read(householdId, ZoneOffset.UTC, LocalDate.parse("2026-11-01")).stream()
                .filter(m -> m.userId().equals(alex))
                .findFirst()
                .orElseThrow()
                .points())
        .isEqualTo(40);
  }

  @Test
  void thankingAHousemateAdvancesSpreadTheThanks() {
    UUID completion = completion("Clean the bathroom", bea, NOW.minusSeconds(7200));
    UUID quest = quest(alex, THIS_WEEK, "THANKS", 1, 10, "ACTIVE");

    thanksService.send(
        householdId, auth(alex), new ThanksRequest("COMPLETION", completion, "sparkling"));

    assertThat(status(quest)).isEqualTo("DONE");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM progress_events WHERE event_type='QUEST_COMPLETED' "
                    + "AND user_id=?",
                Integer.class,
                alex))
        .isEqualTo(1);
  }

  @Test
  void theCloseExpiresUnfinishedQuestsAndBringsTheNewWeeks() {
    occurrence("Wash the dishes", at(1, 18), alex);
    UUID old = quest(alex, LAST_WEEK, "ROOM_DUTY", 3, 20, "ACTIVE");

    // Its close time has passed, but the household hasn't closed the week yet: a completion the
    // close still credits there could finish it, so it stays open.
    questService.settleQuietly(householdId, alex);
    assertThat(status(old)).isEqualTo("ACTIVE");

    questService.afterWeekClosed(householdId, LAST_WEEK);

    assertThat(status(old)).isEqualTo("EXPIRED");
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM progress_events WHERE household_id=? AND source_type='QUEST'",
                Integer.class,
                householdId))
        .isZero();
    assertThat(
            jdbc.queryForList(
                "SELECT quest_type FROM quests WHERE user_id=? AND week_start=?",
                String.class,
                alex,
                THIS_WEEK))
        .containsExactly("CLEAN_SWEEP");
  }

  @Test
  void finishedQuestsEarnTheQuestMedalAndToastOnceUntilAcked() {
    for (int week = 1; week <= 4; week++) {
      quest(alex, THIS_WEEK.minusWeeks(week), "CLEAN_SWEEP", 1, 20, "DONE");
    }
    UUID fresh = quest(alex, THIS_WEEK, "STEADY", 3, 10, "DONE");

    badgeService.sync(alex);
    assertThat(
            jdbc.queryForObject(
                "SELECT MAX(tier) FROM badge_awards WHERE user_id=? AND badge_key='quests'",
                Integer.class,
                alex))
        .isEqualTo(1);
    ProgressQuestsResponse.Medal medal = questService.quests(householdId, auth(alex)).medal();
    assertThat(medal.earnedTier()).isEqualTo(1);
    assertThat(medal.name()).isEqualTo("On a Mission");
    assertThat(medal.current()).isEqualTo(5);

    List<ProgressMomentsResponse.ProgressMoment> moments =
        momentsService.moments(householdId, auth(alex)).moments();
    assertThat(moments.getFirst()).isInstanceOf(ProgressMomentsResponse.QuestDone.class);
    assertThat(moments.getFirst().key()).isEqualTo("quest:" + fresh);
    assertThat(moments).filteredOn(m -> m.type().equals("QUEST_DONE")).hasSize(1);

    momentsService.ack(householdId, auth(alex), List.of("quest:" + fresh));
    assertThat(
            jdbc.queryForObject(
                "SELECT seen_at IS NOT NULL FROM quests WHERE id=?", Boolean.class, fresh))
        .isTrue();
    assertThat(momentsService.moments(householdId, auth(alex)).moments())
        .noneMatch(m -> m.type().equals("QUEST_DONE"));
  }

  @Test
  void theRecapShowsLastWeeksQuestsAndNothingForAMemberWithout() {
    occurrence("Wash the dishes", at(1, 18), alex);
    houseWeek(LAST_WEEK);
    result(alex, LAST_WEEK);
    result(bea, LAST_WEEK);
    quest(alex, LAST_WEEK, "CLEAN_SWEEP", 2, 20, "DONE");
    quest(alex, LAST_WEEK, "LEND_A_HAND", 1, 30, "EXPIRED");

    ProgressRecapResponse.Quests quests =
        storiesService.recap(householdId, auth(alex)).recap().yourWeek().quests();
    assertThat(quests.done()).isEqualTo(1);
    assertThat(quests.total()).isEqualTo(2);
    assertThat(quests.points()).isEqualTo(20);
    assertThat(quests.results())
        .extracting(ProgressRecapResponse.QuestResult::done)
        .containsExactly(false, true);
    // Generated for the new week by the recap itself (one chore → one quest).
    assertThat(quests.newQuests()).isEqualTo(1);

    assertThat(storiesService.recap(householdId, auth(bea)).recap().yourWeek().quests()).isNull();
  }

  @Test
  void spreadTheThanksAsksOnlyForHousematesWhoCanBeThanked() {
    UUID cam = createUser("Cam");
    addMember(cam, "MEMBER", NOW.minusSeconds(86400L * 90));
    // Three of Alex's chores tonight, under 12 hours away, on one day and in no room: beside the
    // clean sweep only the thanks quest can be offered.
    for (int i = 1; i <= 3; i++) {
      occurrence("Misc item " + i, NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC), alex);
    }
    // Bea finished one two hours ago. Cam's, on Monday, is in this week but its thanks window
    // closed at the end of Tuesday (household time), so it doesn't count.
    completion("Misc item", bea, NOW.minusSeconds(7200));
    completion("Misc item", cam, NOW.minusSeconds(86400L * 2));

    questService.ensureQuietly(householdId, alex);

    // Two housemates, but only Bea can be thanked: one recipient, not two.
    assertThat(
            jdbc.queryForList(
                """
                    SELECT quest_type || ' ' || target || ' ' || rule FROM quests
                    WHERE household_id=? AND user_id=? AND week_start=? ORDER BY quest_type
                    """,
                String.class,
                householdId,
                alex,
                THIS_WEEK))
        .containsExactly(
            "CLEAN_SWEEP 3 Finish every chore you have this week. Ones you hand off or swap away still count.",
            "THANKS 1 Thank a housemate");
  }

  /** A turn somebody missed is unfinished for them, but nobody can take it over any more. */
  @Test
  void lendAHandNeedsAnOpenTurnOfSomeoneElse() {
    for (int i = 1; i <= 3; i++) {
      occurrence("Misc item " + i, NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC), alex);
    }
    UUID missed = occurrence("Misc other", NOW.minusSeconds(86400).atOffset(ZoneOffset.UTC), bea);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", missed);
    questService.ensureQuietly(householdId, alex);
    assertThat(offered(alex)).containsExactly("CLEAN_SWEEP");

    jdbc.update("DELETE FROM quests WHERE household_id=?", householdId);
    occurrence("Misc third", NOW.plusSeconds(86400).atOffset(ZoneOffset.UTC), bea);
    questService.ensureQuietly(householdId, alex);
    assertThat(offered(alex)).contains("LEND_A_HAND");
  }

  private List<String> offered(UUID user) {
    return jdbc.queryForList(
        "SELECT quest_type FROM quests WHERE household_id=? AND user_id=? AND week_start=?",
        String.class,
        householdId,
        user,
        THIS_WEEK);
  }

  @Test
  void theRoomLongestUndoneWinsEvenBeyondThreeMonths() {
    // Alex's three chores tonight: one dish chore and two bathroom ones. Nothing else can be
    // offered (too close to be early, one day, nobody to help or thank).
    occurrence("Wash the dishes", NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC), alex);
    occurrence("Clean the bathroom", NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC), alex);
    occurrence("Scrub the bathroom", NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC), alex);
    completion("Wash the dishes", bea, NOW.minusSeconds(86400L * 100));
    completion("Clean the bathroom", bea, NOW.minusSeconds(86400L * 8));

    questService.ensureQuietly(householdId, alex);

    assertThat(
            jdbc.queryForObject(
                """
                    SELECT params->>'speciality' || ' ' || reason FROM quests
                    WHERE household_id=? AND user_id=? AND quest_type='ROOM_DUTY'
                    """,
                String.class,
                householdId,
                alex))
        .isEqualTo("dishes The dishes haven't been done in 100 days.");
  }

  @Test
  void aMidWeekJoinersCleanSweepCountsOnlyTheChoresItWasMadeFor() {
    UUID cam = createUser("Cam");
    addMember(cam, "MEMBER", THIS_WEEK.atTime(10, 0).toInstant(ZoneOffset.UTC));
    // Cam finished Tuesday's chore before their quests existed; Friday's is still open.
    completion(
        "Wash the dishes", cam, THIS_WEEK.plusDays(1).atTime(9, 0).toInstant(ZoneOffset.UTC));
    UUID friday = occurrence("Fold laundry", at(2, 18), cam);

    questService.ensureQuietly(householdId, cam);

    UUID quest =
        jdbc.queryForObject(
            """
                SELECT id FROM quests
                WHERE household_id=? AND user_id=? AND quest_type='CLEAN_SWEEP'
                  AND params->'occurrences' = jsonb_build_array(?::text)
                """,
            UUID.class,
            householdId,
            cam,
            friday.toString());
    // Tuesday's chore isn't in its set, so it pays nothing yet.
    ProgressQuestsResponse.Quest sweep = only(questService.quests(householdId, auth(cam)));
    assertThat(sweep.target()).isEqualTo(1);
    assertThat(sweep.progress()).isZero();
    assertThat(status(quest)).isEqualTo("ACTIVE");

    occurrenceService.complete(householdId, friday, auth(cam));
    assertThat(status(quest)).isEqualTo("DONE");
  }

  @Test
  void aChoreFinishedWhileGenerationReadsCountsOnceSoTheRoomTargetStaysReachable() {
    // Three of Alex's dish chores tonight; only Dish duty and a clean sweep can be offered.
    UUID first =
        occurrence("Wash the dishes", NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC), alex);
    occurrence("Wash the dishes", NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC), alex);
    occurrence("Clean the bathroom", NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC), alex);
    completion("Wash the dishes", bea, NOW.minusSeconds(86400L * 100));
    // Alex finishes one stamped 30 seconds after generation's "now" (its own clock, a little
    // ahead): it is credited already.
    occurrenceService.useClock(Clock.fixed(NOW.plusSeconds(30), ZoneOffset.UTC));
    occurrenceService.complete(householdId, first, auth(alex));
    occurrenceService.useClock(Clock.fixed(NOW, ZoneOffset.UTC));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM progress_events WHERE user_id=? "
                    + "AND event_type='CHORE_COMPLETED' AND week_start=?",
                Integer.class,
                alex,
                THIS_WEEK))
        .isEqualTo(1);

    // Generation's "now" is before the completion's stamp, yet the chore reads as done.
    questService.ensureQuietly(householdId, alex);

    // One credited and one open dish chore: 2, not 3 (the finished one counted again as open).
    assertThat(
            jdbc.queryForObject(
                """
                    SELECT target || ' ' || rule FROM quests
                    WHERE household_id=? AND user_id=? AND quest_type='ROOM_DUTY'
                    """,
                String.class,
                householdId,
                alex))
        .isEqualTo("2 Do 2 dish chores");
  }

  /** Finished a moment ago, its points still to come: it counts, so the target asks for more. */
  @Test
  void aQuestIsNeverMadeAlreadyReachedByAChoreWithoutItsPointsYet() {
    OffsetDateTime tonight = NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC);
    UUID first = occurrence("Wash the dishes", tonight, alex);
    occurrence("Wash the dishes", tonight, alex);
    occurrence("Clean the bathroom", tonight, alex);
    completion("Wash the dishes", bea, NOW.minusSeconds(86400L * 100));
    done(first, alex, NOW.minusSeconds(60).atOffset(ZoneOffset.UTC));

    questService.ensureQuietly(householdId, alex);
    questService.settleQuietly(householdId, alex);

    assertThat(
            jdbc.queryForObject(
                """
                    SELECT target || ' ' || rule || ' ' || status FROM quests
                    WHERE household_id=? AND user_id=? AND quest_type='ROOM_DUTY'
                    """,
                String.class,
                householdId,
                alex))
        .isEqualTo("2 Do 2 dish chores ACTIVE");
  }

  /** Scored while the quests are being made: they wait for its points and then ask for more. */
  @Test
  void aQuestIsNeverStoredAlreadyReachedByAChoreScoredAtThatMoment() throws Exception {
    finishWhileQuestsAreMade(
        dish -> {
          done(dish, alex, NOW.minusSeconds(60).atOffset(ZoneOffset.UTC));
          scoringService.scoreCompletion(completionOf(dish));
        });
  }

  /** Finished while the quests are being made, its points still to come. */
  @Test
  void aQuestIsNeverStoredAlreadyReachedByAChoreFinishedAtThatMoment() throws Exception {
    finishWhileQuestsAreMade(
        dish -> {
          jdbc.queryForList("SELECT id FROM households WHERE id=? FOR UPDATE", householdId);
          done(dish, alex, NOW.minusSeconds(60).atOffset(ZoneOffset.UTC));
        });
  }

  /** Finishes two dish chores in a transaction that ends once quest making waits for it. */
  private void finishWhileQuestsAreMade(Consumer<UUID> finish) throws Exception {
    OffsetDateTime tonight = NOW.plusSeconds(6 * 3600).atOffset(ZoneOffset.UTC);
    List<UUID> dishes =
        List.of(
            occurrence("Wash the dishes", tonight, alex),
            occurrence("Wash the dishes", tonight, alex));
    for (String title : List.of("Clean the bathroom", "Vacuum the floor", "Water plants")) {
      occurrence(title, tonight, alex);
    }
    completion("Wash the dishes", bea, NOW.minusSeconds(86400L * 100));

    var executor = Executors.newSingleThreadExecutor();
    try {
      Future<?> making =
          new TransactionTemplate(transactionManager)
              .execute(
                  status -> {
                    dishes.forEach(finish);
                    Future<?> generation =
                        executor.submit(() -> questService.ensureQuietly(householdId, alex));
                    // Until it has read everything and wants to store them (or has stored them).
                    for (int i = 0; i < 400; i++) {
                      if (generation.isDone() || someoneWaitsForThisTransaction()) break;
                      LockSupport.parkNanos(50_000_000);
                    }
                    return generation;
                  });
      making.get(20, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
    }

    // Whatever was reached when it was stored would be done as soon as the points are there.
    dishes.forEach(dish -> scoringService.scoreCompletion(completionOf(dish)));
    questService.settleQuietly(householdId, alex);
    assertThat(
            jdbc.queryForList(
                "SELECT status FROM quests WHERE household_id=? AND user_id=?",
                String.class,
                householdId,
                alex))
        .isNotEmpty()
        .containsOnly("ACTIVE");
  }

  /** The week closes while quest making waits for the household: they are the new week's. */
  @Test
  void questsMadeWhileTheWeekClosesAreForTheNewWeek() throws Exception {
    LocalDate nextWeek = THIS_WEEK.plusWeeks(1);
    Instant closes = nextWeek.atTime(12, 0).toInstant(ZoneOffset.UTC);
    for (int day = 0; day < 4; day++) {
      for (LocalDate week : List.of(THIS_WEEK.plusDays(3), nextWeek.plusDays(3))) {
        occurrence(
            List.of("Wash the dishes", "Vacuum the floor", "Water plants", "Fold laundry").get(day),
            week.plusDays(day).atTime(18, 0).atOffset(ZoneOffset.UTC),
            alex);
      }
    }
    TIME.set(closes.minusSeconds(1));

    var manager = (ConfigurableTransactionManager) transactionManager;
    var listenersBefore = new ArrayList<>(manager.getTransactionExecutionListeners());
    AtomicReference<Thread> worker = new AtomicReference<>();
    AtomicReference<Integer> workerPid = new AtomicReference<>();
    manager.addListener(
        new TransactionExecutionListener() {
          @Override
          public void afterBegin(TransactionExecution transaction, Throwable failure) {
            if (failure == null && Thread.currentThread() == worker.get()) {
              workerPid.set(jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class));
            }
          }
        });
    var executor = Executors.newSingleThreadExecutor();
    try {
      Future<?> making =
          new TransactionTemplate(transactionManager)
              .execute(
                  status -> {
                    jdbc.queryForList(
                        "SELECT id FROM households WHERE id=? FOR UPDATE", householdId);
                    Future<?> generation =
                        executor.submit(
                            () -> {
                              worker.set(Thread.currentThread());
                              questService.ensureQuietly(householdId, alex);
                            });
                    for (int i = 0; i < 400; i++) {
                      if (generation.isDone() || waitsForThisTransaction(workerPid.get())) break;
                      LockSupport.parkNanos(50_000_000);
                    }
                    assertThat(waitsForThisTransaction(workerPid.get())).isTrue();
                    TIME.set(closes);
                    return generation;
                  });
      making.get(20, TimeUnit.SECONDS);
    } finally {
      executor.shutdownNow();
      manager.setTransactionExecutionListeners(listenersBefore);
    }

    assertThat(
            jdbc.queryForList(
                "SELECT DISTINCT week_start FROM quests WHERE household_id=? AND user_id=?",
                LocalDate.class,
                householdId,
                alex))
        .containsExactly(nextWeek);
  }

  private UUID completionOf(UUID occurrence) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_completions WHERE assignment_id=?", UUID.class, occurrence);
  }

  /** Only whoever needs a row that the caller's own transaction holds. */
  private boolean someoneWaitsForThisTransaction() {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS (SELECT 1 FROM pg_stat_activity a
                    WHERE a.datname=current_database()
                      AND pg_backend_pid() = ANY (pg_blocking_pids(a.pid)))
                """,
            Boolean.class));
  }

  /** That database process, and no other, needs a row that the caller's own transaction holds. */
  private boolean waitsForThisTransaction(Integer pid) {
    return pid != null
        && Boolean.TRUE.equals(
            jdbc.queryForObject(
                "SELECT pg_backend_pid() = ANY (pg_blocking_pids(?))", Boolean.class, pid));
  }

  @Test
  void skippingACleanSweepChoreLowersItsTargetAndTheRestFinishIt() {
    UUID first = occurrence("Wash the dishes", at(1, 18), alex);
    UUID second = occurrence("Fold laundry", at(2, 18), alex);
    UUID third = occurrence("Water plants", at(3, 18), alex);
    UUID quest = sweep(alex, 20, first, second, third);

    occurrenceService.skip(householdId, third, auth(alex));
    ProgressQuestsResponse.Quest lowered = only(questService.quests(householdId, auth(alex)));
    assertThat(lowered.target()).isEqualTo(2);
    assertThat(lowered.progress()).isZero();

    occurrenceService.complete(householdId, first, auth(alex));
    ProgressQuestsResponse.Quest halfway = only(questService.quests(householdId, auth(alex)));
    assertThat(halfway.progress()).isEqualTo(1);
    assertThat(halfway.target()).isEqualTo(2);
    assertThat(status(quest)).isEqualTo("ACTIVE");

    occurrenceService.complete(householdId, second, auth(alex));
    assertThat(status(quest)).isEqualTo("DONE");
    ProgressQuestsResponse.Quest done = only(questService.quests(householdId, auth(alex)));
    assertThat(done.target()).isEqualTo(2);
    assertThat(done.progress()).isEqualTo(2);
    assertThat(questPoints(quest)).containsExactly(20);
  }

  @Test
  void aCleanSweepWithEveryChoreSkippedExpiresAtTheCloseWithoutAReward() {
    UUID first = occurrence("Wash the dishes", at(1, 18), alex);
    UUID second = occurrence("Fold laundry", at(2, 18), alex);
    UUID quest = sweep(alex, 20, first, second);

    occurrenceService.skip(householdId, first, auth(alex));
    occurrenceService.skip(householdId, second, auth(alex));

    // Nothing left to do: it never completes, and stays open while a skip can still be undone.
    ProgressQuestsResponse card = questService.quests(householdId, auth(alex));
    assertThat(status(quest)).isEqualTo("ACTIVE");
    assertThat(card.summary().pointsEarned()).isZero();
    assertThat(card.nudge()).isNull();

    // The close expires it unearned.
    questService.afterWeekClosed(householdId, THIS_WEEK);
    assertThat(status(quest)).isEqualTo("EXPIRED");
    assertThat(questPoints(quest)).isEmpty();
  }

  @Test
  void aCleanSweepChoreSomeoneElseFinishedLateWhileTheOwnerWasAwayDoesNotCountAgainstThem() {
    // Both due Tuesday 18:00; the second is shared with Bea and Alex is away that day.
    UUID first = occurrence("Wash the dishes", at(-1, 18), alex);
    UUID second = occurrence("Fold laundry", at(-1, 18), alex);
    addAssignee(second, bea);
    away(alex, THIS_WEEK.plusDays(1));
    UUID quest = sweep(alex, 20, first, second);

    done(first, alex, at(-1, 12));
    done(second, bea, at(0, 10)); // late, credited to Bea alone

    questService.quests(householdId, auth(alex));
    assertThat(status(quest)).isEqualTo("DONE");
    assertThat(questPoints(quest)).containsExactly(20);
  }

  @Test
  void aCleanSweepChoreReassignedAwayAndFinishedLateDoesNotCountAgainstTheOwner() {
    UUID first = occurrence("Wash the dishes", at(-1, 18), alex);
    UUID second = occurrence("Fold laundry", at(-1, 18), alex);
    UUID quest = sweep(alex, 20, first, second);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", second);
    addAssignee(second, bea);

    done(first, alex, at(-1, 12));
    done(second, bea, at(0, 10));

    questService.quests(householdId, auth(alex));
    assertThat(status(quest)).isEqualTo("DONE");
    assertThat(questPoints(quest)).containsExactly(20);
  }

  /** A2 item 9: a chore handed off by its owner still counts against their sweep. */
  @Test
  void aCleanSweepChoreTheOwnerHandedOffStillCountsAgainstThem() {
    UUID first = occurrence("Wash the dishes", at(-1, 18), alex);
    UUID second = occurrence("Fold laundry", at(-1, 18), alex);
    UUID quest = sweep(alex, 20, first, second);
    handedOver("HANDOFF", alex, second, null, bea);

    done(first, alex, at(-1, 12));
    done(second, bea, at(-1, 14)); // on time, by the person who took it

    ProgressQuestsResponse.Quest card = only(questService.quests(householdId, auth(alex)));
    assertThat(status(quest)).isEqualTo("ACTIVE");
    assertThat(card.target()).isEqualTo(2);
    assertThat(card.progress()).isEqualTo(1);
    assertThat(questPoints(quest)).isEmpty();
  }

  /**
   * A2 item 9: handed off, then handed back to them and done on time by someone else, a chore is
   * neutral for its owner by the credit rules, yet they still gave it away, so it blocks the sweep.
   */
  @Test
  void aCleanSweepChoreHandedOffAndBackStillCountsAgainstTheOwner() {
    UUID first = occurrence("Wash the dishes", at(-1, 18), alex);
    UUID second = occurrence("Fold laundry", at(-1, 18), alex);
    UUID quest = sweep(alex, 20, first, second);
    handedOver("HANDOFF", alex, second, null, bea);
    handedOver("HANDOFF", bea, second, null, alex);

    done(first, alex, at(-1, 12));
    done(second, bea, at(-1, 14)); // on time, but Alex is on it and not credited: NEUTRAL

    ProgressQuestsResponse.Quest card = only(questService.quests(householdId, auth(alex)));
    assertThat(card.target()).isEqualTo(2);
    assertThat(card.progress()).isEqualTo(1);
    assertThat(status(quest)).isEqualTo("ACTIVE");
    assertThat(questPoints(quest)).isEmpty();
  }

  /** A2 item 9: both sides of a swap gave a chore away themselves. */
  @Test
  void aCleanSweepChoreSwappedAwayCountsAgainstWhoeverGaveIt() {
    UUID alexs = occurrence("Wash the dishes", at(-1, 18), alex);
    UUID beas = occurrence("Fold laundry", at(-1, 18), bea);
    UUID alexSweep = sweep(alex, 20, alexs);
    UUID beaSweep = sweep(bea, 20, beas);
    // Bea asked; Alex accepted: Alex now has Fold laundry, Bea has Wash the dishes.
    handedOver("SWAP", bea, beas, alexs, alex);

    done(alexs, bea, at(-1, 12));
    done(beas, alex, at(-1, 12));

    questService.quests(householdId, auth(alex));
    questService.quests(householdId, auth(bea));
    assertThat(status(alexSweep)).isEqualTo("ACTIVE");
    assertThat(status(beaSweep)).isEqualTo("ACTIVE");
  }

  /**
   * A2.2: deleting the other side of a swap deletes the request with it, yet the chore Alex gave
   * away still blocks his sweep.
   */
  @Test
  void aCleanSweepChoreSwappedAwayStillCountsAfterTheOtherSideIsDeleted() {
    UUID alexs = occurrence("Wash the dishes", at(-1, 18), alex);
    UUID beas = occurrence("Fold laundry", at(-1, 18), bea);
    UUID alexSweep = sweep(alex, 20, alexs);
    handedOver("SWAP", bea, beas, alexs, alex);
    done(alexs, bea, at(-1, 12)); // on time, by the person Alex gave it to

    jdbc.update("DELETE FROM chore_assignments WHERE id=?", beas);
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_requests WHERE household_id=?",
                Integer.class,
                householdId))
        .isZero();

    ProgressQuestsResponse.Quest card = only(questService.quests(householdId, auth(alex)));
    assertThat(card.target()).isEqualTo(1);
    assertThat(card.progress()).isZero();
    assertThat(status(alexSweep)).isEqualTo("ACTIVE");
    assertThat(questPoints(alexSweep)).isEmpty();
  }

  /** A2 item 9: reassigned by an admin, or covered while away, stays neutral (no request). */
  @Test
  void aCleanSweepChoreReassignedOrCoveredWhileAwayFinishesTheSweepOnTime() {
    UUID first = occurrence("Wash the dishes", at(-1, 18), alex);
    UUID reassigned = occurrence("Fold laundry", at(-1, 18), alex);
    UUID covered = occurrence("Water plants", at(-1, 18), alex);
    UUID quest = sweep(alex, 20, first, reassigned, covered);
    for (UUID gone : List.of(reassigned, covered)) {
      jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", gone);
      addAssignee(gone, bea);
    }
    away(alex, THIS_WEEK.plusDays(1));

    done(first, alex, at(-1, 12));

    ProgressQuestsResponse.Quest card = only(questService.quests(householdId, auth(alex)));
    assertThat(card.target()).isEqualTo(1);
    assertThat(status(quest)).isEqualTo("DONE");
    assertThat(questPoints(quest)).containsExactly(20);
  }

  @Test
  void aCleanSweepChoreSomeoneElseFinishedLateIsStillMissedForAPresentAssignee() {
    UUID first = occurrence("Wash the dishes", at(-1, 18), alex);
    UUID second = occurrence("Fold laundry", at(-1, 18), alex);
    addAssignee(second, bea);
    UUID quest = sweep(alex, 20, first, second);

    done(first, alex, at(-1, 12));
    done(second, bea, at(0, 10));

    ProgressQuestsResponse.Quest card = only(questService.quests(householdId, auth(alex)));
    assertThat(status(quest)).isEqualTo("ACTIVE");
    assertThat(card.target()).isEqualTo(2);
    assertThat(card.progress()).isEqualTo(1);
    assertThat(questPoints(quest)).isEmpty();
  }

  @Test
  void questsAreNotFoundWhileProgressIsOffAndForbiddenToOutsiders() {
    UUID outsider = createUser("Out");
    assertThatThrownBy(() -> questService.quests(householdId, auth(outsider)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    jdbc.update("UPDATE households SET progress_enabled=FALSE WHERE id=?", householdId);
    assertThatThrownBy(() -> questService.quests(householdId, auth(alex)))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  // ---- Helpers -------------------------------------------------------------------------------

  private static ProgressQuestsResponse.Quest only(ProgressQuestsResponse card) {
    assertThat(card.quests()).hasSize(1);
    return card.quests().getFirst();
  }

  /** Wednesday plus {@code days}, at {@code hour}:00 UTC. */
  private static OffsetDateTime at(int days, int hour) {
    return THIS_WEEK.plusDays(2 + days).atTime(hour, 0).atOffset(ZoneOffset.UTC);
  }

  private String status(UUID quest) {
    return jdbc.queryForObject("SELECT status FROM quests WHERE id=?", String.class, quest);
  }

  private UUID quest(
      UUID user, LocalDate week, String type, int target, int reward, String status) {
    UUID id = UUID.randomUUID();
    boolean done = "DONE".equals(status);
    jdbc.update(
        """
            INSERT INTO quests
                (id, household_id, user_id, week_start, quest_type, target, reward, title, rule,
                 reason, status, completed_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'Do the thing', 'Because.', ?, ?)
            """,
        id,
        householdId,
        user,
        week,
        type,
        target,
        reward,
        type + " quest",
        status,
        done ? week.plusDays(2).atTime(10, 0).atOffset(ZoneOffset.UTC) : null);
    return id;
  }

  /** An ACTIVE clean sweep over exactly these chores. */
  private UUID sweep(UUID user, int reward, UUID... occurrences) {
    UUID id = quest(user, THIS_WEEK, "CLEAN_SWEEP", occurrences.length, reward, "ACTIVE");
    jdbc.update(
        "UPDATE quests SET params=jsonb_build_object('occurrences', to_jsonb(CAST(? AS uuid[]))) "
            + "WHERE id=?",
        "{" + String.join(",", List.of(occurrences).stream().map(UUID::toString).toList()) + "}",
        id);
    return id;
  }

  private List<Integer> questPoints(UUID quest) {
    return jdbc.queryForList(
        "SELECT points FROM progress_events WHERE source_type='QUEST' AND source_id=?",
        Integer.class,
        quest);
  }

  private UUID occurrence(String title, OffsetDateTime dueAt, UUID assignee) {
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

  private void addAssignee(UUID occurrence, UUID user) {
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id) "
            + "VALUES (?, ?, ?)",
        householdId,
        occurrence,
        user);
  }

  /**
   * An accepted hand-off or swap, as ChoreRequestService records it: {@code requester} gives {@code
   * occurrence} to {@code accepter}; a swap also gives {@code swapOccurrence} the other way.
   */
  private void handedOver(
      String type, UUID requester, UUID occurrence, UUID swapOccurrence, UUID accepter) {
    jdbc.update(
        """
            INSERT INTO chore_requests
                (household_id, type, status, requester_user_id, target_user_id, occurrence_id,
                 swap_occurrence_id, occurrence_day, occurrence_people, swap_day, swap_people,
                 expires_at, created_at, resolved_at, resolved_by_user_id)
            VALUES (?, ?, 'ACCEPTED', ?, ?, ?, ?, ?, CAST(? AS uuid[]), ?, CAST(? AS uuid[]),
                    ?, ?, ?, ?)
            """,
        householdId,
        type,
        requester,
        accepter,
        occurrence,
        swapOccurrence,
        THIS_WEEK.plusDays(1),
        "{" + requester + "}",
        swapOccurrence == null ? null : THIS_WEEK.plusDays(1),
        swapOccurrence == null ? null : "{" + accepter + "}",
        at(-1, 18),
        at(-2, 9),
        at(-2, 10),
        accepter);
    // The give-aways accept records with it, kept per occurrence.
    gaveAway(occurrence, requester);
    move(occurrence, requester, accepter);
    if (swapOccurrence != null) {
      gaveAway(swapOccurrence, accepter);
      move(swapOccurrence, accepter, requester);
    }
  }

  private void gaveAway(UUID occurrence, UUID user) {
    jdbc.update(
        "INSERT INTO occurrence_give_aways (occurrence_id, household_id, user_id, given_at)"
            + " VALUES (?, ?, ?, ?) ON CONFLICT DO NOTHING",
        occurrence,
        householdId,
        user,
        at(-2, 10));
  }

  private void move(UUID occurrence, UUID from, UUID to) {
    jdbc.update(
        "DELETE FROM chore_assignment_assignees WHERE assignment_id=? AND user_id=?",
        occurrence,
        from);
    addAssignee(occurrence, to);
    jdbc.update("UPDATE chore_assignments SET assigned_to_user_id=? WHERE id=?", to, occurrence);
  }

  private void away(UUID user, LocalDate day) {
    jdbc.update(
        "INSERT INTO member_away_periods (household_id, user_id, starts_on, ends_on) "
            + "VALUES (?, ?, ?, ?)",
        householdId,
        user,
        day,
        day);
  }

  /** Completes {@code occurrence} at {@code when}, credited to {@code by} alone. */
  private void done(UUID occurrence, UUID by, OffsetDateTime when) {
    UUID completion = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chore_completions (id, household_id, assignment_id, completed_by_user_id, "
            + "completed_at, effort_points) VALUES (?, ?, ?, ?, ?, 2)",
        completion,
        householdId,
        occurrence,
        by,
        when);
    jdbc.update(
        "INSERT INTO completion_credits (completion_id, household_id, user_id, created_at)"
            + " VALUES (?, ?, ?, ?)",
        completion,
        householdId,
        by,
        when);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", occurrence);
  }

  /** A chore already finished by {@code by} at {@code at}; returns the completion id. */
  private UUID completion(String title, UUID by, Instant at) {
    OffsetDateTime when = at.atOffset(ZoneOffset.UTC);
    UUID occurrence = occurrence(title, when.plusHours(1), by);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", occurrence);
    UUID completion = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chore_completions (id, household_id, assignment_id, completed_by_user_id, "
            + "completed_at, effort_points) VALUES (?, ?, ?, ?, ?, 2)",
        completion,
        householdId,
        occurrence,
        by,
        when);
    TestCompletionCredits.creditCompleters(jdbc, householdId);
    return completion;
  }

  private void houseWeek(LocalDate weekStart) {
    jdbc.update(
        """
            INSERT INTO household_weeks
                (household_id, week_start, closes_at, due_count, done_count, on_time_count,
                 completion_rate, perfect, outcome, house_streak_after, active_members)
            VALUES (?, ?, ?, 4, 4, 4, 1.0, TRUE, 'MET', 1, 2)
            """,
        householdId,
        weekStart,
        weekStart.plusDays(7).atTime(12, 0).atOffset(ZoneOffset.UTC));
  }

  private void result(UUID user, LocalDate weekStart) {
    jdbc.update(
        """
            INSERT INTO weekly_results
                (household_id, user_id, week_start, counted, done, on_time, unfinished, outcome,
                 points, rank, on_time_rate, streak_after, shields_after)
            VALUES (?, ?, ?, 2, 2, 2, 0, 'CLEAN', 40, ?, 1.0, 1, 0)
            """,
        householdId,
        user,
        weekStart,
        user.equals(alex) ? 1 : 2);
  }

  private UUID createUser(String label) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "quests-" + label + "-" + id + "@example.test",
        passwordEncoder.encode(PASSWORD),
        label);
    return id;
  }

  private void addMember(UUID userId, String role) {
    addMember(userId, role, NOW.minusSeconds(86400L * 90));
  }

  private void addMember(UUID userId, String role, Instant joinedAt) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, ?, 'ACTIVE', ?)
            """,
        householdId,
        userId,
        role,
        joinedAt.atOffset(ZoneOffset.UTC));
  }

  private Authentication auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
