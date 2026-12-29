package com.dirtyduty.app.config;

import jakarta.persistence.EntityManagerFactory;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.transaction.autoconfigure.TransactionManagerCustomizers;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Work that follows a commit and needs a transaction of its own. Spring calls after-commit
 * listeners while the finished transaction still holds its connection, so each such caller needed a
 * second one from the pool: with as many of them at once as the pool has connections, all wait for
 * each other until they time out. Work handed to {@link #run} goes a moment later instead, once
 * that connection is back, still on the same thread and before the caller's method returns.
 */
@Configuration
public class AfterRelease {
  private static final Logger log = LoggerFactory.getLogger(AfterRelease.class);
  private static final ThreadLocal<List<Runnable>> WAITING = new ThreadLocal<>();

  /**
   * From an after-commit callback: runs {@code work} once the transaction has given its connection
   * back, in the order it was handed over. Without a transaction, at once.
   */
  public static void run(Runnable work) {
    if (!TransactionSynchronizationManager.isActualTransactionActive()) {
      work.run();
      return;
    }
    List<Runnable> waiting = WAITING.get();
    if (waiting == null) {
      waiting = new ArrayList<>();
      WAITING.set(waiting);
    }
    waiting.add(work);
  }

  @Bean
  PlatformTransactionManager transactionManager(
      EntityManagerFactory entityManagerFactory,
      ObjectProvider<TransactionManagerCustomizers> customizers) {
    JpaTransactionManager manager = new ReleasingTransactionManager(entityManagerFactory);
    customizers.ifAvailable(
        all -> all.customize((org.springframework.transaction.TransactionManager) manager));
    return manager;
  }

  private static final class ReleasingTransactionManager extends JpaTransactionManager {
    ReleasingTransactionManager(EntityManagerFactory entityManagerFactory) {
      super(entityManagerFactory);
    }

    @Override
    protected void doCleanupAfterCompletion(Object transaction) {
      super.doCleanupAfterCompletion(transaction);
      List<Runnable> waiting = WAITING.get();
      if (waiting != null) {
        WAITING.remove();
        waiting.forEach(ReleasingTransactionManager::runSafely);
      }
    }

    /** The work before it is committed and an outer transaction may be waiting to go on. */
    private static void runSafely(Runnable work) {
      try {
        work.run();
      } catch (Throwable failure) {
        log.error("Work after a commit failed.", failure);
      }
    }
  }
}
