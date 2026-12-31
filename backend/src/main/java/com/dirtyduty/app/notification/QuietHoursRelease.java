package com.dirtyduty.app.notification;

import com.dirtyduty.app.progress.ProgressPushService;
import com.dirtyduty.app.service.AwayPeriods;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

/**
 * The morning after quiet hours: what was held for a person goes out at the end of their window,
 * once, in this order.
 *
 * <ol>
 *   <li>Held pushes that no longer apply are dropped (the chore was done, skipped or given away;
 *       the post was deleted, fixed or is past; the list item was bought or isn't needed today),
 *       and so are pushes the person no longer wants: the type was switched off, or (for chore
 *       pushes) they are away on the delivery day, or a chore a membership notice names was paused,
 *       archived or edited since.
 *   <li>Pushes about one subject collapse: one chore keeps its most advanced reminder (overdue, due
 *       now, due soon, assigned), one post or one list keeps its latest push.
 *   <li>One or two left go as themselves, most important first, the second 5 minutes later.
 *   <li>More than two become at most two grouped pushes that name the things: the person's chores
 *       first, then everything else 5 minutes later (an empty group is left out). The held pushes
 *       themselves are then never sent.
 * </ol>
 *
 * Grouped pushes are push-only. The in-app rows are untouched, except that a chore reminder that
 * goes as itself is worded from the chore as it is then ({@link #currentWording}).
 */
@Service
public class QuietHoursRelease {
  static final Duration SECOND_PUSH_DELAY = Duration.ofMinutes(5);
  static final Set<String> CHORE_TYPES =
      Set.of(
          "CHORE_OVERDUE",
          "CHORE_DUE_NOW",
          "CHORE_DUE_SOON",
          "CHORE_NEEDS_DOING",
          "CHORE_ASSIGNED",
          "CHORE_DONE_WITH_YOU");

  /** "Farhan marked Bins done with you" (C-b): about a completion, not a turn still to do. */
  private static final String DONE_WITH_YOU = "CHORE_DONE_WITH_YOU";

  private static final DateTimeFormatter WEEKDAY =
      DateTimeFormatter.ofPattern("EEE", Locale.ENGLISH);

  private final JdbcTemplate jdbc;
  private final QuietHoursService quietHours;
  private final WebPushNotificationProvider webPush;
  private final AwayPeriods awayPeriods;
  private final ProgressPushService progressPushes;
  private final NotificationTemplateResolver templates;

  public QuietHoursRelease(
      JdbcTemplate jdbc,
      QuietHoursService quietHours,
      WebPushNotificationProvider webPush,
      AwayPeriods awayPeriods,
      ProgressPushService progressPushes,
      NotificationTemplateResolver templates) {
    this.jdbc = jdbc;
    this.quietHours = quietHours;
    this.webPush = webPush;
    this.awayPeriods = awayPeriods;
    this.progressPushes = progressPushes;
    this.templates = templates;
  }

  /** Releases the pushes held for these people whose window has ended (or who turned it off). */
  public void releaseDue(Collection<UUID> recipientIds) {
    if (recipientIds.isEmpty()) {
      return;
    }
    OffsetDateTime now = quietHours.now();
    List<Object> args = new ArrayList<>();
    args.add(now);
    args.addAll(recipientIds);
    List<Held> held =
        jdbc.query(
            """
                SELECT n.id, n.recipient_user_id, n.type, n.category, n.title, n.reference_type,
                       n.reference_id, n.status, n.expires_at, n.created_at, d.quiet_held_until,
                       n.event_id
                FROM notifications n
                JOIN notification_deliveries d ON d.notification_id=n.id AND d.channel='WEB_PUSH'
                WHERE d.quiet_held_until IS NOT NULL AND d.status IN ('PENDING', 'FAILED')
                  AND d.next_attempt_at<=? AND n.recipient_user_id IN (%s)
                ORDER BY n.recipient_user_id, n.created_at, n.id
                FOR UPDATE OF d SKIP LOCKED
                """
                .formatted(String.join(",", recipientIds.stream().map(id -> "?").toList())),
            QuietHoursRelease::held,
            args.toArray());
    Map<UUID, List<Held>> byRecipient =
        held.stream()
            .collect(
                Collectors.groupingBy(Held::recipientId, LinkedHashMap::new, Collectors.toList()));
    byRecipient.forEach((recipient, items) -> releaseFor(recipient, items, now));
  }

  private void releaseFor(UUID recipient, List<Held> items, OffsetDateTime now) {
    List<Held> live = new ArrayList<>();
    for (Held item : items) {
      // Released late (the job was off since the morning), it may be quiet again by now: then it
      // waits for the end of these quiet hours and is worded from how things are then.
      OffsetDateTime quietAgain = quietHours.holdUntil(item.id());
      if (quietAgain != null) {
        hold(item.id(), quietAgain);
        continue;
      }
      if ("PENDING".equals(item.status())) {
        // Not in the app yet (e.g. held back by a reminder cooldown): it isn't this morning's to
        // send. It goes back to the normal flow, which delivers it once it's live (and checks
        // quiet hours again then).
        resume(item);
        continue;
      }
      if (isStale(item, now)) {
        finish(item, "No longer applies after quiet hours.");
      } else {
        live.add(item);
      }
    }
    Map<String, Held> bySubject = new LinkedHashMap<>();
    for (Held item : live) {
      Held kept = bySubject.get(subjectOf(item));
      if (kept == null) {
        bySubject.put(subjectOf(item), item);
      } else if (supersedes(item, kept)) {
        finish(kept, "Replaced by a newer push after quiet hours.");
        bySubject.put(subjectOf(item), item);
      } else {
        finish(item, "Replaced by a newer push after quiet hours.");
      }
    }
    List<Ranked> remaining =
        bySubject.values().stream()
            .map(item -> new Ranked(item, importance(item)))
            .sorted(
                Comparator.comparingInt(Ranked::importance)
                    .thenComparing(ranked -> ranked.item().createdAt()))
            .toList();
    if (remaining.isEmpty()) {
      return;
    }
    if (remaining.size() == 2 && reminderKind(remaining.getFirst().item(), now) != null) {
      Held first = remaining.getFirst().item();
      Held second = remaining.get(1).item();
      if (reminderKind(first, now).equals(reminderKind(second, now))) {
        // Two reminders of the same kind are one push, as at any other time.
        webPush.deliverTogether(List.of(readyNow(first, now), readyNow(second, now)));
        return;
      }
    }
    if (remaining.size() == 2) {
      // The second goes later as itself through the retry path, which reads the row: word it now.
      reword(remaining.get(1).item(), now);
    }
    if (remaining.size() <= 2) {
      // The first goes now, in this run (the window has ended, so delivery doesn't hold it
      // again); the second 5 minutes after the window's end, or after now when released early.
      Held first = remaining.getFirst().item();
      OffsetDateTime base = first.heldUntil().isBefore(now) ? first.heldUntil() : now;
      sendNow(first, now);
      if (remaining.size() == 2) {
        release(remaining.get(1).item(), base.plus(SECOND_PUSH_DELAY));
      }
      return;
    }
    OffsetDateTime windowEnd =
        remaining.stream()
            .map(ranked -> ranked.item().heldUntil())
            .min(Comparator.naturalOrder())
            .orElse(now);
    List<Held> chores =
        remaining.stream().map(Ranked::item).filter(QuietHoursRelease::isChore).toList();
    List<Held> others =
        remaining.stream().map(Ranked::item).filter(item -> !isChore(item)).toList();
    OffsetDateTime next = now;
    UUID choresPush = null;
    UUID othersPush = null;
    if (!chores.isEmpty()) {
      choresPush =
          digest(
              recipient,
              "CHORES",
              "Your chores",
              GroupedReminderTexts.afterQuietHours(
                  templates.style(recipient, household(chores.getFirst())), choresMessage(chores)),
              "/?screen=my-chores",
              windowEnd,
              next);
      next = now.plus(SECOND_PUSH_DELAY);
    }
    if (!others.isEmpty()) {
      boolean board = others.stream().anyMatch(QuietHoursRelease::isBoard);
      othersPush =
          digest(
              recipient,
              "OTHER",
              board ? "On the Board" : "Household updates",
              othersMessage(others, board),
              board ? "/?screen=board" : "/?screen=notifications",
              windowEnd,
              next);
    }
    for (Ranked ranked : remaining) {
      finish(ranked.item(), groupedInto(isChore(ranked.item()) ? choresPush : othersPush));
    }
  }

  /** Sends the grouped pushes that are due for these people (after the caller commits). */
  public void sendDue(Collection<UUID> recipientIds) {
    if (recipientIds.isEmpty()) {
      return;
    }
    List<Object> args = new ArrayList<>();
    args.add(quietHours.now());
    args.addAll(recipientIds);
    List<Digest> due =
        jdbc.query(
            """
                SELECT id, send_at, recipient_user_id, title, message, target_path,
                       last_error IS NOT NULL refused
                FROM notification_push_digests
                WHERE status='PENDING' AND send_at<=? AND recipient_user_id IN (%s)
                ORDER BY send_at, created_at
                FOR UPDATE SKIP LOCKED
                """
                .formatted(String.join(",", recipientIds.stream().map(id -> "?").toList())),
            (rs, row) ->
                new Digest(
                    rs.getObject("id", UUID.class),
                    rs.getObject("send_at", OffsetDateTime.class),
                    rs.getObject("recipient_user_id", UUID.class),
                    rs.getString("title"),
                    rs.getString("message"),
                    rs.getString("target_path"),
                    rs.getBoolean("refused")),
            args.toArray());
    // Each goes once this transaction commits (no lock held while it's on its way); the
    // provider records how it went.
    for (Digest digest : due) {
      if (quietAgain(digest) || (digest.refused() && groupedAgain(digest))) {
        continue;
      }
      webPush.sendDigest(
          digest.id(),
          digest.sendAt(),
          digest.recipientId(),
          digest.title(),
          digest.message(),
          digest.targetPath());
    }
  }

  /**
   * A grouped push whose time came (or came again) while the person is in quiet hours: it doesn't
   * go. What it stood for is held until they end, and grouped and worded again then.
   */
  private boolean quietAgain(Digest digest) {
    List<UUID> grouped = partsOf(digest).stream().map(Held::id).toList();
    if (grouped.isEmpty()) {
      // Made before its parts were remembered: it waits as it is.
      OffsetDateTime until = quietHours.holdUntilFor(digest.recipientId());
      if (until != null) {
        jdbc.update(
            "UPDATE notification_push_digests SET send_at=? WHERE id=?", until, digest.id());
      }
      return until != null;
    }
    Map<UUID, OffsetDateTime> until = new LinkedHashMap<>();
    grouped.forEach(id -> until.put(id, quietHours.holdUntil(id)));
    if (until.values().stream().allMatch(java.util.Objects::isNull)) {
      return false;
    }
    OffsetDateTime now = quietHours.now();
    until.forEach((id, end) -> hold(id, end == null ? now : end));
    cancel(digest, "Quiet hours had started again.");
    return true;
  }

  /**
   * A grouped push that is tried again after it was refused, while something in it no longer goes
   * (a chore was done meanwhile): the next run groups and words what is left.
   */
  private boolean groupedAgain(Digest digest) {
    OffsetDateTime now = quietHours.now();
    List<Held> parts = partsOf(digest);
    if (parts.stream().noneMatch(part -> isStale(part, now))) {
      return false;
    }
    parts.forEach(part -> hold(part.id(), now));
    cancel(digest, "Something in it had changed.");
    return true;
  }

  private void cancel(Digest digest, String why) {
    jdbc.update(
        "UPDATE notification_push_digests SET status='CANCELLED', last_error=? WHERE id=?",
        why,
        digest.id());
  }

  /** What a grouped push stands for; empty when that wasn't remembered. */
  private List<Held> partsOf(Digest digest) {
    return jdbc.query(
        """
            SELECT n.id, n.recipient_user_id, n.type, n.category, n.title, n.reference_type,
                   n.reference_id, n.status, n.expires_at, n.created_at, d.quiet_held_until,
                   n.event_id
            FROM notification_deliveries d
            JOIN notifications n ON n.id=d.notification_id
            WHERE n.recipient_user_id=? AND d.channel='WEB_PUSH' AND d.status='CANCELLED'
              AND d.last_error=?
            ORDER BY d.notification_id
            """,
        QuietHoursRelease::held,
        digest.recipientId(),
        groupedInto(digest.id()));
  }

  private static Held held(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
    return new Held(
        rs.getObject("id", UUID.class),
        rs.getObject("recipient_user_id", UUID.class),
        rs.getString("type"),
        rs.getString("category"),
        rs.getString("title"),
        rs.getString("reference_type"),
        rs.getObject("reference_id", UUID.class),
        rs.getString("status"),
        rs.getObject("expires_at", OffsetDateTime.class),
        rs.getObject("created_at", OffsetDateTime.class),
        rs.getObject("quiet_held_until", OffsetDateTime.class),
        rs.getObject("event_id", UUID.class));
  }

  private static String groupedInto(UUID digestId) {
    return "Grouped into the push " + digestId + " after quiet hours.";
  }

  private void hold(UUID notificationId, OffsetDateTime until) {
    jdbc.update(
        """
            UPDATE notification_deliveries
            SET status='PENDING', quiet_held_until=?, next_attempt_at=?,
                last_error='Held for quiet hours.'
            WHERE notification_id=? AND channel='WEB_PUSH'
            """,
        until,
        until,
        notificationId);
  }

  // ---- Clean up and collapse -------------------------------------------------------------------

  /** Reuses the freshness rules the delivery path applies to reminders and board pushes. */
  private boolean isStale(Held item, OffsetDateTime now) {
    if ("CANCELLED".equals(item.status())) {
      return true;
    }
    if (item.expiresAt() != null && !item.expiresAt().isAfter(now)) {
      return true;
    }
    // Checked again at release, as the delivery path checks them: the type may have been switched
    // off, or an away period added, while it was held.
    if (!NotificationPreferences.enabled(jdbc, item.type(), item.category(), item.recipientId())) {
      return true;
    }
    if (awayPeriods.suppresses(
        item.type(), item.referenceType(), item.referenceId(), item.recipientId(), now)) {
      return true;
    }
    if (namedChoreChanged(item)) {
      return true;
    }
    if (item.referenceId() == null) {
      return false;
    }
    return switch (item.referenceType()) {
      case "CHORE_ASSIGNMENT" ->
          DONE_WITH_YOU.equals(item.type()) || "CHORE_COMPLETED".equals(item.type())
              ? !choreStillDone(item)
              : isChore(item) && !choreStillTheirs(item);
      case "BOARD_POST" ->
          !Boolean.TRUE.equals(
              jdbc.queryForObject(
                  """
                      SELECT EXISTS(SELECT 1 FROM board_posts
                                    WHERE id=? AND past_at IS NULL AND fixed_at IS NULL)
                      """,
                  Boolean.class,
                  item.referenceId()));
      case "BOARD_LIST" -> neededToday(item).isEmpty();
      // Progress off since, or a streak no longer at risk (finished overnight, away today).
      case ProgressPushService.REFERENCE_TYPE ->
          progressPushes.compose(item.referenceId(), item.title(), item.title()).isEmpty();
      // An ask or "nobody took it" about a request that has closed (E11).
      case "CHORE_REQUEST" ->
          item.type().startsWith("REQUEST_")
              && !"REQUEST_ACCEPTED".equals(item.type())
              && !"REQUEST_DECLINED".equals(item.type())
              && !"REQUEST_EXPIRED".equals(item.type())
              && !Boolean.TRUE.equals(
                  jdbc.queryForObject(
                      "SELECT EXISTS(SELECT 1 FROM chore_requests WHERE id=? AND status='OPEN')",
                      Boolean.class,
                      item.referenceId()));
      default -> false;
    };
  }

  /**
   * A membership notice (coverage, moved turns, needs someone) stores the chores it names at their
   * edit version, and coverage and moved-turn notices the turns too. If any chore was paused,
   * archived, deleted or edited since, or a turn is no longer the recipient's (given back,
   * reassigned, moved again, done or cancelled), the push would be wrong, so it doesn't go.
   */
  private boolean namedChoreChanged(Held item) {
    return namedChoreChanged(item.eventId(), item.recipientId());
  }

  /** As above, for a notice's event and recipient (also used for notices kept until F32). */
  boolean namedChoreChanged(UUID eventId, UUID recipientId) {
    if (eventId == null) {
      return false;
    }
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS (
                    SELECT 1
                    FROM notification_events e
                    CROSS JOIN LATERAL jsonb_array_elements(e.chore_refs) ref
                    LEFT JOIN chores c ON c.id=CAST(ref->>'choreId' AS uuid)
                    WHERE e.id=? AND e.chore_refs IS NOT NULL
                      AND (c.id IS NULL OR c.archived_at IS NOT NULL
                           OR c.version<>CAST(ref->>'version' AS bigint)
                           -- A "needs someone" chore is paused by design; the others must run.
                           OR (NOT c.is_active AND e.event_type<>'CHORE_NEEDS_SOMEONE')
                           -- The turn it names is no longer theirs to do (on that day).
                           OR (ref->>'occurrenceId' IS NOT NULL AND NOT EXISTS (
                               SELECT 1 FROM chore_assignments a
                               JOIN chore_assignment_assignees aa
                                 ON aa.assignment_id=a.id AND aa.user_id=?
                               WHERE a.id=CAST(ref->>'occurrenceId' AS uuid)
                                 AND a.status='PENDING'
                                 AND (ref->>'day' IS NULL
                                      OR a.scheduled_for=CAST(ref->>'day' AS date))
                                 AND (e.event_type<>'CHORE_COVERING'
                                      OR a.away_from_user_id IS NOT NULL)
                                 -- Still covered for the same person (a re-plan can move the
                                 -- cover to someone else who is away).
                                 AND (ref->>'awayFrom' IS NULL
                                      OR a.away_from_user_id
                                         =CAST(ref->>'awayFrom' AS uuid))))))
                """,
            Boolean.class,
            eventId,
            recipientId));
  }

  /**
   * A "done" or "done with you" push applies while the chore is still done: one held overnight is
   * dropped if the completion was undone (Undo also cancels it outright).
   */
  private boolean choreStillDone(Held item) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM chore_assignments WHERE id=? AND status='COMPLETED')",
            Boolean.class,
            item.referenceId()));
  }

  private boolean choreStillTheirs(Held item) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS(
                    SELECT 1 FROM chore_assignments a
                    WHERE a.id=? AND a.status IN ('PENDING', 'SUBMITTED')
                      AND (a.assigned_to_user_id=? OR EXISTS (
                          SELECT 1 FROM chore_assignment_assignees aa
                          WHERE aa.assignment_id=a.id AND aa.user_id=?)
                          OR (a.kind_snapshot='AS_NEEDED' AND ?='CHORE_NEEDS_DOING')))
                """,
            Boolean.class,
            item.referenceId(),
            item.recipientId(),
            item.recipientId(),
            item.type()));
  }

  /** The list's open items flagged for its household's today, oldest flag first. */
  private List<String> neededToday(Held item) {
    LocalDate today =
        quietHours
            .now()
            .atZoneSameInstant(quietHours.zoneFor(item.id(), item.recipientId()))
            .toLocalDate();
    return jdbc.queryForList(
        """
            SELECT i.name FROM board_list_items i
            JOIN board_lists l ON l.id=i.list_id AND l.archived_at IS NULL
            WHERE i.list_id=? AND i.bought_at IS NULL AND i.needed_today_on=?
            ORDER BY i.needed_today_at, i.id
            """,
        String.class,
        item.referenceId(),
        today);
  }

  /**
   * What a push is about. A chore push is about its occurrence, except for "After it's done" and
   * "When needed" chores (one open copy) and pushes about the chore's schedule ("New shared job"):
   * those are about the chore, so "assigned" and "needs doing" for one job collapse.
   */
  private String subjectOf(Held item) {
    if (item.referenceId() == null || DONE_WITH_YOU.equals(item.type())) {
      // Each "done with you" stands alone: never collapsed into a reminder about the next turn.
      return "n:" + item.id();
    }
    if (isChore(item) && "CHORE_SCHEDULE".equals(item.referenceType())) {
      return jdbc
          .queryForList(
              "SELECT chore_id FROM chore_schedules WHERE id=?", UUID.class, item.referenceId())
          .stream()
          .findFirst()
          .map(chore -> "chore:" + chore)
          .orElse("n:" + item.id());
    }
    return switch (item.referenceType()) {
      case "CHORE_ASSIGNMENT" ->
          isChore(item)
              ? jdbc
                  .query(
                      "SELECT chore_id, kind_snapshot FROM chore_assignments WHERE id=?",
                      (rs, row) ->
                          "CALENDAR".equals(rs.getString("kind_snapshot"))
                              ? "occurrence:" + item.referenceId()
                              : "chore:" + rs.getObject("chore_id", UUID.class),
                      item.referenceId())
                  .stream()
                  .findFirst()
                  .orElse("occurrence:" + item.referenceId())
              : "n:" + item.id();
      case "BOARD_POST" -> "post:" + item.referenceId();
      case "BOARD_LIST" -> "list:" + item.referenceId();
      default -> "n:" + item.id();
    };
  }

  /** A chore's most advanced reminder wins; otherwise the latest push about the subject. */
  private static boolean supersedes(Held candidate, Held kept) {
    if (isChore(candidate) && isChore(kept)) {
      int byStage = Integer.compare(choreStage(candidate.type()), choreStage(kept.type()));
      if (byStage != 0) {
        return byStage > 0;
      }
    }
    return candidate.createdAt().isAfter(kept.createdAt());
  }

  private static int choreStage(String type) {
    return switch (type) {
      case "CHORE_OVERDUE" -> 4;
      case "CHORE_DUE_NOW", "CHORE_NEEDS_DOING" -> 3;
      case "CHORE_DUE_SOON" -> 2;
      default -> 1;
    };
  }

  /**
   * Lower goes first: overdue, due now, due today, newly assigned; then posts picked for this
   * person, event reminders, everything else; last, "done with you" news, which asks nothing of the
   * person.
   */
  private int importance(Held item) {
    if (DONE_WITH_YOU.equals(item.type())) {
      return 20;
    }
    if (isChore(item)) {
      return switch (item.type()) {
        case "CHORE_OVERDUE" -> 0;
        case "CHORE_DUE_NOW", "CHORE_NEEDS_DOING" -> 1;
        case "CHORE_DUE_SOON" -> 2;
        default -> 3;
      };
    }
    if ("BOARD_POST".equals(item.referenceType()) && item.referenceId() != null) {
      if ("BOARD_EVENT_REMINDER".equals(item.type())) {
        return 11;
      }
      Boolean picked =
          jdbc.queryForObject(
              "SELECT EXISTS(SELECT 1 FROM board_posts WHERE id=? AND notify_mode='PICKED')",
              Boolean.class,
              item.referenceId());
      return Boolean.TRUE.equals(picked) ? 10 : 12;
    }
    return isBoard(item) ? 12 : 13;
  }

  private static boolean isChore(Held item) {
    return CHORE_TYPES.contains(item.type());
  }

  private static boolean isBoard(Held item) {
    return "BOARD_POST".equals(item.referenceType()) || "BOARD_LIST".equals(item.referenceType());
  }

  // ---- Send ------------------------------------------------------------------------------------

  /**
   * It goes as itself, now, through the usual Web Push delivery, worded from the chore as it is now
   * ({@link #currentWording}).
   */
  private void sendNow(Held item, OffsetDateTime now) {
    NotificationDeliveryProvider.Outgoing outgoing = readyNow(item, now);
    webPush.deliver(outgoing.message(), outgoing.eventId());
  }

  /** What kind of chore reminder it is by now ("due soon" may be overdue), or null. */
  private String reminderKind(Held item, OffsetDateTime now) {
    if (!"CHORE_ASSIGNMENT".equals(item.referenceType())
        || !Set.of("CHORE_DUE_SOON", "CHORE_DUE_NOW", "CHORE_OVERDUE").contains(item.type())) {
      return null;
    }
    return currentWording(item, now) == null ? item.type() : "CHORE_OVERDUE";
  }

  private UUID household(Held item) {
    return jdbc
        .queryForList(
            """
                SELECT household_id FROM chore_assignments WHERE id=?
                UNION ALL SELECT household_id FROM chore_schedules WHERE id=?
                """,
            UUID.class,
            item.referenceId(),
            item.referenceId())
        .stream()
        .findFirst()
        .orElse(null);
  }

  /** No longer held, its row worded as things are now, and its kind too. */
  private NotificationDeliveryProvider.Outgoing readyNow(Held item, OffsetDateTime now) {
    String kind = reminderKind(item, now);
    // Stored on the row, so a retry of this push (which reads the row) says the same.
    reword(item, now);
    jdbc.update(
        """
            UPDATE notification_deliveries
            SET quiet_held_until=NULL, next_attempt_at=NULL, last_error=NULL
            WHERE notification_id=? AND channel='WEB_PUSH'
            """,
        item.id());
    return jdbc.queryForObject(
        """
                SELECT recipient_user_id, type, category, priority, title, message, reference_type,
                       reference_id, scheduled_at, expires_at, deduplication_key, event_id
                FROM notifications WHERE id=?
                """,
        (rs, row) ->
            new NotificationDeliveryProvider.Outgoing(
                new NotificationMessage(
                    rs.getObject("recipient_user_id", UUID.class),
                    kind == null ? rs.getString("type") : kind,
                    rs.getString("category"),
                    rs.getString("priority"),
                    rs.getString("title"),
                    rs.getString("message"),
                    rs.getString("reference_type"),
                    rs.getObject("reference_id", UUID.class),
                    rs.getObject("scheduled_at", OffsetDateTime.class),
                    rs.getObject("expires_at", OffsetDateTime.class),
                    rs.getString("deduplication_key")),
                rs.getObject("event_id", UUID.class)),
        item.id());
  }

  /** Push-only wording for a held chore reminder, from the chore's state at release. */
  record Wording(String title, String message) {}

  /**
   * A chore reminder held overnight is worded from the chore as it is when it goes, not as it was
   * when it was held: past its deadline it says so ("Dishes is overdue"). Null keeps the push's own
   * wording. {@link #reword} stores it on the row (push and in-app card say the same).
   */
  Wording currentWording(Held item, OffsetDateTime now) {
    if (!"CHORE_ASSIGNMENT".equals(item.referenceType())
        || item.referenceId() == null
        || !Set.of("CHORE_DUE_SOON", "CHORE_DUE_NOW", "CHORE_OVERDUE").contains(item.type())) {
      return null;
    }
    Map<String, Object> chore = chore(item);
    if (chore.isEmpty()
        || chore.get("due_at") == null
        || instant(chore.get("due_at")).isAfter(now)) {
      return null;
    }
    String title = (String) chore.get("title_snapshot");
    return "CHORE_OVERDUE".equals(item.type())
        ? null
        : new Wording(OVERDUE_BY_NOW, title + " is overdue.");
  }

  private static final String OVERDUE_BY_NOW = "Chore overdue";

  /** A retried reminder that had become overdue while it was held is still of that kind. */
  static NotificationMessage asItWent(NotificationMessage message) {
    boolean overdue =
        OVERDUE_BY_NOW.equals(message.title())
            && Set.of("CHORE_DUE_SOON", "CHORE_DUE_NOW").contains(message.type());
    return overdue ? message.withType("CHORE_OVERDUE") : message;
  }

  /** Stores the current wording on a push that will be sent later from its row. */
  private void reword(Held item, OffsetDateTime now) {
    if (ProgressPushService.REFERENCE_TYPE.equals(item.referenceType())
        && item.referenceId() != null) {
      // A streak warning says what's left now (a recap keeps its week's numbers: no message).
      progressPushes
          .compose(item.referenceId(), item.title(), null)
          .filter(composed -> composed.message() != null)
          .ifPresent(
              composed ->
                  jdbc.update(
                      "UPDATE notifications SET title=?, message=? WHERE id=?",
                      composed.title(),
                      composed.message(),
                      item.id()));
      return;
    }
    Wording wording = currentWording(item, now);
    if (wording == null) {
      return;
    }
    // Push-only: the delivery goes from this row, so its text is set to what it will say. The
    // in-app card shows the same, current, words.
    jdbc.update(
        "UPDATE notifications SET title=?, message=? WHERE id=?",
        wording.title(),
        wording.message(),
        item.id());
  }

  private Map<String, Object> chore(Held item) {
    return jdbc
        .queryForList(
            """
                SELECT a.id, a.title_snapshot, a.due_at, h.timezone, a.kind_snapshot
                FROM chore_assignments a
                JOIN households h ON h.id=a.household_id WHERE a.id=?
                """,
            item.referenceId())
        .stream()
        .findFirst()
        .orElse(Map.of());
  }

  /** It goes as itself at {@code at} (the retry path sends it then; it's no longer held). */
  private void release(Held item, OffsetDateTime at) {
    jdbc.update(
        """
            UPDATE notification_deliveries
            SET quiet_held_until=NULL, next_attempt_at=?, last_error=NULL
            WHERE notification_id=? AND channel='WEB_PUSH'
            """,
        at,
        item.id());
  }

  /** Back to the normal flow, untouched by the morning release. */
  private void resume(Held item) {
    jdbc.update(
        """
            UPDATE notification_deliveries
            SET quiet_held_until=NULL, next_attempt_at=NULL, last_error=NULL
            WHERE notification_id=? AND channel='WEB_PUSH'
            """,
        item.id());
  }

  /** It won't go: dropped, replaced, or carried by a grouped push. The in-app row stays. */
  private void finish(Held item, String reason) {
    jdbc.update(
        """
            UPDATE notification_deliveries
            SET status='CANCELLED', quiet_held_until=NULL, next_attempt_at=NULL, last_error=?
            WHERE notification_id=? AND channel='WEB_PUSH'
            """,
        reason,
        item.id());
  }

  /** Writes the grouped push; its id. */
  private UUID digest(
      UUID recipient,
      String kind,
      String title,
      String message,
      String targetPath,
      OffsetDateTime windowEnd,
      OffsetDateTime sendAt) {
    // One of each kind per window. A window released twice (quiet hours were changed in between)
    // is named by the moment instead, so what is in the second one isn't lost.
    for (OffsetDateTime window : List.of(windowEnd, quietHours.now())) {
      List<UUID> written =
          jdbc.query(
              """
                  INSERT INTO notification_push_digests
                      (recipient_user_id, kind, title, message, target_path, window_end, send_at)
                  VALUES (?, ?, ?, ?, ?, ?, ?)
                  ON CONFLICT (recipient_user_id, window_end, kind) DO NOTHING
                  RETURNING id
                  """,
              (rs, row) -> rs.getObject("id", UUID.class),
              recipient,
              kind,
              title,
              message,
              targetPath,
              window,
              sendAt);
      if (!written.isEmpty()) {
        return written.getFirst();
      }
    }
    return null;
  }

  // ---- Grouped wording -------------------------------------------------------------------------

  /**
   * The grouped chores push, most pressing first: overdue (or still needing doing), then due now,
   * then due today by time, then newly assigned, then "done with you" news (F30). One or two are
   * named in full ("Bins is overdue · Dishes due by 6:00 PM"); more name the first and count the
   * rest ("Wash the dishes and 2 more today", "Bins is overdue, and 2 more today").
   */
  String choresMessage(List<Held> chores) {
    OffsetDateTime now = quietHours.now();
    List<ChoreLine> lines =
        chores.stream()
            .map(item -> choreLine(item, now))
            .sorted(
                Comparator.comparingInt(ChoreLine::rank)
                    .thenComparing(
                        ChoreLine::dueAt, Comparator.nullsLast(Comparator.naturalOrder()))
                    .thenComparing(line -> line.item().createdAt()))
            .toList();
    int total = lines.stream().mapToInt(ChoreLine::count).sum();
    if (lines.size() <= 2 && total == lines.size()) {
      return String.join(" · ", lines.stream().map(ChoreLine::phrase).toList());
    }
    if (lines.size() == 1) {
      return lines.getFirst().phrase();
    }
    ChoreLine first = lines.getFirst();
    String more = (total - 1) + " more today";
    return first.rank() == 0 ? first.phrase() + ", and " + more : first.title() + " and " + more;
  }

  /** One chore in the grouped push: its name, how it's worded, and where it sorts. */
  record ChoreLine(
      Held item, String title, String phrase, int rank, OffsetDateTime dueAt, int count) {
    ChoreLine(Held item, String title, String phrase, int rank, OffsetDateTime dueAt) {
      this(item, title, phrase, rank, dueAt, 1);
    }
  }

  private ChoreLine choreLine(Held item, OffsetDateTime now) {
    Map<String, Object> chore = item.referenceId() == null ? Map.of() : chore(item);
    String name =
        !chore.isEmpty()
            ? (String) chore.get("title_snapshot")
            : "CHORE_SCHEDULE".equals(item.referenceType()) && item.referenceId() != null
                ? jdbc
                    .queryForList(
                        """
                            SELECT c.title FROM chore_schedules s JOIN chores c ON c.id=s.chore_id
                            WHERE s.id=?
                            """,
                        String.class,
                        item.referenceId())
                    .stream()
                    .findFirst()
                    .orElse(item.title())
                : item.title();
    // Shortened, so what's said about it and the number after it always fit on a lock screen.
    String title = name == null ? "" : GroupedReminders.shorten(name, 32);
    OffsetDateTime dueAt = chore.get("due_at") == null ? null : instant(chore.get("due_at"));
    // Worded from the chore as it is now: a reminder held overnight may be past its deadline.
    String type = item.type();
    if (dueAt != null
        && !dueAt.isAfter(now)
        && ("CHORE_DUE_SOON".equals(type) || "CHORE_DUE_NOW".equals(type))) {
      type = "CHORE_OVERDUE";
    }
    return switch (type) {
      case "CHORE_OVERDUE" -> new ChoreLine(item, title, title + " is overdue", 0, dueAt);
      case "CHORE_DUE_NOW" -> new ChoreLine(item, title, title + " is due now", 1, dueAt);
      case "CHORE_NEEDS_DOING" -> new ChoreLine(item, title, title + " needs doing", 1, dueAt);
      // The notice's own title names who tapped: "Farhan marked Bins done with you".
      case DONE_WITH_YOU ->
          new ChoreLine(
              item,
              title,
              item.title() != null && !item.title().isBlank()
                  ? item.title()
                  : title + " done with you",
              4,
              null);
      case "CHORE_DUE_SOON" -> {
        String by = dueTime(chore);
        String day = dueDay(chore, now);
        yield new ChoreLine(
            item,
            title,
            by == null
                ? title + " is due " + day
                : title + " due by " + by + ("today".equals(day) ? "" : " " + day),
            2,
            dueAt);
      }
      default -> {
        // A grouped "assigned" notice (F13) stands for every chore under it.
        int followers =
            AssignmentNoticeGroups.TYPE.equals(item.type())
                ? AssignmentNoticeGroups.followers(jdbc, item.id())
                : 0;
        yield followers > 0
            ? new ChoreLine(item, title, item.title(), 3, dueAt, 1 + followers)
            : new ChoreLine(item, title, title + " assigned to you", 3, dueAt);
      }
    };
  }

  private static OffsetDateTime instant(Object value) {
    return value instanceof java.sql.Timestamp timestamp
        ? timestamp.toInstant().atOffset(java.time.ZoneOffset.UTC)
        : (OffsetDateTime) value;
  }

  /** "today", "tomorrow" or "on Friday": an intense reminder can come two days ahead. */
  private static String dueDay(Map<String, Object> chore, OffsetDateTime now) {
    if (chore.get("due_at") == null) {
      return "today";
    }
    String zone = (String) chore.get("timezone");
    ZoneId home = ZoneId.of(zone == null ? "UTC" : zone);
    LocalDate day = instant(chore.get("due_at")).atZoneSameInstant(home).toLocalDate();
    LocalDate today = now.atZoneSameInstant(home).toLocalDate();
    if (!day.isAfter(today)) {
      return "today";
    }
    return day.equals(today.plusDays(1)) ? "tomorrow" : "on " + WEEKDAY.format(day);
  }

  /** "6:00 PM"; null when there's no time to show (no deadline, or one without a time). */
  private static String dueTime(Map<String, Object> chore) {
    Object due = chore.get("due_at");
    if (due == null) {
      return null;
    }
    OffsetDateTime at = instant(due);
    String zone = (String) chore.get("timezone");
    LocalTime time = at.atZoneSameInstant(ZoneId.of(zone == null ? "UTC" : zone)).toLocalTime();
    // Only an open copy's fallback deadline (no due time set) is the end of its day.
    boolean fallback =
        chore.get("kind_snapshot") != null
            && !"CALENDAR".equals(chore.get("kind_snapshot"))
            && time.equals(LocalTime.of(23, 59));
    return fallback ? null : clock(time);
  }

  /** "6:00 PM", "6:30 PM": the shared reminder clock. */
  static String clock(LocalTime time) {
    return ClockTime.format(time);
  }

  /**
   * "Pest control Thu 10 AM · Package for you · Shopping: Milk needed today"; more than three name
   * two and add "+N more on the Board".
   */
  String othersMessage(List<Held> others, boolean board) {
    List<String> phrases = others.stream().map(this::otherPhrase).toList();
    if (phrases.size() <= 3) {
      return String.join(" · ", phrases);
    }
    return String.join(" · ", phrases.subList(0, 2))
        + ", +"
        + (phrases.size() - 2)
        + " more"
        + (board ? " on the Board" : "");
  }

  private String otherPhrase(Held item) {
    if ("BOARD_POST".equals(item.referenceType()) && item.referenceId() != null) {
      List<Map<String, Object>> posts =
          jdbc.queryForList(
              "SELECT title, type, event_date, start_time FROM board_posts WHERE id=?",
              item.referenceId());
      if (!posts.isEmpty()) {
        Map<String, Object> post = posts.getFirst();
        String title = (String) post.get("title");
        if ("EVENT".equals(post.get("type")) && post.get("event_date") != null) {
          LocalDate day = ((java.sql.Date) post.get("event_date")).toLocalDate();
          Object start = post.get("start_time");
          String when =
              WEEKDAY.format(day)
                  + (start == null ? "" : " " + clock(((java.sql.Time) start).toLocalTime()));
          return title + " " + when;
        }
        return title;
      }
    }
    if ("BOARD_LIST".equals(item.referenceType()) && item.referenceId() != null) {
      List<String> names = neededToday(item);
      String list =
          jdbc
              .queryForList(
                  "SELECT name FROM board_lists WHERE id=?", String.class, item.referenceId())
              .stream()
              .findFirst()
              .orElse("List");
      String what =
          names.size() <= 2
              ? String.join(", ", names)
              : String.join(", ", names.subList(0, 2)) + " +" + (names.size() - 2);
      return list + ": " + what + " needed today";
    }
    return item.title();
  }

  record Held(
      UUID id,
      UUID recipientId,
      String type,
      String category,
      String title,
      String referenceType,
      UUID referenceId,
      String status,
      OffsetDateTime expiresAt,
      OffsetDateTime createdAt,
      OffsetDateTime heldUntil,
      UUID eventId) {}

  private record Ranked(Held item, int importance) {}

  private record Digest(
      UUID id,
      OffsetDateTime sendAt,
      UUID recipientId,
      String title,
      String message,
      String targetPath,
      boolean refused) {}
}
