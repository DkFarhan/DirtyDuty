package com.dirtyduty.app.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class NotificationJobsTest {
  @Test
  void passesRunOnTheirOwnThreadAndNeverTwoAtOnce() throws Exception {
    NotificationScheduler notifications = mock(NotificationScheduler.class);
    CountDownLatch passes = new CountDownLatch(5);
    CountDownLatch cleanups = new CountDownLatch(1);
    AtomicInteger running = new AtomicInteger();
    AtomicInteger most = new AtomicInteger();
    AtomicReference<String> thread = new AtomicReference<>();
    doAnswer(
            call -> {
              most.accumulateAndGet(running.incrementAndGet(), Math::max);
              thread.set(Thread.currentThread().getName());
              Thread.sleep(5);
              running.decrementAndGet();
              passes.countDown();
              return null;
            })
        .when(notifications)
        .run();
    // The cleanup every second beside a pass every millisecond: still one at a time.
    doAnswer(
            call -> {
              most.accumulateAndGet(running.incrementAndGet(), Math::max);
              Thread.sleep(5);
              running.decrementAndGet();
              cleanups.countDown();
              return null;
            })
        .when(notifications)
        .cleanupOldNotifications();
    NotificationJobs jobs = new NotificationJobs(notifications, "1", "0", "* * * * * *");
    jobs.start();
    try {
      assertThat(passes.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(cleanups.await(10, TimeUnit.SECONDS)).isTrue();
    } finally {
      jobs.stop();
    }
    assertThat(thread.get()).startsWith(NotificationJobs.THREAD_PREFIX);
    assertThat(most.get()).isEqualTo(1);
    assertThat(jobs.isRunning()).isFalse();
  }

  @Test
  void acceptsTheSettingsAScheduledMethodAccepts() {
    NotificationScheduler notifications = mock(NotificationScheduler.class);
    NotificationJobs jobs = new NotificationJobs(notifications, "PT0.01S", "5ms", "-");
    jobs.start();
    try {
      verify(notifications, timeout(10_000).atLeast(2)).run();
    } finally {
      jobs.stop();
    }
    verify(notifications, never()).cleanupOldNotifications();
  }

  @Test
  void stoppingInterruptsAPassAndNeverWaitsForTheNextCleanup() throws Exception {
    NotificationScheduler notifications = mock(NotificationScheduler.class);
    CountDownLatch started = new CountDownLatch(1);
    CountDownLatch interrupted = new CountDownLatch(1);
    doAnswer(
            call -> {
              started.countDown();
              try {
                Thread.sleep(60_000);
              } catch (InterruptedException stop) {
                interrupted.countDown();
              }
              return null;
            })
        .when(notifications)
        .run();
    NotificationJobs jobs = new NotificationJobs(notifications, "60000", "0", "0 10 3 1 1 *");
    jobs.start();
    assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
    long before = System.nanoTime();
    jobs.stop();
    assertThat(interrupted.await(1, TimeUnit.SECONDS)).isTrue();
    assertThat(TimeUnit.NANOSECONDS.toSeconds(System.nanoTime() - before)).isLessThan(4);
  }
}
