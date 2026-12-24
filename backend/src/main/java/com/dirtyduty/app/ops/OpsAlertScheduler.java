package com.dirtyduty.app.ops;

import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;
import org.springframework.stereotype.Component;

/**
 * Runs {@link OpsAlerts}, emails included, on a thread of its own: a job that hangs can't stop the
 * checks, and a slow mail server can't hold up the jobs. The scheduler is deliberately not a bean,
 * because another TaskScheduler bean would replace the one the jobs run on.
 */
@Component
class OpsAlertScheduler implements SmartLifecycle {
  static final String THREAD_PREFIX = "ops-alerts-";

  /** How long a shutdown waits for a check (or an email) that is under way. */
  private static final int STOP_WAIT_SECONDS = 3;

  private final OpsAlerts alerts;
  private final Duration checkDelay;
  private ThreadPoolTaskScheduler scheduler;

  OpsAlertScheduler(
      OpsAlerts alerts, @Value("${app.ops.alerts.check-delay:300000}") long checkDelayMillis) {
    this.alerts = alerts;
    this.checkDelay = Duration.ofMillis(checkDelayMillis);
  }

  @Override
  public synchronized void start() {
    if (scheduler != null || !alerts.isOn()) return;
    scheduler = new ThreadPoolTaskScheduler();
    scheduler.setPoolSize(1);
    scheduler.setThreadNamePrefix(THREAD_PREFIX);
    // Never keeps the process alive past the wait below.
    scheduler.setDaemon(true);
    scheduler.setWaitForTasksToCompleteOnShutdown(true);
    scheduler.setAwaitTerminationSeconds(STOP_WAIT_SECONDS);
    scheduler.initialize();
    scheduler.scheduleWithFixedDelay(alerts::run, Instant.now().plus(checkDelay), checkDelay);
  }

  /** Before the beans it uses (database, mail) are closed. */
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
