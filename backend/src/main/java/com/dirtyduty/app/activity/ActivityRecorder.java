package com.dirtyduty.app.activity;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.ResourceHolderSupport;
import org.springframework.transaction.support.ResourceHolderSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The only writer of {@code activity_events}: who did what in a household. Call it where the change
 * is made and only when something really changed.
 *
 * <p>It writes in the caller's transaction, so an action and its record commit or roll back
 * together, and it is one INSERT that locks nothing itself (its foreign keys take the usual KEY
 * SHARE on the household and membership rows, which the caller's own locks already cover).
 *
 * <p>Every event of one transaction gets the same {@code correlation_id}: a bulk action, and the
 * automatic changes a person's action caused, read as one. A null actor is DirtyDuty itself.
 */
@Component
public class ActivityRecorder {
  private final JdbcTemplate jdbc;

  public ActivityRecorder(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void record(
      UUID householdId,
      UUID actorId,
      ActivityType type,
      ActivityEntity entity,
      UUID entityId,
      ActivityDetails details) {
    UUID id = UUID.randomUUID();
    insert(id, householdId, actorId, type, entity, entityId, type + ":" + id, details, null);
  }

  /**
   * A completion, keyed by its own id as the V56 backfill keys it, so one completion can never have
   * two events. It happened when the chore was marked done.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordCompletion(
      UUID householdId,
      UUID actorId,
      UUID completionId,
      UUID choreId,
      OffsetDateTime completedAt,
      ActivityDetails details) {
    insert(
        UUID.randomUUID(),
        householdId,
        actorId,
        ActivityType.CHORE_COMPLETED,
        ActivityEntity.CHORE,
        choreId,
        ActivityType.CHORE_COMPLETED + ":" + completionId,
        details,
        completedAt);
  }

  private void insert(
      UUID id,
      UUID householdId,
      UUID actorId,
      ActivityType type,
      ActivityEntity entity,
      UUID entityId,
      String eventKey,
      ActivityDetails details,
      OffsetDateTime occurredAt) {
    // clock_timestamp, not NOW(): the transaction may have waited for the household's lock, and
    // events must read in the order they happened.
    jdbc.update(
        """
            INSERT INTO activity_events
                (id, household_id, actor_user_id, event_type, entity_type, entity_id, event_key,
                 correlation_id, metadata, occurred_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb,
                    COALESCE(?::timestamptz, clock_timestamp()))
            """,
        id,
        householdId,
        actorId,
        type.name(),
        entity.name(),
        entityId,
        eventKey,
        correlationId(),
        details.json(),
        occurredAt);
  }

  /** This transaction's id, made on its first event. A transaction nested in it has its own. */
  private static UUID correlationId() {
    Correlation bound =
        (Correlation) TransactionSynchronizationManager.getResource(ActivityRecorder.class);
    if (bound == null) {
      bound = new Correlation();
      TransactionSynchronizationManager.bindResource(ActivityRecorder.class, bound);
      TransactionSynchronizationManager.registerSynchronization(
          new ResourceHolderSynchronization<Correlation, Object>(bound, ActivityRecorder.class) {});
    }
    return bound.id;
  }

  private static final class Correlation extends ResourceHolderSupport {
    private final UUID id = UUID.randomUUID();
  }
}
