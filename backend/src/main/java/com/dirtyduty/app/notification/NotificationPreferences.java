package com.dirtyduty.app.notification;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/** Whether someone has a notification type switched on, one rule for every path that checks. */
final class NotificationPreferences {
  private NotificationPreferences() {}

  static boolean enabled(JdbcTemplate jdbc, String type, String category, UUID recipientId) {
    Boolean enabled =
        jdbc.queryForObject(
            """
                SELECT CASE
                    WHEN ? IN ('CHORE_ASSIGNED', 'CHORE_OCCURRENCE_MOVED', 'CHORE_OCCURRENCE_SKIPPED',
                               'CHORE_TURN', 'CHORE_TURN_MOVED', 'CHORE_COVERING',
                               'CHORE_DONE_WITH_YOU',
                               'REQUEST_HANDOFF_ASK', 'REQUEST_SWAP_ASK', 'REQUEST_ACCEPTED',
                               'REQUEST_DECLINED', 'REQUEST_UNCLAIMED', 'REQUEST_EXPIRED')
                        THEN COALESCE(p.chore_assigned_enabled, TRUE)
                    WHEN ? IN ('CHORE_DUE_SOON', 'CHORE_DUE_NOW', 'CHORE_NEEDS_DOING')
                        THEN COALESCE(p.chore_reminders_enabled, TRUE)
                    WHEN ?='CHORE_OVERDUE'
                        THEN COALESCE(p.chore_reminders_enabled, TRUE)
                             AND COALESCE(p.overdue_enabled, TRUE)
                    WHEN ?='CHORE_COMPLETED' THEN COALESCE(p.chore_completion_enabled, TRUE)
                    WHEN ?='THANKS_RECEIVED' THEN COALESCE(p.thanks_enabled, TRUE)
                    WHEN ?='PROGRESS_WEEKLY_RECAP'
                        THEN COALESCE(p.weekly_recap_push_enabled, FALSE)
                    WHEN ?='PROGRESS_STREAK_RISK'
                        THEN COALESCE(p.streak_risk_push_enabled, FALSE)
                    WHEN ?='COMPETITIVE' THEN COALESCE(p.competitive_notifications_enabled, TRUE)
                    ELSE COALESCE(p.household_updates_enabled, TRUE)
                END
                FROM users u LEFT JOIN notification_preferences p ON p.user_id=u.id
                WHERE u.id=?
                """,
            Boolean.class,
            type,
            type,
            type,
            type,
            type,
            type,
            type,
            category,
            recipientId);
    return Boolean.TRUE.equals(enabled);
  }
}
