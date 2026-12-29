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
 * After a thanks commits: the Thanks medals for both people, the sender's quests, then the
 * recipient's daily push, each in its own transaction so neither can fail or roll back the thanks
 * (same shape as {@link ProgressCompletionListener}). A missed medal is awarded by the next moments
 * request; a missed push only loses that day's notification.
 *
 * <p>The two medal syncs are separate transactions, sender first: one transaction holding both
 * users' award keys could deadlock with a thanks sent the other way at the same moment.
 */
@Component
public class ProgressThanksListener {
  private static final Logger log = LoggerFactory.getLogger(ProgressThanksListener.class);

  private final BadgeService badgeService;
  private final ThanksPushService pushService;
  private final QuestService questService;
  private final TransactionTemplate newTransaction;

  public ProgressThanksListener(
      BadgeService badgeService,
      ThanksPushService pushService,
      QuestService questService,
      PlatformTransactionManager transactionManager) {
    this.badgeService = badgeService;
    this.pushService = pushService;
    this.questService = questService;
    this.newTransaction = new TransactionTemplate(transactionManager);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void onThanksSent(ThanksService.ThanksSentEvent event) {
    AfterRelease.run(() -> followUp(event));
  }

  private void followUp(ThanksService.ThanksSentEvent event) {
    badgeService.syncQuietly(event.senderId());
    badgeService.syncQuietly(event.recipientId());
    // The sender's Spread the thanks quest (own transaction; failure only logged).
    questService.settleQuietly(event.householdId(), event.senderId());
    try {
      newTransaction.executeWithoutResult(status -> pushService.scheduleFor(event.thanksId()));
    } catch (Exception exception) {
      log.warn("Thanks push scheduling failed: {}", exception.getClass().getSimpleName());
      log.debug("Thanks push scheduling failure for {}", event.thanksId(), exception);
    }
  }
}
