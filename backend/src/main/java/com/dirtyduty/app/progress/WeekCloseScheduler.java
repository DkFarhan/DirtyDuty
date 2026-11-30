package com.dirtyduty.app.progress;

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
 * hold up reminders on the shared scheduler thread. One session advisory lock covers both, so two
 * instances never run them at once and a month never closes while its last week is closing.
 */
@Component
public class WeekCloseScheduler {
  private static final Logger log = LoggerFactory.getLogger(WeekCloseScheduler.class);
  private static final String LOCK_NAME = "dirtyduty.progress.week-close";

  private final JdbcTemplate jdbc;
  private final WeekCloseService weekCloseService;
  private final MonthCloseService monthCloseService;
  private final TaskScheduler taskScheduler;
  private final boolean enabled;
  private final Duration startupDelay;
  private final int maxWeeks;
  private final int maxMonths;

  public WeekCloseScheduler(
      JdbcTemplate jdbc,
      WeekCloseService weekCloseService,
      MonthCloseService monthCloseService,
      TaskScheduler taskScheduler,
      @Value("${app.progress.week-close.enabled:true}") boolean enabled,
      @Value("${app.progress.week-close.startup-delay:90000}") long startupDelayMillis,
      @Value("${app.progress.week-close.max-weeks:500}") int maxWeeks,
      @Value("${app.progress.month-close.max-months:500}") int maxMonths) {
    this.jdbc = jdbc;
    this.weekCloseService = weekCloseService;
    this.monthCloseService = monthCloseService;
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
   * Closes due weeks, then due months; returns how many weeks, or null when another instance holds
   * the lock. A failing monthly close never undoes or blocks the weekly one.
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
              }
              return weeks;
            });
    if (closed == null) {
      log.debug("Weekly close skipped: another instance is running it.");
    } else if (closed > 0 || months[0] > 0) {
      log.info("Weekly close finished: weeks={} months={}", closed, months[0]);
    }
    return closed;
  }

  private void runSafely() {
    try {
      run();
    } catch (RuntimeException exception) {
      log.warn("Weekly close failed: {}", exception.getClass().getSimpleName());
      log.debug("Weekly close failure", exception);
    }
  }
}
