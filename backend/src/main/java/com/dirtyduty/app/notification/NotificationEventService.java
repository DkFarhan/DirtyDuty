package com.dirtyduty.app.notification;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationEventService {
  private final JdbcTemplate jdbc;
  private final NotificationEngine engine;

  public NotificationEventService(JdbcTemplate jdbc, NotificationEngine engine) {
    this.jdbc = jdbc;
    this.engine = engine;
  }

  @Transactional
  public void publish(NotificationEvent event) {
    publish(event, null, null);
  }

  /**
   * As above, also storing who the event is about when that isn't its actor ({@code subjectUserId})
   * and the chores it names as {@code [{"choreId": ..., "version": n}]} JSON ({@code choreRefs}),
   * so a push held for quiet hours can be checked again before it goes.
   */
  @Transactional
  public void publish(NotificationEvent event, UUID subjectUserId, String choreRefs) {
    UUID eventId = UUID.randomUUID();
    jdbc.update(
        """
                INSERT INTO notification_events
                    (id, event_type, actor_user_id, household_id, reference_type,
                     reference_id, title, message, category, subject_user_id, chore_refs)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, CAST(? AS jsonb))
                """,
        eventId,
        event.type(),
        event.actorUserId(),
        event.householdId(),
        event.referenceType(),
        event.referenceId(),
        event.type(),
        "",
        event.category(),
        subjectUserId,
        choreRefs);
    engine.process(event, eventId);
    jdbc.update("UPDATE notification_events SET processed_at=NOW() WHERE id=?", eventId);
  }
}
