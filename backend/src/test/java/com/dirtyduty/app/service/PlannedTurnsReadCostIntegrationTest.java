package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.config.AfterRelease;
import com.dirtyduty.app.dto.household.AwayPeriodRequest;
import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.BadgeService;
import com.dirtyduty.app.progress.OccurrenceCredits;
import com.dirtyduty.app.progress.ProgressMomentsService;
import com.dirtyduty.app.progress.ProgressStoriesService;
import com.dirtyduty.app.progress.ProgressWeeks;
import com.dirtyduty.app.progress.TitleService;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.support.StatementCounter;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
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
import org.springframework.security.core.Authentication;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * What opening Home and My Chores costs in a house whose turns are already planned: nothing is
 * written, and the number of statements doesn't follow the number of planned turns.
 */
// Its own context (the counting data source), closed after the class so its connections go.
@DirtiesContext
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.chores.generation.enabled=false"
    })
class PlannedTurnsReadCostIntegrationTest {
  /** For 40 chores and about 860 planned turns; it was thousands. */
  private static final int LIMIT = 120;

  private static final LocalDate TODAY = LocalDate.of(2027, 3, 3);
  private static final Instant NOW = TODAY.atTime(15, 0).toInstant(ZoneOffset.UTC);

  @TestConfiguration
  static class Counting {
    @Bean
    static StatementCounter statementCounter() {
      return new StatementCounter();
    }

    /** Points, weeks and recaps on the day the turns are planned for, whenever the test runs. */
    @Bean
    @Primary
    Clock fixedClock() {
      return Clock.fixed(NOW, ZoneOffset.UTC);
    }
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private AwayModeService awayModeService;
  @Autowired private BadgeService badgeService;
  @Autowired private TitleService titleService;
  @Autowired private ChoreService choreService;
  @Autowired private BoardListService boardListService;
  @Autowired private OccurrenceCredits occurrenceCredits;
  @Autowired private UserRepository users;
  @Autowired private ProgressMomentsService momentsService;
  @Autowired private ProgressStoriesService storiesService;
  @Autowired private NotificationScheduler notificationScheduler;
  @Autowired private PlatformTransactionManager transactionManager;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> people = new ArrayList<>();
  private UUID householdId;
  private final List<UUID> neighbors = new ArrayList<>();

  @BeforeEach
  void setUp() {
    pin(TODAY);
    householdId = UUID.randomUUID();
    for (int i = 0; i < 4; i++) {
      UUID id = UUID.randomUUID();
      people.add(id);
      jdbc.update(
          "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, ?, ?)",
          id,
          id + "@example.test",
          UUID.randomUUID().toString(),
          "Person " + i);
    }
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id)"
            + " VALUES (?, 'Big house', 'America/Halifax', ?)",
        householdId,
        people.getFirst());
    for (int i = 0; i < 4; i++) {
      jdbc.update(
          """
              INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
              VALUES (?, ?, ?, 'ACTIVE', TIMESTAMPTZ '2027-01-01 00:00:00+00' + ? * INTERVAL '1 minute')
              """,
          householdId,
          people.get(i),
          i == 0 ? "OWNER" : "MEMBER",
          i);
    }
  }

  @AfterEach
  void cleanFixtures() {
    occurrenceService.useClock(null);
    awayModeService.useClock(null);
    for (UUID neighborId : neighbors) {
      jdbc.update(
          "DELETE FROM notifications WHERE event_id IN"
              + " (SELECT id FROM notification_events WHERE household_id=?)",
          neighborId);
      for (String table :
          List.of(
              "notification_events",
              "board_list_items",
              "board_lists",
              "chore_completions",
              "chore_assignment_assignees",
              "chore_assignments",
              "chores",
              "weekly_results",
              "household_weeks",
              "household_memberships")) {
        jdbc.update("DELETE FROM " + table + " WHERE household_id=?", neighborId);
      }
      jdbc.update("DELETE FROM households WHERE id=?", neighborId);
    }
    jdbc.update(
        "DELETE FROM badge_awards WHERE user_id IN"
            + " (SELECT user_id FROM household_memberships WHERE household_id=?)",
        householdId);
    jdbc.update(
        "DELETE FROM notifications WHERE recipient_user_id IN"
            + " (SELECT user_id FROM household_memberships WHERE household_id=?)",
        householdId);
    for (String table :
        List.of(
            "notification_events",
            "activity_events",
            "member_away_periods",
            "board_posts",
            "weekly_results",
            "household_weeks",
            "chore_completions",
            "chore_assignment_assignees",
            "chore_assignments")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id=?", householdId);
    }
    jdbc.update(
        "DELETE FROM recurring_chore_assignment_announcements WHERE schedule_id IN"
            + " (SELECT id FROM chore_schedules WHERE household_id=?)",
        householdId);
    for (String table : List.of("chore_schedules", "chores", "household_memberships")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id=?", householdId);
    }
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    people.forEach(id -> jdbc.update("DELETE FROM users WHERE id=?", id));
    jdbc.update("DELETE FROM users WHERE email LIKE 'crowd-%@example.test'");
  }

  @Test
  void openingAPlannedHouseWritesNothingAndCostsTheSameHoweverManyTurnsArePlanned() {
    chores(40);
    occurrenceService.generateHousehold(householdId);
    assertThat(plannedTurns()).isBetween(800, 900);
    assertSettled(LIMIT);
  }

  @Test
  void aHouseWithSomeoneAwayCostsAboutTheSame() {
    chores(40);
    occurrenceService.generateHousehold(householdId);
    // Covered and paused turns are checked again on every visit, without a query each.
    awayModeService.set(
        householdId,
        people.get(1),
        new AwayPeriodRequest(TODAY.plusDays(1), TODAY.plusDays(14), false, false),
        auth(people.get(1)));
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_assignments WHERE household_id=?"
                    + " AND (away_paused OR away_from_user_id IS NOT NULL)",
                Integer.class,
                householdId))
        .isGreaterThan(50);
    assertSettled(LIMIT + 60);
  }

  @Test
  void theChoresListCostsTheSameHoweverManyChoresThereAre() {
    chores(2);
    long few = statementsOf(() -> choreService.listChores(householdId, false, auth(owner())));
    chores(20);
    assertThat(statementsOf(() -> choreService.listChores(householdId, false, auth(owner()))))
        .isEqualTo(few);
  }

  @Test
  void titlesCostTheSameHoweverManyPeopleThereAre() {
    assertThat(statementsOf(() -> titleService.worn(householdId, people)))
        .isEqualTo(statementsOf(() -> titleService.worn(householdId, people.getFirst())));
    assertThat(titleService.worn(householdId, people)).containsOnlyKeys(people);
  }

  private UUID owner() {
    return people.getFirst();
  }

  private static long statementsOf(Runnable read) {
    StatementCounter.reset();
    read.run();
    return StatementCounter.statements().size();
  }

  @Test
  void aNewDayPlansOnlyTheNewDay() {
    chores(8);
    occurrenceService.generateHousehold(householdId);
    List<String> before = turns();

    pin(TODAY.plusDays(1));
    occurrenceService.generateHousehold(householdId);

    List<String> after = turns();
    // Every turn there was is untouched (same row, people and time written), and new ones follow.
    assertThat(after).containsAll(before).hasSizeGreaterThan(before.size());
    assertSettled(LIMIT);
  }

  @Test
  void anotherHomesHistoryIsNeverRead() {
    chores(8);
    occurrenceService.generateHousehold(householdId);
    neighborWithALongHistory();
    UUID viewer = people.getFirst();
    assertThat(
            rowsScanned(() -> occurrenceService.dashboard(householdId, auth(viewer)))
                + rowsScanned(
                    () -> occurrenceService.myChores(householdId, "UPCOMING", auth(viewer)))
                + rowsScanned(
                    () -> occurrenceService.myChores(householdId, "COMPLETED", auth(viewer)))
                + rowsScanned(() -> badgeService.sync(viewer))
                + rowsScanned(() -> boardListService.shoppingSummary(householdId, ZoneOffset.UTC))
                + rowsScanned(() -> users.findByEmailIgnoreCase(viewer + "@example.test")))
        .isZero();
  }

  @Test
  void anotherHomesOpenTurnsAreNeverRead() {
    chores(40);
    occurrenceService.generateHousehold(householdId);
    UUID choreId = neighbor();
    UUID neighborId = neighbors.getLast();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (household_id, chore_id, scheduled_for, planned_for, due_at, status, title_snapshot,
                 priority_snapshot, difficulty_snapshot)
            SELECT ?, ?, DATE '2026-01-01' + n % 300, DATE '2026-01-01' + n % 300,
                   TIMESTAMPTZ '2026-01-01 12:00:00+00' + n % 300 * INTERVAL '1 day',
                   CASE WHEN n % 3 = 0 THEN 'COMPLETED' ELSE 'PENDING' END, 'Theirs', 'NORMAL', 1
            FROM generate_series(1, 9000) n
            """,
        neighborId, choreId);
    jdbc.execute("ANALYZE");
    Authentication viewer = auth(owner());
    long before = turnsOfAllHomesRead();
    occurrenceService.dashboard(householdId, viewer);
    occurrenceService.myChores(householdId, "UPCOMING", viewer);
    occurrenceService.myChores(householdId, "COMPLETED", viewer);
    assertThat(turnsOfAllHomesRead() - before).isLessThan(3000);
  }

  /** Entries read so far from the two indexes that hold every home's turns by status only. */
  private long turnsOfAllHomesRead() {
    jdbc.execute("SELECT pg_stat_force_next_flush()");
    return jdbc.queryForObject(
        """
            SELECT SUM(idx_tup_read) FROM pg_stat_user_indexes
            WHERE indexrelname IN ('ix_assignments_due_pending', 'ix_assignments_status')
            """,
        Long.class);
  }

  @Test
  void aWeekIsReadWithoutTheHomesOlderHistory() {
    neighborWithALongHistory();
    assertThat(
            counted(
                """
                    SELECT COALESCE(SUM(idx_scan), 0) FROM pg_stat_xact_user_tables
                    WHERE relname='chore_completions'
                    """,
                () ->
                    assertThat(
                            occurrenceCredits.loadWeek(
                                neighbors.getFirst(),
                                ZoneOffset.UTC,
                                LocalDate.of(2026, 10, 19),
                                Instant.parse("2026-10-26T12:00:00Z")))
                        .hasSize(140)))
        .isLessThan(300);
  }

  @Test
  void noRequestHoldsOneConnectionWhileItWaitsForAnother() {
    chores(1);
    occurrenceService.generateHousehold(householdId);
    UUID turn =
        jdbc.queryForObject(
            "SELECT id FROM chore_assignments WHERE household_id=?"
                + " ORDER BY scheduled_for, id LIMIT 1",
            UUID.class,
            householdId);
    UUID person =
        jdbc.queryForObject(
            "SELECT assigned_to_user_id FROM chore_assignments WHERE id=?", UUID.class, turn);
    Authentication doer = auth(person);
    // A closed week with a result, so there is a recap to show.
    LocalDate week = ProgressWeeks.latestClosedWeek(NOW, ZoneId.of("America/Halifax"));
    closedWeeks(householdId, person, week, 1);
    StatementCounter.reset();
    occurrenceService.complete(householdId, turn, null, doer);
    long scored =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM progress_events WHERE household_id=?", Long.class, householdId);
    momentsService.moments(householdId, doer);
    assertThat(storiesService.recap(householdId, doer).recap()).isNotNull();
    occurrenceService.uncomplete(householdId, turn, doer);
    // Points and medals follow the commit, each in a transaction of its own, before the answer.
    assertThat(scored).isPositive();
    assertThat(StatementCounter.mostConnectionsHeld()).isEqualTo(1);
  }

  @Test
  void aFailureAfterACommitStopsNeitherTheCallerNorTheOtherWork() {
    List<String> done = new ArrayList<>();
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status ->
                TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                      @Override
                      public void afterCommit() {
                        AfterRelease.run(
                            () -> {
                              throw new IllegalStateException("planned failure");
                            });
                        AfterRelease.run(() -> done.add("other work"));
                      }
                    }));
    assertThat(done).containsExactly("other work");
  }

  /** Rows read by walking through a whole table with every home's history in it. */
  private long rowsScanned(Runnable screen) {
    return counted(
        """
            SELECT COALESCE(SUM(seq_tup_read), 0) FROM pg_stat_xact_user_tables
            WHERE relname IN ('chore_assignments', 'weekly_results', 'chore_completions',
                              'board_list_items', 'users')
            """,
        screen);
  }

  /** How much PostgreSQL's own {@code counter} goes up while {@code work} runs. */
  private long counted(String counter, Runnable work) {
    return new TransactionTemplate(transactionManager)
        .execute(
            status -> {
              long before = jdbc.queryForObject(counter, Long.class);
              work.run();
              return jdbc.queryForObject(counter, Long.class) - before;
            });
  }

  @Test
  void aMinuteWithNothingDueCostsTheNotificationJobTheSameHoweverManyHomesThereAre() {
    neighborWithAPlannedTurn();
    long one = statementsOfAQuietRun();
    for (int i = 0; i < 3; i++) {
      neighborWithAPlannedTurn();
    }
    assertThat(statementsOfAQuietRun()).isEqualTo(one);
  }

  /** The run after the one that planned every reminder. */
  private long statementsOfAQuietRun() {
    notificationScheduler.run();
    for (UUID home : neighbors) {
      assertThat(
              jdbc.queryForObject(
                  """
                      SELECT COUNT(*) FROM notifications n
                      JOIN notification_events e ON e.id=n.event_id
                      WHERE e.household_id=? AND n.status='PENDING'
                      """,
                  Integer.class,
                  home))
          .isPositive();
    }
    StatementCounter.reset();
    notificationScheduler.run();
    return StatementCounter.statements().size();
  }

  private void neighborWithAPlannedTurn() {
    UUID choreId = neighbor();
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for, due_at,
                 status, title_snapshot, priority_snapshot, difficulty_snapshot)
            VALUES (?, ?, ?, CURRENT_DATE + 5, CURRENT_DATE + 5, NOW() + INTERVAL '5 days',
                    'PENDING', 'Later', 'NORMAL', 1)
            """,
        neighbors.getLast(),
        choreId,
        people.get(3));
  }

  /** Another home with one chore, whose id is returned. */
  private UUID neighbor() {
    UUID neighborId = UUID.randomUUID();
    neighbors.add(neighborId);
    UUID choreId = UUID.randomUUID();
    UUID neighbor = people.get(3);
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) VALUES (?, 'Next', 'UTC', ?)",
        neighborId,
        neighbor);
    jdbc.update(
        "INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)"
            + " VALUES (?, ?, 'OWNER', 'ACTIVE', NOW())",
        neighborId,
        neighbor);
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, created_by_user_id) VALUES (?, ?, 'Old', ?)",
        choreId,
        neighborId,
        neighbor);
    return choreId;
  }

  /** {@code count} closed weeks up to {@code last}, with a result for {@code person} in each. */
  private void closedWeeks(UUID household, UUID person, LocalDate last, int count) {
    jdbc.update(
        """
            INSERT INTO household_weeks
                (household_id, week_start, closes_at, due_count, done_count, on_time_count, perfect,
                 outcome, house_streak_after, active_members)
            SELECT ?, week, week + INTERVAL '7 days 12 hours', 1, 1, 1, TRUE, 'MET', 0, 1
            FROM (SELECT CAST(? AS date) - n * 7 AS week FROM generate_series(0, ? - 1) n) weeks
            """,
        household,
        last,
        count);
    jdbc.update(
        """
            INSERT INTO weekly_results
                (household_id, user_id, week_start, counted, done, on_time, unfinished, outcome,
                 points, rank, streak_after, shields_after)
            SELECT household_id, ?, week_start, 1, 1, 1, 0, 'CLEAN', 10, 1, 0, 0
            FROM household_weeks WHERE household_id=?
            """,
        person,
        household);
  }

  private void neighborWithALongHistory() {
    UUID choreId = neighbor();
    UUID neighborId = neighbors.getLast();
    UUID neighbor = people.get(3);
    jdbc.update(
        """
            INSERT INTO chore_assignments
                (household_id, chore_id, scheduled_for, planned_for, status, title_snapshot,
                 priority_snapshot, difficulty_snapshot)
            SELECT ?, ?, DATE '2026-12-31' - n % 2000, DATE '2026-12-31' - n % 2000, 'COMPLETED',
                   'Old', 'NORMAL', 1
            FROM generate_series(1, 40000) n
            """,
        neighborId, choreId);
    closedWeeks(neighborId, neighbor, LocalDate.of(2026, 1, 5), 3000);
    jdbc.update(
        """
            INSERT INTO chore_completions
                (household_id, assignment_id, completed_by_user_id, completed_at, effort_points)
            SELECT household_id, id, ?, scheduled_for + INTERVAL '15 hours', 1
            FROM chore_assignments WHERE household_id=?
            """,
        neighbor,
        neighborId);
    UUID listId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO board_lists (id, household_id, name, is_default) VALUES (?, ?, 'Shop', TRUE)",
        listId,
        neighborId);
    jdbc.update(
        """
            INSERT INTO board_list_items (list_id, household_id, name, bought_at, bought_on)
            SELECT ?, ?, 'Item ' || n, NOW(), CURRENT_DATE FROM generate_series(1, 2000) n
            """,
        listId,
        neighborId);
    jdbc.update(
        """
            INSERT INTO users (email, password_hash, display_name)
            SELECT 'crowd-' || n || '@example.test', gen_random_uuid()::text, 'Crowd'
            FROM generate_series(1, 2000) n
            """);
    // Everything, as autovacuum would: a table without statistics makes PostgreSQL guess.
    jdbc.execute("ANALYZE");
  }

  private void assertSettled(int limit) {
    List<String> before = turns();
    for (UUID viewer : List.of(people.get(0), people.get(1))) {
      for (Runnable screen :
          List.<Runnable>of(
              () -> occurrenceService.generateHousehold(householdId),
              () -> occurrenceService.myChores(householdId, "UPCOMING", auth(viewer)),
              () -> occurrenceService.dashboard(householdId, auth(viewer)))) {
        StatementCounter.reset();
        screen.run();
        assertThat(StatementCounter.writes()).isEmpty();
        assertThat(StatementCounter.statements()).hasSizeBetween(1, limit);
      }
    }
    assertThat(turns()).isEqualTo(before);
  }

  /** Every turn with its people and when it was last written. */
  private List<String> turns() {
    return jdbc.queryForList(
        """
            SELECT a.id || ' ' || a.planned_for || ' ' || a.status || ' ' || a.updated_at || ' '
                   || COALESCE((SELECT string_agg(aa.user_id || '@' || aa.created_at, ','
                                                  ORDER BY aa.user_id)
                                FROM chore_assignment_assignees aa WHERE aa.assignment_id=a.id), '')
            FROM chore_assignments a WHERE a.household_id=? ORDER BY 1
            """,
        String.class,
        householdId);
  }

  private int plannedTurns() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM chore_assignments WHERE household_id=? AND status='PENDING'",
        Integer.class,
        householdId);
  }

  /** Every kind and strategy, eight at a time: about 172 planned turns per eight chores. */
  void chores(int count) {
    for (int i = 0; i < count; i++) {
      switch (i % 8) {
        case 0 -> chore(i, "CALENDAR", "FREQ=DAILY", "ROUND_ROBIN", people, "");
        case 1 -> chore(i, "CALENDAR", "FREQ=DAILY", "ROUND_ROBIN", people, ",\"everyone\":true");
        case 2 ->
            chore(
                i,
                "CALENDAR",
                "FREQ=DAILY",
                "ROUND_ROBIN",
                people,
                ",\"rotationWeeks\":1,\"rotationStartsOn\":\"2027-03-01\"");
        case 3 -> chore(i, "CALENDAR", "FREQ=DAILY", "BALANCED", people, "");
        case 4 -> chore(i, "CALENDAR", "FREQ=DAILY", "FIXED", List.of(people.get(1)), "");
        case 5 ->
            chore(i, "CALENDAR", "FREQ=DAILY;INTERVAL=2", "RANDOM", people, ",\"peopleNeeded\":2");
        case 6 ->
            chore(
                i,
                "CALENDAR",
                i % 16 == 6 ? "FREQ=ONCE" : "FREQ=WEEKLY;BYDAY=MO,TH",
                "ROUND_ROBIN",
                people,
                ",\"peopleNeeded\":2");
        default ->
            chore(
                i, i % 16 == 7 ? "AFTER_COMPLETION" : "AS_NEEDED", null, "ROUND_ROBIN", people, "");
      }
    }
  }

  private void chore(
      int number, String kind, String rule, String strategy, List<UUID> pool, String settings) {
    UUID choreId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, difficulty, created_by_user_id)"
            + " VALUES (?, ?, ?, ?, ?)",
        choreId,
        householdId,
        "Chore " + number,
        1 + number % 5,
        people.getFirst());
    String ids = String.join("\",\"", pool.stream().map(UUID::toString).toList());
    jdbc.update(
        """
            INSERT INTO chore_schedules
                (household_id, chore_id, kind, recurrence_rule, timezone, starts_on, due_time,
                 assignment_strategy, fixed_assignee_user_id, strategy_config,
                 interval_count, interval_unit, backstop_days)
            VALUES (?, ?, ?, ?, 'America/Halifax', ?, ?, ?, ?, ?::jsonb, ?, ?, ?)
            """,
        householdId,
        choreId,
        kind,
        rule,
        "FREQ=ONCE".equals(rule) ? TODAY.plusDays(5) : TODAY,
        LocalTime.of(18, number),
        strategy,
        "FIXED".equals(strategy) ? pool.getFirst() : null,
        "{\"participantUserIds\":[\"" + ids + "\"]" + settings + "}",
        "AFTER_COMPLETION".equals(kind) ? 3 : null,
        "AFTER_COMPLETION".equals(kind) ? "DAY" : null,
        "AS_NEEDED".equals(kind) ? 2 : null);
  }

  private void pin(LocalDate day) {
    OffsetDateTime at = day.atTime(14, 0).atOffset(ZoneOffset.UTC);
    occurrenceService.useClock(Clock.fixed(at.toInstant(), ZoneOffset.UTC));
    awayModeService.useClock(Clock.fixed(at.toInstant(), ZoneOffset.UTC));
  }

  private Authentication auth(UUID userId) {
    return new UsernamePasswordAuthenticationToken(userId + "@example.test", null);
  }
}
