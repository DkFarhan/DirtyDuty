package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.dto.household.AwayPeriodRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.support.StatementCounter;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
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
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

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

  @TestConfiguration
  static class Counting {
    @Bean
    static StatementCounter statementCounter() {
      return new StatementCounter();
    }
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private AwayModeService awayModeService;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> people = new ArrayList<>();
  private UUID householdId;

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
