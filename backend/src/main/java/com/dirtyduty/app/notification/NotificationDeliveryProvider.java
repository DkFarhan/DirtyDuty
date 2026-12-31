package com.dirtyduty.app.notification;

public interface NotificationDeliveryProvider {
  String channel();

  void deliver(NotificationMessage notification, java.util.UUID eventId);

  /** One notification with the event behind it. */
  record Outgoing(NotificationMessage message, java.util.UUID eventId) {}

  /** One person's chore reminders of the same kind whose time has come together. */
  default void deliverTogether(java.util.List<Outgoing> reminders) {
    reminders.forEach(reminder -> deliver(reminder.message(), reminder.eventId()));
  }
}
