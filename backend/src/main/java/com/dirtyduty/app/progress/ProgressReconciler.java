package com.dirtyduty.app.progress;

import com.dirtyduty.app.ops.OpsSignals;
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
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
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
 * max-batches} batches so the backfill doesn't hold up the other jobs on the shared scheduler
 * thread; the next hourly run continues. A session advisory lock keeps two instances from running
 * at once.
 */
@Component
public class ProgressReconciler {
  private static final Logger log = LoggerFactory.getLogger(ProgressReconciler.class);
  static final int BATCH_SIZE = 500;

  /** Hourly runs look back a day and a bit, so a few missed runs still catch up. */
  static final int BADGE_WINDOW_HOURS = 26;

  private static final String LOCK_NAME = "dirtyduty.progress.reconcile";

  /** Completions someone credited with has no CHORE_COMPLETED row for. */
  private static final String UNSCORED =
      "SELECT c.id, c.household_id, c.completed_at FROM chore_completions c WHERE "
          + ProgressScoringService.UNSCORED;

  /**
   * Clutch Save backfill: scored completions that were late, credited to someone not on the chore,
   * that have never been evaluated (no progress_clutch_evaluations row) and whose week is still
   * open. The Clutch Save window ends at most 7.5 days after the deadline, so anything later can't
   * qualify. Each candidate is evaluated once, awarded or not; only a failed evaluation is tried
   * again.
   */
  private static final String CLUTCH_CANDIDATES =
      """
      SELECT c.id, c.household_id, c.completed_at FROM chore_completions c
      JOIN chore_assignments a ON a.id=c.assignment_id
      WHERE %1$s IS NOT NULL AND c.completed_at > %1$s
        AND c.completed_at < %1$s + INTERVAL '8 days'
        AND %2$s
        AND EXISTS (SELECT 1 FROM progress_events e
                    WHERE e.source_type='CHORE_COMPLETION' AND e.source_id=c.id
                      AND e.event_type='CHORE_COMPLETED')
        AND NOT EXISTS (SELECT 1 FROM progress_events e
                        WHERE e.source_type='CHORE_COMPLETION' AND e.source_id=c.id
                          AND e.event_type='CLUTCH_SAVE')
        AND NOT EXISTS (SELECT 1 FROM progress_clutch_evaluations ev
                        WHERE ev.completion_id=c.id)
        AND NOT EXISTS (SELECT 1 FROM household_weeks w
                        WHERE w.household_id=c.household_id AND w.closes_at > c.completed_at)
      """
          .formatted(OccurrenceCredits.DUE_AT, ProgressScoringService.CREDITS_A_HELPER);

  private final JdbcTemplate jdbc;
  private final ProgressScoringService scoringService;
  private final BadgeService badgeService;
  private final TaskScheduler taskScheduler;
  private final TransactionTemplate transactions;
  private final boolean enabled;
  private final Duration startupDelay;
  private final int maxBatches;

  public ProgressReconciler(
      JdbcTemplate jdbc,
      ProgressScoringService scoringService,
      BadgeService badgeService,
      TaskScheduler taskScheduler,
      PlatformTransactionManager transactionManager,
      @Value("${app.progress.reconcile.enabled:true}") boolean enabled,
      @Value("${app.progress.reconcile.startup-delay:60000}") long startupDelayMillis,
      @Value("${app.progress.reconcile.max-batches:20}") int maxBatches) {
    this.jdbc = jdbc;
    this.scoringService = scoringService;
    this.badgeService = badgeService;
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
    Result result = ProgressJobLock.runExclusively(jdbc, LOCK_NAME, this::reconcile);
    if (result == null) {
      log.debug("Progress reconcile skipped: another instance is running it.");
    }
    return result;
  }

  private Result reconcile() {
    Pass completions = pass(UNSCORED, scoringService::scoreCompletion);
    Pass clutch = pass(CLUTCH_CANDIDATES, scoringService::scoreClutchSave);
    Pass badges = badgePass();
    Result result =
        new Result(
            completions.scored(),
            completions.failed(),
            clutch.scored(),
            clutch.failed(),
            badges.scored(),
            badges.failed());
    int failed = result.failed() + result.clutchFailed() + result.badgesFailed();
    if (failed > 0) {
      log.warn(
          "Progress reconcile finished: scored={} clutchSaves={} medals={} failed={}",
          result.scored(),
          result.clutchSaves(),
          result.medals(),
          failed);
    } else if (result.scored() > 0 || result.clutchSaves() > 0 || result.medals() > 0) {
      log.info(
          "Progress reconcile finished: scored={} clutchSaves={} medals={}",
          result.scored(),
          result.clutchSaves(),
          result.medals());
    } else {
      log.debug("Progress reconcile finished: nothing to score");
    }
    return result;
  }

  /** One keyset pass over {@code candidates}, oldest first, at most max-batches batches. */
  private Pass pass(String candidates, Function<UUID, Boolean> scorer) {
    int scored = 0;
    int failed = 0;
    Cursor cursor = null;
    for (int batches = 0; batches < maxBatches; batches++) {
      List<Cursor> batch = nextBatch(candidates, cursor);
      if (batch.isEmpty()) {
        break;
      }
      Map<UUID, List<UUID>> byHousehold = new LinkedHashMap<>();
      for (Cursor item : batch) {
        byHousehold.computeIfAbsent(item.householdId(), id -> new ArrayList<>()).add(item.id());
      }
      for (List<UUID> completionIds : byHousehold.values()) {
        try {
          scored += transactions.execute(status -> scoreAll(completionIds, scorer));
        } catch (RuntimeException groupFailure) {
          // Something failed and rolled the group back: score it one by one so only the failing
          // completions are left for the next run.
          for (UUID completionId : completionIds) {
            try {
              if (Boolean.TRUE.equals(transactions.execute(status -> scorer.apply(completionId)))) {
                scored++;
              }
            } catch (RuntimeException exception) {
              failed++;
              log.warn(
                  "Progress reconcile could not score completion {}: {}",
                  completionId,
                  exception.getClass().getSimpleName());
              log.debug("Progress reconcile failure for completion {}", completionId, exception);
              OpsSignals.shared().failed(OpsSignals.Job.POINTS_CHECK, exception);
            }
          }
        }
      }
      cursor = batch.getLast();
      if (batch.size() < BATCH_SIZE) {
        break;
      }
    }
    return new Pass(scored, failed);
  }

  /**
   * Awards medals for users whose ledger, closed weeks or monthly wins changed in the last {@value
   * #BADGE_WINDOW_HOURS} hours, one user per short transaction, in user id order, at most
   * max-batches batches per run. A history backfill writes fresh ledger and weekly rows, so it is
   * covered by the same window; anything a missed run leaves behind is awarded by the user's next
   * moments or trophy-case request (both sync). Awarding is idempotent. Speciality and rank titles
   * need nothing here: they are computed from the ledger when read.
   */
  private Pass badgePass() {
    int awarded = 0;
    int failed = 0;
    UUID after = null;
    for (int batches = 0; batches < maxBatches; batches++) {
      List<UUID> users =
          jdbc.queryForList(
              """
                  SELECT user_id FROM (
                      SELECT user_id FROM progress_events
                      WHERE created_at > NOW() - make_interval(hours => ?)
                      UNION
                      SELECT user_id FROM weekly_results
                      WHERE created_at > NOW() - make_interval(hours => ?)
                      UNION
                      SELECT user_id FROM monthly_awards
                      WHERE user_id IS NOT NULL
                        AND created_at > NOW() - make_interval(hours => ?)) changed
                  WHERE ?::uuid IS NULL OR user_id > ?::uuid
                  ORDER BY user_id LIMIT ?
                  """,
              UUID.class,
              BADGE_WINDOW_HOURS,
              BADGE_WINDOW_HOURS,
              BADGE_WINDOW_HOURS,
              after,
              after,
              BATCH_SIZE);
      for (UUID userId : users) {
        try {
          Integer added = transactions.execute(status -> badgeService.sync(userId));
          awarded += added == null ? 0 : added;
        } catch (RuntimeException exception) {
          failed++;
          log.warn(
              "Progress reconcile could not award medals for a user: {}",
              exception.getClass().getSimpleName());
          log.debug("Progress reconcile medal failure for user {}", userId, exception);
          OpsSignals.shared().failed(OpsSignals.Job.POINTS_CHECK, exception);
        }
      }
      if (users.size() < BATCH_SIZE) {
        break;
      }
      after = users.getLast();
    }
    return new Pass(awarded, failed);
  }

  private static int scoreAll(List<UUID> completionIds, Function<UUID, Boolean> scorer) {
    int scored = 0;
    for (UUID completionId : completionIds) {
      if (Boolean.TRUE.equals(scorer.apply(completionId))) {
        scored++;
      }
    }
    return scored;
  }

  /** Candidates after the cursor, oldest first. */
  private List<Cursor> nextBatch(String candidates, Cursor after) {
    String order = " ORDER BY c.completed_at, c.id LIMIT " + BATCH_SIZE;
    if (after == null) {
      return jdbc.query(candidates + order, (rs, row) -> cursor(rs));
    }
    return jdbc.query(
        candidates + " AND (c.completed_at, c.id) > (?, ?)" + order,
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

  private void runSafely() {
    try {
      OpsSignals.shared().track(OpsSignals.Job.POINTS_CHECK, this::run);
    } catch (RuntimeException exception) {
      log.warn("Progress reconcile failed: {}", exception.getClass().getSimpleName());
      log.debug("Progress reconcile failure", exception);
    }
  }

  private record Cursor(UUID id, UUID householdId, OffsetDateTime completedAt) {}

  private record Pass(int scored, int failed) {}

  /** Completions scored, Clutch Saves added, medal tiers awarded, and failures in each pass. */
  public record Result(
      int scored, int failed, int clutchSaves, int clutchFailed, int medals, int badgesFailed) {}
}
