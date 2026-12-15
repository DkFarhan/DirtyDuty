package com.dirtyduty.app.notification;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

@Component
public class DefaultNotificationGenerator implements NotificationGenerator {
  /**
   * Optional event variable ("r2", "r3", ...) that versions a reminder's deduplication key when the
   * notification scheduler re-plans a slot whose earlier rows were all cancelled before delivery.
   */
  public static final String DEDUPLICATION_REVISION = "deduplication_revision";

  /**
   * Event types where each event is its own occurrence: two people joining the same household are
   * two notifications, though they share the household reference. Their key adds the persisted
   * event's id, so only a re-delivery of the same event deduplicates.
   */
  private static final Set<String> PER_EVENT_TYPES =
      Set.of(
          "HOUSEHOLD_JOINED",
          "HOUSEHOLD_MEMBER_LEFT",
          "HOUSEHOLD_NEW_OWNER",
          "HOUSEHOLD_OWNER_CHANGED",
          "CHORE_NEEDS_SOMEONE",
          "CHORE_TURN_MOVED",
          "CHORE_COVERING",
          "CHORE_DONE_WITH_YOU");

  private final NotificationTemplateResolver templateResolver;
  private final JdbcTemplate jdbc;

  public DefaultNotificationGenerator(
      NotificationTemplateResolver templateResolver, JdbcTemplate jdbc) {
    this.templateResolver = templateResolver;
    this.jdbc = jdbc;
  }

  @Override
  public List<NotificationMessage> generate(NotificationEvent event) {
    return generate(event, null);
  }

  @Override
  public List<NotificationMessage> generate(NotificationEvent event, UUID eventId) {
    List<UUID> recipients = event.recipientUserIds() == null ? List.of() : event.recipientUserIds();
    if (event.householdId() != null && !recipients.isEmpty()) {
      Set<UUID> activeRecipients =
          Set.copyOf(
              jdbc.query(
                  "SELECT user_id FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
                  (rs, rowNum) -> rs.getObject("user_id", UUID.class),
                  event.householdId()));
      recipients = recipients.stream().filter(activeRecipients::contains).toList();
    }
    return recipients.stream()
        .distinct()
        .map(
            userId -> {
              NotificationTemplateResolver.ResolvedTemplate template =
                  templateResolver.resolve(event, userId);
              if (template == null) {
                return null;
              }
              OffsetDateTime scheduledAt =
                  event.variables() == null
                      ? null
                      : parseScheduledAt(event.variables().get("scheduled_at"));
              OffsetDateTime expiresAt =
                  event.variables() == null
                      ? null
                      : parseScheduledAt(event.variables().get("expires_at"));
              String deduplicationKey =
                  String.join(
                      ":",
                      event.type(),
                      event.referenceId() == null ? "none" : event.referenceId().toString(),
                      userId.toString(),
                      scheduledAt == null ? "event" : scheduledAt.toInstant().toString());
              String revision =
                  event.variables() == null ? null : event.variables().get(DEDUPLICATION_REVISION);
              if (revision != null && revision.matches("r[0-9]{1,6}")) {
                // A re-planned reminder whose earlier rows were all cancelled unsent.
                deduplicationKey = deduplicationKey + ":" + revision;
              }
              if (eventId != null && PER_EVENT_TYPES.contains(event.type())) {
                deduplicationKey = deduplicationKey + ":" + eventId;
              }
              return new NotificationMessage(
                  userId,
                  event.type(),
                  event.category(),
                  "NORMAL",
                  template.title(),
                  template.message(),
                  event.referenceType(),
                  event.referenceId(),
                  scheduledAt,
                  expiresAt,
                  deduplicationKey);
            })
        .filter(java.util.Objects::nonNull)
        .toList();
  }

  private OffsetDateTime parseScheduledAt(String value) {
    return value == null ? null : OffsetDateTime.parse(value).withOffsetSameInstant(ZoneOffset.UTC);
  }
}
