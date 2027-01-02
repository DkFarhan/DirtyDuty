package com.dirtyduty.app.ops;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;

/**
 * What {@link OpsAlerts} watches, counted where it's already logged: security events and push
 * results in the last hour, and how the scheduled jobs went. Numbers and exception class names
 * only, in memory, reset by a restart.
 */
public final class OpsSignals {
  /** Things counted over a rolling hour. */
  public enum Event {
    LOGIN_FAILED,
    LOGIN_THROTTLED,
    RATE_LIMITED,
    ACCESS_DENIED,
    CSP_REPORT,
    PUSH_SENT,
    PUSH_FAILED
  }

  /** Watched jobs, and how long one may go without finishing: well over its usual interval. */
  public enum Job {
    NOTIFICATIONS("Notification scheduler (every minute)", Duration.ofMinutes(15)),
    TURN_PLANNING("Turn planning (hourly)", Duration.ofHours(3)),
    POINTS_CHECK("Points check (hourly)", Duration.ofHours(3)),
    BOARD_SERIES("Repeating Board posts (hourly)", Duration.ofHours(3)),
    WEEK_CLOSE("Weekly close (every 15 minutes)", Duration.ofHours(2)),
    USAGE_ROLLUP("Usage rollup (daily)", Duration.ofHours(26)),
    NOTIFICATION_RETENTION("Notification and Board cleanup (daily)", Duration.ofHours(26)),
    ACTIVITY_RETENTION("Activity cleanup (daily)", Duration.ofHours(26)),
    SENT_REQUEST_RETENTION("Save key cleanup (daily)", Duration.ofHours(26)),
    ACCOUNT_RETENTION("Account cleanup (daily)", Duration.ofHours(26));

    final String label;
    final Duration window;

    Job(String label, Duration window) {
      this.label = label;
      this.window = window;
    }
  }

  /** {@code failures} and {@code lastError} cover the time since the last reported failure. */
  record JobStatus(Instant lastSuccess, int failures, String lastError) {
    private static final JobStatus NEW = new JobStatus(null, 0, null);
  }

  private static final OpsSignals SHARED = new OpsSignals(Clock.systemUTC());

  private final Clock clock;
  private final Map<Event, RollingHour> events = new EnumMap<>(Event.class);
  private final Map<Job, JobStatus> jobs = new EnumMap<>(Job.class);

  OpsSignals(Clock clock) {
    this.clock = clock;
    for (Event event : Event.values()) {
      events.put(event, new RollingHour());
    }
  }

  /** The app's one set of counts: some are taken in static code (SecurityEvents). */
  public static OpsSignals shared() {
    return SHARED;
  }

  public void count(Event event) {
    events.get(event).add(minute());
  }

  long lastHour(Event event) {
    return events.get(event).total(minute());
  }

  /** Runs one pass of a job and notes how it ended; whatever it throws is passed on. */
  public void track(Job job, Runnable pass) {
    try {
      pass.run();
    } catch (RuntimeException | Error failure) {
      failed(job, failure);
      throw failure;
    }
    synchronized (jobs) {
      JobStatus status = status(job);
      jobs.put(job, new JobStatus(clock.instant(), status.failures(), status.lastError()));
    }
  }

  /** One stage or one household of the job failed, although the pass went on. */
  public void failed(Job job, Throwable failure) {
    synchronized (jobs) {
      JobStatus status = status(job);
      jobs.put(
          job,
          new JobStatus(
              status.lastSuccess(), status.failures() + 1, failure.getClass().getSimpleName()));
    }
  }

  JobStatus status(Job job) {
    synchronized (jobs) {
      return jobs.getOrDefault(job, JobStatus.NEW);
    }
  }

  /** Only the {@code reported} ones are done with: more may have come in during the email. */
  void failuresReported(Job job, int reported) {
    synchronized (jobs) {
      JobStatus status = status(job);
      int left = status.failures() - reported;
      jobs.put(
          job, new JobStatus(status.lastSuccess(), left, left > 0 ? status.lastError() : null));
    }
  }

  private long minute() {
    return clock.millis() / 60_000;
  }

  /** One slot per minute, each reused an hour later. */
  private static final class RollingHour {
    private final long[] minutes = new long[60];
    private final long[] counts = new long[60];

    synchronized void add(long minute) {
      int slot = (int) (minute % 60);
      if (minutes[slot] != minute) {
        minutes[slot] = minute;
        counts[slot] = 0;
      }
      counts[slot]++;
    }

    synchronized long total(long minute) {
      long total = 0;
      for (int slot = 0; slot < 60; slot++) {
        if (minutes[slot] > minute - 60) {
          total += counts[slot];
        }
      }
      return total;
    }
  }
}
