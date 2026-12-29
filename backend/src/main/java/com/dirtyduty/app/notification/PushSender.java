package com.dirtyduty.app.notification;

import jakarta.annotation.PreDestroy;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Sends pushes that are already claimed. A request's own go one after another on its thread. During
 * the notification job's pass ({@link #sideBySide}) up to {@code parallel} are on their way at
 * once, and only the sending is side by side: the job's own thread hands them out and records every
 * result, one after another, so the pass never uses more than one database connection.
 *
 * <ul>
 *   <li>One person's pushes go strictly in order, each device's too: one is on its way at a time.
 *   <li>One push service never gets every place, so a slow one leaves some for the others. Once it
 *       has kept all of its places for {@link #SLOW_AFTER}, or one push failed after that long,
 *       what still waits for it goes back unsent (no attempt counted) for the next pass, which
 *       starts afresh.
 *   <li>Only a few wait here at any time ({@link Batch#send} holds the job back), so what goes out
 *       was checked moments ago.
 * </ul>
 */
@Component
public class PushSender {
  private static final Logger logger = LoggerFactory.getLogger(PushSender.class);

  private static final Duration SLOW_AFTER = Duration.ofSeconds(5);

  /** How long pushes on their way may still finish when the app stops, then to give up. */
  private static final Duration STOP_GRACE = Duration.ofSeconds(2);

  private static final Duration STOP_GIVE_UP = Duration.ofSeconds(1);

  /** One device's send: {@code attempt} never throws for a failed push, it returns the result. */
  record Send(UUID subscriptionId, String service, Supplier<PushResult> attempt) {}

  private final int parallel;
  private final int perService;
  private final Duration slowAfter;
  private final ThreadPoolExecutor senders;

  /** The pass running on this thread, if any. */
  private final ThreadLocal<Batch> batches = new ThreadLocal<>();

  @Autowired
  PushSender(@Value("${app.notifications.web-push.parallel:8}") int parallel) {
    this(parallel, SLOW_AFTER);
  }

  PushSender(int parallel, Duration slowAfter) {
    if (parallel < 1) {
      throw new IllegalArgumentException(
          "app.notifications.web-push.parallel (WEB_PUSH_PARALLEL) must be at least 1.");
    }
    this.parallel = parallel;
    this.perService = Math.max(1, parallel - Math.max(1, parallel / 4));
    this.slowAfter = slowAfter;
    // Threads only while there is something to send.
    this.senders =
        new ThreadPoolExecutor(
            parallel,
            parallel,
            30,
            TimeUnit.SECONDS,
            new LinkedBlockingQueue<>(),
            Thread.ofPlatform().daemon().name("push-", 1).factory());
    this.senders.allowCoreThreadTimeOut(true);
  }

  /**
   * Runs {@code pass}: the pushes it sends go side by side, and all are recorded before this
   * returns.
   */
  void sideBySide(Runnable pass) {
    Batch batch = new Batch();
    batches.set(batch);
    try {
      pass.run();
    } finally {
      try {
        batch.finish();
      } finally {
        batches.remove();
      }
    }
  }

  /** Whether an earlier push to any of these people isn't recorded yet. */
  boolean isBusy(Collection<UUID> people) {
    Batch batch = batches.get();
    return batch != null && batch.isBusy(people);
  }

  /**
   * Waits until every earlier push to these people is recorded: rules such as the reminder cooldown
   * read those results.
   */
  void settle(Collection<UUID> people) {
    Batch batch = batches.get();
    if (batch != null) {
      batch.settle(people);
    }
  }

  /**
   * Sends one push to its devices in this order, then hands every result to {@code record} on this
   * thread. Call it with no transaction open.
   */
  void send(UUID recipient, List<Send> sends, Consumer<List<PushResult>> record) {
    Batch batch = batches.get();
    if (batch != null) {
      batch.send(new Push(recipient, sends, record));
      return;
    }
    List<PushResult> results = new ArrayList<>();
    for (Send send : sends) {
      results.add(
          Thread.currentThread().isInterrupted()
              ? PushResult.released(send.subscriptionId())
              : send.attempt().get());
    }
    record.accept(results);
  }

  @PreDestroy
  void close() {
    senders.shutdownNow();
  }

  private static final class Push {
    final UUID recipient;
    final List<Send> sends;
    final Consumer<List<PushResult>> record;
    final List<PushResult> results = new ArrayList<>();
    boolean onItsWay;

    Push(UUID recipient, List<Send> sends, Consumer<List<PushResult>> record) {
      this.recipient = recipient;
      this.sends = sends;
      this.record = record;
    }

    Send next() {
      return results.size() < sends.size() ? sends.get(results.size()) : null;
    }
  }

  private static final class Flight {
    final Push push;
    final UUID device;
    final String service;
    final long started = System.nanoTime();
    Future<?> task;

    Flight(Push push, Send send) {
      this.push = push;
      this.device = send.subscriptionId();
      this.service = send.service();
    }

    boolean longerThan(Duration time) {
      return System.nanoTime() - started >= time.toNanos();
    }
  }

  /** Every push that was started gets one, even when its send broke or was given up. */
  private record Answer(Flight flight, PushResult result, boolean late) {
    /** Made as the answer comes: the job's thread may only look at it much later. */
    static Answer of(Flight flight, PushResult result, Duration slowAfter) {
      return new Answer(flight, result, flight.longerThan(slowAfter));
    }
  }

  /** One pass's pushes. Only the job's thread touches it; the senders just add {@link #answers}. */
  private final class Batch {
    /** Each person's pushes, the first one being sent. */
    private final Map<UUID, Deque<Push>> lanes = new LinkedHashMap<>();

    private final Set<Flight> flights = new HashSet<>();
    private final BlockingQueue<Answer> answers = new LinkedBlockingQueue<>();

    /** Push services that kept all their places too long in this pass. */
    private final Set<String> slowServices = new HashSet<>();

    /** Devices a push went back for: later ones go back too, so they never overtake it. */
    private final Set<UUID> heldBack = new HashSet<>();

    private boolean stopping;

    void send(Push push) {
      lanes.computeIfAbsent(push.recipient, id -> new ArrayDeque<>()).add(push);
      advance();
      // About two rounds may wait; the job goes on once one of them is on its way.
      while (waiting() > 2 * parallel && !stopping) {
        await();
      }
    }

    boolean isBusy(Collection<UUID> people) {
      advance();
      return people.stream().anyMatch(lanes::containsKey);
    }

    void settle(Collection<UUID> people) {
      while (isBusy(people)) {
        await();
      }
    }

    void finish() {
      advance();
      while (!lanes.isEmpty()) {
        await();
      }
    }

    private int waiting() {
      return lanes.values().stream().mapToInt(Deque::size).sum() - flights.size();
    }

    /** Takes the answers that are there and fills every free place, without waiting. */
    private void advance() {
      if (Thread.currentThread().isInterrupted()) {
        stop();
        return;
      }
      for (Answer answer = answers.poll(); answer != null; answer = answers.poll()) {
        take(answer);
      }
      fill();
    }

    /** Waits for the next answer, or until a service may have become slow. */
    private void await() {
      try {
        long wait = Math.max(1, slowAfter.toMillis() / 10);
        Answer answer = answers.poll(wait, TimeUnit.MILLISECONDS);
        if (answer != null) {
          take(answer);
        }
      } catch (InterruptedException interrupted) {
        Thread.currentThread().interrupt();
      }
      advance();
    }

    private void take(Answer answer) {
      Flight flight = answer.flight();
      flights.remove(flight);
      flight.push.onItsWay = false;
      if (answer.result().accepted() || !answer.late()) {
        // It answers after all.
        slowServices.remove(flight.service);
      } else {
        slow(flight.service);
      }
      flight.push.results.add(answer.result());
    }

    private void fill() {
      for (Flight flight : flights) {
        List<Flight> same =
            flights.stream().filter(other -> other.service.equals(flight.service)).toList();
        if (same.size() >= perService
            && same.stream().allMatch(other -> other.longerThan(slowAfter))) {
          slow(flight.service);
        }
      }
      for (Deque<Push> lane : List.copyOf(lanes.values())) {
        // A lane goes on past pushes that are done or go back.
        for (Push push = lane.peek(); push != null && !push.onItsWay; push = lane.peek()) {
          Send next = push.next();
          if (next == null) {
            remove(push);
            record(push);
          } else if (stopping
              || slowServices.contains(next.service())
              || heldBack.contains(next.subscriptionId())) {
            heldBack.add(next.subscriptionId());
            push.results.add(PushResult.released(next.subscriptionId()));
          } else if (!start(push, next)) {
            break;
          }
        }
      }
    }

    private void slow(String service) {
      if (slowServices.add(service)) {
        logger.warn("A push service is slow; its other pushes wait for the next pass.");
      }
    }

    private Answer broken(Flight flight) {
      return Answer.of(flight, PushResult.failed(flight.device, "PROVIDER_ERROR"), slowAfter);
    }

    private boolean start(Push push, Send send) {
      long same = flights.stream().filter(on -> on.service.equals(send.service())).count();
      if (flights.size() >= parallel || same >= perService) {
        return false;
      }
      Flight flight = new Flight(push, send);
      flights.add(flight);
      push.onItsWay = true;
      try {
        flight.task =
            senders.submit(
                () -> {
                  Answer answer = null;
                  try {
                    answer = Answer.of(flight, send.attempt().get(), slowAfter);
                  } catch (RuntimeException failure) {
                    logger.warn("Sending a push broke off.", failure);
                  } finally {
                    answers.add(answer == null ? broken(flight) : answer);
                  }
                });
      } catch (RuntimeException | OutOfMemoryError failure) {
        // No thread for it: without an answer the pass would wait for ever.
        logger.warn("A push could not be started.", failure);
        take(broken(flight));
      }
      return true;
    }

    private void remove(Push push) {
      Deque<Push> lane = lanes.get(push.recipient);
      lane.remove(push);
      if (lane.isEmpty()) {
        lanes.remove(push.recipient);
      }
    }

    private void record(Push push) {
      try {
        push.record.accept(push.results);
      } catch (RuntimeException failure) {
        logger.warn("Recording a push result failed; it will be retried.", failure);
      }
    }

    /**
     * The app is stopping: nothing new goes out, what waits goes back unsent, and what is on its
     * way gets a moment to answer, so it's recorded and not sent again after the restart.
     */
    private void stop() {
      // Off while the results are written; on again for the job's own loops.
      Thread.interrupted();
      try {
        if (stopping) {
          fill();
          return;
        }
        stopping = true;
        fill();
        collect(STOP_GRACE);
        flights.forEach(flight -> flight.task.cancel(true));
        collect(STOP_GIVE_UP);
        // No answer even so: a failed attempt, recorded with what the person's other devices said.
        List.copyOf(flights).forEach(flight -> take(broken(flight)));
        fill();
      } finally {
        Thread.currentThread().interrupt();
      }
    }

    private void collect(Duration time) {
      long end = System.nanoTime() + time.toNanos();
      while (!flights.isEmpty()) {
        try {
          Answer answer = answers.poll(end - System.nanoTime(), TimeUnit.NANOSECONDS);
          if (answer == null) {
            return;
          }
          take(answer);
          fill();
        } catch (InterruptedException again) {
          return;
        }
      }
    }
  }
}
