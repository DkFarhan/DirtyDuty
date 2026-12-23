package com.dirtyduty.app.notification;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
@Order(1)
public class InAppNotificationProvider implements NotificationDeliveryProvider {
  private final JdbcTemplate jdbc;
  private final NotificationCooldownService cooldownService;
  private final AssignmentNoticeGroups groups;

  public InAppNotificationProvider(
      JdbcTemplate jdbc,
      NotificationCooldownService cooldownService,
      AssignmentNoticeGroups groups) {
    this.jdbc = jdbc;
    this.cooldownService = cooldownService;
    this.groups = groups;
  }

  @Override
  public String channel() {
    return "IN_APP";
  }

  @Override
  public void deliver(NotificationMessage notification, UUID eventId) {
    boolean enabled =
        NotificationPreferences.enabled(
            jdbc, notification.type(), notification.category(), notification.recipientUserId());
    if (!enabled) {
      return;
    }
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    OffsetDateTime scheduledAt =
        notification.scheduledAt() == null ? now : notification.scheduledAt();
    boolean due = !scheduledAt.isAfter(now);
    boolean cooldownAvailable =
        due && cooldownService.isAvailable(notification, now, notification.deduplicationKey());
    if (cooldownAvailable
        && AssignmentNoticeGroups.TYPE.equals(notification.type())
        && groups.absorb(notification, eventId, scheduledAt)) {
      return;
    }
    jdbc.update(
        """
                INSERT INTO notifications
                    (recipient_user_id, event_id, type, category, priority, title, message,
                     reference_type, reference_id, status, scheduled_at, expires_at, sent_at, deduplication_key)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (deduplication_key) DO NOTHING
                """,
        notification.recipientUserId(),
        eventId,
        notification.type(),
        notification.category(),
        notification.priority(),
        notification.title(),
        notification.message(),
        notification.referenceType(),
        notification.referenceId(),
        cooldownAvailable ? "SENT" : "PENDING",
        scheduledAt,
        notification.expiresAt(),
        cooldownAvailable ? now : null,
        notification.deduplicationKey());
    jdbc.update(
        """
                INSERT INTO notification_deliveries (notification_id, channel, status, sent_at)
                SELECT id, 'IN_APP', CASE WHEN status='SENT' THEN 'SENT' ELSE 'PENDING' END, sent_at
                FROM notifications WHERE deduplication_key=?
                ON CONFLICT (notification_id, channel) DO NOTHING
                """,
        notification.deduplicationKey());
  }
}
