package com.dirtyduty.app.notification;

import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.format.annotation.DurationFormat;
import org.springframework.format.datetime.standard.DurationFormatterUtils;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.scheduling.support.CronTrigger;
import org.springframework.stereotype.Component;

/**
 * Runs the {@link NotificationScheduler} on a thread of its own, so a reminder never waits for a
 * long hourly or weekly job to finish. One thread: a pass never overlaps itself or the daily
 * cleanup. Beside the other jobs it is what it already was beside the app's requests: every write
 * takes its household's lock first. The scheduler is deliberately not a bean, because another
 * TaskScheduler bean would replace the one the other jobs run on.
 */
@Component
class NotificationJobs implements SmartLifecycle {
  static final String THREAD_PREFIX = "notifications-";

  /** How long a shutdown waits for a pass that is under way. */
  private static final int STOP_WAIT_SECONDS = 5;

  private final NotificationScheduler notifications;
  private final Duration delay;
  private final Duration initialDelay;
  private final String cleanupCron;
  private ThreadPoolTaskScheduler scheduler;

  NotificationJobs(
      NotificationScheduler notifications,
      @Value("${app.notifications.scheduler-delay:60000}") String delay,
      @Value("${app.notifications.scheduler-initial-delay:0}") String initialDelay,
      @Value("${app.notifications.retention-cron:0 10 3 * * *}") String cleanupCron) {
    this.notifications = notifications;
    this.delay = duration(delay);
    this.initialDelay = duration(initialDelay);
    this.cleanupCron = cleanupCron;
  }

  @Override
  public synchronized void start() {
    if (scheduler != null) return;
    scheduler = new ThreadPoolTaskScheduler();
    scheduler.setPoolSize(1);
    scheduler.setThreadNamePrefix(THREAD_PREFIX);
    // Never keeps the process alive past the wait below.
    scheduler.setDaemon(true);
    scheduler.setWaitForTasksToCompleteOnShutdown(true);
    scheduler.setAwaitTerminationSeconds(STOP_WAIT_SECONDS);
    scheduler.initialize();
    scheduler.scheduleWithFixedDelay(notifications::run, Instant.now().plus(initialDelay), delay);
    if (!Scheduled.CRON_DISABLED.equals(cleanupCron)) {
      scheduler.schedule(notifications::cleanupOldNotifications, new CronTrigger(cleanupCron));
    }
  }

  /** As {@link Scheduled} reads its delays: milliseconds, "60s" or "PT1M". */
  private static Duration duration(String value) {
    return DurationFormatterUtils.detectAndParse(value, DurationFormat.Unit.MILLIS);
  }

  /** Before the beans it uses (the database) are closed. */
  @Override
  public synchronized void stop() {
    if (scheduler == null) return;
    scheduler.shutdown();
    scheduler = null;
  }

  @Override
  public synchronized boolean isRunning() {
    return scheduler != null;
  }
}
