package com.dirtyduty.app.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.household.CreateHouseholdRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.service.AuthService;
import com.dirtyduty.app.service.ChoreService;
import com.dirtyduty.app.service.HouseholdInviteLinkService;
import com.dirtyduty.app.service.HouseholdService;
import com.dirtyduty.app.service.OccurrenceService;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** C2: step events are written once, only for committed actions, and survive account deletion. */
@SpringBootTest
class ProductEventsIntegrationTest {

  @Autowired private AuthService authService;
  @Autowired private HouseholdService householdService;
  @Autowired private HouseholdInviteLinkService linkService;
  @Autowired private ChoreService choreService;
  @Autowired private OccurrenceService occurrenceService;
  @Autowired private ProductEvents productEvents;
  @Autowired private ProductEventRollup rollup;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JsonMapper jsonMapper;
  @MockitoBean private WebPushClient webPushClient;

  @Test
  void theSetupFlowWritesEachStepOnceForTheRightPeople() {
    Person owner = register("owner");
    assertThat(events(owner.id(), "account_created")).isEqualTo(1);
    assertThat(prop(owner.id(), "account_created", "method")).isEqualTo("EMAIL");

    UUID householdId = createHousehold(owner);
    assertThat(prop(owner.id(), "first_household", "path")).isEqualTo("CREATED");
    assertThat(events(owner.id(), "first_chore_setup")).isZero();
    assertThat(events(owner.id(), "has_housemate")).isZero();

    choreService.createChore(householdId, chore("Bins"), owner.auth());
    choreService.createChore(householdId, chore("Dishes"), owner.auth());
    assertThat(events(owner.id(), "first_chore_setup")).isEqualTo(1);

    // A later joiner counts when they join a household that already has a chore.
    Person member = register("member");
    String token = linkService.getLink(householdId, owner.auth()).token();
    linkService.join(token, member.auth());
    assertThat(prop(member.id(), "first_household", "path")).isEqualTo("JOINED");
    assertThat(events(member.id(), "first_chore_setup")).isEqualTo(1);
    assertThat(events(owner.id(), "has_housemate")).isEqualTo(1);
    assertThat(events(member.id(), "has_housemate")).isEqualTo(1);

    UUID first = assignment(householdId, owner.id());
    UUID second = assignment(householdId, owner.id());
    occurrenceService.complete(householdId, first, owner.auth());
    occurrenceService.complete(householdId, second, owner.auth());
    assertThat(events(owner.id(), "first_completion")).isEqualTo(1);
    assertThat(events(member.id(), "first_completion")).isZero();

    // Callbacks can commit out of order: a later completion recorded first is corrected to the
    // earliest one when that one's callback lands.
    UUID earliest =
        jdbc.queryForObject(
            "SELECT id FROM chore_completions WHERE completed_by_user_id=?"
                + " ORDER BY completed_at LIMIT 1",
            UUID.class,
            owner.id());
    jdbc.update(
        "UPDATE product_events SET occurred_at = occurred_at + INTERVAL '1 hour'"
            + " WHERE user_id=? AND name='first_completion'",
        owner.id());
    productEvents.completed(earliest);
    assertThat(
            jdbc.queryForObject(
                "SELECT e.occurred_at = c.completed_at FROM product_events e, chore_completions c"
                    + " WHERE e.user_id=? AND e.name='first_completion' AND c.id=?",
                Boolean.class,
                owner.id(),
                earliest))
        .isTrue();
  }

  @Test
  void retriesAndRacesCountAStepOnce() throws Exception {
    Person owner = register("racer");
    UUID householdId = createHousehold(owner);
    Person member = register("racer-member");
    jdbc.update(
        "INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)"
            + " VALUES (?, ?, 'MEMBER', 'ACTIVE', NOW())",
        householdId,
        member.id());

    int threads = 8;
    CyclicBarrier start = new CyclicBarrier(threads);
    ExecutorService pool = Executors.newFixedThreadPool(threads);
    try {
      List<Future<?>> calls = new ArrayList<>();
      for (int i = 0; i < threads; i++) {
        calls.add(
            pool.submit(
                (Callable<Void>)
                    () -> {
                      start.await(5, TimeUnit.SECONDS);
                      productEvents.accountCreated(member.id(), ProductEvents.METHOD_EMAIL);
                      productEvents.joinedHousehold(member.id(), householdId, false);
                      productEvents.emailVerified(member.id());
                      return null;
                    }));
      }
      for (Future<?> call : calls) call.get(20, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
    assertThat(events(member.id(), "account_created")).isEqualTo(1);
    assertThat(events(member.id(), "first_household")).isEqualTo(1);
    assertThat(events(member.id(), "has_housemate")).isEqualTo(1);
    assertThat(events(owner.id(), "has_housemate")).isEqualTo(1);
    // Never verified: nothing to record.
    assertThat(events(member.id(), "email_verified")).isZero();
  }

  @Test
  void anEventWriteWaitsForTheHouseholdBeforeLockingAnyoneSoExitsDontDeadlock() throws Exception {
    Person owner = register("lock-owner");
    UUID householdId = createHousehold(owner);
    choreService.createChore(householdId, chore("Bins"), owner.auth());
    jdbc.update(
        "DELETE FROM product_events WHERE user_id=? AND name='first_chore_setup'", owner.id());

    // As a leave, removal or account deletion does: the household first, then the people in it.
    CountDownLatch householdLocked = new CountDownLatch(1);
    CountDownLatch writerStarted = new CountDownLatch(1);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    try {
      Future<?> exit =
          pool.submit(
              () ->
                  new TransactionTemplate(transactionManager)
                      .executeWithoutResult(
                          status -> {
                            jdbc.execute("SET LOCAL lock_timeout = '5s'");
                            jdbc.queryForList(
                                "SELECT id FROM households WHERE id=? FOR UPDATE",
                                UUID.class,
                                householdId);
                            householdLocked.countDown();
                            awaitQuietly(writerStarted);
                            sleepQuietly(300); // let the writer reach its lock
                            jdbc.update("UPDATE users SET updated_at=NOW() WHERE id=?", owner.id());
                          }));
      assertThat(householdLocked.await(5, TimeUnit.SECONDS)).isTrue();
      Future<?> writer =
          pool.submit(
              () -> {
                writerStarted.countDown();
                productEvents.choreActive(householdId);
              });
      exit.get(15, TimeUnit.SECONDS);
      writer.get(15, TimeUnit.SECONDS);
    } finally {
      pool.shutdownNow();
    }
    assertThat(events(owner.id(), "first_chore_setup")).isEqualTo(1);
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      if (!latch.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("latch timed out");
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(exception);
    }
  }

  private static void sleepQuietly(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
    }
  }

  @Test
  void aRolledBackActionLogsNothing() {
    Person owner = register("rollback");
    TransactionTemplate transaction = new TransactionTemplate(transactionManager);
    transaction.executeWithoutResult(
        status -> {
          householdService.createHousehold(
              new CreateHouseholdRequest("Gone Home", "UTC", null), owner.auth());
          status.setRollbackOnly();
        });
    assertThatThrownBy(
            () ->
                transaction.executeWithoutResult(
                    status -> {
                      householdService.createHousehold(
                          new CreateHouseholdRequest("Failing Home", "UTC", null), owner.auth());
                      throw new IllegalStateException("simulated failure after the action");
                    }))
        .isInstanceOf(IllegalStateException.class);
    assertThat(events(owner.id(), "first_household")).isZero();
  }

  @Test
  void appActiveIsOncePerDayAndReturnedWeekComesOnDaySeven() {
    Person person = register("active");
    OffsetDateTime signedUp = OffsetDateTime.of(2031, 5, 1, 10, 0, 0, 0, ZoneOffset.UTC);
    jdbc.update("UPDATE users SET created_at=? WHERE id=?", signedUp, person.id());

    ProductEvents.ActiveDay day0 = at(signedUp.plusHours(1)).active(person.id());
    at(signedUp.plusHours(5)).active(person.id());
    assertThat(events(person.id(), "app_active")).isEqualTo(1);
    assertThat(day0.returnSettled()).isFalse();
    assertThat(day0.returnDueAt()).isEqualTo(Instant.parse("2031-05-08T00:00:00Z"));

    at(signedUp.plusDays(6).plusHours(13)).active(person.id()); // 23:00 on day 6
    assertThat(events(person.id(), "returned_week")).isZero();

    ProductEvents.ActiveDay day7 = at(signedUp.plusDays(7)).active(person.id());
    at(signedUp.plusDays(8)).active(person.id());
    assertThat(day7.returnSettled()).isTrue();
    assertThat(events(person.id(), "returned_week")).isEqualTo(1);
    assertThat(events(person.id(), "app_active")).isEqualTo(4);
  }

  @Test
  void deletingAnAccountKeepsItsEventsInTheTotalsButUnlinksThem() {
    Person owner = register("stayer");
    UUID householdId = createHousehold(owner);
    Person person = register("leaver");
    linkService.join(linkService.getLink(householdId, owner.auth()).token(), person.auth());
    UUID anonId = UUID.randomUUID();
    productEvents.anonymous("visit", anonId, java.util.Map.of("device", "mobile"));
    productEvents.linkAnon(person.id(), anonId);
    List<UUID> eventIds =
        jdbc.queryForList("SELECT id FROM product_events WHERE user_id=?", UUID.class, person.id());
    // account_created, first_household, has_housemate, link_user
    assertThat(eventIds).hasSize(4);
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    long totalBefore = dayTotal(today);

    authService.deleteAccount(person.email(), person.secret(), person.email(), false);

    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM product_events WHERE user_id=?", Long.class, person.id()))
        .isZero();
    // Every one of their events is still there, linked to no account and no household.
    for (UUID eventId : eventIds) {
      assertThat(
              jdbc.queryForMap(
                  "SELECT user_id, household_id FROM product_events WHERE id=?", eventId))
          .containsEntry("user_id", null)
          .containsEntry("household_id", null);
    }
    assertThat(
            jdbc.queryForObject(
                "SELECT anon_id FROM product_events WHERE id IN (?, ?, ?, ?) AND name='link_user'",
                UUID.class,
                eventIds.toArray()))
        .isEqualTo(anonId);
    // The owner's events keep their household.
    assertThat(
            jdbc.queryForObject(
                "SELECT household_id FROM product_events WHERE user_id=? AND name='first_household'",
                UUID.class,
                owner.id()))
        .isEqualTo(householdId);
    assertThat(dayTotal(today)).isEqualTo(totalBefore);
  }

  @Test
  void rollupIsIdempotentAndThePurgeOnlyRemovesOldRawEvents() {
    UUID anonId = UUID.randomUUID();
    OffsetDateTime old = OffsetDateTime.of(2001, 2, 3, 12, 0, 0, 0, ZoneOffset.UTC);
    for (int i = 0; i < 3; i++) {
      jdbc.update(
          "INSERT INTO product_events (name, occurred_at, anon_id, props)"
              + " VALUES ('visit', ?, ?, '{\"device\":\"desktop\"}'::jsonb)",
          old.plusMinutes(i),
          anonId);
    }
    LocalDate day = old.toLocalDate();
    rollup.rollUp(day);
    rollup.rollUp(day);
    assertThat(
            jdbc.queryForList(
                "SELECT count, unique_anons FROM product_event_daily"
                    + " WHERE day=? AND name='visit' AND device='desktop'",
                day))
        .singleElement()
        .satisfies(
            row -> {
              assertThat(((Number) row.get("count")).longValue()).isEqualTo(3);
              assertThat(((Number) row.get("unique_anons")).longValue()).isEqualTo(1);
            });

    jdbc.update(
        "INSERT INTO product_events (name, occurred_at, anon_id) VALUES ('visit', NOW(), ?)",
        anonId);
    assertThat(rollup.purge()).isGreaterThanOrEqualTo(3);
    assertThat(rollup.purge()).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM product_events WHERE anon_id=?", Long.class, anonId))
        .isEqualTo(1);
    // Daily totals are kept forever.
    assertThat(
            jdbc.queryForObject(
                "SELECT SUM(count) FROM product_event_daily WHERE day=? AND name='visit'",
                Long.class,
                day))
        .isEqualTo(3);
  }

  // --- helpers -------------------------------------------------------------------------------

  private record Person(UUID id, String email, String secret) {
    Authentication auth() {
      return new UsernamePasswordAuthenticationToken(email, null);
    }
  }

  private Person register(String prefix) {
    String email = "c2-" + prefix + "-" + UUID.randomUUID() + "@example.test";
    // Generated per run: no credential-like literals in the source.
    String secret = "Pw-" + UUID.randomUUID();
    UUID id = authService.register(new RegisterRequest("C2 " + prefix, email, secret)).userId();
    return new Person(id, email, secret);
  }

  private UUID createHousehold(Person owner) {
    return householdService
        .createHousehold(new CreateHouseholdRequest("C2 Home", "UTC", null), owner.auth())
        .id();
  }

  private static ChoreRequest chore(String title) {
    return new ChoreRequest(title, null, null, null, null, null, false, null);
  }

  /** A to-do occurrence for someone, as QuietHoursIntegrationTest makes them. */
  private UUID assignment(UUID householdId, UUID assignee) {
    UUID choreId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO chores (id, household_id, title, created_by_user_id) VALUES (?, ?, ?, ?)",
        choreId,
        householdId,
        "C2 chore",
        assignee);
    UUID id = UUID.randomUUID();
    LocalDate day = LocalDate.now(ZoneOffset.UTC);
    jdbc.update(
        """
        INSERT INTO chore_assignments
            (id, household_id, chore_id, assigned_to_user_id, scheduled_for, planned_for,
             status, title_snapshot, priority_snapshot, difficulty_snapshot)
        VALUES (?, ?, ?, ?, ?, ?, 'PENDING', 'C2 chore', 'NORMAL', 1)
        """,
        id,
        householdId,
        choreId,
        assignee,
        day,
        day);
    jdbc.update(
        "INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)"
            + " VALUES (?, ?, ?)",
        householdId,
        id,
        assignee);
    return id;
  }

  private ProductEvents at(OffsetDateTime now) {
    return new ProductEvents(
        jdbc, transactionManager, jsonMapper, Clock.fixed(now.toInstant(), ZoneOffset.UTC));
  }

  private long events(UUID userId, String name) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM product_events WHERE user_id=? AND name=?", Long.class, userId, name);
  }

  private String prop(UUID userId, String name, String key) {
    return jdbc.queryForObject(
        "SELECT props->>? FROM product_events WHERE user_id=? AND name=?",
        String.class,
        key,
        userId,
        name);
  }

  private long dayTotal(LocalDate day) {
    rollup.rollUp(day);
    Long total =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(count), 0) FROM product_event_daily WHERE day=?", Long.class, day);
    return total == null ? 0 : total;
  }
}
