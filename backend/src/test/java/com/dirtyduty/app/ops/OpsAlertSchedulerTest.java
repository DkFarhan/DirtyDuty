package com.dirtyduty.app.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.context.PropertyPlaceholderAutoConfiguration;
import org.springframework.boot.autoconfigure.task.TaskSchedulingAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.scheduling.annotation.EnableScheduling;

/** The alerts next to the app's real job scheduler. */
class OpsAlertSchedulerTest {
  @Configuration
  @EnableScheduling
  static class Scheduling {}

  private final OpsAlertMailer mailer = mock(OpsAlertMailer.class);

  /** Any disk is over 1%, so every start has something to send. */
  private final ApplicationContextRunner app =
      new ApplicationContextRunner()
          .withConfiguration(
              AutoConfigurations.of(
                  PropertyPlaceholderAutoConfiguration.class,
                  TaskSchedulingAutoConfiguration.class))
          .withUserConfiguration(Scheduling.class, OpsAlerts.class, OpsAlertScheduler.class)
          .withBean(OpsAlertMailer.class, () -> mailer)
          .withBean(JdbcTemplate.class, () -> mock(JdbcTemplate.class))
          .withBean(Clock.class, Clock::systemUTC)
          .withPropertyValues(
              "app.ops.alerts.check-delay=20",
              "app.ops.alerts.disk-percent=1",
              "app.ops.alerts.disk-critical-percent=101");

  @Test
  void aBlockedJobSchedulerDoesNotStopTheAlertsAndTheirThreadEndsWithTheApp()
      throws InterruptedException {
    when(mailer.isConfigured()).thenReturn(true);
    CountDownLatch jobsBlocked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    CompletableFuture<Thread> sentOn = new CompletableFuture<>();
    // The email only goes out once the jobs' one thread is taken, whichever comes first.
    doAnswer(
            call ->
                jobsBlocked.await(10, TimeUnit.SECONDS) && sentOn.complete(Thread.currentThread()))
        .when(mailer)
        .send(anyString(), anyString(), anyString());
    app.withPropertyValues("app.insights.admin-emails=owner@example.test")
        .run(
            context -> {
              // getBean also shows that the alerts added no second TaskScheduler for the jobs.
              Future<?> job =
                  context
                      .getBean(TaskScheduler.class)
                      .schedule(
                          () -> {
                            jobsBlocked.countDown();
                            awaitQuietly(release);
                          },
                          Instant.now());
              try {
                assertThat(sentOn.get(20, TimeUnit.SECONDS).getName())
                    .startsWith(OpsAlertScheduler.THREAD_PREFIX);
                assertThat(job.isDone()).isFalse();
              } finally {
                release.countDown();
              }
            });
    assertThat(sentOn.join().join(Duration.ofSeconds(5))).isTrue();
  }

  @Test
  void withoutAnAddressNothingIsScheduled() {
    when(mailer.isConfigured()).thenReturn(true);
    app.run(context -> assertThat(context.getBean(OpsAlertScheduler.class).isRunning()).isFalse());
  }

  private static void awaitQuietly(CountDownLatch latch) {
    try {
      latch.await();
    } catch (InterruptedException stopped) {
      Thread.currentThread().interrupt();
    }
  }
}
