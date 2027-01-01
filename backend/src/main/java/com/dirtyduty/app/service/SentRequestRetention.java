package com.dirtyduty.app.service;

import com.dirtyduty.app.ops.OpsSignals;
import java.time.Clock;
import java.time.Duration;
import java.time.OffsetDateTime;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Nightly: deletes the keys of saves ({@link SentRequests}) older than two days. In short batches
 * that skip rows someone else holds, like the cleanup of old activity.
 */
@Component
public class SentRequestRetention {
  private static final Logger log = LoggerFactory.getLogger(SentRequestRetention.class);
  static final Duration KEPT = Duration.ofDays(2);
  static final int BATCH = 1_000;
  static final int MAX_BATCHES = 200;

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;
  private final boolean enabled;

  public SentRequestRetention(
      JdbcTemplate jdbc,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.sent-requests.retention.enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(transactionManager);
    this.clock = clock;
    this.enabled = enabled;
  }

  @Scheduled(cron = "${app.sent-requests.retention.cron:0 55 0 * * *}", zone = "UTC")
  public void scheduledRun() {
    if (!enabled) return;
    try {
      OpsSignals.shared().track(OpsSignals.Job.SENT_REQUEST_RETENTION, this::run);
    } catch (RuntimeException exception) {
      log.warn("Cleanup of old save keys failed: {}", exception.getClass().getName());
    }
  }

  /** Returns how many keys it deleted. */
  public int run() {
    OffsetDateTime cutoff = OffsetDateTime.now(clock).minus(KEPT);
    int total = 0;
    for (int batch = 0; batch < MAX_BATCHES; batch++) {
      Integer deleted =
          transactions.execute(
              status ->
                  jdbc.update(
                      """
                      DELETE FROM sent_requests
                      WHERE (user_id, request_key) IN (
                          SELECT user_id, request_key FROM sent_requests WHERE created_at < ?
                          ORDER BY created_at LIMIT ? FOR UPDATE SKIP LOCKED)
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
