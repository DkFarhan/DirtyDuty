package com.dirtyduty.app.notification;

import java.util.List;
import java.util.UUID;

public interface NotificationGenerator {
  List<NotificationMessage> generate(NotificationEvent event);

  /**
   * Same, knowing the id of the persisted notification event. Re-delivering that event gives the
   * same id, so it still deduplicates.
   */
  default List<NotificationMessage> generate(NotificationEvent event, UUID eventId) {
    return generate(event);
  }
}
