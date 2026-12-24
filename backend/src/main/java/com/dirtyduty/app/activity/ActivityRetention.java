package com.dirtyduty.app.activity;

import com.dirtyduty.app.ops.OpsSignals;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.Period;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Nightly: deletes activity older than 12 months, the only thing besides deleting a household that
 * removes events. Each batch is its own short transaction and skips rows someone else holds (a
 * household being deleted), so it never waits for, or deadlocks with, anything; the next batch or
 * night takes what is left.
 */
@Component
public class ActivityRetention {
  private static final Logger log = LoggerFactory.getLogger(ActivityRetention.class);
  static final Period KEPT = Period.ofMonths(12);
  static final int BATCH = 5_000;
  static final int MAX_BATCHES = 200;

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;
  private final boolean enabled;

  public ActivityRetention(
      JdbcTemplate jdbc,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.activity.retention.enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(transactionManager);
    this.clock = clock;
    this.enabled = enabled;
  }

  @Scheduled(cron = "${app.activity.retention.cron:0 50 0 * * *}", zone = "UTC")
  public void scheduledRun() {
    if (!enabled) return;
    try {
      OpsSignals.shared().track(OpsSignals.Job.ACTIVITY_RETENTION, this::run);
    } catch (RuntimeException exception) {
      log.warn("Activity retention failed: {}", exception.getClass().getName());
    }
  }

  /** Returns how many events it deleted. */
  public int run() {
    OffsetDateTime cutoff = OffsetDateTime.now(clock).minus(KEPT);
    int total = 0;
    for (int batch = 0; batch < MAX_BATCHES; batch++) {
      Integer deleted =
          transactions.execute(
              status ->
                  jdbc.update(
                      """
                      DELETE FROM activity_events
                      WHERE id IN (
                          SELECT id FROM activity_events WHERE occurred_at < ?
                          ORDER BY occurred_at LIMIT ? FOR UPDATE SKIP LOCKED)
                      """,
                      cutoff,
                      BATCH));
      int count = deleted == null ? 0 : deleted;
      total += count;
      if (count < BATCH) break;
    }
    return total;
  }
}
