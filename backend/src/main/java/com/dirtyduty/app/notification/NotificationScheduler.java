package com.dirtyduty.app.notification;

import com.dirtyduty.app.ops.OpsSignals;
import com.dirtyduty.app.progress.ProgressPushService;
import com.dirtyduty.app.progress.ThanksPushService;
import com.dirtyduty.app.service.AwayPeriods;
import com.dirtyduty.app.service.BoardListService;
import com.dirtyduty.app.service.BoardPostService;
import com.dirtyduty.app.service.MembershipExitCleanupService;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.TextStyle;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class NotificationScheduler {
  private static final Logger log = LoggerFactory.getLogger(NotificationScheduler.class);
  private static final String NOTIFICATION_SCOPE_CTE =
      """
      WITH notification_scope AS (
          SELECT n.id, n.recipient_user_id,
              COALESCE(
                  e.household_id,
                  CASE n.reference_type
                      WHEN 'HOUSEHOLD' THEN n.reference_id
                      WHEN 'CHORE_ASSIGNMENT' THEN (
                          SELECT a.household_id FROM chore_assignments a WHERE a.id=n.reference_id
                      )
                      WHEN 'CHORE_SCHEDULE' THEN (
                          SELECT s.household_id FROM chore_schedules s WHERE s.id=n.reference_id
                      )
                  END,
                  CASE e.reference_type
                      WHEN 'HOUSEHOLD' THEN e.reference_id
                      WHEN 'CHORE_ASSIGNMENT' THEN (
                          SELECT a.household_id FROM chore_assignments a WHERE a.id=e.reference_id
                      )
                      WHEN 'CHORE_SCHEDULE' THEN (
                          SELECT s.household_id FROM chore_schedules s WHERE s.id=e.reference_id
                      )
                  END
              ) AS household_id
          FROM notifications n
          LEFT JOIN notification_events e ON e.id=n.event_id
      )
      """;

  private final JdbcTemplate jdbc;
  private final NotificationEventService eventService;
  private final List<NotificationDeliveryProvider> providers;
  private final NotificationCooldownService cooldownService;
  private final NotificationTemplateResolver templateResolver;
  private final MembershipExitCleanupService membershipExitCleanupService;
  private final BoardPostService boardPostService;
  private final BoardListService boardListService;
  private final QuietHoursRelease quietHoursRelease;
  private final AwayPeriods awayPeriods;
  private final com.dirtyduty.app.service.ChoreRequestService choreRequests;
  private final QuietHoursService quietHours;
  private final ThanksPushService thanksPush;
  private final ProgressPushService progressPushes;
  private final NotificationRetention notificationRetention;
  private final PushSender pushSender;

  /** Unlocked reads (finding work, planning reminders). */
  private final TransactionTemplate reads;

  /** One short locked write per household or person. */
  private final TransactionTemplate writes;

  public NotificationScheduler(
      JdbcTemplate jdbc,
      NotificationEventService eventService,
      List<NotificationDeliveryProvider> providers,
      NotificationCooldownService cooldownService,
      NotificationTemplateResolver templateResolver,
      MembershipExitCleanupService membershipExitCleanupService,
      BoardPostService boardPostService,
      BoardListService boardListService,
      QuietHoursRelease quietHoursRelease,
      AwayPeriods awayPeriods,
      com.dirtyduty.app.service.ChoreRequestService choreRequests,
      QuietHoursService quietHours,
      ThanksPushService thanksPush,
      ProgressPushService progressPushes,
      NotificationRetention notificationRetention,
      PushSender pushSender,
      PlatformTransactionManager transactionManager) {
    this.jdbc = jdbc;
    this.eventService = eventService;
    this.providers = providers;
    this.cooldownService = cooldownService;
    this.templateResolver = templateResolver;
    this.membershipExitCleanupService = membershipExitCleanupService;
    this.boardPostService = boardPostService;
    this.boardListService = boardListService;
    this.quietHoursRelease = quietHoursRelease;
    this.awayPeriods = awayPeriods;
    this.choreRequests = choreRequests;
    this.quietHours = quietHours;
    this.thanksPush = thanksPush;
    this.progressPushes = progressPushes;
    this.notificationRetention = notificationRetention;
    this.pushSender = pushSender;
    this.reads = new TransactionTemplate(transactionManager);
    this.reads.setReadOnly(true);
    this.writes = new TransactionTemplate(transactionManager);
  }

  /**
   * One pass. Slow work (finding what needs doing, reading live notifications and planning
   * reminders) runs without any lock. Each household is then written in its own short transaction
   * that takes the household lock, re-checks the plan against what is there now, and writes; then
   * each person with account-level or quiet-hours work gets one short transaction of their own.
   *
   * <p>Lock order in every transaction: households, users, notifications/deliveries, then push
   * subscriptions (updated by providers). Every processing statement is restricted to notifications
   * whose household and recipient are locked.
   *
   * <p>Web pushes are never sent inside these transactions: the provider claims the push targets (a
   * short lease) and writes the notification and delivery rows, the transaction commits and
   * releases its locks, and only then is the push sent, its results recorded in a separate short
   * transaction (WebPushNotificationProvider). A slow push service never holds a household lock.
   * Several pushes are on their way at once ({@link PushSender}); this thread records them all, and
   * writes for a person only once their earlier pushes are recorded.
   */
  public void run() {
    OpsSignals.shared()
        .track(OpsSignals.Job.NOTIFICATIONS, () -> pushSender.sideBySide(this::runOnce));
  }

  private void runOnce() {
    long started = System.nanoTime();
    // Hand-off and swap requests past their deadline (or whose chores changed) close first, each
    // household in its own transaction, before this pass takes any lock (E11).
    choreRequests.maintain();
    // Only what has something to do now: the reminders already planned wait untouched, so a pass
    // costs what is due and not one locked visit to every household.
    Set<UUID> missingReminders =
        reads.execute(
            status -> {
              withoutJit();
              return Set.copyOf(householdsMissingReminders());
            });
    LiveNotifications live =
        reads.execute(
            status -> {
              withoutJit();
              return actionableNotifications();
            });
    Set<UUID> householdIds = new TreeSet<>(Comparator.comparing(UUID::toString));
    householdIds.addAll(missingReminders);
    householdIds.addAll(live.byHousehold().keySet());
    Map<String, List<ReminderSchedulePlanner.ReminderRule>> rulesByMode = new HashMap<>();
    long longestLock = 0;
    int written = 0;
    TogetherAcrossHomes acrossHomes = new TogetherAcrossHomes(live);
    Deque<UUID> households = new ArrayDeque<>(householdIds);
    Set<UUID> putOff = new HashSet<>();
    while (!households.isEmpty() && !Thread.currentThread().isInterrupted()) {
      UUID householdId = households.remove();
      try {
        List<ReminderCandidate> plan =
            missingReminders.contains(householdId)
                ? reads.execute(status -> planReminders(householdId, rulesByMode))
                : List.of();
        List<LiveNotification> scope = live.byHousehold().getOrDefault(householdId, List.of());
        if (plan.isEmpty() && scope.isEmpty()) {
          continue;
        }
        Set<UUID> recipients = new HashSet<>();
        scope.forEach(notification -> recipients.add(notification.recipientId()));
        plan.forEach(candidate -> recipients.add(candidate.recipientId()));
        // Someone here has a push on its way for another household: the others go first.
        if (pushSender.isBusy(recipients) && putOff.add(householdId)) {
          households.add(householdId);
          continue;
        }
        pushSender.settle(recipients);
        long lockStarted = System.nanoTime();
        writes.executeWithoutResult(
            status -> processHousehold(householdId, plan, scope, acrossHomes));
        longestLock = Math.max(longestLock, millisSince(lockStarted));
        written++;
      } catch (RuntimeException exception) {
        log.warn("Notification run failed for household {}", householdId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.NOTIFICATIONS, exception);
      }
    }
    List<UUID> people = reads.execute(status -> peopleWithAccountLevelWork(live));
    Set<UUID> peopleToWrite = new LinkedHashSet<>(people);
    peopleToWrite.addAll(acrossHomes.reminders.keySet());
    Deque<UUID> peopleLeft = new ArrayDeque<>(peopleToWrite);
    putOff.clear();
    while (!peopleLeft.isEmpty() && !Thread.currentThread().isInterrupted()) {
      UUID userId = peopleLeft.remove();
      try {
        if (pushSender.isBusy(List.of(userId)) && putOff.add(userId)) {
          peopleLeft.add(userId);
          continue;
        }
        pushSender.settle(List.of(userId));
        List<UUID> accountLevel = live.accountLevelByUser().getOrDefault(userId, List.of());
        long lockStarted = System.nanoTime();
        List<UUID> together = acrossHomes.reminders.getOrDefault(userId, List.of());
        writes.executeWithoutResult(status -> processPerson(userId, accountLevel, together));
        longestLock = Math.max(longestLock, millisSince(lockStarted));
      } catch (RuntimeException exception) {
        log.warn("Notification run failed for user {}", userId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.NOTIFICATIONS, exception);
      }
    }
    log.debug(
        "Notification run: {} ms, {} households written ({} touched), {} people,"
            + " longest write (with its pushes) {} ms",
        millisSince(started),
        written,
        householdIds.size(),
        people.size(),
        longestLock);
  }

  /** Compiling these two large reads takes PostgreSQL longer than running them. */
  private void withoutJit() {
    jdbc.execute("SET LOCAL jit=off");
  }

  private static long millisSince(long nanoTime) {
    return Duration.ofNanos(System.nanoTime() - nanoTime).toMillis();
  }

  /**
   * The notifications this pass has to send, retry or cancel, by household (or by recipient when
   * they belong to no household). Read without locks: anything that comes due after this snapshot
   * is picked up by the next run.
   *
   * <p>It may name one that turns out to need nothing (writing checks every rule again), but it
   * must never miss one: a condition added to {@link #processHousehold} belongs here too.
   */
  private LiveNotifications actionableNotifications() {
    Map<UUID, List<LiveNotification>> byHousehold = new HashMap<>();
    Map<UUID, List<UUID>> accountLevelByUser = new HashMap<>();
    jdbc.query(
        NOTIFICATION_SCOPE_CTE
            + """
        , open AS (
            -- What a pass can still act on, sent or not: nearly all of it is reminders
            -- waiting for their time.
            SELECT n.id, n.type, n.status, n.recipient_user_id, n.reference_type, n.reference_id,
                   n.expires_at, n.scheduled_at<=NOW() AS due
            FROM notifications n WHERE n.status='PENDING'
            UNION ALL
            SELECT n.id, n.type, n.status, n.recipient_user_id, n.reference_type, n.reference_id,
                   n.expires_at,
                   n.scheduled_at<=NOW() AND d.channel='WEB_PUSH' AND d.quiet_held_until IS NULL
                       AND (d.next_attempt_at IS NULL OR d.next_attempt_at<=NOW())
                       AND (d.push_targets_snapshotted_at IS NULL OR EXISTS (
                           SELECT 1 FROM notification_push_delivery_targets t
                           WHERE t.notification_id=n.id
                             AND t.status IN ('PENDING', 'FAILED') AND t.attempts<3))
            FROM notification_deliveries d JOIN notifications n ON n.id=d.notification_id
            WHERE d.status IN ('PENDING', 'FAILED') AND n.status<>'PENDING'
            UNION ALL
            SELECT n.id, n.type, n.status, n.recipient_user_id, n.reference_type, n.reference_id,
                   n.expires_at, FALSE
            FROM notification_push_delivery_targets t JOIN notifications n ON n.id=t.notification_id
            WHERE t.status IN ('PENDING', 'FAILED') AND n.status<>'PENDING'
        ), actionable AS (
            SELECT o.id FROM open o
            -- Joined to open turns only: the finished ones are most of the table.
            LEFT JOIN chore_assignments a
              ON o.reference_type='CHORE_ASSIGNMENT' AND a.id=o.reference_id
             AND a.status IN ('PENDING', 'SUBMITTED')
            WHERE o.due OR o.expires_at<=NOW() OR o.status='CANCELLED'
               -- A turn that is over, undone, or no longer the recipient's.
               OR (o.reference_type='CHORE_ASSIGNMENT' AND (
                      (CASE WHEN o.type='CHORE_DONE_WITH_YOU'
                       THEN NOT EXISTS (SELECT 1 FROM chore_assignments done
                                        WHERE done.id=o.reference_id AND done.status='COMPLETED')
                       ELSE a.id IS NULL END)
                      OR (o.type IN ('CHORE_DUE_SOON', 'CHORE_DUE_NOW', 'CHORE_OVERDUE')
                          AND a.assigned_to_user_id IS DISTINCT FROM o.recipient_user_id
                          AND NOT EXISTS (
                              SELECT 1 FROM chore_assignment_assignees aa
                              WHERE aa.assignment_id=a.id AND aa.user_id=o.recipient_user_id))))
        )
        SELECT s.id, s.recipient_user_id, s.household_id FROM notification_scope s
        WHERE s.id = ANY(ARRAY(SELECT id FROM actionable))
        """,
        (RowCallbackHandler)
            rs -> {
              UUID id = rs.getObject("id", UUID.class);
              UUID recipient = rs.getObject("recipient_user_id", UUID.class);
              UUID householdId = rs.getObject("household_id", UUID.class);
              if (householdId == null) {
                accountLevelByUser.computeIfAbsent(recipient, key -> new ArrayList<>()).add(id);
              } else {
                byHousehold
                    .computeIfAbsent(householdId, key -> new ArrayList<>())
                    .add(new LiveNotification(id, recipient));
              }
            });
    return new LiveNotifications(byHousehold, accountLevelByUser);
  }

  /** The short write for one household: lock, re-check the plan, write, deliver what is due. */
  private void processHousehold(
      UUID householdId,
      List<ReminderCandidate> plan,
      List<LiveNotification> scope,
      TogetherAcrossHomes acrossHomes) {
    if (membershipExitCleanupService.lockExistingHouseholds(List.of(householdId)).isEmpty()) {
      return;
    }
    Set<UUID> people = new HashSet<>();
    scope.forEach(notification -> people.add(notification.recipientId()));
    plan.forEach(candidate -> people.add(candidate.recipientId()));
    Set<UUID> lockedPeople =
        Set.copyOf(membershipExitCleanupService.lockExistingUsers(List.copyOf(people)));
    List<UUID> ids = new ArrayList<>();
    for (LiveNotification notification : scope) {
      if (lockedPeople.contains(notification.recipientId())) {
        ids.add(notification.id());
      }
    }
    cancelInactiveAssignmentReminders(idScope(ids));
    ids.addAll(publishReminders(householdId, plan, lockedPeople));
    QueryScope locked = idScope(ids);
    cancelExpiredNotifications(locked);
    dispatchPending(locked, acrossHomes);
    dispatchPushRetries(locked, acrossHomes);
  }

  /**
   * Chore reminders of people with something to do in several homes in this pass. Their pushes wait
   * for the person's own turn at the end of it, so one push can name chores of all their homes. If
   * the pass stops before that, the next one sends them.
   */
  private static final class TogetherAcrossHomes {
    private static final TogetherAcrossHomes NOBODY =
        new TogetherAcrossHomes(new LiveNotifications(Map.of(), Map.of()));

    private final Set<UUID> people = new HashSet<>();

    /** The reminders whose push waits, by person. */
    private final Map<UUID, List<UUID>> reminders = new LinkedHashMap<>();

    TogetherAcrossHomes(LiveNotifications live) {
      Set<UUID> seen = new HashSet<>();
      live.byHousehold()
          .values()
          .forEach(
              home ->
                  home.stream()
                      .map(LiveNotification::recipientId)
                      .distinct()
                      .filter(person -> !seen.add(person))
                      .forEach(people::add));
    }

    boolean waits(PendingNotification reminder) {
      if (!people.contains(reminder.recipientUserId())) {
        return false;
      }
      List<UUID> waiting =
          reminders.computeIfAbsent(reminder.recipientUserId(), key -> new ArrayList<>());
      if (!waiting.contains(reminder.id())) {
        waiting.add(reminder.id());
      }
      return true;
    }
  }

  /**
   * People with work outside any household lock: notifications that belong to no household, pushes
   * held for quiet hours whose window has ended, and grouped morning pushes that are due.
   */
  private List<UUID> peopleWithAccountLevelWork(LiveNotifications live) {
    OffsetDateTime now = quietHours.now();
    Set<UUID> people = new TreeSet<>(Comparator.comparing(UUID::toString));
    people.addAll(live.accountLevelByUser().keySet());
    people.addAll(
        jdbc.queryForList(
            """
                SELECT DISTINCT n.recipient_user_id
                FROM notification_deliveries d
                JOIN notifications n ON n.id=d.notification_id
                WHERE d.channel='WEB_PUSH' AND d.quiet_held_until IS NOT NULL
                  AND d.status IN ('PENDING', 'FAILED') AND d.next_attempt_at<=?
                """,
            UUID.class,
            now));
    people.addAll(
        jdbc.queryForList(
            """
                SELECT DISTINCT recipient_user_id FROM notification_push_digests
                WHERE status='PENDING' AND send_at<=?
                """,
            UUID.class,
            now));
    return List.copyOf(people);
  }

  /**
   * The short write for one person: their account-level notifications, the morning release of
   * pushes held for quiet hours, grouped pushes, then push retries for what was released. The
   * households of the held pushes are locked first (the release checks those chores and posts).
   */
  private void processPerson(UUID userId, List<UUID> accountLevel, List<UUID> together) {
    OffsetDateTime now = quietHours.now();
    List<UUID> inHouseholds = new ArrayList<>(heldPushes(userId, now));
    inHouseholds.addAll(together);
    List<UUID> lockedHouseholds =
        membershipExitCleanupService.lockExistingHouseholds(householdsOf(inHouseholds));
    if (membershipExitCleanupService.lockExistingUsers(List.of(userId)).isEmpty()) {
      return;
    }
    List<UUID> held = heldPushes(userId, now);
    if (!lockedHouseholds.containsAll(householdsOf(held))) {
      // A push was held in another household meanwhile; households lock before people, so the
      // next run takes this person again in order.
      return;
    }
    QueryScope accountScope = idScope(accountLevel);
    cancelInactiveAssignmentReminders(accountScope);
    cancelExpiredNotifications(accountScope);
    dispatchPending(accountScope, TogetherAcrossHomes.NOBODY);
    // Pushes held for quiet hours: at the end of the window, clean up, collapse and group them;
    // the one or two that go as themselves are then picked up by the retry pass below.
    quietHoursRelease.releaseDue(List.of(userId));
    quietHoursRelease.sendDue(List.of(userId));
    List<UUID> retries = new ArrayList<>(accountLevel);
    retries.addAll(held);
    retries.addAll(together);
    dispatchPushRetries(idScope(retries), TogetherAcrossHomes.NOBODY);
  }

  private List<UUID> heldPushes(UUID userId, OffsetDateTime now) {
    return jdbc.queryForList(
        """
            SELECT d.notification_id
            FROM notification_deliveries d
            JOIN notifications n ON n.id=d.notification_id
            WHERE d.channel='WEB_PUSH' AND d.quiet_held_until IS NOT NULL
              AND d.status IN ('PENDING', 'FAILED') AND d.next_attempt_at<=?
              AND n.recipient_user_id=?
            """,
        UUID.class,
        now,
        userId);
  }

  private List<UUID> householdsOf(List<UUID> notificationIds) {
    if (notificationIds.isEmpty()) {
      return List.of();
    }
    return jdbc.queryForList(
        NOTIFICATION_SCOPE_CTE
            + """
            SELECT DISTINCT s.household_id FROM notification_scope s
            WHERE s.id = ANY(CAST(? AS uuid[])) AND s.household_id IS NOT NULL
            """,
        UUID.class,
        uuidArray(notificationIds));
  }

  /**
   * Households with a reminder slot at or after now that has no pending, sent or failed row. Like
   * {@link #actionableNotifications}, it may name too many (someone away, no template), never too
   * few: a rule that adds slots to {@link #planReminders} belongs here too.
   */
  private List<UUID> householdsMissingReminders() {
    return jdbc.queryForList(
        """
            WITH slots AS (
                SELECT a.id, a.household_id, a.assigned_to_user_id, r.event_type,
                       a.due_at - make_interval(mins => r.minutes_before_due) AS scheduled_at
                FROM chore_assignments a
                JOIN chores ch ON ch.id=a.chore_id
                JOIN notification_reminder_rules r ON r.mode=ch.reminder_mode AND r.enabled=TRUE
                WHERE a.status IN ('PENDING', 'SUBMITTED') AND a.due_at IS NOT NULL
                  AND a.due_at - make_interval(mins => r.minutes_before_due) >= NOW()
            ), needed AS (
                SELECT s.id, s.household_id, s.event_type, s.scheduled_at, aa.user_id
                FROM slots s JOIN chore_assignment_assignees aa ON aa.assignment_id=s.id
                UNION ALL
                SELECT s.id, s.household_id, s.event_type, s.scheduled_at, s.assigned_to_user_id
                FROM slots s WHERE s.assigned_to_user_id IS NOT NULL
            )
            SELECT DISTINCT needed.household_id FROM needed
            WHERE NOT EXISTS (
                SELECT 1 FROM notifications n
                WHERE n.reference_type='CHORE_ASSIGNMENT' AND n.reference_id=needed.id
                  AND n.recipient_user_id=needed.user_id AND n.type=needed.event_type
                  AND n.scheduled_at=needed.scheduled_at AND n.scheduled_at>=NOW()
                  AND n.status<>'CANCELLED')
            """,
        UUID.class);
  }

  /**
   * Plans the reminder slots one household still needs, without locks. Slots that already have a
   * live or delivered row, or that would produce no notification (the recipient is not an active
   * member, has switched the reminder off, has no enabled template, or is away that day), are left
   * out so no event is written for nothing. The plan is checked again under the household lock
   * before anything is written.
   */
  private List<ReminderCandidate> planReminders(
      UUID householdId, Map<String, List<ReminderSchedulePlanner.ReminderRule>> rulesByMode) {
    Map<UUID, Assignment> assignments = activeAssignments(householdId);
    if (assignments.isEmpty()) {
      return List.of();
    }
    // Each chore has its own reminder level (E13); OFF has no rules, so it plans nothing.
    assignments
        .values()
        .removeIf(
            assignment ->
                rulesByMode
                    .computeIfAbsent(assignment.reminderMode(), this::reminderRules)
                    .isEmpty());
    if (assignments.isEmpty()) {
      return List.of();
    }
    Map<UUID, List<UUID>> recipients = recipientsByAssignment(householdId);
    Set<UUID> members = activeMembers(householdId);
    Map<UUID, Integer> completions = completionsThisWeek(householdId);
    Map<ReminderGroup, List<ExistingReminder>> existing = existingReminders(assignments.keySet());
    Map<String, Boolean> wanted = new HashMap<>();
    OffsetDateTime planningTime = OffsetDateTime.now(ZoneOffset.UTC);
    List<ReminderCandidate> plan = new ArrayList<>();
    for (Assignment assignment : assignments.values()) {
      String mode = assignment.reminderMode();
      List<ReminderSchedulePlanner.ReminderRule> rules = rulesByMode.get(mode);
      for (ReminderSchedulePlanner.PlannedReminder planned :
          ReminderSchedulePlanner.plan(assignment.dueAt(), rules, planningTime)) {
        String eventType = planned.rule().eventType();
        for (UUID recipient : recipients.getOrDefault(assignment.id(), List.of())) {
          if (!members.contains(recipient)
              || !wanted.computeIfAbsent(
                  eventType + ":" + recipient,
                  key -> wantsReminder(eventType, householdId, recipient))
              || reminderRevision(existing, eventType, assignment.id(), recipient, planned) < 0
              || awayPeriods.suppresses(
                  eventType,
                  "CHORE_ASSIGNMENT",
                  assignment.id(),
                  recipient,
                  planned.scheduledAt())) {
            continue;
          }
          plan.add(
              new ReminderCandidate(
                  assignment.id(),
                  assignment.dueAt(),
                  mode,
                  planned,
                  recipient,
                  completions.getOrDefault(recipient, 0)));
        }
      }
    }
    return plan;
  }

  /**
   * Under the household and recipient locks: drops planned slots whose chore, deadline, assignee,
   * reminder mode or template changed since planning, or that gained a row meanwhile; publishes the
   * rest. Returns the ids of the notifications this created, so they are delivered in this run.
   */
  private List<UUID> publishReminders(
      UUID householdId, List<ReminderCandidate> plan, Set<UUID> lockedPeople) {
    if (plan.isEmpty()) {
      return List.of();
    }
    Map<UUID, Assignment> assignments = activeAssignments(householdId);
    Map<UUID, List<UUID>> recipients = recipientsByAssignment(householdId);
    Set<UUID> members = activeMembers(householdId);
    Map<ReminderGroup, List<ExistingReminder>> existing =
        existingReminders(
            plan.stream().map(ReminderCandidate::assignmentId).collect(Collectors.toSet()));
    Map<String, Boolean> wanted = new HashMap<>();
    List<String> keys = new ArrayList<>();
    for (ReminderCandidate candidate : plan) {
      Assignment assignment = assignments.get(candidate.assignmentId());
      UUID recipient = candidate.recipientId();
      String eventType = candidate.planned().rule().eventType();
      if (assignment == null
          || !assignment.dueAt().toInstant().equals(candidate.dueAt().toInstant())
          || !assignment.reminderMode().equals(candidate.reminderMode())
          || !lockedPeople.contains(recipient)
          || !members.contains(recipient)
          || !recipients.getOrDefault(assignment.id(), List.of()).contains(recipient)
          || !wanted.computeIfAbsent(
              eventType + ":" + recipient,
              key -> wantsReminder(eventType, householdId, recipient))) {
        continue;
      }
      int revision =
          reminderRevision(existing, eventType, assignment.id(), recipient, candidate.planned());
      if (revision < 0) {
        continue;
      }
      publishReminder(assignment, candidate, revision);
      String key = reminderKey(eventType, assignment.id(), recipient, candidate.planned());
      keys.add(revision > 1 ? key + ":r" + revision : key);
    }
    if (keys.isEmpty()) {
      return List.of();
    }
    return jdbc.queryForList(
        "SELECT id FROM notifications WHERE deduplication_key IN ("
            + placeholders(keys.size())
            + ")",
        UUID.class,
        keys.toArray());
  }

  /** Whether this reminder would be written for them at all: switched on, with a template. */
  private boolean wantsReminder(String eventType, UUID householdId, UUID recipientId) {
    return NotificationPreferences.enabled(jdbc, eventType, "CHORE_REMINDER", recipientId)
        && templateResolver.hasEnabledTemplate(eventType, householdId, recipientId);
  }

  /** The due time reminders show: "6:00 PM" in the household's zone (the shared 12-hour clock). */
  static String dueTime(OffsetDateTime dueAt, String timezone) {
    return ClockTime.format(dueAt.atZoneSameInstant(ZoneId.of(timezone)).toLocalTime());
  }

  /**
   * What a reminder says for the deadline: "6:00 PM", or "6:00 PM on Friday" when the reminder
   * comes on an earlier day (the text stays in the list, so never "tomorrow"). An open copy without
   * a time of its own is due at the end of its day (23:59): that reads "the end of the day", or
   * "the end of Friday" when the reminder comes on an earlier day, never as a time nobody set.
   */
  static String dueWords(
      OffsetDateTime dueAt, String timezone, String kind, OffsetDateTime remindAt) {
    ZonedDateTime due = dueAt.atZoneSameInstant(ZoneId.of(timezone));
    boolean noTime =
        kind != null && !"CALENDAR".equals(kind) && due.toLocalTime().equals(LocalTime.of(23, 59));
    LocalDate remindDay = remindAt.atZoneSameInstant(due.getZone()).toLocalDate();
    String weekday = due.getDayOfWeek().getDisplayName(TextStyle.FULL, Locale.ENGLISH);
    if (!noTime) {
      String time = dueTime(dueAt, timezone);
      return due.toLocalDate().isAfter(remindDay) ? time + " on " + weekday : time;
    }
    return due.toLocalDate().equals(remindDay) ? "the end of the day" : "the end of " + weekday;
  }

  private void publishReminder(Assignment assignment, ReminderCandidate candidate, int revision) {
    ReminderSchedulePlanner.PlannedReminder planned = candidate.planned();
    OffsetDateTime scheduledAt = planned.scheduledAt();
    Map<String, String> variables = new HashMap<>();
    variables.put("chore_name", assignment.title());
    variables.put(
        "due_time",
        dueWords(assignment.dueAt(), assignment.timezone(), assignment.kind(), scheduledAt));
    variables.put(
        "hours_late",
        Long.toString(Math.max(0, Duration.between(assignment.dueAt(), scheduledAt).toHours())));
    variables.put("scheduled_at", scheduledAt.withOffsetSameInstant(ZoneOffset.UTC).toString());
    variables.put(
        "expires_at", planned.expiresAt().withOffsetSameInstant(ZoneOffset.UTC).toString());
    variables.put("completion_count", Integer.toString(candidate.completionCount()));
    if (revision > 1) {
      variables.put(DefaultNotificationGenerator.DEDUPLICATION_REVISION, "r" + revision);
    }
    eventService.publish(
        new NotificationEvent(
            planned.rule().eventType(),
            null,
            assignment.householdId(),
            "CHORE_ASSIGNMENT",
            assignment.id(),
            "CHORE_REMINDER",
            Map.copyOf(variables),
            List.of(candidate.recipientId())),
        null,
        null);
  }

  private Map<UUID, Assignment> activeAssignments(UUID householdId) {
    Map<UUID, Assignment> assignments = new LinkedHashMap<>();
    jdbc.query(
        """
            SELECT a.id, a.household_id, a.due_at, a.title_snapshot, h.timezone, ch.reminder_mode,
                   a.kind_snapshot
            FROM chore_assignments a
            JOIN households h ON h.id=a.household_id
            JOIN chores ch ON ch.id=a.chore_id
            WHERE a.status IN ('PENDING', 'SUBMITTED') AND a.due_at IS NOT NULL
              AND a.household_id=?
            ORDER BY a.due_at, a.id
            """,
        (RowCallbackHandler)
            rs -> {
              Assignment assignment =
                  new Assignment(
                      rs.getObject("id", UUID.class),
                      rs.getObject("household_id", UUID.class),
                      rs.getObject("due_at", OffsetDateTime.class),
                      rs.getString("title_snapshot"),
                      rs.getString("timezone"),
                      rs.getString("reminder_mode"),
                      rs.getString("kind_snapshot"));
              assignments.put(assignment.id(), assignment);
            },
        householdId);
    return assignments;
  }

  private List<ReminderSchedulePlanner.ReminderRule> reminderRules(String mode) {
    return jdbc.query(
        """
            SELECT event_type, minutes_before_due
            FROM notification_reminder_rules
            WHERE mode=? AND enabled=TRUE
            ORDER BY minutes_before_due DESC
            """,
        (rs, row) ->
            new ReminderSchedulePlanner.ReminderRule(
                rs.getString("event_type"), rs.getInt("minutes_before_due")),
        mode);
  }

  /** Each live assignment's people: its assignees and its assigned member. */
  private Map<UUID, List<UUID>> recipientsByAssignment(UUID householdId) {
    Map<UUID, Set<UUID>> recipients = new HashMap<>();
    jdbc.query(
        """
            SELECT aa.assignment_id, aa.user_id
            FROM chore_assignment_assignees aa
            JOIN chore_assignments a ON a.id=aa.assignment_id
            WHERE a.household_id=? AND (a.status='PENDING' OR a.status='SUBMITTED')
            UNION
            SELECT id, assigned_to_user_id FROM chore_assignments
            WHERE household_id=? AND (status='PENDING' OR status='SUBMITTED')
              AND assigned_to_user_id IS NOT NULL
            """,
        (RowCallbackHandler)
            rs ->
                recipients
                    .computeIfAbsent(
                        rs.getObject(1, UUID.class),
                        key -> new TreeSet<>(Comparator.comparing(UUID::toString)))
                    .add(rs.getObject(2, UUID.class)),
        householdId,
        householdId);
    Map<UUID, List<UUID>> ordered = new HashMap<>();
    recipients.forEach((assignmentId, people) -> ordered.put(assignmentId, List.copyOf(people)));
    return ordered;
  }

  private Set<UUID> activeMembers(UUID householdId) {
    return Set.copyOf(
        jdbc.queryForList(
            "SELECT user_id FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
            UUID.class,
            householdId));
  }

  private Map<UUID, Integer> completionsThisWeek(UUID householdId) {
    Map<UUID, Integer> completions = new HashMap<>();
    jdbc.query(
        """
            SELECT cr.user_id, COUNT(*) AS completions
            FROM chore_completions c
            JOIN completion_credits cr ON cr.completion_id=c.id
            WHERE c.household_id=? AND c.completed_at >= date_trunc('week', NOW())
            GROUP BY cr.user_id
            """,
        (RowCallbackHandler)
            rs -> completions.put(rs.getObject("user_id", UUID.class), rs.getInt("completions")),
        householdId);
    return completions;
  }

  /** Every reminder row so far for these assignments, by assignment, recipient and type. */
  private Map<ReminderGroup, List<ExistingReminder>> existingReminders(Set<UUID> assignmentIds) {
    Map<ReminderGroup, List<ExistingReminder>> existing = new HashMap<>();
    if (assignmentIds.isEmpty()) {
      return existing;
    }
    jdbc.query(
        // The ids are unnested once (a per-row cast is slow in a generic plan), and the delivery
        // checks run only for the matching rows.
        """
            WITH matched AS MATERIALIZED (
                SELECT n.id, n.reference_id, n.recipient_user_id, n.type, n.deduplication_key,
                       n.status
                FROM notifications n
                WHERE n.reference_type='CHORE_ASSIGNMENT'
                  AND n.reference_id IN (SELECT unnest(CAST(? AS uuid[])))
            )
            SELECT n.reference_id, n.recipient_user_id, n.type, n.deduplication_key,
                   n.status='CANCELLED'
                   AND NOT EXISTS (
                       SELECT 1 FROM notification_deliveries d
                       WHERE d.notification_id=n.id
                         AND (d.attempts>0 OR d.sent_at IS NOT NULL
                              OR d.status IN ('SENT', 'FAILED'))
                   )
                   AND NOT EXISTS (
                       SELECT 1 FROM notification_push_delivery_targets t
                       WHERE t.notification_id=n.id
                         AND (t.attempts>0 OR t.sent_at IS NOT NULL
                              OR t.status IN ('SENT', 'FAILED'))
                   ) AS reusable
            FROM matched n
            """,
        (RowCallbackHandler)
            rs ->
                existing
                    .computeIfAbsent(
                        new ReminderGroup(
                            rs.getObject("reference_id", UUID.class),
                            rs.getObject("recipient_user_id", UUID.class),
                            rs.getString("type")),
                        key -> new ArrayList<>())
                    .add(
                        new ExistingReminder(
                            rs.getString("deduplication_key"), rs.getBoolean("reusable"))),
        uuidArray(assignmentIds));
    return existing;
  }

  private void cancelInactiveAssignmentReminders(QueryScope scope) {
    jdbc.update(
        NOTIFICATION_SCOPE_CTE
            + """
            UPDATE notifications n SET status='CANCELLED'
            WHERE n.status='PENDING' AND n.reference_type='CHORE_ASSIGNMENT'
              AND n.type IN ('CHORE_DUE_SOON', 'CHORE_DUE_NOW', 'CHORE_OVERDUE')
              AND n.id IN (
                  SELECT s.id FROM notification_scope s
                  JOIN notifications scoped ON scoped.id=s.id
                  LEFT JOIN chore_assignments a
                    ON scoped.reference_type='CHORE_ASSIGNMENT' AND a.id=scoped.reference_id
                  WHERE %s AND (a.id IS NULL OR a.status NOT IN ('PENDING', 'SUBMITTED')
                      OR (a.assigned_to_user_id IS DISTINCT FROM s.recipient_user_id
                          AND NOT EXISTS (
                              SELECT 1 FROM chore_assignment_assignees aa
                              WHERE aa.assignment_id=a.id AND aa.user_id=s.recipient_user_id
                          )))
              )
            """
                .formatted(scope.predicate()),
        scope.args().toArray());
    jdbc.update(
        NOTIFICATION_SCOPE_CTE
            + """
            UPDATE notification_deliveries d SET status='CANCELLED'
            FROM notifications n
            LEFT JOIN chore_assignments a
              ON n.reference_type='CHORE_ASSIGNMENT' AND a.id=n.reference_id
            WHERE d.notification_id=n.id AND d.status IN ('PENDING', 'FAILED')
              AND (n.status='CANCELLED'
                  OR (n.reference_type='CHORE_ASSIGNMENT'
                      AND (a.id IS NULL OR (CASE WHEN n.type='CHORE_DONE_WITH_YOU'
                              THEN a.status<>'COMPLETED' ELSE a.status NOT IN ('PENDING', 'SUBMITTED') END)
                          OR (n.type IN ('CHORE_DUE_SOON', 'CHORE_DUE_NOW', 'CHORE_OVERDUE')
                              AND a.assigned_to_user_id IS DISTINCT FROM n.recipient_user_id
                              AND NOT EXISTS (
                                  SELECT 1 FROM chore_assignment_assignees aa
                                  WHERE aa.assignment_id=a.id
                                    AND aa.user_id=n.recipient_user_id
                              )))))
              AND n.id IN (
                  SELECT s.id FROM notification_scope s
                  WHERE %s
              )
            """
                .formatted(scope.predicate()),
        scope.args().toArray());
    jdbc.update(
        NOTIFICATION_SCOPE_CTE
            + """
            UPDATE notification_push_delivery_targets t
            SET status='CANCELLED', next_attempt_at=NULL, updated_at=NOW()
            WHERE t.status IN ('PENDING', 'FAILED')
              AND t.notification_id IN (
                  SELECT s.id FROM notification_scope s
                  JOIN notifications n ON n.id=s.id
                  LEFT JOIN chore_assignments a
                    ON n.reference_type='CHORE_ASSIGNMENT' AND a.id=n.reference_id
                  WHERE %s AND (n.status='CANCELLED'
                      OR (n.reference_type='CHORE_ASSIGNMENT'
                          AND (a.id IS NULL OR (CASE WHEN n.type='CHORE_DONE_WITH_YOU'
                                  THEN a.status<>'COMPLETED' ELSE a.status NOT IN ('PENDING', 'SUBMITTED') END)
                              OR (n.type IN ('CHORE_DUE_SOON', 'CHORE_DUE_NOW', 'CHORE_OVERDUE')
                                  AND a.assigned_to_user_id IS DISTINCT FROM n.recipient_user_id
                                  AND NOT EXISTS (
                                      SELECT 1 FROM chore_assignment_assignees aa
                                      WHERE aa.assignment_id=a.id
                                        AND aa.user_id=n.recipient_user_id
                                  )))))
              )
            """
                .formatted(scope.predicate()),
        scope.args().toArray());
  }

  private void dispatchPending(QueryScope scope, TogetherAcrossHomes acrossHomes) {
    List<PendingNotification> pending =
        jdbc.query(
            NOTIFICATION_SCOPE_CTE
                + """
                SELECT n.id, n.event_id, n.recipient_user_id, n.type, n.category, n.priority,
                       n.title, n.message, n.reference_type, n.reference_id, n.scheduled_at,
                       n.expires_at, n.deduplication_key
                FROM notifications n
                JOIN notification_scope s ON s.id=n.id
                WHERE n.status='PENDING' AND n.scheduled_at<=NOW()
                  AND (n.expires_at IS NULL OR n.expires_at>NOW())
                  AND %s
                ORDER BY n.scheduled_at, n.created_at
                LIMIT 200
                FOR UPDATE OF n SKIP LOCKED
                """
                    .formatted(scope.predicate()),
            (rs, row) ->
                new PendingNotification(
                    rs.getObject("id", UUID.class),
                    rs.getObject("event_id", UUID.class),
                    rs.getObject("recipient_user_id", UUID.class),
                    rs.getString("type"),
                    rs.getString("category"),
                    rs.getString("priority"),
                    rs.getString("title"),
                    rs.getString("message"),
                    rs.getString("reference_type"),
                    rs.getObject("reference_id", UUID.class),
                    rs.getObject("scheduled_at", OffsetDateTime.class),
                    rs.getObject("expires_at", OffsetDateTime.class),
                    rs.getString("deduplication_key")),
            scope.args().toArray());

    ReminderGroups reminders = new ReminderGroups(acrossHomes);
    for (PendingNotification item : pending) {
      NotificationMessage message = item.toMessage();
      // A notice kept for someone's return (F32) whose away period was extended waits for the new
      // return morning instead of being dropped.
      if (!turnNoticeOutdated(item) && deferAgain(item)) {
        continue;
      }
      if (!isEnabled(item)
          || !isAssignmentActive(item)
          || !isBoardReminderLive(item)
          || !isBoardListPushLive(item)
          || !membershipExitCleanupService.isRecipientActiveForNotification(item.id())
          || isHeldForAway(item)
          || turnNoticeOutdated(item)) {
        cancelNotification(item.id());
        continue;
      }
      OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
      if (!cooldownService.isAvailable(message, now)) {
        continue;
      }
      message = composeThanks(item, message);
      if (message == null) {
        continue;
      }
      int sent =
          jdbc.update(
              """
                    UPDATE notifications SET status='SENT', sent_at=?
                    WHERE id=? AND status='PENDING' AND scheduled_at<=?
                    """,
              now,
              item.id(),
              now);
      if (sent == 0) {
        continue;
      }
      jdbc.update(
          """
                    UPDATE notification_deliveries SET status='SENT', sent_at=?, attempts=attempts+1
                    WHERE notification_id=? AND channel='IN_APP' AND status='PENDING'
                    """,
          now,
          item.id());
      if (reminders.add(item, message)) {
        continue;
      }
      for (NotificationDeliveryProvider provider : providers) {
        provider.deliver(message, item.eventId());
      }
    }
    reminders.deliver(providers);
  }

  /** Reminders of one kind for one person that go out in the same pass: one push. */
  private final class ReminderGroups {
    private record Key(UUID recipientId, String type) {}

    private final TogetherAcrossHomes acrossHomes;

    private final Map<Key, List<NotificationDeliveryProvider.Outgoing>> groups =
        new LinkedHashMap<>();

    ReminderGroups(TogetherAcrossHomes acrossHomes) {
      this.acrossHomes = acrossHomes;
    }

    /** Whether it waits here for the others of its kind. */
    boolean add(PendingNotification item, NotificationMessage message) {
      if (!isChoreReminder(item.type())
          || !"CHORE_ASSIGNMENT".equals(item.referenceType())
          || item.referenceId() == null) {
        return false;
      }
      if (acrossHomes.waits(item)) {
        jdbc.update(
            """
                INSERT INTO notification_deliveries (notification_id, channel, status)
                VALUES (?, 'WEB_PUSH', 'PENDING') ON CONFLICT (notification_id, channel) DO NOTHING
                """,
            item.id());
        return true;
      }
      groups
          .computeIfAbsent(new Key(item.recipientUserId(), item.type()), key -> new ArrayList<>())
          .add(new NotificationDeliveryProvider.Outgoing(message, item.eventId()));
      return true;
    }

    void deliver(List<NotificationDeliveryProvider> to) {
      groups.values().forEach(group -> to.forEach(provider -> provider.deliverTogether(group)));
    }
  }

  private void cancelExpiredNotifications(QueryScope scope) {
    jdbc.update(
        NOTIFICATION_SCOPE_CTE
            + """
                UPDATE notifications SET status='CANCELLED'
                WHERE status='PENDING' AND expires_at IS NOT NULL AND expires_at<=NOW()
                  AND id IN (
                      SELECT s.id FROM notification_scope s WHERE %s
                  )
                """
                .formatted(scope.predicate()),
        scope.args().toArray());
    jdbc.update(
        NOTIFICATION_SCOPE_CTE
            + """
                UPDATE notification_deliveries d SET status='CANCELLED'
                FROM notifications n
                WHERE d.notification_id=n.id AND d.status IN ('PENDING', 'FAILED')
                  AND n.expires_at IS NOT NULL AND n.expires_at<=NOW()
                  AND n.id IN (
                      SELECT s.id FROM notification_scope s WHERE %s
                  )
                """
                .formatted(scope.predicate()),
        scope.args().toArray());
    jdbc.update(
        NOTIFICATION_SCOPE_CTE
            + """
                UPDATE notification_push_delivery_targets t
                SET status='CANCELLED', next_attempt_at=NULL, updated_at=NOW()
                WHERE t.status IN ('PENDING', 'FAILED')
                  AND t.notification_id IN (
                      SELECT s.id FROM notification_scope s
                      JOIN notifications n ON n.id=s.id
                      WHERE n.expires_at IS NOT NULL AND n.expires_at<=NOW()
                        AND %s
                  )
                """
                .formatted(scope.predicate()),
        scope.args().toArray());
  }

  private void dispatchPushRetries(QueryScope scope, TogetherAcrossHomes acrossHomes) {
    List<PendingNotification> retries =
        jdbc.query(
            NOTIFICATION_SCOPE_CTE
                + """
                SELECT n.id, n.event_id, n.recipient_user_id, n.type, n.category, n.priority,
                       n.title, n.message, n.reference_type, n.reference_id, n.scheduled_at,
                       n.expires_at, n.deduplication_key
                FROM notifications n
                JOIN notification_scope s ON s.id=n.id
                JOIN notification_deliveries d ON d.notification_id=n.id AND d.channel='WEB_PUSH'
                WHERE d.status IN ('PENDING', 'FAILED') AND d.quiet_held_until IS NULL
                  AND (d.push_targets_snapshotted_at IS NULL OR EXISTS (
                      SELECT 1 FROM notification_push_delivery_targets t
                      WHERE t.notification_id=n.id
                        AND t.status IN ('PENDING', 'FAILED') AND t.attempts<3
                  ))
                  AND n.scheduled_at<=NOW()
                  AND (d.next_attempt_at IS NULL OR d.next_attempt_at<=NOW())
                  AND (n.expires_at IS NULL OR n.expires_at>NOW())
                  AND %s
                ORDER BY d.next_attempt_at NULLS FIRST, n.created_at
                LIMIT 200
                FOR UPDATE OF n, d SKIP LOCKED
                """
                    .formatted(scope.predicate()),
            (rs, row) ->
                new PendingNotification(
                    rs.getObject("id", UUID.class),
                    rs.getObject("event_id", UUID.class),
                    rs.getObject("recipient_user_id", UUID.class),
                    rs.getString("type"),
                    rs.getString("category"),
                    rs.getString("priority"),
                    rs.getString("title"),
                    rs.getString("message"),
                    rs.getString("reference_type"),
                    rs.getObject("reference_id", UUID.class),
                    rs.getObject("scheduled_at", OffsetDateTime.class),
                    rs.getObject("expires_at", OffsetDateTime.class),
                    rs.getString("deduplication_key")),
            scope.args().toArray());
    List<NotificationDeliveryProvider> webPush =
        providers.stream().filter(provider -> "WEB_PUSH".equals(provider.channel())).toList();
    ReminderGroups reminders = new ReminderGroups(acrossHomes);
    for (PendingNotification item : retries) {
      NotificationMessage message = item.toMessage();
      if (!isEnabled(item)
          || !isAssignmentActive(item)
          || !isBoardReminderLive(item)
          || !isBoardListPushLive(item)
          || !membershipExitCleanupService.isRecipientActiveForNotification(item.id())
          || isHeldForAway(item)) {
        cancelNotification(item.id());
        continue;
      }
      // A retried Thanks push is gated and counted again, like its first try.
      NotificationMessage retry = composeThanks(item, message);
      if (retry == null) {
        continue;
      }
      if (!reminders.add(item, retry)) {
        webPush.forEach(provider -> provider.deliver(retry, item.eventId()));
      }
    }
    reminders.deliver(webPush);
  }

  /**
   * Progress pushes are worded when they go (first try or retry): the grouped Thanks push counts
   * the day's senders, the streak-at-risk push counts the chores left. Returns the message with
   * that text, or null after cancelling it (Progress off, the day gone, every thanks that day
   * removed, or the streak no longer at risk). Any other type is returned as it is.
   */
  private NotificationMessage composeThanks(PendingNotification item, NotificationMessage message) {
    String title;
    String text;
    if (ThanksPushService.TYPE.equals(item.type())) {
      java.util.Optional<ThanksPushService.Composed> composed =
          item.referenceId() == null
              ? java.util.Optional.empty()
              : thanksPush.compose(item.referenceId());
      if (composed.isEmpty()) {
        cancelNotification(item.id());
        return null;
      }
      title = composed.get().title();
      text = composed.get().message();
    } else if (ProgressPushService.REFERENCE_TYPE.equals(item.referenceType())) {
      java.util.Optional<ProgressPushService.Composed> composed =
          item.referenceId() == null
              ? java.util.Optional.empty()
              : progressPushes.compose(item.referenceId(), item.title(), item.message());
      if (composed.isEmpty()) {
        cancelNotification(item.id());
        return null;
      }
      title = composed.get().title();
      text = composed.get().message();
    } else {
      return message;
    }
    // The in-app entry keeps the same text as the push.
    jdbc.update("UPDATE notifications SET title=?, message=? WHERE id=?", title, text, item.id());
    return new NotificationMessage(
        message.recipientUserId(),
        message.type(),
        message.category(),
        message.priority(),
        title,
        text,
        message.referenceType(),
        message.referenceId(),
        message.scheduledAt(),
        message.expiresAt(),
        message.deduplicationKey());
  }

  private boolean isEnabled(PendingNotification item) {
    boolean enabled =
        NotificationPreferences.enabled(jdbc, item.type(), item.category(), item.recipientUserId());
    return enabled;
  }

  private boolean isAssignmentActive(PendingNotification item) {
    if (!"CHORE_ASSIGNMENT".equals(item.referenceType())) {
      return true;
    }
    if ("CHORE_DONE_WITH_YOU".equals(item.type())) {
      // About a completion, not a turn to do: it applies while the chore stays done.
      return Boolean.TRUE.equals(
          jdbc.queryForObject(
              "SELECT EXISTS(SELECT 1 FROM chore_assignments WHERE id=? AND status='COMPLETED')",
              Boolean.class,
              item.referenceId()));
    }
    Boolean active =
        jdbc.queryForObject(
            """
                SELECT EXISTS(SELECT 1 FROM chore_assignments
                              WHERE id=? AND status IN ('PENDING', 'SUBMITTED')
                                -- "Due soon" is never said once the deadline has passed, also when
                                -- the deadline was moved after the reminder was planned.
                                AND (?<>'CHORE_DUE_SOON' OR due_at IS NULL OR due_at>?)
                )
                """,
            Boolean.class,
            item.referenceId(),
            item.type(),
            OffsetDateTime.now(ZoneOffset.UTC));
    if (!Boolean.TRUE.equals(active) || !isChoreReminder(item.type())) {
      return Boolean.TRUE.equals(active);
    }
    Boolean assigned =
        jdbc.queryForObject(
            """
                SELECT EXISTS(
                    SELECT 1 FROM chore_assignments a
                    WHERE a.id=? AND (
                        a.assigned_to_user_id=? OR EXISTS (
                            SELECT 1 FROM chore_assignment_assignees aa
                            WHERE aa.assignment_id=a.id AND aa.user_id=?
                        )
                    )
                )
                """,
            Boolean.class,
            item.referenceId(),
            item.recipientUserId(),
            item.recipientUserId());
    return Boolean.TRUE.equals(assigned);
  }

  /** A board event reminder goes only while its post exists and is still active. */
  private boolean isBoardReminderLive(PendingNotification item) {
    if (!"BOARD_POST".equals(item.referenceType()) || !"BOARD_EVENT_REMINDER".equals(item.type())) {
      return true;
    }
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS(SELECT 1 FROM board_posts
                              WHERE id=? AND type='EVENT' AND past_at IS NULL)
                """,
            Boolean.class,
            item.referenceId()));
  }

  /**
   * A scheduled "Need it today" push (the bundle at the end of a list's 30-minute window) goes only
   * while a flag it carries is still open today; an immediate one always goes.
   */
  private boolean isBoardListPushLive(PendingNotification item) {
    if (!"BOARD_LIST".equals(item.referenceType())
        || !"BOARD_LIST_NEEDED_TODAY".equals(item.type())
        || item.referenceId() == null
        || item.deduplicationKey() == null
        || item.deduplicationKey().contains(":event")) {
      return true;
    }
    return boardListService.claimDeferredPush(item.referenceId(), item.scheduledAt());
  }

  /** An away member gets no chore notifications for their away days (E10). */
  /**
   * A covering or "your turn moved" notice kept for the person's return (F32) goes only while every
   * turn it names is still theirs to do; otherwise (done, over, given back, moved again) it's
   * dropped.
   */
  private boolean turnNoticeOutdated(PendingNotification item) {
    if (!"CHORE_TURN_MOVED".equals(item.type()) && !"CHORE_COVERING".equals(item.type())) {
      return false;
    }
    if (quietHoursRelease.namedChoreChanged(item.eventId(), item.recipientUserId())) {
      return true;
    }
    // A calendar turn whose day has already passed in the household's zone is over, done or not.
    // An open copy ("when needed", after completion) stays open past its day until it's done,
    // and a done or moved one is caught by namedChoreChanged above.
    return item.eventId() != null
        && Boolean.TRUE.equals(
            jdbc.queryForObject(
                """
                    SELECT EXISTS (
                        SELECT 1 FROM notification_events e
                        CROSS JOIN LATERAL jsonb_array_elements(e.chore_refs) ref
                        JOIN chore_assignments a ON a.id=CAST(ref->>'occurrenceId' AS uuid)
                        JOIN households h ON h.id=a.household_id
                        WHERE e.id=? AND e.chore_refs IS NOT NULL
                          AND COALESCE(a.kind_snapshot, 'CALENDAR')='CALENDAR'
                          AND a.scheduled_for < CAST(NOW() AT TIME ZONE h.timezone AS date))
                    """,
                Boolean.class,
                item.eventId()));
  }

  /** Moves a deferred turn notice to the recipient's new return morning, if they're still away. */
  private boolean deferAgain(PendingNotification item) {
    OffsetDateTime back =
        awayPeriods.deferUntil(
            item.type(),
            item.referenceType(),
            item.referenceId(),
            item.recipientUserId(),
            OffsetDateTime.now(ZoneOffset.UTC));
    if (back == null) {
      return false;
    }
    jdbc.update(
        "UPDATE notifications SET scheduled_at=? WHERE id=? AND status='PENDING'", back, item.id());
    return true;
  }

  private boolean isHeldForAway(PendingNotification item) {
    return awayPeriods.suppresses(
        item.type(),
        item.referenceType(),
        item.referenceId(),
        item.recipientUserId(),
        OffsetDateTime.now(ZoneOffset.UTC));
  }

  private boolean isChoreReminder(String type) {
    return "CHORE_DUE_SOON".equals(type)
        || "CHORE_DUE_NOW".equals(type)
        || "CHORE_OVERDUE".equals(type);
  }

  private void cancelNotification(UUID notificationId) {
    jdbc.update(
        "UPDATE notifications SET status='CANCELLED' WHERE id=? AND status='PENDING'",
        notificationId);
    jdbc.update(
        """
                UPDATE notification_deliveries SET status='CANCELLED'
                WHERE notification_id=? AND status IN ('PENDING', 'FAILED')
                """,
        notificationId);
    jdbc.update(
        """
                UPDATE notification_push_delivery_targets
                SET status='CANCELLED', next_attempt_at=NULL, updated_at=NOW()
                WHERE notification_id=? AND status IN ('PENDING', 'FAILED')
                """,
        notificationId);
  }

  /** Restricts a statement to these notifications (whose household and recipient are locked). */
  private static QueryScope idScope(Collection<UUID> notificationIds) {
    if (notificationIds.isEmpty()) {
      return new QueryScope("FALSE", List.of());
    }
    return new QueryScope("s.id = ANY(CAST(? AS uuid[]))", List.of(uuidArray(notificationIds)));
  }

  private static String uuidArray(Collection<UUID> ids) {
    return ids.stream().map(UUID::toString).distinct().collect(Collectors.joining(",", "{", "}"));
  }

  private static String placeholders(int count) {
    return String.join(",", java.util.Collections.nCopies(count, "?"));
  }

  private static String reminderKey(
      String eventType,
      UUID assignmentId,
      UUID recipient,
      ReminderSchedulePlanner.PlannedReminder planned) {
    // The same key DefaultNotificationGenerator gives the reminder's notification.
    return String.join(
        ":",
        eventType,
        assignmentId.toString(),
        recipient.toString(),
        planned.scheduledAt().toInstant().toString());
  }

  /**
   * Decides whether a reminder slot (type, assignment, recipient, scheduled time) needs a row.
   *
   * <p>Returns -1 when it must not be planned: a row for the slot is still live (pending, sent or
   * failed), or any earlier row for it was delivered or attempted on any channel or subscription.
   * Returns 1 for a first plan (the original key), and n &gt; 1 when every earlier row was
   * cancelled before any delivery attempt, for example because the deadline moved away and came
   * back. The new row then uses a versioned key so cancelled rows and their delivery history stay
   * untouched and the unique key still prevents duplicates.
   */
  private static int reminderRevision(
      Map<ReminderGroup, List<ExistingReminder>> existing,
      String eventType,
      UUID assignmentId,
      UUID recipient,
      ReminderSchedulePlanner.PlannedReminder planned) {
    String baseKey = reminderKey(eventType, assignmentId, recipient, planned);
    List<Boolean> reusable =
        existing
            .getOrDefault(new ReminderGroup(assignmentId, recipient, eventType), List.of())
            .stream()
            .filter(
                row ->
                    row.deduplicationKey().equals(baseKey)
                        || row.deduplicationKey().startsWith(baseKey + ":r"))
            .map(ExistingReminder::reusable)
            .toList();
    if (reusable.isEmpty()) {
      return 1;
    }
    if (reusable.contains(Boolean.FALSE)) {
      return -1;
    }
    return reusable.size() + 1;
  }

  public void cleanupOldNotifications() {
    // In transactions of its own making, so a failing commit counts as a failed job too.
    OpsSignals.shared()
        .track(
            OpsSignals.Job.NOTIFICATION_RETENTION,
            () -> {
              writes.executeWithoutResult(status -> boardCleanUp());
              notificationRetention.run();
            });
  }

  private void boardCleanUp() {
    // All the households of both, locked once and in the usual order: a second round of locks could
    // wait for someone who waits for the first.
    List<UUID> posts = boardPostService.retentionHouseholds();
    List<UUID> lists = boardListService.retentionHouseholds();
    Set<UUID> either = new HashSet<>(posts);
    either.addAll(lists);
    List<UUID> locked = membershipExitCleanupService.lockExistingHouseholds(either);
    // Board posts move to Past when their time is up and are deleted 30 days later.
    boardPostService.runRetention(locked.stream().filter(Set.copyOf(posts)::contains).toList());
    // List items go a day after they're bought; Today flags clear when the day ends.
    boardListService.runRetention(locked.stream().filter(Set.copyOf(lists)::contains).toList());
  }

  private record Assignment(
      UUID id,
      UUID householdId,
      OffsetDateTime dueAt,
      String title,
      String timezone,
      String reminderMode,
      String kind) {}

  private record QueryScope(String predicate, List<Object> args) {}

  private record LiveNotification(UUID id, UUID recipientId) {}

  private record LiveNotifications(
      Map<UUID, List<LiveNotification>> byHousehold, Map<UUID, List<UUID>> accountLevelByUser) {}

  /** A reminder slot planned without locks, checked again under the household lock. */
  private record ReminderCandidate(
      UUID assignmentId,
      OffsetDateTime dueAt,
      String reminderMode,
      ReminderSchedulePlanner.PlannedReminder planned,
      UUID recipientId,
      int completionCount) {}

  private record ReminderGroup(UUID assignmentId, UUID recipientId, String type) {}

  private record ExistingReminder(String deduplicationKey, boolean reusable) {}

  private record PendingNotification(
      UUID id,
      UUID eventId,
      UUID recipientUserId,
      String type,
      String category,
      String priority,
      String title,
      String message,
      String referenceType,
      UUID referenceId,
      OffsetDateTime scheduledAt,
      OffsetDateTime expiresAt,
      String deduplicationKey) {
    private NotificationMessage toMessage() {
      return new NotificationMessage(
          recipientUserId,
          type,
          category,
          priority,
          title,
          message,
          referenceType,
          referenceId,
          scheduledAt,
          expiresAt,
          deduplicationKey);
    }
  }
}
