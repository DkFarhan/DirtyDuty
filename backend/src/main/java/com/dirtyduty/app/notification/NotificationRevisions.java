package com.dirtyduty.app.notification;

import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The deduplication revision ("r2", "r3", ...) for a type that may be sent about the same thing to
 * the same person more than once (a second reminder, a second move).
 */
public final class NotificationRevisions {
  private NotificationRevisions() {}

  /**
   * The next revision, or empty for the first one. It follows the highest revision still stored,
   * not the number of rows: old rows are deleted after 30 days ({@link NotificationRetention}), and
   * a count would then give a revision a newer row already has, dropping the new notification.
   */
  public static Optional<String> next(
      JdbcTemplate jdbc, String referenceType, UUID referenceId, UUID recipient, String type) {
    Integer highest =
        jdbc.queryForObject(
            """
                SELECT MAX(COALESCE(
                    CAST(substring(deduplication_key FROM ':r([0-9]{1,6})$') AS integer), 1))
                FROM notifications
                WHERE reference_type=? AND reference_id=? AND recipient_user_id=? AND type=?
                """,
            Integer.class,
            referenceType,
            referenceId,
            recipient,
            type);
    return highest == null ? Optional.empty() : Optional.of("r" + (highest + 1));
  }
}
