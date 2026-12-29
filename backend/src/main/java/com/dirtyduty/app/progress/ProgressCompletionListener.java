package com.dirtyduty.app.progress;

import com.dirtyduty.app.config.AfterRelease;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Scores a completion once its transaction has committed, so scoring can never roll back or fail a
 * completion. Runs in the request thread (not async), so the points exist by the time the client
 * reads the response.
 *
 * <p>The new transaction is opened inside the try block, through a template rather than
 * {@code @Transactional} on this method: a failed statement leaves the Postgres transaction
 * aborted, and with the annotation the resulting commit error would be thrown by the proxy after
 * the catch, out to the request. Anything missed here is picked up by {@link ProgressReconciler}.
 */
@Component
public class ProgressCompletionListener {
  private static final Logger log = LoggerFactory.getLogger(ProgressCompletionListener.class);

  private final ProgressScoringService scoringService;
  private final BadgeService badgeService;
  private final QuestService questService;
  private final TransactionTemplate newTransaction;

  public ProgressCompletionListener(
      ProgressScoringService scoringService,
      BadgeService badgeService,
      QuestService questService,
      PlatformTransactionManager transactionManager) {
    this.scoringService = scoringService;
    this.badgeService = badgeService;
    this.questService = questService;
    this.newTransaction = new TransactionTemplate(transactionManager);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /**
   * After an undo commits, medals for everyone it touched, each in its own transaction, so the
   * rebuild never holds the household lock the undo took.
   */
  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onCompletionUndone(CompletionUndo.Undone event) {
    AfterRelease.run(
        () -> {
          for (java.util.UUID user : event.userIds()) {
            badgeService.reconcileQuietly(user, event.householdId());
          }
        });
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onChoreCompleted(ChoreCompletedEvent event) {
    AfterRelease.run(() -> score(event));
  }

  private void score(ChoreCompletedEvent event) {
    try {
      newTransaction.executeWithoutResult(
          status -> scoringService.scoreCompletion(event.completionId()));
    } catch (Exception exception) {
      // Never surfaces to the user; the reconciler retries within the hour.
      log.warn(
          "Progress scoring failed for completion {}: {}",
          event.completionId(),
          exception.getClass().getSimpleName());
      log.debug("Progress scoring failure for completion {}", event.completionId(), exception);
      return;
    }
    // Medals in their own transaction after the points have committed, so a failure here never
    // loses the points. Missed awards are made by the next moments request or the reconciler.
    try {
      newTransaction.executeWithoutResult(
          status -> badgeService.syncCredited(event.completionId()));
    } catch (Exception exception) {
      log.warn(
          "Medal awarding failed for completion {}: {}",
          event.completionId(),
          exception.getClass().getSimpleName());
      log.debug("Medal awarding failure for completion {}", event.completionId(), exception);
    }
    // Quests last, once the points they count are committed: the completer's and the chore's
    // assignees' (a takeover finishes their chore too), each in its own transactions.
    try {
      questService.afterCompletion(event.completionId());
    } catch (Exception exception) {
      log.warn(
          "Quest progress failed for completion {}: {}",
          event.completionId(),
          exception.getClass().getSimpleName());
      log.debug("Quest progress failure for completion {}", event.completionId(), exception);
    }
  }
}
