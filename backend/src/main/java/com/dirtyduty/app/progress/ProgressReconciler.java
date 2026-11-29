package com.dirtyduty.app.progress;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Scores every completion that has no ledger row yet: the catch-up for a missed or failed
 * completion listener, and the backfill of all history when the ledger is first deployed.
 *
 * <p>Covers every household whatever {@code progress_enabled} says (the flag only hides the UI).
 * Works oldest first in batches of {@value #BATCH_SIZE}, moving a cursor forward so one completion
 * that keeps failing can't stall the rest; it is retried on the next run. Each batch commits per
 * household (one short transaction each, household row locked first), so a large backfill never
 * holds locks across households or blocks a household delete for long. A pass stops after {@code
 * max-batches} batches so the backfill doesn't hold up reminders on the shared scheduler thread;
 * the next hourly run continues. A session advisory lock keeps two instances from running at once.
 */
@Component
public class ProgressReconciler {
  private static final Logger log = LoggerFactory.getLogger(ProgressReconciler.class);
  static final int BATCH_SIZE = 500;
  private static final String LOCK_NAME = "dirtyduty.progress.reconcile";

  private final JdbcTemplate jdbc;
  private final ProgressScoringService scoringService;
  private final TaskScheduler taskScheduler;
  private final TransactionTemplate transactions;
  private final boolean enabled;
  private final Duration startupDelay;
  private final int maxBatches;

  public ProgressReconciler(
      JdbcTemplate jdbc,
      ProgressScoringService scoringService,
      TaskScheduler taskScheduler,
      PlatformTransactionManager transactionManager,
      @Value("${app.progress.reconcile.enabled:true}") boolean enabled,
      @Value("${app.progress.reconcile.startup-delay:60000}") long startupDelayMillis,
      @Value("${app.progress.reconcile.max-batches:20}") int maxBatches) {
    this.jdbc = jdbc;
    this.scoringService = scoringService;
    this.taskScheduler = taskScheduler;
    this.transactions = new TransactionTemplate(transactionManager);
    this.transactions.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.enabled = enabled;
    this.startupDelay = Duration.ofMillis(Math.max(0, startupDelayMillis));
    this.maxBatches = Math.max(1, maxBatches);
  }

  /** One pass shortly after startup (the backfill on first deploy), on the scheduler thread. */
  @EventListener(ApplicationReadyEvent.class)
  public void scheduleStartupRun() {
    if (enabled) {
      taskScheduler.schedule(this::runSafely, Instant.now().plus(startupDelay));
    }
  }

  @Scheduled(cron = "${app.progress.reconcile.cron:0 23 * * * *}")
  public void scheduledRun() {
    if (enabled) {
      runSafely();
    }
  }

  /**
   * Scores every unscored completion. Returns null when another instance holds the lock. Called
   * directly by tests.
   */
  public Result run() {
    // Session-level advisory locks belong to one connection, so hold one for the whole run; the
    // batches use their own connections through the transaction manager.
    return jdbc.execute(
        (ConnectionCallback<Result>)
            connection -> {
              if (!advisoryLock(connection, "pg_try_advisory_lock")) {
                log.debug("Progress reconcile skipped: another instance is running it.");
                return null;
              }
              try {
                return reconcile();
              } finally {
                advisoryLock(connection, "pg_advisory_unlock");
              }
            });
  }

  private Result reconcile() {
    int scored = 0;
    int failed = 0;
    Cursor cursor = null;
    for (int batches = 0; batches < maxBatches; batches++) {
      List<Cursor> batch = nextBatch(cursor);
      if (batch.isEmpty()) {
        break;
      }
      Map<UUID, List<UUID>> byHousehold = new LinkedHashMap<>();
      for (Cursor item : batch) {
        byHousehold.computeIfAbsent(item.householdId(), id -> new ArrayList<>()).add(item.id());
      }
      for (List<UUID> completionIds : byHousehold.values()) {
        try {
          scored += transactions.execute(status -> scoreAll(completionIds));
        } catch (RuntimeException groupFailure) {
          // Something failed and rolled the group back: score it one by one so only the failing
          // completions are left for the next run.
          for (UUID completionId : completionIds) {
            try {
              if (Boolean.TRUE.equals(
                  transactions.execute(status -> scoringService.scoreCompletion(completionId)))) {
                scored++;
              }
            } catch (RuntimeException exception) {
              failed++;
              log.warn(
                  "Progress reconcile could not score completion {}: {}",
                  completionId,
                  exception.getClass().getSimpleName());
              log.debug("Progress reconcile failure for completion {}", completionId, exception);
            }
          }
        }
      }
      cursor = batch.getLast();
      if (batch.size() < BATCH_SIZE) {
        break;
      }
    }
    Result result = new Result(scored, failed);
    if (failed > 0) {
      log.warn("Progress reconcile finished: scored={} failed={}", scored, failed);
    } else if (scored > 0) {
      log.info("Progress reconcile finished: scored={}", scored);
    } else {
      log.debug("Progress reconcile finished: nothing to score");
    }
    return result;
  }

  private int scoreAll(List<UUID> completionIds) {
    int scored = 0;
    for (UUID completionId : completionIds) {
      if (scoringService.scoreCompletion(completionId)) {
        scored++;
      }
    }
    return scored;
  }

  /** Unscored completions after the cursor, oldest first. */
  private List<Cursor> nextBatch(Cursor after) {
    String unscored =
        """
            SELECT c.id, c.household_id, c.completed_at FROM chore_completions c
            WHERE NOT EXISTS (SELECT 1 FROM progress_events e
                              WHERE e.source_type='CHORE_COMPLETION' AND e.source_id=c.id)
            """;
    String order = " ORDER BY c.completed_at, c.id LIMIT " + BATCH_SIZE;
    if (after == null) {
      return jdbc.query(unscored + order, (rs, row) -> cursor(rs));
    }
    return jdbc.query(
        unscored + " AND (c.completed_at, c.id) > (?, ?)" + order,
        (rs, row) -> cursor(rs),
        after.completedAt(),
        after.id());
  }

  private static Cursor cursor(ResultSet rs) throws SQLException {
    return new Cursor(
        rs.getObject("id", UUID.class),
        rs.getObject("household_id", UUID.class),
        rs.getObject("completed_at", OffsetDateTime.class));
  }

  private static boolean advisoryLock(java.sql.Connection connection, String function)
      throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement("SELECT " + function + "(hashtextextended(?, 0))")) {
      statement.setString(1, LOCK_NAME);
      try (ResultSet rs = statement.executeQuery()) {
        return rs.next() && rs.getBoolean(1);
      }
    }
  }

  private void runSafely() {
    try {
      run();
    } catch (RuntimeException exception) {
      log.warn("Progress reconcile failed: {}", exception.getClass().getSimpleName());
      log.debug("Progress reconcile failure", exception);
    }
  }

  private record Cursor(UUID id, UUID householdId, OffsetDateTime completedAt) {}

  public record Result(int scored, int failed) {}
}
