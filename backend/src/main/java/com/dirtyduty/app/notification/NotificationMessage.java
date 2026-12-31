package com.dirtyduty.app.notification;

import java.time.OffsetDateTime;
import java.util.UUID;

public record NotificationMessage(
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

  /** The same message, to be delivered at {@code at}. */
  public NotificationMessage scheduledFor(OffsetDateTime at) {
    return new NotificationMessage(
        recipientUserId,
        type,
        category,
        priority,
        title,
        message,
        referenceType,
        referenceId,
        at,
        expiresAt,
        deduplicationKey);
  }

  NotificationMessage withType(String other) {
    return new NotificationMessage(
        recipientUserId,
        other,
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
