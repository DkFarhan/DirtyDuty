package com.dirtyduty.app.notification;

import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.function.IntSupplier;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes notifications 30 days after delivery, read or not (one never delivered, 30 days after it
 * was made or due). Kept past that: one about a request that is still open, and any that can still
 * be sent (pending, held for quiet hours, or a push with retries left). Each batch is its own short
 * transaction and skips rows someone else holds; the next batch or night takes what is left.
 *
 * <p>Deleting a row also deletes its deduplication key, so nothing may rely on an old row to not
 * send again. Nothing does: reminders are only planned for times still to come, thanks and Progress
 * pushes keep their own send records, repeating chores' announcements have their own table, a
 * one-time chore's people are on its occurrence (someone taken off it and put back over a month
 * later is told again: it is a new assignment), and everything else is sent once, by the action it
 * is about.
 */
@Component
public class NotificationRetention {
  static final Duration KEPT = Duration.ofDays(30);
  static final int BATCH = 1_000;
  static final int MAX_BATCHES = 200;

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;

  public NotificationRetention(
      JdbcTemplate jdbc, PlatformTransactionManager transactionManager, Clock clock) {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(transactionManager);
    this.clock = clock;
  }

  /** Returns how many notifications it deleted. */
  public int run() {
    OffsetDateTime cutoff = OffsetDateTime.now(clock).minus(KEPT);
    int total = inBatches(() -> deleteNotifications(cutoff));
    inBatches(() -> deleteGroupedPushes(cutoff));
    return total;
  }

  private int inBatches(IntSupplier batch) {
    int total = 0;
    PessimisticLockingFailureException failure = null;
    for (int i = 0; i < MAX_BATCHES; i++) {
      Integer deleted;
      try {
        deleted = transactions.execute(status -> batch.getAsInt());
      } catch (PessimisticLockingFailureException exception) {
        // Deleting a group's leader also updates the rest of the group, which an account deletion
        // may hold: PostgreSQL ended this batch to break the deadlock. The next one tries again.
        failure = exception;
        continue;
      }
      failure = null;
      int count = deleted == null ? 0 : deleted;
      total += count;
      // Until nothing is left, not until a short batch: deleting a group's leader frees the rest.
      if (count == 0) break;
    }
    // Still blocked at the end: the job reports a failure instead of a clean run.
    if (failure != null) throw failure;
    return total;
  }

  /**
   * A notice grouped under another (F13) stays while that one does, so the group's wording can
   * still be made again from its chores; it goes in the next batch, once its leader has.
   */
  private int deleteNotifications(OffsetDateTime cutoff) {
    return jdbc.update(
        """
            DELETE FROM notifications WHERE id IN (
                SELECT n.id FROM notifications n
                WHERE n.status<>'PENDING' AND n.grouped_into_id IS NULL
                  AND n.created_at < ?
                  AND COALESCE(n.sent_at, n.scheduled_at, n.created_at) < ?
                  AND NOT EXISTS (
                      SELECT 1 FROM notification_deliveries d
                      WHERE d.notification_id=n.id
                        AND (d.sent_at >= ? OR d.status='PENDING'
                             OR (d.status='FAILED' AND (d.quiet_held_until IS NOT NULL
                                                        OR d.next_attempt_at IS NOT NULL))))
                  AND NOT EXISTS (
                      SELECT 1 FROM notification_push_delivery_targets t
                      WHERE t.notification_id=n.id
                        AND t.status IN ('PENDING', 'FAILED') AND t.attempts<3)
                  AND NOT EXISTS (
                      SELECT 1 FROM chore_requests r
                      WHERE n.reference_type='CHORE_REQUEST' AND r.id=n.reference_id
                        AND r.status='OPEN')
                LIMIT ? FOR UPDATE OF n SKIP LOCKED)
            """,
        cutoff,
        cutoff,
        cutoff,
        BATCH);
  }

  /** The morning's grouped pushes repeat notifications' words, so they go at the same age. */
  private int deleteGroupedPushes(OffsetDateTime cutoff) {
    return jdbc.update(
        """
            DELETE FROM notification_push_digests WHERE id IN (
                SELECT id FROM notification_push_digests
                WHERE status<>'PENDING' AND send_at < ? AND window_end < ?
                LIMIT ? FOR UPDATE SKIP LOCKED)
            """,
        cutoff,
        cutoff,
        BATCH);
  }
}
