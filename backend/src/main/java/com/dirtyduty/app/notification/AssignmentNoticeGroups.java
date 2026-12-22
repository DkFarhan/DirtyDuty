package com.dirtyduty.app.notification;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Several chores assigned to one person within the same minute (a batch of new chores, a new member
 * joining a busy household) make one notice, "4 new chores assigned to you", instead of one card
 * and one push per chore (F13). A single assignment is worded as before.
 *
 * <p>The first "assigned" notice in a minute leads: it is delivered in the app and pushed as usual,
 * so a single assignment is unchanged. Each later one within {@link #WINDOW} is kept as a row for
 * history and deduplication, but cancelled (never shown, never pushed), and marked on its in-app
 * delivery as grouped into the leader; the leader is then reworded from everything it carries and
 * shown as unread again.
 *
 * <p>Push: the leader's push is sent after its transaction commits and reads the row's wording then
 * ({@link WebPushNotificationProvider}), so chores assigned in one transaction (a batch, or joining
 * a household with chores) go as one grouped push. One assigned in a later request within the
 * minute joins the in-app notice without a push of its own: the person was already pushed about
 * this batch a moment ago. A leader held for quiet hours goes in the morning with the grouped
 * wording.
 */
@Component
public class AssignmentNoticeGroups {
  static final String TYPE = "CHORE_ASSIGNED";
  static final Duration WINDOW = Duration.ofMinutes(1);
  private static final String GROUPED_INTO = "Grouped into ";

  private final JdbcTemplate jdbc;

  public AssignmentNoticeGroups(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Joins {@code notification} to the person's open group, if a leader is within the window: its
   * row is stored cancelled and the leader reworded. Returns false (nothing written) when there is
   * no leader, so the caller delivers it as usual and it may lead the next ones.
   */
  boolean absorb(NotificationMessage notification, UUID eventId, OffsetDateTime scheduledAt) {
    // One group change at a time per person, so two batches in flight can't both lead. Never
    // waited for: one transaction can assign to several people, in any order, so waiting could
    // deadlock with another doing the same in another order. If someone else is changing this
    // person's group right now, this notice simply goes on its own.
    Boolean locked =
        jdbc.queryForObject(
            "SELECT pg_try_advisory_xact_lock(hashtext(?), hashtext('assignment-notice-group'))",
            Boolean.class,
            notification.recipientUserId().toString());
    if (!Boolean.TRUE.equals(locked)) {
      return false;
    }
    List<UUID> leaders =
        jdbc.queryForList(
            """
                SELECT id FROM notifications
                WHERE recipient_user_id=? AND type=? AND status='SENT' AND read_at IS NULL
                  AND created_at >= NOW() - CAST(? AS interval) AND deduplication_key<>?
                ORDER BY created_at, id
                LIMIT 1
                """,
            UUID.class,
            notification.recipientUserId(),
            TYPE,
            WINDOW.toSeconds() + " seconds",
            notification.deduplicationKey());
    if (leaders.isEmpty()) {
      return false;
    }
    UUID leader = leaders.getFirst();
    List<UUID> inserted =
        jdbc.queryForList(
            """
                INSERT INTO notifications
                    (recipient_user_id, event_id, type, category, priority, title, message,
                     reference_type, reference_id, status, scheduled_at, expires_at, sent_at,
                     deduplication_key, created_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 'CANCELLED', ?, ?, NULL, ?, clock_timestamp())
                ON CONFLICT (deduplication_key) DO NOTHING
                RETURNING id
                """,
            UUID.class,
            notification.recipientUserId(),
            eventId,
            notification.type(),
            notification.category(),
            notification.priority(),
            notification.title(),
            notification.message(),
            notification.referenceType(),
            notification.referenceId(),
            scheduledAt,
            notification.expiresAt(),
            notification.deduplicationKey());
    if (inserted.isEmpty()) {
      // Delivered before (a re-delivery of the same event): nothing changes.
      return true;
    }
    jdbc.update(
        """
            INSERT INTO notification_deliveries (notification_id, channel, status, last_error)
            VALUES (?, 'IN_APP', 'CANCELLED', ?)
            ON CONFLICT (notification_id, channel) DO NOTHING
            """,
        inserted.getFirst(),
        GROUPED_INTO + leader);
    reword(leader, notification.recipientUserId());
    return true;
  }

  /**
   * Before "assigned" notices about {@code assignmentId} are deleted (the chore copy never
   * happened): the chores they lead stop being hidden behind them and show as notices of their own
   * again, so deleting one chore's notice never takes others with it.
   */
  public static void releaseGroupsLedBy(JdbcTemplate jdbc, UUID assignmentId) {
    List<UUID> leaders =
        jdbc.queryForList(
            """
                SELECT id FROM notifications
                WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=? AND type=?
                """,
            UUID.class,
            assignmentId,
            TYPE);
    for (UUID leader : leaders) {
      List<UUID> followers =
          jdbc.queryForList(
              """
                  SELECT d.notification_id FROM notification_deliveries d
                  JOIN notifications n ON n.id=d.notification_id
                  WHERE d.channel='IN_APP' AND d.last_error=? AND n.status='CANCELLED'
                    AND n.type=?
                  """,
              UUID.class,
              GROUPED_INTO + leader,
              TYPE);
      for (UUID follower : followers) {
        jdbc.update("UPDATE notifications SET status='SENT', sent_at=NOW() WHERE id=?", follower);
        jdbc.update(
            """
                UPDATE notification_deliveries
                SET status='SENT', last_error=NULL, sent_at=NOW()
                WHERE notification_id=? AND channel='IN_APP'
                """,
            follower);
      }
    }
  }

  /**
   * Before a finished chore's notifications are cancelled: a grouped "assigned" notice it leads
   * whose push hasn't gone yet (held for quiet hours, or waiting to retry) hands that push and the
   * group to the first chore under it still to do, so the others are still pushed. The old leader
   * joins the new one's group as history; the new one is reworded from itself and the chores after
   * it.
   */
  public static void handOverUnsentPush(JdbcTemplate jdbc, UUID assignmentId) {
    List<Map<String, Object>> leaders =
        jdbc.queryForList(
            """
                SELECT n.id, n.recipient_user_id, d.status, d.quiet_held_until, d.next_attempt_at
                FROM notifications n
                JOIN notification_deliveries d ON d.notification_id=n.id AND d.channel='WEB_PUSH'
                WHERE n.reference_type='CHORE_ASSIGNMENT' AND n.reference_id=? AND n.type=?
                  AND n.status='SENT' AND d.status IN ('PENDING', 'FAILED')
                  -- Never tried (held or not yet claimed): a claimed push may be on its way, or
                  -- have reached some devices, and handing it over would push the chores twice.
                  AND d.push_targets_snapshotted_at IS NULL
                FOR UPDATE OF d
                """,
            assignmentId,
            TYPE);
    for (Map<String, Object> leader : leaders) {
      UUID leaderId = (UUID) leader.get("id");
      List<UUID> next =
          jdbc.queryForList(
              """
                  SELECT n.id FROM notifications n
                  JOIN notification_deliveries d ON d.notification_id=n.id AND d.channel='IN_APP'
                  LEFT JOIN chore_assignments a
                    ON n.reference_type='CHORE_ASSIGNMENT' AND a.id=n.reference_id
                  WHERE d.last_error=? AND n.status='CANCELLED' AND n.type=?
                    AND (a.id IS NULL OR a.status IN ('PENDING', 'SUBMITTED'))
                    AND n.reference_id IS DISTINCT FROM ?
                  ORDER BY n.created_at, n.id
                  LIMIT 1
                  """,
              UUID.class,
              GROUPED_INTO + leaderId,
              TYPE,
              assignmentId);
      if (next.isEmpty()) {
        continue;
      }
      UUID heir = next.getFirst();
      jdbc.update(
          "UPDATE notifications SET status='SENT', sent_at=NOW(), read_at=NULL WHERE id=?", heir);
      jdbc.update(
          """
              UPDATE notification_deliveries SET status='SENT', last_error=NULL, sent_at=NOW()
              WHERE notification_id=? AND channel='IN_APP'
              """,
          heir);
      jdbc.update(
          """
              INSERT INTO notification_deliveries
                  (notification_id, channel, status, quiet_held_until, next_attempt_at)
              VALUES (?, 'WEB_PUSH', ?, ?, ?)
              ON CONFLICT (notification_id, channel) DO UPDATE
              SET status=EXCLUDED.status, quiet_held_until=EXCLUDED.quiet_held_until,
                  next_attempt_at=EXCLUDED.next_attempt_at, attempts=0, last_error=NULL,
                  push_targets_snapshotted_at=NULL, sent_at=NULL
              """,
          heir,
          leader.get("status"),
          leader.get("quiet_held_until"),
          leader.get("next_attempt_at"));
      // The rest of the group, and the old leader, now sit under the heir.
      jdbc.update(
          """
              UPDATE notification_deliveries SET last_error=?
              WHERE channel='IN_APP' AND last_error=? AND notification_id<>?
              """,
          GROUPED_INTO + heir,
          GROUPED_INTO + leaderId,
          heir);
      jdbc.update("UPDATE notifications SET status='CANCELLED' WHERE id=?", leaderId);
      jdbc.update(
          """
              UPDATE notification_deliveries SET status='CANCELLED', last_error=?
              WHERE notification_id=? AND channel='IN_APP'
              """,
          GROUPED_INTO + heir,
          leaderId);
      new AssignmentNoticeGroups(jdbc).reword(heir, (UUID) leader.get("recipient_user_id"));
    }
  }

  /** How many other chores' notices are grouped under this leader (0 for a single notice). */
  static int followers(JdbcTemplate jdbc, UUID leader) {
    Integer count =
        jdbc.queryForObject(
            """
                SELECT COUNT(*) FROM notification_deliveries d
                JOIN notifications n ON n.id=d.notification_id
                WHERE d.channel='IN_APP' AND d.last_error=? AND n.status='CANCELLED'
                """,
            Integer.class,
            GROUPED_INTO + leader);
    return count == null ? 0 : count;
  }

  /** "4 new chores assigned to you" / "Wash the dishes, Mop floors and 2 more. …". */
  private void reword(UUID leader, UUID recipient) {
    List<String> chores =
        jdbc.queryForList(
            """
                SELECT COALESCE(a.title_snapshot, c.title, n.title) AS chore
                FROM notifications n
                LEFT JOIN notification_deliveries d
                  ON d.notification_id=n.id AND d.channel='IN_APP'
                LEFT JOIN chore_assignments a
                  ON n.reference_type='CHORE_ASSIGNMENT' AND a.id=n.reference_id
                LEFT JOIN chore_schedules s
                  ON n.reference_type='CHORE_SCHEDULE' AND s.id=n.reference_id
                LEFT JOIN chores c ON c.id=s.chore_id
                -- The person's own recent "assigned" rows only, so the recipient index serves it.
                WHERE n.recipient_user_id=? AND n.type=?
                  AND n.created_at >= (SELECT created_at FROM notifications WHERE id=?)
                  AND (n.id=? OR (n.status='CANCELLED' AND d.last_error=?))
                  -- Chores done since they joined aren't named (a group handed over on completion).
                  AND (n.id=? OR a.id IS NULL OR a.status IN ('PENDING', 'SUBMITTED'))
                -- The leader first, then the rest as they joined (clock time, so in order even
                -- within one transaction).
                ORDER BY (n.id<>?), n.created_at, n.id
                """,
            String.class,
            recipient,
            TYPE,
            leader,
            leader,
            GROUPED_INTO + leader,
            leader,
            leader);
    if (chores.size() < 2) {
      // Only itself (a group handed over to its last chore): its own words stand.
      return;
    }
    jdbc.update(
        "UPDATE notifications SET title=?, message=?, read_at=NULL WHERE id=?",
        title(chores.size()),
        message(chores),
        leader);
  }

  static String title(int count) {
    return count + " new chores assigned to you";
  }

  /** Names two chores and counts the rest: "Dishes, Bins and 2 more. We'll remind you…". */
  static String message(List<String> chores) {
    String names =
        switch (chores.size()) {
          case 0, 1 -> String.join("", chores);
          case 2 -> chores.get(0) + " and " + chores.get(1);
          case 3 -> chores.get(0) + ", " + chores.get(1) + " and " + chores.get(2);
          default -> chores.get(0) + ", " + chores.get(1) + " and " + (chores.size() - 2) + " more";
        };
    return names + ". We'll remind you when each one is yours to do.";
  }
}
