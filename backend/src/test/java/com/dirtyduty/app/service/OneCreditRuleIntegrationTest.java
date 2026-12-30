package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import com.dirtyduty.app.dto.chore.DashboardResponse;
import com.dirtyduty.app.dto.chore.HouseholdMemberStatsResponse;
import com.dirtyduty.app.dto.progress.ProgressHouseholdResponse;
import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.BadgeService;
import com.dirtyduty.app.progress.MonthCloseService;
import com.dirtyduty.app.progress.MonthRules;
import com.dirtyduty.app.progress.MonthSnapshotReader;
import com.dirtyduty.app.progress.ProgressScoringService;
import com.dirtyduty.app.progress.ProgressService;
import com.dirtyduty.app.progress.ProgressWeeks;
import com.dirtyduty.app.progress.WeekCloseService;
import com.dirtyduty.app.progress.WeekSnapshotReader;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.stream.Collectors;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/**
 * The one credit rule (C-a) end to end: who is credited did it (a help is never late for the
 * helper), an assignee someone else did it for late is missed and in time is neutral, and the week
 * reader, the month reader, Home, Household member stats and Progress all show the same numbers.
 * Also the weekly close's earliest week and a retried scoring into a closed week, and V48's
 * backfill, the first monthly close, Clutch Save totals, and that a chore and its points count in
 * the same week. Every instant is pinned (a UTC household, the week of Monday 8 March 2027).
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false",
      "app.progress.reconcile.enabled=false"
    })
class OneCreditRuleIntegrationTest {
  private static final ZoneId UTC = ZoneOffset.UTC;
  private static final LocalDate MON = LocalDate.of(2027, 3, 8);
  private static final LocalDate MARCH = LocalDate.of(2027, 3, 1);
  private static final AtomicReference<Instant> NOW = new AtomicReference<>(Instant.EPOCH);

  @TestConfiguration
  static class SettableClock {
    @Bean
    @Primary
    Clock settableClock() {
      return new Clock() {
        @Override
        public ZoneId getZone() {
          return UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
          return Clock.fixed(NOW.get(), zone);
        }

        @Override
        public Instant instant() {
          return NOW.get();
        }
      };
    }
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private DataSource dataSource;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private ProgressService progressService;
  @Autowired private WeekSnapshotReader weekSnapshots;
  @Autowired private MonthSnapshotReader monthSnapshots;
  @Autowired private WeekCloseService weekCloseService;
  @Autowired private MonthCloseService monthCloseService;
  @Autowired private BadgeService badgeService;
  @MockitoSpyBean private ProgressScoringService scoring;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID farhan;
  private UUID kazi;
  private UUID mo;

  @BeforeEach
  void setUp() {
    farhan = createUser("farhan");
    kazi = createUser("kazi");
    mo = createUser("mo");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled)"
            + " VALUES (?, 'Credit', 'UTC', ?, TRUE)",
        householdId,
        farhan);
    addMember(farhan, "OWNER");
    addMember(kazi, "MEMBER");
    addMember(mo, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    occurrenceService.useClock(null);
    NOW.set(Instant.EPOCH);
    jdbc.update(
        "DELETE FROM notifications WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id IN"
            + " (SELECT id FROM chore_assignments WHERE household_id=?)",
        householdId);
    jdbc.update("DELETE FROM notification_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM activity_events WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    // Memberships cascade to the ledger, quests, weekly results and member progress; the
    // household to its weeks and house progress.
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID userId : userIds) {
      jdbc.update("DELETE FROM badge_awards WHERE user_id=?", userId);
      jdbc.update("DELETE FROM users WHERE id=?", userId);
    }
    userIds.clear();
  }

  // ---- The rule --------------------------------------------------------------------------------

  @Test
  void kazisOverdueWhenNeededTurnDoneByFarhanIsFarhansHelpAndKazisMiss() {
    at(MON.plusDays(2).atTime(12, 0));
    UUID turn = occurrence("AS_NEEDED", MON.plusDays(1).atTime(18, 0), 2, kazi);
    UUID completion = complete(turn, farhan, MON.plusDays(2).atTime(10, 0), farhan);
    scoring.scoreCompletion(completion);

    // Farhan: done, on time (a help is never late for the helper), effort × 10, a help.
    assertThat(points(completion, farhan)).isEqualTo(20);
    assertThat(detail(completion, farhan, "onTime")).isEqualTo("true");
    assertThat(detail(completion, farhan, "wasAssigned")).isEqualTo("false");
    assertThat(points(completion, kazi)).isNull();
    assertThat(takeovers(farhan)).isEqualTo(1);

    WeekSnapshotReader.Snapshot week = liveWeek();
    assertMember(week, farhan, 1, 1, 1);
    // Kazi: missed, like leaving it unfinished.
    assertMember(week, kazi, 1, 0, 0);
    assertMember(week, mo, 0, 0, 0);
    assertThat(List.of(week.houseDue(), week.houseDone(), week.houseOnTime()))
        .containsExactly(1, 1, 1);
    assertMonthAgreesWithWeek(week);
    assertThat(month().get(farhan).helps()).isEqualTo(1);
    assertSurfacesAgree(week);
  }

  @Test
  void theSameTurnDoneBeforeItsDeadlineLeavesKaziNeutral() {
    at(MON.plusDays(2).atTime(12, 0));
    UUID turn = occurrence("AS_NEEDED", MON.plusDays(1).atTime(18, 0), 2, kazi);
    UUID completion = complete(turn, farhan, MON.plusDays(1).atTime(17, 0), farhan);
    scoring.scoreCompletion(completion);

    assertThat(points(completion, farhan)).isEqualTo(20);
    WeekSnapshotReader.Snapshot week = liveWeek();
    assertMember(week, farhan, 1, 1, 1);
    assertMember(week, kazi, 0, 0, 0);
    assertThat(List.of(week.houseDue(), week.houseDone(), week.houseOnTime()))
        .containsExactly(1, 1, 1);
    assertMonthAgreesWithWeek(week);
    assertSurfacesAgree(week);
  }

  @Test
  void aLateCompletionCreditedToTwoGivesBothFullPointsMissesTheThirdAndUndoTakesItAllBack() {
    at(MON.plusDays(2).atTime(12, 0));
    UUID shared = occurrence("CALENDAR", MON.plusDays(1).atTime(18, 0), 2, farhan, kazi, mo);
    // Two credit rows, inserted directly (choosing them comes in C-b).
    UUID completion = complete(shared, farhan, MON.plusDays(2).atTime(10, 0), farhan, kazi);
    scoring.scoreCompletion(completion);

    // Each credited assignee was late: effort × 5 each, in full (never split).
    assertThat(points(completion, farhan)).isEqualTo(10);
    assertThat(points(completion, kazi)).isEqualTo(10);
    // Being credited on your own shared chore isn't a help.
    assertThat(takeovers(kazi)).isZero();
    WeekSnapshotReader.Snapshot week = liveWeek();
    assertMember(week, farhan, 1, 1, 0);
    assertMember(week, kazi, 1, 1, 0);
    assertMember(week, mo, 1, 0, 0);
    assertMonthAgreesWithWeek(week);
    assertSurfacesAgree(week);

    occurrenceService.uncomplete(householdId, shared, auth(farhan));

    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM completion_credits WHERE completion_id=?",
                Integer.class,
                completion))
        .isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM progress_events WHERE source_id=?",
                Integer.class,
                completion))
        .isZero();
    WeekSnapshotReader.Snapshot undone = liveWeek();
    assertMember(undone, farhan, 1, 0, 0);
    assertMember(undone, kazi, 1, 0, 0);
    assertMember(undone, mo, 1, 0, 0);
    assertSurfacesAgree(undone);
  }

  @Test
  void anOnTimeCompletionCreditedToTwoLeavesTheThirdAssigneeNeutral() {
    at(MON.plusDays(2).atTime(12, 0));
    UUID shared = occurrence("CALENDAR", MON.plusDays(1).atTime(18, 0), 2, farhan, kazi, mo);
    UUID completion = complete(shared, farhan, MON.plusDays(1).atTime(17, 0), farhan, kazi);
    scoring.scoreCompletion(completion);

    assertThat(points(completion, farhan)).isEqualTo(20);
    assertThat(points(completion, kazi)).isEqualTo(20);
    WeekSnapshotReader.Snapshot week = liveWeek();
    assertMember(week, farhan, 1, 1, 1);
    assertMember(week, kazi, 1, 1, 1);
    assertMember(week, mo, 0, 0, 0);
    assertMonthAgreesWithWeek(week);
    assertSurfacesAgree(week);
  }

  @Test
  void completingInsertsTheCompletersCreditWithTheCompletion() {
    at(MON.plusDays(1).atTime(12, 0));
    UUID own = occurrence("CALENDAR", MON.plusDays(1).atTime(18, 0), 1, kazi);

    occurrenceService.complete(householdId, own, auth(kazi));

    assertThat(
            jdbc.queryForList(
                """
                    SELECT cr.user_id FROM completion_credits cr
                    JOIN chore_completions c ON c.id=cr.completion_id
                    WHERE c.assignment_id=?
                    """,
                UUID.class,
                own))
        .containsExactly(kazi);
  }

  // ---- Needs doing across the end of a week ----------------------------------------------------

  @Test
  void needsDoingShortlyBeforeMondayNoonCountsOnceInTheWeekOfItsNewDeadline() {
    UUID beforeNoon = occurrence("AS_NEEDED", MON.plusDays(4).atTime(18, 0), 2, kazi);
    UUID evening = occurrence("AS_NEEDED", MON.plusDays(4).atTime(18, 0), 2, kazi);
    UUID left = occurrence("AS_NEEDED", MON.plusDays(4).atTime(18, 0), 2, mo);
    at(MON.atTime(11, 30)); // last week is open until noon
    for (UUID asked : List.of(beforeNoon, evening, left)) {
      occurrenceService.flag(householdId, asked, auth(farhan));
      assertThat(dueAt(asked)).isEqualTo(MON.atTime(23, 30).atOffset(ZoneOffset.UTC));
    }

    at(MON.atTime(11, 45));
    occurrenceService.complete(householdId, beforeNoon, auth(kazi));
    at(MON.atTime(23, 0));
    occurrenceService.complete(householdId, evening, auth(kazi));
    for (UUID done : List.of(beforeNoon, evening)) {
      UUID completion =
          jdbc.queryForObject(
              "SELECT id FROM chore_completions WHERE assignment_id=?", UUID.class, done);
      scoring.scoreCompletion(completion);
      assertThat(points(completion, kazi)).isEqualTo(20);
      assertThat(detail(completion, kazi, "onTime")).isEqualTo("true");
    }

    // Both are this week's, on time, and neither is last week's too. The one nobody did is late
    // only now that its deadline has passed.
    at(MON.plusDays(1).atTime(12, 0));
    WeekSnapshotReader.Snapshot week = liveWeek();
    assertMember(week, kazi, 2, 2, 2);
    assertMember(week, mo, 1, 0, 0);
    assertThat(List.of(week.houseDue(), week.houseDone(), week.houseOnTime()))
        .containsExactly(3, 2, 2);
    WeekSnapshotReader.Snapshot lastWeek =
        weekSnapshots.read(
            householdId, UTC, MON.minusWeeks(1), MON.atTime(12, 0).toInstant(ZoneOffset.UTC));
    assertThat(lastWeek.houseDue()).isZero();
  }

  private OffsetDateTime dueAt(UUID occurrence) {
    return jdbc.queryForObject(
            "SELECT due_at FROM chore_assignments WHERE id=?", OffsetDateTime.class, occurrence)
        .withOffsetSameInstant(ZoneOffset.UTC);
  }

  // ---- The weekly close ------------------------------------------------------------------------

  @Test
  void theFirstCloseIncludesAWeekWhoseOnlyWorkIsAWhenNeededJob() {
    // Done the week before the household's first chore is due.
    UUID job = undatedCopy(MON.minusDays(3), 1, farhan);
    complete(job, farhan, MON.minusDays(3).atTime(9, 0), farhan);
    occurrence("CALENDAR", MON.atTime(18, 0), 1, farhan);
    at(MON.plusDays(9).atTime(12, 0));

    weekCloseService.closeDueWeeks(householdId, 10);

    assertThat(storedPoints(MON.minusWeeks(1), farhan)).isEqualTo(10);
    assertThat(lastClosedWeek()).isEqualTo(MON);
  }

  @Test
  void aRetriedScoringIntoAClosedWeekUpdatesItsStoredPointsAndRanking() {
    UUID farhans = occurrence("CALENDAR", MON.plusDays(1).atTime(18, 0), 1, farhan);
    UUID kazis = occurrence("CALENDAR", MON.plusDays(1).atTime(18, 0), 3, kazi);
    complete(farhans, farhan, MON.plusDays(1).atTime(10, 0), farhan);
    UUID kaziCompletion = complete(kazis, kazi, MON.plusDays(1).atTime(10, 0), kazi);
    at(MON.plusDays(9).atTime(12, 0));
    // Kazi's first scoring fails; the week closes without those points.
    doThrow(new IllegalStateException("first scoring fails"))
        .doCallRealMethod()
        .when(scoring)
        .scoreCompletion(eq(kaziCompletion));

    weekCloseService.closeDueWeeks(householdId, 10);

    assertThat(lastClosedWeek()).isEqualTo(MON);
    assertThat(storedPoints(MON, farhan)).isEqualTo(10);
    assertThat(storedPoints(MON, kazi)).isZero();
    assertThat(storedRank(MON, farhan)).isEqualTo(1);

    assertThat(scoring.scoreCompletion(kaziCompletion)).isTrue();

    assertThat(storedPoints(MON, kazi)).isEqualTo(30);
    assertThat(storedRank(MON, kazi)).isEqualTo(1);
    assertThat(storedRank(MON, farhan)).isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT points_per_due FROM weekly_results "
                    + "WHERE household_id=? AND user_id=? AND week_start=?",
                java.math.BigDecimal.class,
                householdId,
                kazi,
                MON))
        .isEqualByComparingTo("30");
    doCallRealMethod().when(scoring).scoreCompletion(eq(kaziCompletion));
  }

  @Test
  void aWhenNeededJobDoneOnMondayMorningIsThisWeeksAndNotAlsoLastWeeks() {
    UUID copy = undatedCopy(MON, 1, kazi);
    UUID completion = complete(copy, kazi, MON.atTime(9, 0), kazi);
    at(MON.atTime(9, 30));
    scoring.scoreCompletion(completion);
    assertThat(pointsWeek(completion, kazi)).isEqualTo(MON);

    // Home, Household member stats and Progress show last week until noon, without it.
    WeekSnapshotReader.Snapshot lastWeek =
        weekSnapshots.readLive(householdId, UTC, MON.minusWeeks(1), NOW.get());
    assertMember(lastWeek, kazi, 0, 0, 0);
    assertSurfacesAgree(lastWeek);

    at(MON.atTime(13, 0));
    WeekSnapshotReader.Snapshot thisWeek = liveWeek();
    assertMember(thisWeek, kazi, 1, 1, 1);
    assertThat(thisWeek.member(kazi).points()).isEqualTo(10);
    assertSurfacesAgree(thisWeek);
    assertThat(month().get(kazi).done()).isEqualTo(1);
  }

  // ---- A chore and its points count in the same week --------------------------------------------

  @Test
  void aSundayChoreDoneOnMondayMorningIsLastWeeksWithHalfPoints() {
    UUID sunday = occurrence("CALENDAR", MON.minusDays(1).atTime(18, 0), 2, kazi);
    assertCountsIn(MON.minusWeeks(1), complete(sunday, kazi, MON.atTime(9, 0), kazi), 10, 0);
  }

  @Test
  void aMondayChoreDoneOnMondayMorningIsThisWeeksWithFullPoints() {
    UUID monday = occurrence("CALENDAR", MON.atTime(18, 0), 2, kazi);
    assertCountsIn(MON, complete(monday, kazi, MON.atTime(9, 0), kazi), 20, 1);
  }

  @Test
  void aChoreOfNextWeekDoneOnSaturdayIsNextWeeksAndTheTotalGoesUpAtOnce() {
    UUID wednesday = occurrence("CALENDAR", MON.plusDays(9).atTime(18, 0), 2, kazi);
    UUID completion = complete(wednesday, kazi, MON.plusDays(5).atTime(10, 0), kazi);
    at(MON.plusDays(5).atTime(10, 1));
    scoring.scoreCompletion(completion);

    assertThat(progressService.me(householdId, auth(kazi)).totalPoints()).isEqualTo(20);
    WeekSnapshotReader.Snapshot thisWeek = liveWeek();
    assertMember(thisWeek, kazi, 0, 0, 0);
    assertThat(thisWeek.member(kazi).points()).isZero();
    assertSurfacesAgree(thisWeek);
    assertCountsIn(MON.plusWeeks(1), completion, 20, 1);
    // The empty week closes, and next week's result has the chore and its points.
    at(MON.plusWeeks(2).atTime(12, 0));
    weekCloseService.closeDueWeeks(householdId, 10);
    assertThat(storedPoints(MON.plusWeeks(1), kazi)).isEqualTo(20);
  }

  @Test
  void aWhenNeededJobIsTheWeeksItIsDoneInWellBeforeItsDeadlineAndAfterIt() {
    UUID early = occurrence("AS_NEEDED", MON.plusDays(20).atTime(18, 0), 2, kazi);
    assertCountsIn(MON, complete(early, kazi, MON.plusDays(2).atTime(9, 0), kazi), 20, 1);
    assertMember(readWeek(MON.plusWeeks(2)), kazi, 0, 0, 0);

    // Due last Sunday and done this Monday morning: late, this week's, and not last week's too.
    UUID late = occurrence("AS_NEEDED", MON.minusDays(1).atTime(18, 0), 2, mo);
    assertMember(readWeek(MON.minusWeeks(1)), mo, 1, 0, 0);
    assertCountsIn(MON, complete(late, mo, MON.atTime(9, 0), mo), 10, 0);
    assertMember(readWeek(MON.minusWeeks(1)), mo, 0, 0, 0);
  }

  @Test
  void aWeekReadUpToAMomentLeavesOutAWhenNeededJobDoneLaterFromAnotherWeek() {
    UUID job = occurrence("AS_NEEDED", MON.plusDays(8).atTime(18, 0), 1, kazi);
    complete(job, farhan, MON.plusDays(6).atTime(19, 0), farhan);

    Instant before = MON.plusDays(6).atTime(18, 0).toInstant(ZoneOffset.UTC);
    assertThat(weekSnapshots.read(householdId, UTC, MON, before).houseDue()).isZero();
    Instant after = MON.plusDays(6).atTime(20, 0).toInstant(ZoneOffset.UTC);
    assertThat(weekSnapshots.read(householdId, UTC, MON, after).houseDue()).isOne();
  }

  @Test
  void aChoreDoneAfterItsWeekClosedStaysUnfinishedThereAndItsHalfPointsAreThisWeeks() {
    UUID friday = occurrence("CALENDAR", MON.minusDays(3).atTime(18, 0), 2, kazi);
    UUID allDay = occurrence("CALENDAR", MON.minusDays(3).atTime(18, 0), 2, mo);
    jdbc.update("UPDATE chore_assignments SET due_at=NULL WHERE id=?", allDay);
    at(MON.atTime(12, 0));
    weekCloseService.closeDueWeeks(householdId, 10);
    UUID kazis = complete(friday, kazi, MON.atTime(12, 0), kazi);
    UUID mos = complete(allDay, mo, MON.plusDays(1).atTime(9, 0), mo);
    at(MON.plusDays(1).atTime(10, 0));
    scoring.scoreCompletion(kazis);
    scoring.scoreCompletion(mos);

    for (UUID completion : List.of(kazis, mos)) {
      UUID person = completion.equals(kazis) ? kazi : mo;
      assertThat(points(completion, person)).isEqualTo(10);
      assertThat(pointsWeek(completion, person)).isEqualTo(MON);
      assertThat(detail(completion, person, "choreWeek")).isEqualTo(MON.minusWeeks(1).toString());
      assertMember(readWeek(MON.minusWeeks(1)), person, 1, 0, 0);
      assertMember(liveWeek(), person, 0, 0, 0);
      assertThat(liveWeek().member(person).points()).isEqualTo(10);
    }
    // The closed week isn't touched, and the undo is still possible: this week is open.
    assertThat(storedPoints(MON.minusWeeks(1), kazi)).isZero();
    occurrenceService.uncomplete(householdId, allDay, auth(mo));
    assertThat(points(mos, mo)).isNull();
  }

  /** Scores the completion and finds it, once, with its points in {@code week} and no other. */
  private void assertCountsIn(LocalDate week, UUID completion, int points, int onTime) {
    UUID person =
        jdbc.queryForObject(
            "SELECT completed_by_user_id FROM chore_completions WHERE id=?",
            UUID.class,
            completion);
    scoring.scoreCompletion(completion);
    assertThat(points(completion, person)).isEqualTo(points);
    assertThat(pointsWeek(completion, person)).isEqualTo(week);
    assertThat(detail(completion, person, "choreWeek")).isNull();
    for (LocalDate other = MON.minusWeeks(2); other.isBefore(MON.plusWeeks(4)); ) {
      boolean here = other.equals(week);
      assertMember(readWeek(other), person, here ? 1 : 0, here ? 1 : 0, here ? onTime : 0);
      assertThat(readWeek(other).member(person).points()).isEqualTo(here ? points : 0);
      other = other.plusWeeks(1);
    }
  }

  /** The week as its close reads it. */
  private WeekSnapshotReader.Snapshot readWeek(LocalDate week) {
    return weekSnapshots.read(householdId, UTC, week, ProgressWeeks.closesAt(week, UTC));
  }

  private LocalDate pointsWeek(UUID completion, UUID userId) {
    return jdbc.queryForObject(
        "SELECT week_start FROM progress_events WHERE source_id=? AND user_id=?"
            + " AND event_type='CHORE_COMPLETED'",
        LocalDate.class,
        completion,
        userId);
  }

  // ---- The monthly close -----------------------------------------------------------------------

  @Test
  void theFirstMonthlyCloseStartsAtAMonthWhoseOnlyWorkIsDoneUndatedCopies() {
    // March: only a done deadline-free When-needed copy. February: an unfinished one, which
    // doesn't count. The first dated chore is in April.
    UUID copy = undatedCopy(MON.plusDays(1), 1, farhan);
    complete(copy, farhan, MON.plusDays(1).atTime(10, 0), farhan);
    undatedCopy(LocalDate.of(2027, 2, 10), 1, kazi);
    occurrence("CALENDAR", LocalDateTime.of(2027, 4, 14, 18, 0), 1, kazi);
    at(LocalDateTime.of(2027, 5, 10, 12, 0));

    weekCloseService.closeDueWeeks(householdId, 20);
    monthCloseService.closeDueMonths(householdId, 5);

    assertThat(
            jdbc.queryForList(
                "SELECT month FROM household_months WHERE household_id=? ORDER BY month",
                LocalDate.class,
                householdId))
        .containsExactly(MARCH, MARCH.plusMonths(1));
  }

  // ---- Clutch Save ------------------------------------------------------------------------------

  @Test
  void aClutchSaveTotalsDoubleTheOnTimeAwardEvenOnABaseScoredAtTheOldLateRate() {
    // Kazi's Saturday chores, done by Farhan on Sunday evening with the house below its goal.
    UUID legacyTurn = occurrence("CALENDAR", MON.plusDays(5).atTime(18, 0), 2, kazi);
    UUID freshTurn = occurrence("CALENDAR", MON.plusDays(5).atTime(18, 0), 2, kazi);
    occurrence("CALENDAR", MON.plusDays(5).atTime(18, 0), 2, kazi);
    UUID legacy = complete(legacyTurn, farhan, MON.plusDays(6).atTime(19, 0), farhan);
    UUID fresh = complete(freshTurn, farhan, MON.plusDays(6).atTime(19, 30), farhan);
    // Scored before the one credit rule: the helper at the late rate (5 per effort), and its Clutch
    // evaluation rolled back, so the backfill evaluates it again.
    jdbc.update(
        """
            INSERT INTO progress_events
                (household_id, user_id, event_type, points, source_type, source_id, occurred_at,
                 week_start)
            VALUES (?, ?, 'CHORE_COMPLETED', 10, 'CHORE_COMPLETION', ?, ?, ?)
            """,
        householdId,
        farhan,
        legacy,
        MON.plusDays(6).atTime(19, 0).atOffset(ZoneOffset.UTC),
        MON);
    at(MON.plusDays(6).atTime(20, 0));

    assertThat(scoring.scoreClutchSave(legacy)).isTrue();
    scoring.scoreCompletion(fresh);

    // The preserved base is untouched; the bonus makes up the rest of effort × 20.
    assertThat(points(legacy, farhan)).isEqualTo(10);
    assertThat(clutchPoints(legacy, farhan)).isEqualTo(30);
    assertThat(points(fresh, farhan)).isEqualTo(20);
    assertThat(clutchPoints(fresh, farhan)).isEqualTo(20);
  }

  // ---- V48 -------------------------------------------------------------------------------------

  @Test
  void v48CreditsEveryExistingCompletionToWhoeverCompletedIt() {
    String schema = "v48_backfill_" + UUID.randomUUID().toString().replace("-", "");
    try {
      migrate(schema, "47");
      UUID user = UUID.randomUUID();
      UUID home = UUID.randomUUID();
      UUID chore = UUID.randomUUID();
      jdbc.update(
          "INSERT INTO "
              + schema
              + ".users (id, email, password_hash, display_name) VALUES (?, ?, ?, 'Backfill')",
          user,
          "backfill-" + user + "@example.test",
          UUID.randomUUID().toString());
      jdbc.update(
          "INSERT INTO "
              + schema
              + ".households (id, name, timezone, created_by_user_id) VALUES (?, 'B', 'UTC', ?)",
          home,
          user);
      jdbc.update(
          "INSERT INTO "
              + schema
              + ".household_memberships (household_id, user_id, role, status, joined_at)"
              + " VALUES (?, ?, 'OWNER', 'ACTIVE', NOW())",
          home,
          user);
      jdbc.update(
          "INSERT INTO "
              + schema
              + ".chores (id, household_id, title, created_by_user_id) VALUES (?, ?, 'B', ?)",
          chore,
          home,
          user);
      OffsetDateTime doneAt = MON.atTime(9, 0).atOffset(ZoneOffset.UTC);
      for (int i = 0; i < 2; i++) {
        UUID occurrence = UUID.randomUUID();
        jdbc.update(
            "INSERT INTO "
                + schema
                + ".chore_assignments (id, household_id, chore_id, assigned_to_user_id,"
                + " scheduled_for, planned_for, status, title_snapshot, priority_snapshot,"
                + " difficulty_snapshot) VALUES (?, ?, ?, ?, ?, ?, 'COMPLETED', 'B', 'NORMAL', 1)",
            occurrence,
            home,
            chore,
            user,
            MON,
            MON);
        jdbc.update(
            "INSERT INTO "
                + schema
                + ".chore_completions (household_id, assignment_id, completed_by_user_id,"
                + " completed_at, effort_points) VALUES (?, ?, ?, ?, 1)",
            home,
            occurrence,
            user,
            doneAt.plusHours(i));
      }

      migrate(schema, "48");

      assertThat(
              jdbc.queryForList(
                  "SELECT COUNT(*) FROM "
                      + schema
                      + ".chore_completions c JOIN "
                      + schema
                      + ".completion_credits cr ON cr.completion_id=c.id"
                      + " AND cr.household_id=c.household_id"
                      + " AND cr.user_id=c.completed_by_user_id"
                      + " AND cr.created_at=c.completed_at",
                  Integer.class))
          .containsExactly(2);
      assertThat(
              jdbc.queryForObject(
                  "SELECT COUNT(*) FROM " + schema + ".completion_credits", Integer.class))
          .isEqualTo(2);
    } finally {
      jdbc.execute("DROP SCHEMA IF EXISTS " + schema + " CASCADE");
    }
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private void migrate(String schema, String target) {
    Flyway.configure()
        .dataSource(dataSource)
        .schemas(schema)
        .createSchemas(true)
        .locations("classpath:db/migration")
        .target(target)
        .load()
        .migrate();
  }

  /**
   * Home's "Your week" and house card, Household member stats, and Progress (me and household) all
   * show this week's numbers.
   */
  private void assertSurfacesAgree(WeekSnapshotReader.Snapshot week) {
    Map<UUID, HouseholdMemberStatsResponse> stats =
        occurrenceService.members(householdId, auth(farhan)).stream()
            .collect(Collectors.toMap(HouseholdMemberStatsResponse::userId, Function.identity()));
    for (WeekSnapshotReader.MemberWeek member : week.members()) {
      DashboardResponse home = occurrenceService.dashboard(householdId, auth(member.userId()));
      assertThat(home.personalWeek())
          .isEqualTo(new DashboardResponse.PersonalWeek(member.counted(), member.done()));
      assertThat(occurrenceService.choreStatus(householdId, auth(member.userId())).personalWeek())
          .isEqualTo(home.personalWeek());
      assertThat(stats.get(member.userId()).assignedThisWeek()).isEqualTo(member.counted());
      assertThat(stats.get(member.userId()).completedThisWeek()).isEqualTo(member.done());
      ProgressMeResponse.ThisWeek me =
          progressService.me(householdId, auth(member.userId())).thisWeek();
      assertThat(me.counted()).isEqualTo(member.counted());
      assertThat(me.done()).isEqualTo(member.done());
      assertThat(home.weekSummary().totalCount()).isEqualTo(week.houseDue());
      assertThat(home.weekSummary().completedCount()).isEqualTo(week.houseDone());
    }
    ProgressHouseholdResponse.ThisWeek house =
        progressService.household(householdId, auth(farhan)).thisWeek();
    assertThat(house.due()).isEqualTo(week.houseDue());
    assertThat(house.done()).isEqualTo(week.houseDone());
  }

  /** The month (all of it inside March) counts exactly what the week does. */
  private void assertMonthAgreesWithWeek(WeekSnapshotReader.Snapshot week) {
    Map<UUID, MonthRules.MemberMonth> month = month();
    for (WeekSnapshotReader.MemberWeek member : week.members()) {
      MonthRules.MemberMonth inMonth = month.get(member.userId());
      assertThat(List.of(inMonth.counted(), inMonth.done(), inMonth.onTime()))
          .as("month for %s", member.displayName())
          .containsExactly(member.counted(), member.done(), member.onTime());
      assertThat(inMonth.points()).isEqualTo(member.points());
    }
  }

  private Map<UUID, MonthRules.MemberMonth> month() {
    return monthSnapshots.read(householdId, UTC, MARCH).stream()
        .collect(Collectors.toMap(MonthRules.MemberMonth::userId, Function.identity()));
  }

  private WeekSnapshotReader.Snapshot liveWeek() {
    return weekSnapshots.readLive(householdId, UTC, MON, NOW.get());
  }

  private static void assertMember(
      WeekSnapshotReader.Snapshot week, UUID userId, int counted, int done, int onTime) {
    WeekSnapshotReader.MemberWeek member = week.member(userId);
    assertThat(List.of(member.counted(), member.done(), member.onTime()))
        .as("week for %s", member.displayName())
        .containsExactly(counted, done, onTime);
  }

  private long takeovers(UUID userId) {
    return badgeService.states(userId).stream()
        .filter(state -> state.family().key().equals("takeovers"))
        .findFirst()
        .orElseThrow()
        .count();
  }

  private Integer points(UUID completion, UUID userId) {
    List<Integer> points =
        jdbc.queryForList(
            "SELECT points FROM progress_events WHERE source_id=? AND user_id=?"
                + " AND event_type='CHORE_COMPLETED'",
            Integer.class,
            completion,
            userId);
    return points.isEmpty() ? null : points.getFirst();
  }

  private String detail(UUID completion, UUID userId, String key) {
    return jdbc.queryForObject(
        "SELECT details->>? FROM progress_events WHERE source_id=? AND user_id=?"
            + " AND event_type='CHORE_COMPLETED'",
        String.class,
        key,
        completion,
        userId);
  }

  private Integer storedPoints(LocalDate week, UUID userId) {
    return jdbc.queryForObject(
        "SELECT points FROM weekly_results WHERE household_id=? AND user_id=? AND week_start=?",
        Integer.class,
        householdId,
        userId,
        week);
  }

  private Integer storedRank(LocalDate week, UUID userId) {
    return jdbc.queryForObject(
        "SELECT rank FROM weekly_results WHERE household_id=? AND user_id=? AND week_start=?",
        Integer.class,
        householdId,
        userId,
        week);
  }

  private LocalDate lastClosedWeek() {
    return jdbc.queryForObject(
        "SELECT last_closed_week FROM household_progress WHERE household_id=?",
        LocalDate.class,
        householdId);
  }

  private void at(LocalDateTime utc) {
    Instant instant = utc.toInstant(ZoneOffset.UTC);
    NOW.set(instant);
    occurrenceService.useClock(Clock.fixed(instant, ZoneOffset.UTC));
  }

  /** A one-off occurrence (no schedule) of {@code kind}, due at {@code due} UTC. */
  private UUID occurrence(String kind, LocalDateTime due, int effort, UUID... assignees) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id)"
            + " VALUES (?, ?, 'Bins', ?, ?)",
        chore,
        householdId,
        effort,
        farhan);
    UUID occurrence = UUID.randomUUID();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
                 due_at, status, kind_snapshot, title_snapshot, priority_snapshot,
                 difficulty_snapshot)
            VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 'Bins', 'NORMAL', ?)
            """,
        occurrence,
        householdId,
        chore,
        assignees[0],
        due.toLocalDate(),
        due.toLocalDate(),
        due.atOffset(ZoneOffset.UTC),
        kind,
        effort);
    for (UUID assignee : assignees) {
      jdbc.update(
          "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)"
              + " VALUES (?, ?, ?)",
          householdId,
          occurrence,
          assignee);
    }
    return occurrence;
  }

  /** A deadline-free When-needed copy dated {@code day}, not done yet. */
  private UUID undatedCopy(LocalDate day, int effort, UUID... assignees) {
    UUID occurrence = occurrence("AS_NEEDED", day.atTime(0, 0), effort, assignees);
    jdbc.update("UPDATE chore_assignments SET due_at=NULL WHERE id=?", occurrence);
    return occurrence;
  }

  private Integer clutchPoints(UUID completion, UUID userId) {
    List<Integer> points =
        jdbc.queryForList(
            "SELECT points FROM progress_events WHERE source_id=? AND user_id=?"
                + " AND event_type='CLUTCH_SAVE'",
            Integer.class,
            completion,
            userId);
    return points.isEmpty() ? null : points.getFirst();
  }

  /** A completion by {@code by}, credited to {@code credited}, not yet scored. */
  private UUID complete(UUID occurrence, UUID by, LocalDateTime utc, UUID... credited) {
    UUID completionId = UUID.randomUUID();
    OffsetDateTime at = utc.atOffset(ZoneOffset.UTC);
    jdbc.update(
        """
            INSERT INTO chore_completions
                (id, household_id, assignment_id, completed_by_user_id, completed_at, effort_points)
            SELECT ?, ?, a.id, ?, ?, a.difficulty_snapshot FROM chore_assignments a WHERE a.id=?
            """,
        completionId,
        householdId,
        by,
        at,
        occurrence);
    for (UUID person : credited) {
      jdbc.update(
          "INSERT INTO completion_credits (completion_id, household_id, user_id, created_at)"
              + " VALUES (?, ?, ?, ?)",
          completionId,
          householdId,
          person,
          at);
    }
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", occurrence);
    return completionId;
  }

  private UUID createUser(String label) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
        id,
        "credit-" + label + "-" + id + "@example.test",
        UUID.randomUUID().toString(),
        "Credit " + label);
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
        OffsetDateTime.of(2027, 1, 1, 0, 0, 0, 0, ZoneOffset.UTC));
  }

  private Authentication auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
