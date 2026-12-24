package com.dirtyduty.app.security;

import com.dirtyduty.app.exception.PasswordHashingBusyException;
import java.time.Duration;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Bounds how many passwords are hashed at once (each takes CPU time and about 19 MB). A request
 * waits briefly for its turn, then is told to try again. Re-entrant: work already holding a turn
 * hashes without taking another.
 *
 * <p>Take a turn before a database connection, never while holding one.
 */
@Component
public class PasswordHashingGate {
  private final Semaphore turns;
  private final Duration maxWait;
  private final ThreadLocal<Boolean> holding = new ThreadLocal<>();

  public PasswordHashingGate(
      @Value("${app.auth.password-hashing.max-concurrent:4}") int maxConcurrent,
      @Value("${app.auth.password-hashing.max-wait:3s}") Duration maxWait) {
    this.turns = new Semaphore(maxConcurrent, true);
    this.maxWait = maxWait;
  }

  int waitingForTests() {
    return turns.getQueueLength();
  }

  public <T> T run(Supplier<T> work) {
    if (holding.get() != null) return work.get();
    boolean taken;
    try {
      taken = turns.tryAcquire(maxWait.toMillis(), TimeUnit.MILLISECONDS);
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      taken = false;
    }
    if (!taken) throw new PasswordHashingBusyException();
    holding.set(Boolean.TRUE);
    try {
      return work.get();
    } finally {
      holding.remove();
      turns.release();
    }
  }
}
