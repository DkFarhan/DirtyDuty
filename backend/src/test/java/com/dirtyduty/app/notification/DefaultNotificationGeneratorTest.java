package com.dirtyduty.app.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class DefaultNotificationGeneratorTest {
  @Test
  void rerunningReminderPlanningProducesTheSameDeduplicationKeyAndExpiry() {
    NotificationTemplateResolver resolver = mock(NotificationTemplateResolver.class);
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    DefaultNotificationGenerator generator = new DefaultNotificationGenerator(resolver, jdbc);
    UUID userId = UUID.randomUUID();
    UUID assignmentId = UUID.randomUUID();
    OffsetDateTime scheduledAt = OffsetDateTime.parse("2026-10-01T12:00:00Z");
    OffsetDateTime expiresAt = scheduledAt.plusHours(5);
    NotificationEvent event =
        new NotificationEvent(
            "CHORE_DUE_SOON",
            null,
            null,
            "CHORE_ASSIGNMENT",
            assignmentId,
            "CHORE_REMINDER",
            Map.of(
                "scheduled_at", scheduledAt.toString(),
                "expires_at", expiresAt.toString()),
            List.of(userId));
    when(resolver.resolve(event, userId))
        .thenReturn(
            new NotificationTemplateResolver.ResolvedTemplate("Reminder", "Chore due soon"));

    NotificationMessage first = generator.generate(event).getFirst();
    NotificationMessage rerun = generator.generate(event).getFirst();

    assertThat(first.deduplicationKey()).isEqualTo(rerun.deduplicationKey());
    assertThat(first.scheduledAt()).isEqualTo(scheduledAt);
    assertThat(first.expiresAt()).isEqualTo(expiresAt);
    assertThat(first.deduplicationKey()).contains(assignmentId.toString(), userId.toString());
  }

  @Test
  void eachHouseholdJoinIsItsOwnNotificationButARedeliveryIsNot() {
    NotificationTemplateResolver resolver = mock(NotificationTemplateResolver.class);
    DefaultNotificationGenerator generator =
        new DefaultNotificationGenerator(resolver, mock(JdbcTemplate.class));
    UUID ownerId = UUID.randomUUID();
    UUID householdId = UUID.randomUUID();
    NotificationEvent firstJoin = joined(UUID.randomUUID(), householdId, ownerId);
    NotificationEvent secondJoin = joined(UUID.randomUUID(), householdId, ownerId);
    for (NotificationEvent event : List.of(firstJoin, secondJoin)) {
      when(resolver.resolve(event, ownerId))
          .thenReturn(
              new NotificationTemplateResolver.ResolvedTemplate("Joined", "Someone joined"));
    }
    UUID firstEventId = UUID.randomUUID();
    UUID secondEventId = UUID.randomUUID();

    NotificationMessage first = generator.generate(firstJoin, firstEventId).getFirst();
    NotificationMessage second = generator.generate(secondJoin, secondEventId).getFirst();
    NotificationMessage redelivered = generator.generate(firstJoin, firstEventId).getFirst();

    assertThat(first.deduplicationKey()).isNotEqualTo(second.deduplicationKey());
    assertThat(redelivered.deduplicationKey()).isEqualTo(first.deduplicationKey());
    assertThat(first.deduplicationKey()).contains(firstEventId.toString());
    assertThat(first.referenceId()).isEqualTo(householdId);
    assertThat(second.referenceId()).isEqualTo(householdId);
  }

  @Test
  void otherEventTypesKeepTheirKeyWhateverTheEventId() {
    NotificationTemplateResolver resolver = mock(NotificationTemplateResolver.class);
    DefaultNotificationGenerator generator =
        new DefaultNotificationGenerator(resolver, mock(JdbcTemplate.class));
    UUID userId = UUID.randomUUID();
    NotificationEvent event =
        new NotificationEvent(
            "BOARD_POST_REMIND",
            UUID.randomUUID(),
            null,
            "BOARD_POST",
            UUID.randomUUID(),
            "BOARD",
            Map.of(),
            List.of(userId));
    when(resolver.resolve(event, userId))
        .thenReturn(
            new NotificationTemplateResolver.ResolvedTemplate("Have you seen this?", "Read it"));

    assertThat(generator.generate(event, UUID.randomUUID()).getFirst().deduplicationKey())
        .isEqualTo(generator.generate(event, UUID.randomUUID()).getFirst().deduplicationKey());
  }

  /** A join event with no household id, so the generator doesn't query active members. */
  private static NotificationEvent joined(UUID joinerId, UUID householdId, UUID recipientId) {
    return new NotificationEvent(
        "HOUSEHOLD_JOINED",
        joinerId,
        null,
        "HOUSEHOLD",
        householdId,
        "HOUSEHOLD_UPDATE",
        Map.of(),
        List.of(recipientId));
  }
}
