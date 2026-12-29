package com.dirtyduty.app.progress;

import com.dirtyduty.app.ops.OpsSignals;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs the weekly close, then the monthly close, every 15 minutes (so each household's Monday noon
 * and 1st-of-the-month noon are caught soon after, whatever its time zone) and once after startup.
 * The first runs close each household's history. At most {@code max-weeks} household weeks and
 * {@code max-months} household months per run so a large backfill is spread over runs and doesn't
 * hold up the other jobs on the shared scheduler thread. One session advisory lock covers both, so
 * two instances never run them at once and a month never closes while its last week is closing.
 * After the lock, the same run sends Progress's opt-in pushes (the Monday recap, Saturday's streak
 * at risk: {@link ProgressPushService}).
 */
@Component
public class WeekCloseScheduler {
  private static final Logger log = LoggerFactory.getLogger(WeekCloseScheduler.class);
  private static final String LOCK_NAME = "dirtyduty.progress.week-close";

  private final JdbcTemplate jdbc;
  private final WeekCloseService weekCloseService;
  private final MonthCloseService monthCloseService;
  private final ProgressPushService progressPushes;
  private final TaskScheduler taskScheduler;
  private final boolean enabled;
  private final Duration startupDelay;
  private final int maxWeeks;
  private final int maxMonths;

  public WeekCloseScheduler(
      JdbcTemplate jdbc,
      WeekCloseService weekCloseService,
      MonthCloseService monthCloseService,
      ProgressPushService progressPushes,
      TaskScheduler taskScheduler,
      @Value("${app.progress.week-close.enabled:true}") boolean enabled,
      @Value("${app.progress.week-close.startup-delay:90000}") long startupDelayMillis,
      @Value("${app.progress.week-close.max-weeks:500}") int maxWeeks,
      @Value("${app.progress.month-close.max-months:500}") int maxMonths) {
    this.jdbc = jdbc;
    this.weekCloseService = weekCloseService;
    this.monthCloseService = monthCloseService;
    this.progressPushes = progressPushes;
    this.taskScheduler = taskScheduler;
    this.enabled = enabled;
    this.startupDelay = Duration.ofMillis(Math.max(0, startupDelayMillis));
    this.maxWeeks = Math.max(1, maxWeeks);
    this.maxMonths = Math.max(1, maxMonths);
  }

  @EventListener(ApplicationReadyEvent.class)
  public void scheduleStartupRun() {
    if (enabled) {
      taskScheduler.schedule(this::runSafely, Instant.now().plus(startupDelay));
    }
  }

  @Scheduled(cron = "${app.progress.week-close.cron:0 */15 * * * *}")
  public void scheduledRun() {
    if (enabled) {
      runSafely();
    }
  }

  /**
   * Closes due weeks, then due months, then (outside the lock) sends Progress's pushes; returns how
   * many weeks, or null when another instance holds the lock. A failing monthly close never undoes
   * or blocks the weekly one.
   */
  public Integer run() {
    int[] months = new int[1];
    Integer closed =
        ProgressJobLock.runExclusively(
            jdbc,
            LOCK_NAME,
            () -> {
              int weeks = weekCloseService.closeDueWeeks(maxWeeks);
              try {
                months[0] = monthCloseService.closeDueMonths(maxMonths);
              } catch (RuntimeException exception) {
                log.warn("Monthly close failed: {}", exception.getClass().getSimpleName());
                log.debug("Monthly close failure", exception);
                OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
              }
              return weeks;
            });
    if (closed == null) {
      log.debug("Weekly close skipped: another instance is running it.");
      return null;
    }
    if (closed > 0 || months[0] > 0) {
      log.info("Weekly close finished: weeks={} months={}", closed, months[0]);
    }
    sendProgressPushes();
    return closed;
  }

  /**
   * Progress's opt-in pushes, after the close (so they read the weeks it just closed) and outside
   * its lock, so their network calls never hold up a close. The send row keeps each to once a week,
   * whichever instance runs it; a failure only waits for the next run.
   */
  private void sendProgressPushes() {
    try {
      progressPushes.sendRecaps();
    } catch (RuntimeException exception) {
      log.warn("Monday recap pushes failed: {}", exception.getClass().getSimpleName());
      log.debug("Monday recap push failure", exception);
      OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
    }
    try {
      progressPushes.sendStreakRisks();
    } catch (RuntimeException exception) {
      log.warn("Streak-at-risk pushes failed: {}", exception.getClass().getSimpleName());
      log.debug("Streak-at-risk push failure", exception);
      OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
    }
  }

  private void runSafely() {
    try {
      OpsSignals.shared().track(OpsSignals.Job.WEEK_CLOSE, this::run);
    } catch (RuntimeException exception) {
      log.warn("Weekly close failed: {}", exception.getClass().getSimpleName());
      log.debug("Weekly close failure", exception);
    }
  }
}
