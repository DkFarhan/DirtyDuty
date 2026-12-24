package com.dirtyduty.app.analytics;

import com.dirtyduty.app.ops.OpsSignals;
import java.time.Clock;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Nightly: rolls the last few UTC days of raw product events up into product_event_daily (kept
 * forever), then deletes raw events older than 180 days. Both are idempotent and safe to re-run:
 * each day's totals are recomputed from the raw rows and replace what was there, and the purge only
 * ever deletes by age. Re-rolling a few days catches events that arrived after midnight; days that
 * old are always still in the raw table, so a re-roll never shrinks a day to a partial purge.
 *
 * <p>Each day and each purge batch is its own short transaction, on the shared scheduler thread. A
 * day is rolled under a transaction advisory lock, so two instances never roll the same day at
 * once; one day's failure is logged and the others (and the purge) still run.
 *
 * <p>Account deletion clears user_id, so a re-rolled day can count fewer unique users than before
 * (its event count stays): the totals keep the events, not the people.
 */
@Component
public class ProductEventRollup {
  private static final Logger log = LoggerFactory.getLogger(ProductEventRollup.class);
  static final int ROLL_DAYS = 7;

  /** How far back a missed rollup is caught up: inside the 180-day raw retention. */
  static final int CATCH_UP_DAYS = 170;

  /** Advisory-lock namespace for the rollup ("C254"), one lock per day. */
  private static final int LOCK_NAMESPACE = 0x43323534;

  static final int PURGE_BATCH = 5_000;
  static final int MAX_PURGE_BATCHES = 200;

  private final JdbcTemplate jdbc;
  private final TransactionTemplate transactions;
  private final Clock clock;
  private final boolean enabled;

  public ProductEventRollup(
      JdbcTemplate jdbc,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.insights.rollup.enabled:true}") boolean enabled) {
    this.jdbc = jdbc;
    this.transactions = new TransactionTemplate(transactionManager);
    this.clock = clock;
    this.enabled = enabled;
  }

  @Scheduled(cron = "${app.insights.rollup.cron:0 35 0 * * *}", zone = "UTC")
  public void scheduledRun() {
    if (!enabled) return;
    try {
      OpsSignals.shared().track(OpsSignals.Job.USAGE_ROLLUP, this::run);
    } catch (RuntimeException exception) {
      log.warn("Product event rollup failed: {}", exception.getClass().getName());
    }
  }

  /**
   * Rolls up the last {@link #ROLL_DAYS} finished UTC days, and every day since the last one with
   * totals if the job missed more nights than that (up to {@link #CATCH_UP_DAYS}, well inside the
   * raw retention, so a caught-up day is never a partly purged one); then purges. Returns rows
   * purged.
   */
  public int run() {
    LocalDate today = LocalDate.now(clock.withZone(ZoneOffset.UTC));
    LocalDate lastRolled =
        jdbc.queryForObject("SELECT MAX(day) FROM product_event_daily", LocalDate.class);
    for (long back = daysBack(lastRolled, today); back >= 1; back--) {
      LocalDate day = today.minusDays(back);
      try {
        rollUp(day);
      } catch (RuntimeException exception) {
        // Oldest first, and stop: rolling later days would move MAX(day) past this one, and the
        // catch-up would never come back for it. It keeps its old totals and is retried tomorrow.
        log.warn("Product event rollup for {} failed: {}", day, exception.getClass().getName());
        OpsSignals.shared().failed(OpsSignals.Job.USAGE_ROLLUP, exception);
        break;
      }
    }
    return purge();
  }

  /** How many finished days to roll: the usual window, or back to the last rolled day (capped). */
  static long daysBack(LocalDate lastRolled, LocalDate today) {
    long missed = lastRolled == null ? 0 : ChronoUnit.DAYS.between(lastRolled, today) - 1;
    return Math.min(CATCH_UP_DAYS, Math.max(ROLL_DAYS, missed));
  }

  /** Replaces one UTC day's totals with a fresh count of its raw rows. */
  public void rollUp(LocalDate day) {
    OffsetDateTime from = day.atStartOfDay().atOffset(ZoneOffset.UTC);
    OffsetDateTime to = from.plusDays(1);
    transactions.executeWithoutResult(
        status -> {
          // Another instance is rolling this day: its result is the same, so leave it to it.
          Boolean locked =
              jdbc.queryForObject(
                  "SELECT pg_try_advisory_xact_lock(?, ?)",
                  Boolean.class,
                  LOCK_NAMESPACE,
                  (int) day.toEpochDay());
          if (!Boolean.TRUE.equals(locked)) return;
          jdbc.update("DELETE FROM product_event_daily WHERE day = ?", day);
          jdbc.update(
              """
              INSERT INTO product_event_daily
                  (day, name, method, path, device, count, unique_users, unique_anons)
              SELECT ?, e.name,
                     COALESCE(e.props->>'method', ''), COALESCE(e.props->>'path', ''),
                     COALESCE(e.props->>'device', ''),
                     COUNT(*), COUNT(DISTINCT e.user_id), COUNT(DISTINCT e.anon_id)
              FROM product_events e
              WHERE e.occurred_at >= ? AND e.occurred_at < ?
              GROUP BY 2, 3, 4, 5
              ORDER BY 2, 3, 4, 5
              ON CONFLICT (day, name, method, path, device) DO UPDATE SET
                  count = EXCLUDED.count,
                  unique_users = EXCLUDED.unique_users,
                  unique_anons = EXCLUDED.unique_anons
              """,
              day,
              from,
              to);
        });
  }

  /** Deletes raw events older than the retention, in bounded batches. */
  public int purge() {
    OffsetDateTime cutoff = OffsetDateTime.now(clock).minus(ProductEvents.RETENTION);
    int total = 0;
    for (int batch = 0; batch < MAX_PURGE_BATCHES; batch++) {
      Integer deleted =
          transactions.execute(
              status ->
                  jdbc.update(
                      """
                      DELETE FROM product_events
                      WHERE id IN (
                          SELECT id FROM product_events WHERE occurred_at < ? LIMIT ?)
                      """,
                      cutoff,
                      PURGE_BATCH));
      int count = deleted == null ? 0 : deleted;
      total += count;
      if (count < PURGE_BATCH) break;
    }
    return total;
  }
}
