package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.dto.chore.DashboardResponse;
import com.dirtyduty.app.dto.progress.ProgressHouseholdResponse;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.ProgressService;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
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

/**
 * One Progress week (F52, F73): Home's house card and Progress's house figure read the same open
 * week, which turns over at Monday 12:00 household time, here in Halifax (UTC-4 that week).
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class HomeProgressWeekIntegrationTest {
  private static final ZoneId HALIFAX = ZoneId.of("America/Halifax");
  private static final LocalDate MON = LocalDate.of(2027, 3, 8);
  private static final AtomicReference<Instant> NOW = new AtomicReference<>(Instant.EPOCH);

  @TestConfiguration
  static class SettableClock {
    @Bean
    @Primary
    Clock settableClock() {
      return new Clock() {
        @Override
        public ZoneId getZone() {
          return ZoneOffset.UTC;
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
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private ProgressService progressService;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID owner;
  private UUID ana;

  @BeforeEach
  void setUp() {
    owner = createUser("owner");
    ana = createUser("ana");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled)"
            + " VALUES (?, 'Week', 'America/Halifax', ?, TRUE)",
        householdId,
        owner);
    addMember(owner, "OWNER");
    addMember(ana, "MEMBER");
  }

  @AfterEach
  void cleanFixtures() {
    occurrenceService.useClock(null);
    NOW.set(Instant.EPOCH);
    jdbc.update("DELETE FROM chore_completions WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", householdId);
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID userId : userIds) {
      jdbc.update("DELETE FROM users WHERE id=?", userId);
    }
    userIds.clear();
  }

  @Test
  void lastWeeksOverdueChoreDoneMondayAfternoonGivesTheSameHousePercentOnHomeAndProgress() {
    // Last week's Friday chore, still overdue on Monday; this week's Tuesday and Wednesday ones.
    UUID friday = occurrence("Bins", MON.minusDays(3), ana);
    UUID tuesday = occurrence("Dishes", MON.plusDays(1), owner);
    occurrence("Laundry", MON.plusDays(2), ana);
    complete(tuesday, owner, MON.atTime(11, 0));
    complete(friday, ana, MON.atTime(14, 0));

    // 11:59: last week is still open. Friday's chore isn't done yet (that's at 14:00); this
    // week's two don't count yet.
    at(MON.atTime(11, 59));
    assertSameHouseFigure(0, 1);

    // 12:00: the new week is open. Friday's chore belongs to the closed week.
    at(MON.atTime(12, 0));
    assertSameHouseFigure(1, 2);

    // 15:00: Friday's chore was done at 14:00. Home and Progress still agree: one of two, 50%.
    at(MON.atTime(15, 0));
    DashboardResponse.WeekSummary home = assertSameHouseFigure(1, 2);
    assertThat(home.completionPercentage()).isEqualTo(50.0);
  }

  private DashboardResponse.WeekSummary assertSameHouseFigure(int done, int due) {
    DashboardResponse.WeekSummary home =
        occurrenceService.dashboard(householdId, auth(owner)).weekSummary();
    ProgressHouseholdResponse.ThisWeek progress =
        progressService.household(householdId, auth(owner)).thisWeek();
    assertThat(home.completedCount()).isEqualTo(done).isEqualTo(progress.done());
    assertThat(home.totalCount()).isEqualTo(due).isEqualTo(progress.due());
    assertThat(BigDecimal.valueOf(home.completionPercentage()).setScale(1, RoundingMode.HALF_UP))
        .isEqualTo(
            progress.rate() == null
                ? BigDecimal.ZERO.setScale(1)
                : progress.rate().movePointRight(2).setScale(1, RoundingMode.HALF_UP));
    return home;
  }

  private void at(LocalDateTime local) {
    Instant instant = local.atZone(HALIFAX).toInstant();
    NOW.set(instant);
    occurrenceService.useClock(Clock.fixed(instant, ZoneOffset.UTC));
  }

  /** A one-off occurrence due at 21:00 Halifax time on {@code day} (no schedule). */
  private UUID occurrence(String title, LocalDate day, UUID person) {
    UUID chore = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, created_by_user_id) VALUES (?, ?, ?, ?)",
        chore,
        householdId,
        title,
        owner);
    UUID occurrence = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO chore_assignments
            (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for, due_at,
             status, title_snapshot, priority_snapshot, difficulty_snapshot)
        VALUES (?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, 'NORMAL', 1)
        """,
        occurrence,
        householdId,
        chore,
        person,
        day,
        day,
        day.atTime(21, 0).atZone(HALIFAX).toOffsetDateTime(),
        title);
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)"
            + " VALUES (?, ?, ?)",
        householdId,
        occurrence,
        person);
    return occurrence;
  }

  private void complete(UUID occurrence, UUID by, LocalDateTime local) {
    jdbc.update(
        "INSERT INTO chore_completions (household_id, assignment_id, completed_by_user_id, "
            + "completed_at, effort_points) VALUES (?, ?, ?, ?, 1)",
        householdId,
        occurrence,
        by,
        local.atZone(HALIFAX).toOffsetDateTime());
    TestCompletionCredits.creditCompleters(jdbc, householdId);
    jdbc.update("UPDATE chore_assignments SET status='COMPLETED' WHERE id=?", occurrence);
  }

  private UUID createUser(String label) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, NULL, ?)",
        id,
        "home-week-" + label + "-" + id + "@example.test",
        "Week " + label);
    return id;
  }

  private void addMember(UUID userId, String role) {
    jdbc.update(
        """
        INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
        VALUES (?, ?, ?, 'ACTIVE', TIMESTAMPTZ '2027-01-01 00:00:00+00')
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
