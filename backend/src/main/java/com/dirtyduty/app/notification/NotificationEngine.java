package com.dirtyduty.app.notification;

import com.dirtyduty.app.service.AwayPeriods;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;

@Service
public class NotificationEngine {
  private final NotificationGenerator generator;
  private final List<NotificationDeliveryProvider> providers;
  private final AwayPeriods awayPeriods;

  public NotificationEngine(
      NotificationGenerator generator,
      List<NotificationDeliveryProvider> providers,
      AwayPeriods awayPeriods) {
    this.generator = generator;
    this.providers = providers;
    this.awayPeriods = awayPeriods;
  }

  public void process(NotificationEvent event, UUID eventId) {
    for (NotificationMessage generated : generator.generate(event, eventId)) {
      NotificationMessage message = generated;
      // Away mode: no chore notifications for an away member's away days (E10).
      OffsetDateTime at =
          message.scheduledAt() == null
              ? OffsetDateTime.now(ZoneOffset.UTC)
              : message.scheduledAt();
      // Except covering and "your turn moved": those wait for the morning they're back (F32).
      OffsetDateTime back =
          awayPeriods.deferUntil(
              message.type(),
              message.referenceType(),
              message.referenceId(),
              message.recipientUserId(),
              at);
      if (back != null) {
        message = message.scheduledFor(back);
        at = back;
      }
      if (awayPeriods.suppresses(
          message.type(),
          message.referenceType(),
          message.referenceId(),
          message.recipientUserId(),
          at)) {
        continue;
      }
      for (NotificationDeliveryProvider provider : providers) {
        provider.deliver(message, eventId);
      }
    }
  }
}
