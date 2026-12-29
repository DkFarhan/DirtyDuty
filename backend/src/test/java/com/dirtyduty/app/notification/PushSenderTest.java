package com.dirtyduty.app.notification;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(30)
class PushSenderTest {
  private static final String FAST = "fast.push.example";
  private static final String STUCK = "stuck.push.example";

  private final List<String> sent = Collections.synchronizedList(new ArrayList<>());
  private final List<String> recorded = new ArrayList<>();

  /** The stuck service answers (badly) once this many pushes went back unsent. */
  private final CountDownLatch unstick = new CountDownLatch(7);

  private PushSender sender = new PushSender(8, Duration.ofMillis(300));

  @AfterEach
  void close() {
    sender.close();
  }

  @Test
  void sendsUpToTheSettingAtOnceAndRecordsOnTheJobsOwnThread() {
    AtomicInteger onTheirWay = new AtomicInteger();
    AtomicInteger most = new AtomicInteger();
    ConcurrentHashMap<String, AtomicInteger> perService = new ConcurrentHashMap<>();
    ConcurrentHashMap<String, AtomicInteger> mostPerService = new ConcurrentHashMap<>();
    List<Thread> recorders = new ArrayList<>();
    sender.sideBySide(
        () -> {
          for (int i = 0; i < 60; i++) {
            UUID device = UUID.randomUUID();
            String service = i % 2 == 0 ? FAST : "other.push.example";
            sender.send(
                UUID.randomUUID(),
                List.of(
                    new PushSender.Send(
                        device,
                        service,
                        () -> {
                          most.accumulateAndGet(onTheirWay.incrementAndGet(), Math::max);
                          mostPerService
                              .computeIfAbsent(service, name -> new AtomicInteger())
                              .accumulateAndGet(
                                  perService
                                      .computeIfAbsent(service, name -> new AtomicInteger())
                                      .incrementAndGet(),
                                  Math::max);
                          sleep(10);
                          perService.get(service).decrementAndGet();
                          onTheirWay.decrementAndGet();
                          return PushResult.sent(device);
                        })),
                results -> recorders.add(Thread.currentThread()));
          }
        });
    assertThat(most.get()).isBetween(5, 8);
    // Always room for another service.
    assertThat(mostPerService.values()).allMatch(count -> count.get() <= 6);
    assertThat(recorders).hasSize(60).containsOnly(Thread.currentThread());
  }

  @Test
  void onePersonsPushesGoInOrderOneAtATime() {
    UUID person = UUID.randomUUID();
    UUID phone = UUID.randomUUID();
    UUID laptop = UUID.randomUUID();
    sender.sideBySide(
        () -> {
          send(
              person,
              "first",
              send(phone, FAST, "first/phone", 40),
              send(laptop, "b", "first/laptop", 20));
          send(
              person,
              "second",
              send(phone, FAST, "second/phone", 0),
              send(laptop, "b", "second/laptop", 0));
          sender.settle(List.of(person));
          assertThat(recorded).containsExactly("first:SENT,SENT", "second:SENT,SENT");
          assertThat(sender.isBusy(List.of(person))).isFalse();
        });
    assertThat(sent)
        .containsExactly("first/phone", "first/laptop", "second/phone", "second/laptop");
  }

  @Test
  void aStuckServiceKeepsItsPlacesOnlyAndItsOtherPushesGoBackUnsent() {
    long started = System.nanoTime();
    UUID phone = UUID.randomUUID();
    UUID person = UUID.randomUUID();
    sender.sideBySide(
        () -> {
          for (int i = 0; i < 12; i++) {
            send(UUID.randomUUID(), "stuck", stuck(UUID.randomUUID()));
          }
          // The device behind it still gets its push; the stuck one keeps its order.
          send(person, "both", stuck(UUID.randomUUID()), send(phone, FAST, "phone", 0));
          for (int i = 0; i < 100; i++) {
            send(UUID.randomUUID(), "other", send(UUID.randomUUID(), FAST, "other", 0));
          }
        });
    assertThat(recorded.stream().filter("other:SENT"::equals)).hasSize(100);
    assertThat(sent.stream().filter("stuck"::equals)).hasSize(6);
    assertThat(sent).contains("phone");
    assertThat(recorded.stream().filter("stuck:null"::equals)).hasSize(6);
    assertThat(recorded.stream().filter("stuck:FAILED"::equals)).hasSize(6);
    assertThat(recorded).contains("both:null,SENT");
    assertThat(Duration.ofNanos(System.nanoTime() - started)).isLessThan(Duration.ofSeconds(10));
  }

  @Test
  void aSlowServiceWithFewPushesIsWaitedForOnlyOnce() {
    AtomicInteger tries = new AtomicInteger();
    UUID person = UUID.randomUUID();
    sender.sideBySide(
        () -> {
          for (int i = 0; i < 10; i++) {
            UUID device = UUID.randomUUID();
            send(
                person,
                "slow",
                new PushSender.Send(
                    device,
                    STUCK,
                    () -> {
                      tries.incrementAndGet();
                      sleep(400);
                      return PushResult.failed(device, "PROVIDER_ERROR");
                    }));
          }
        });
    assertThat(tries).hasValue(1);
    assertThat(recorded).hasSize(10).startsWith("slow:FAILED").endsWith("slow:null");
  }

  @Test
  void aQuickAnswerIsNotSlowBecauseTheJobLooksLate() {
    UUID device = UUID.randomUUID();
    sender.sideBySide(
        () -> {
          send(
              UUID.randomUUID(),
              "refused",
              new PushSender.Send(device, FAST, () -> PushResult.failed(device, "PROVIDER_ERROR")));
          // The job is busy with other households meanwhile.
          sleep(500);
          send(UUID.randomUUID(), "next", send(UUID.randomUUID(), FAST, "next", 0));
        });
    assertThat(recorded).containsExactly("refused:FAILED", "next:SENT");
  }

  @Test
  void aPassEndsWhenNothingCanBeStarted() {
    sender.close();
    sender.sideBySide(
        () -> {
          UUID person = UUID.randomUUID();
          send(person, "one", send(UUID.randomUUID(), FAST, "one", 0));
          send(person, "two", send(UUID.randomUUID(), FAST, "two", 0));
        });
    assertThat(sent).isEmpty();
    assertThat(recorded).containsExactly("one:FAILED", "two:FAILED");
  }

  @Test
  void aBrokenSendOrRecordLeavesTheOthersAlone() {
    sender.sideBySide(
        () -> {
          UUID person = UUID.randomUUID();
          sender.send(
              person,
              List.of(
                  new PushSender.Send(
                      UUID.randomUUID(),
                      FAST,
                      () -> {
                        throw new IllegalStateException("broken");
                      })),
              results -> recorded.add("broken:" + names(results)));
          sender.send(
              person,
              List.of(send(UUID.randomUUID(), FAST, "unrecorded", 0)),
              results -> {
                throw new IllegalStateException("no database");
              });
          send(person, "last", send(UUID.randomUUID(), FAST, "last", 0));
        });
    assertThat(recorded).containsExactly("broken:FAILED", "last:SENT");
  }

  @Test
  void stoppingRecordsWhatAnswersSendsNothingNewAndEndsInTime() throws Exception {
    CountDownLatch onTheirWay = new CountDownLatch(2);
    CountDownLatch done = new CountDownLatch(1);
    boolean[] stillInterrupted = new boolean[1];
    Thread job =
        Thread.ofPlatform()
            .start(
                () -> {
                  sender.sideBySide(
                      () -> {
                        UUID quick = UUID.randomUUID();
                        send(
                            quick,
                            "answers",
                            new PushSender.Send(
                                quick,
                                FAST,
                                () -> {
                                  onTheirWay.countDown();
                                  sleep(500);
                                  return PushResult.sent(quick);
                                }));
                        send(quick, "waits", send(quick, FAST, "waits", 0));
                        UUID never = UUID.randomUUID();
                        send(
                            never,
                            "hangs",
                            new PushSender.Send(
                                never,
                                STUCK,
                                () -> {
                                  onTheirWay.countDown();
                                  return hang(never);
                                }));
                      });
                  stillInterrupted[0] = Thread.currentThread().isInterrupted();
                  done.countDown();
                });
    await(onTheirWay);
    long before = System.nanoTime();
    job.interrupt();
    assertThat(done.await(5, TimeUnit.SECONDS)).isTrue();
    assertThat(Duration.ofNanos(System.nanoTime() - before)).isLessThan(Duration.ofSeconds(4));
    assertThat(sent).doesNotContain("waits");
    assertThat(recorded).containsExactlyInAnyOrder("answers:SENT", "waits:null", "hangs:FAILED");
    assertThat(stillInterrupted[0]).isTrue();
  }

  @Test
  void aRequestsOwnPushesGoOneAfterAnotherOnItsThread() {
    Thread request = Thread.currentThread();
    UUID device = UUID.randomUUID();
    sender.send(
        UUID.randomUUID(),
        List.of(
            new PushSender.Send(
                device,
                FAST,
                () -> {
                  assertThat(Thread.currentThread()).isSameAs(request);
                  return PushResult.sent(device);
                })),
        results -> recorded.add(names(results)));
    assertThat(recorded).containsExactly("SENT");
    assertThat(sender.isBusy(List.of(device))).isFalse();
  }

  @Test
  void worksOneAtATimeAndRefusesNone() {
    sender.close();
    sender = new PushSender(1, Duration.ofSeconds(5));
    sender.sideBySide(
        () -> {
          for (int i = 0; i < 5; i++) {
            send(UUID.randomUUID(), "one", send(UUID.randomUUID(), FAST, "one", 0));
          }
        });
    assertThat(recorded).hasSize(5).containsOnly("one:SENT");
    assertThatThrownBy(() -> new PushSender(0)).isInstanceOf(IllegalArgumentException.class);
  }

  private void send(UUID person, String name, PushSender.Send... sends) {
    sender.send(
        person,
        List.of(sends),
        results -> {
          recorded.add(name + ":" + names(results));
          results.stream().filter(PushResult::isReleased).forEach(result -> unstick.countDown());
        });
  }

  private PushSender.Send send(UUID device, String service, String name, long millis) {
    return new PushSender.Send(
        device,
        service,
        () -> {
          sleep(millis);
          sent.add(name);
          return PushResult.sent(device);
        });
  }

  private PushSender.Send stuck(UUID device) {
    return new PushSender.Send(
        device,
        STUCK,
        () -> {
          sent.add("stuck");
          return hang(device);
        });
  }

  /** No answer until the test lets go, or the sender gives up. */
  private PushResult hang(UUID device) {
    try {
      unstick.await();
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
    return PushResult.failed(device, "PROVIDER_ERROR");
  }

  private static String names(List<PushResult> results) {
    return String.join(",", results.stream().map(result -> "" + result.status()).toList());
  }

  private static void sleep(long millis) {
    try {
      Thread.sleep(millis);
    } catch (InterruptedException interrupted) {
      Thread.currentThread().interrupt();
    }
  }

  private static void await(CountDownLatch latch) {
    try {
      assertThat(latch.await(20, TimeUnit.SECONDS)).isTrue();
    } catch (InterruptedException interrupted) {
      throw new IllegalStateException(interrupted);
    }
  }
}
