package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.board.BoardPostRequest;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreRequestCreate;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.notification.NotificationPageResponse;
import com.dirtyduty.app.dto.notification.NotificationResponse;
import com.dirtyduty.app.dto.progress.ThanksRequest;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.notification.NotificationRetention;
import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.ThanksService;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** The paged list, marking read up to a cutoff, the 30-day cleanup, and that it never resends. */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.chores.generation.enabled=false"
    })
class NotificationListAndRetentionIntegrationTest {
  @Autowired private JdbcTemplate jdbc;
  @Autowired private NotificationService notifications;
  @Autowired private NotificationRetention retention;
  @Autowired private NotificationScheduler scheduler;
  @Autowired private ChoreService chores;
  @Autowired private OccurrenceService occurrences;
  @Autowired private ChoreRequestService requests;
  @Autowired private BoardPostService board;
  @Autowired private ThanksService thanks;
  @Autowired private PlatformTransactionManager transactionManager;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private final OffsetDateTime now =
      OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
  private UUID householdId;
  private UUID ana;
  private UUID ben;

  @BeforeEach
  void setUp() {
    ana = createUser("Ana");
    ben = createUser("Ben");
    householdId = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled)"
            + " VALUES (?, 'Notices', 'UTC', ?, TRUE)",
        householdId,
        ana);
    addMember(ana, "OWNER");
    addMember(ben, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    board.useClock(null);
    for (UUID id : userIds) {
      jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", id);
    }
    for (String table :
        List.of(
            "notification_events",
            "activity_events",
            "board_posts",
            "chore_requests",
            "chore_completions",
            "chore_assignment_assignees",
            "chore_assignments",
            "chore_schedules",
            "chores",
            "household_memberships")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id=?", householdId);
    }
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
    for (UUID id : userIds) {
      jdbc.update("DELETE FROM users WHERE id=?", id);
    }
  }

  // ---- List ------------------------------------------------------------------------------------

  @Test
  void pagesNeverRepeatOrSkipEqualTimesAndShowOnlyYourOwn() {
    for (int i = 0; i < 65; i++) {
      delivered(ana, now); // all at the same instant
    }
    UUID bens = delivered(ben, now);

    NotificationPageResponse first = notifications.page(null, auth(ana));
    assertThat(first.items()).hasSize(NotificationService.PAGE_SIZE);
    assertThat(first.newCount()).isEqualTo(65);
    // One that arrives while scrolling is newer than the cursor: the next pages don't shift.
    UUID late = delivered(ana, now.plusSeconds(5));
    NotificationPageResponse second = notifications.page(first.nextCursor(), auth(ana));
    NotificationPageResponse third = notifications.page(second.nextCursor(), auth(ana));

    List<UUID> ids = new ArrayList<>();
    for (NotificationPageResponse page : List.of(first, second, third)) {
      ids.addAll(page.items().stream().map(NotificationResponse::id).toList());
    }
    assertThat(ids).hasSize(65).doesNotHaveDuplicates().doesNotContain(late, bens);
    assertThat(third.nextCursor()).isNull();
    assertThatThrownBy(() -> notifications.page("nonsense", auth(ana)))
        .isInstanceOf(InvalidHouseholdException.class);
    assertThatThrownBy(() -> notifications.targetAvailable(bens, auth(ana)))
        .isInstanceOf(ResourceNotFoundException.class);
  }

  @Test
  void theArrayForOlderAppsIsCapped() {
    for (int i = 0; i < NotificationService.LEGACY_LIST_LIMIT + 1; i++) {
      delivered(ana, now.minusMinutes(i));
    }
    assertThat(notifications.list(auth(ana))).hasSize(NotificationService.LEGACY_LIST_LIMIT);
  }

  @Test
  void readUpToLeavesLaterOnesAndOtherPeopleAlone() {
    UUID older = delivered(ana, now.minusDays(3));
    UUID newest = delivered(ana, now);
    UUID bens = delivered(ben, now.minusDays(1));
    String readUpTo = notifications.page(null, auth(ana)).readUpTo();
    UUID sameInstantLaterId = delivered(ana, now, new UUID(-1L, -1L));
    UUID later = delivered(ana, now.plusSeconds(1));

    OffsetDateTime readAt = notifications.markReadUpTo(readUpTo, auth(ana));

    assertThat(readAt(older)).isEqualTo(readAt);
    assertThat(readAt(newest)).isEqualTo(readAt);
    assertThat(readAt(sameInstantLaterId)).isNull();
    assertThat(readAt(later)).isNull();
    assertThat(readAt(bens)).isNull();
    assertThat(notifications.unreadCount(auth(ana))).isEqualTo(2);
  }

  /** Delivered times are taken before the commit, so an "older" one can still appear later. */
  @Test
  void readUpToLeavesOnesCommittedOrRewordedAfterThePage() {
    UUID shown = delivered(ana, now);
    UUID reworded = delivered(ana, now.minusMinutes(1));
    UUID[] late = new UUID[1];
    String[] readUpTo = new String[1];
    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> {
              late[0] = delivered(ana, now.minusSeconds(1));
              // Ana's phone reads the page while this transaction is still open.
              readUpTo[0] =
                  CompletableFuture.supplyAsync(() -> notifications.page(null, auth(ana)))
                      .join()
                      .readUpTo();
            });
    jdbc.update("UPDATE notifications SET title='2 new chores' WHERE id=?", reworded);

    notifications.markReadUpTo(readUpTo[0], auth(ana));

    assertThat(readAt(shown)).isNotNull();
    assertThat(readAt(late[0])).isNull();
    assertThat(readAt(reworded)).isNull();
  }

  @Test
  void anOpenRequestWaitsAboveTheListInsteadOfInIt() {
    UUID request = askBen(weekly("Bins", ana));

    NotificationPageResponse open = notifications.page(null, auth(ben));
    assertThat(open.waiting())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.id()).isEqualTo(request);
              assertThat(item.householdId()).isEqualTo(householdId);
            });
    // Worded exactly as its notification.
    NotificationResponse ask =
        notifications.list(auth(ben)).stream()
            .filter(item -> request.equals(item.referenceId()))
            .findFirst()
            .orElseThrow();
    assertThat(open.waiting().getFirst().title()).isEqualTo(ask.title());
    assertThat(open.waiting().getFirst().message()).isEqualTo(ask.message());
    assertThat(open.items()).extracting(NotificationResponse::id).doesNotContain(ask.id());
    assertThat(open.newCount()).isEqualTo(open.items().size());
    assertThat(notifications.targetAvailable(ask.id(), auth(ben))).isTrue();

    // Still waiting once its notification has gone: it comes from the request itself.
    jdbc.update("DELETE FROM notifications WHERE id=?", ask.id());
    assertThat(notifications.page(null, auth(ben)).waiting()).hasSize(1);
    requests.decline(householdId, request, auth(ben));
    assertThat(notifications.page(null, auth(ben)).waiting()).isEmpty();
  }

  @Test
  void aNotificationKnowsWhenWhatItOpensIsGone() {
    UUID post = board.create(householdId, headsUp("Hot water off"), auth(ana)).id();
    UUID chore = weekly("Bins", ben);
    UUID bin = occurrence(chore);
    UUID request = askAna(bin);
    UUID aboutPost = delivered(ben, now, "BOARD_POST_NEW", "BOARD_POST", post);
    UUID aboutChore = delivered(ben, now, "CHORE_DUE_SOON", "CHORE_ASSIGNMENT", bin);
    UUID aboutRequest = delivered(ana, now, "REQUEST_HANDOFF_ASK", "CHORE_REQUEST", request);
    assertThat(notifications.targetAvailable(aboutPost, auth(ben))).isTrue();
    assertThat(notifications.targetAvailable(aboutChore, auth(ben))).isTrue();

    board.delete(householdId, post, auth(ana));
    requests.cancel(householdId, request, auth(ben));
    jdbc.update("UPDATE chore_assignments SET status='CANCELLED' WHERE id=?", bin);

    assertThat(notifications.targetAvailable(aboutPost, auth(ben))).isFalse();
    assertThat(notifications.targetAvailable(aboutChore, auth(ben))).isFalse();
    assertThat(notifications.targetAvailable(aboutRequest, auth(ana))).isFalse();
  }

  @Test
  void aRemovedListOrAFormerHouseholdsBoardIsGone() {
    UUID post = board.create(householdId, headsUp("Hot water off"), auth(ana)).id();
    UUID list = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO board_lists (id, household_id, name, created_by_user_id) VALUES (?, ?, ?, ?)",
        list,
        householdId,
        "Shopping",
        ana);
    UUID aboutPost = delivered(ben, now, "BOARD_POST_NEW", "BOARD_POST", post);
    UUID aboutList = delivered(ben, now, "BOARD_LIST_NEEDED_TODAY", "BOARD_LIST", list);
    assertThat(notifications.targetAvailable(aboutList, auth(ben))).isTrue();

    jdbc.update("UPDATE board_lists SET archived_at=NOW() WHERE id=?", list);
    assertThat(notifications.targetAvailable(aboutList, auth(ben))).isFalse();

    jdbc.update(
        "UPDATE household_memberships SET status='LEFT', left_at=NOW() WHERE user_id=?", ben);
    assertThat(notifications.targetAvailable(aboutPost, auth(ben))).isFalse();
  }

  // ---- Cleanup ---------------------------------------------------------------------------------

  @Test
  void cleanupGoesByDeliveryReadOrNotAndKeepsWhatIsOpenOrUnsent() {
    OffsetDateTime old = now.minusDays(31);
    UUID unread = delivered(ana, old);
    UUID read = delivered(ana, old);
    jdbc.update("UPDATE notifications SET read_at=NOW() WHERE id=?", read);
    UUID recent = delivered(ana, now.minusDays(29));
    // Made long ago, delivered recently (kept for someone's return from away).
    UUID deliveredLate = delivered(ana, now.minusDays(2));
    jdbc.update("UPDATE notifications SET created_at=? WHERE id=?", old, deliveredLate);
    UUID pending = delivered(ana, old);
    jdbc.update("UPDATE notifications SET status='PENDING', sent_at=NULL WHERE id=?", pending);
    UUID held = delivered(ana, old);
    webPush(held, "PENDING", now.plusHours(1));
    UUID retrying = delivered(ana, old);
    webPush(retrying, "FAILED", null);
    jdbc.update(
        "UPDATE notification_deliveries SET next_attempt_at=NOW()"
            + " WHERE notification_id=? AND channel='WEB_PUSH'",
        retrying);
    UUID gaveUp = delivered(ana, old);
    webPush(gaveUp, "FAILED", null);
    UUID cancelled = delivered(ana, old);
    jdbc.update("UPDATE notifications SET status='CANCELLED', sent_at=NULL WHERE id=?", cancelled);
    UUID request = askBen(weekly("Bins", ana));
    UUID openAsk = delivered(ben, old, "REQUEST_HANDOFF_ASK", "CHORE_REQUEST", request);

    retention.run();

    assertThat(List.of(unread, read, gaveUp, cancelled)).noneMatch(this::exists);
    assertThat(List.of(recent, deliveredLate, pending, held, retrying, openAsk))
        .allMatch(this::exists);

    requests.decline(householdId, request, auth(ben));
    retention.run();
    assertThat(exists(openAsk)).isFalse();
  }

  /**
   * The deduplication keys go with the rows, so every publisher is run again with its source still
   * there (the harder case: in life the source is a month older too) and must send nothing.
   */
  @Test
  void deletingOldRowsNeverSendsAnythingAgain() {
    // Due 40 days ago and never done, and one due yesterday: every reminder time has passed.
    UUID longOverdue = occurrence(weekly("Mop floors", ben));
    due(longOverdue, now.minusDays(40));
    UUID justOverdue = occurrence(weekly("Wash dishes", ben));
    due(justOverdue, now.minusDays(1));
    askBen(weekly("Bins", ana));
    UUID post = board.create(householdId, event("Plumber visit"), auth(ana)).id();
    board.remind(householdId, post, auth(ana));
    UUID done = occurrence(weekly("Vacuum", ben));
    occurrences.complete(householdId, done, auth(ben));
    UUID completion =
        jdbc.queryForObject(
            "SELECT id FROM chore_completions WHERE assignment_id=?", UUID.class, done);
    thanks.send(householdId, auth(ana), new ThanksRequest("COMPLETION", completion, "sparkling"));
    scheduler.run();
    assertThat(sentTypes())
        .contains(
            "CHORE_ASSIGNED",
            "CHORE_COMPLETED",
            "REQUEST_HANDOFF_ASK",
            "BOARD_POST_NEW",
            "BOARD_POST_REMIND");
    // Everything planned for later counts as sent, and all of it was a month ago.
    jdbc.update(
        """
            UPDATE notifications SET status='SENT', sent_at=NOW() - INTERVAL '31 days',
                scheduled_at=NOW() - INTERVAL '31 days', created_at=NOW() - INTERVAL '31 days'
            WHERE recipient_user_id IN (?, ?)
            """,
        ana,
        ben);
    jdbc.update(
        """
            UPDATE notification_deliveries d SET status='SENT', sent_at=NOW() - INTERVAL '31 days'
            FROM notifications n WHERE n.id=d.notification_id AND n.recipient_user_id IN (?, ?)
            """,
        ana,
        ben);
    jdbc.update(
        "UPDATE chore_requests SET status='CANCELLED', resolved_at=NOW() WHERE household_id=?",
        householdId);
    // The chores still ahead would rightly get their first reminders: only the past ones matter.
    jdbc.update(
        "UPDATE chore_assignments SET status='SKIPPED' WHERE household_id=? AND due_at>NOW()",
        householdId);

    retention.run();
    assertThat(sentTypes()).isEmpty();

    occurrences.generateHousehold(householdId);
    jdbc.update(
        "UPDATE chore_assignments SET status='SKIPPED' WHERE household_id=? AND due_at>NOW()",
        householdId);
    // Both overdue chores are still there to be reminded about.
    assertThat(
            jdbc.queryForObject(
                "SELECT COUNT(*) FROM chore_assignments WHERE id IN (?, ?) AND status='PENDING'"
                    + " AND due_at<NOW()",
                Integer.class,
                longOverdue,
                justOverdue))
        .isEqualTo(2);
    scheduler.run();
    scheduler.cleanupOldNotifications();
    scheduler.run();
    assertThat(sentTypes()).isEmpty();
  }

  /** The revision follows the newest row left, so a later reminder isn't taken for a repeat. */
  @Test
  void aNewReminderStillGoesOnceOlderOnesAreDeleted() {
    UUID post = board.create(householdId, headsUp("Fridge door broken"), auth(ana)).id();
    for (int i = 0; i < 3; i++) {
      board.useClock(Clock.offset(Clock.systemUTC(), Duration.ofHours(3L * i)));
      board.remind(householdId, post, auth(ana));
    }
    // The first two go; the third (r3) stays.
    jdbc.update(
        """
            UPDATE notifications SET sent_at=NOW() - INTERVAL '31 days',
                created_at=NOW() - INTERVAL '31 days'
            WHERE reference_id=? AND type='BOARD_POST_REMIND' AND deduplication_key NOT LIKE '%:r3'
            """,
        post);
    jdbc.update(
        """
            UPDATE notification_deliveries d SET sent_at=n.sent_at
            FROM notifications n WHERE n.id=d.notification_id AND d.sent_at IS NOT NULL
              AND n.reference_id=?
            """,
        post);
    retention.run();
    assertThat(reminders(post)).isEqualTo(1);

    for (int i = 3; i < 5; i++) {
      board.useClock(Clock.offset(Clock.systemUTC(), Duration.ofHours(3L * i)));
      board.remind(householdId, post, auth(ana));
    }
    assertThat(reminders(post)).isEqualTo(3);
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private int reminders(UUID post) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM notifications WHERE reference_id=? AND type='BOARD_POST_REMIND'",
        Integer.class,
        post);
  }

  private List<String> sentTypes() {
    return jdbc.queryForList(
        "SELECT type FROM notifications WHERE recipient_user_id IN (?, ?)", String.class, ana, ben);
  }

  private UUID delivered(UUID recipient, OffsetDateTime at) {
    return delivered(recipient, at, UUID.randomUUID());
  }

  private UUID delivered(UUID recipient, OffsetDateTime at, UUID id) {
    return insert(recipient, at, id, "HOUSEHOLD_JOINED", "HOUSEHOLD", householdId);
  }

  private UUID delivered(
      UUID recipient, OffsetDateTime at, String type, String referenceType, UUID referenceId) {
    return insert(recipient, at, UUID.randomUUID(), type, referenceType, referenceId);
  }

  private UUID insert(
      UUID recipient,
      OffsetDateTime at,
      UUID id,
      String type,
      String referenceType,
      UUID referenceId) {
    jdbc.update(
        """
            INSERT INTO notifications
                (id, recipient_user_id, type, category, title, message, reference_type,
                 reference_id, status, scheduled_at, sent_at, created_at, deduplication_key)
            VALUES (?, ?, ?, 'HOUSEHOLD', 'Update', 'Body', ?, ?, 'SENT', ?, ?, ?, ?)
            """,
        id,
        recipient,
        type,
        referenceType,
        referenceId,
        at,
        at,
        at,
        "list-test-" + id);
    jdbc.update(
        "INSERT INTO notification_deliveries (notification_id, channel, status, sent_at)"
            + " VALUES (?, 'IN_APP', 'SENT', ?)",
        id,
        at);
    return id;
  }

  private void webPush(UUID notification, String status, OffsetDateTime heldUntil) {
    jdbc.update(
        """
            INSERT INTO notification_deliveries
                (notification_id, channel, status, quiet_held_until, next_attempt_at)
            VALUES (?, 'WEB_PUSH', ?, ?, ?)
            """,
        notification,
        status,
        heldUntil,
        heldUntil);
  }

  private OffsetDateTime readAt(UUID id) {
    return jdbc.queryForObject(
        "SELECT read_at FROM notifications WHERE id=?", OffsetDateTime.class, id);
  }

  private boolean exists(UUID id) {
    return jdbc.queryForObject("SELECT COUNT(*) FROM notifications WHERE id=?", Integer.class, id)
        == 1;
  }

  /** A weekly chore for one person, first due tomorrow at 6 PM. */
  private UUID weekly(String title, UUID person) {
    var tomorrow = now.toLocalDate().plusDays(1);
    return chores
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
                    "FREQ=WEEKLY;BYDAY=" + tomorrow.getDayOfWeek().name().substring(0, 2),
                    null,
                    tomorrow,
                    null,
                    LocalTime.of(18, 0),
                    AssignmentStrategy.FIXED,
                    person,
                    List.of(person),
                    1)),
            auth(ana))
        .id();
  }

  private UUID occurrence(UUID chore) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=? AND status='PENDING'"
            + " ORDER BY scheduled_for LIMIT 1",
        UUID.class,
        chore);
  }

  private void due(UUID occurrence, OffsetDateTime at) {
    jdbc.update(
        "UPDATE chore_assignments SET due_at=?, scheduled_for=?, planned_for=?, date_overridden=TRUE"
            + " WHERE id=?",
        at,
        at.toLocalDate(),
        at.toLocalDate(),
        occurrence);
  }

  private UUID askBen(UUID chore) {
    return ask(occurrence(chore), ana, ben);
  }

  private UUID askAna(UUID occurrence) {
    return ask(occurrence, ben, ana);
  }

  private UUID ask(UUID occurrence, UUID asker, UUID target) {
    return requests
        .create(
            householdId, new ChoreRequestCreate("HANDOFF", occurrence, target, null), auth(asker))
        .id();
  }

  private static BoardPostRequest headsUp(String title) {
    return new BoardPostRequest("HEADS_UP", title, null, null, null, null, null, null, null);
  }

  private BoardPostRequest event(String title) {
    return new BoardPostRequest(
        "EVENT", title, null, now.toLocalDate().plusDays(1), null, null, null, null, null);
  }

  private UUID createUser(String name) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, 'x', ?)",
        id,
        "notices-" + name.toLowerCase() + "-" + id + "@example.test",
        name);
    return id;
  }

  private void addMember(UUID userId, String role) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, ?, 'ACTIVE', NOW() - INTERVAL '60 days')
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
