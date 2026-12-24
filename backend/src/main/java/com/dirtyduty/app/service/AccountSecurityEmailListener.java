package com.dirtyduty.app.service;

import com.dirtyduty.app.config.AuthAsyncConfiguration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/** Emails about a committed account change. A failed email never affects the change. */
@Component
public class AccountSecurityEmailListener {
  private static final Logger logger = LoggerFactory.getLogger(AccountSecurityEmailListener.class);

  private final AccountSecurityMailer mailer;

  public AccountSecurityEmailListener(AccountSecurityMailer mailer) {
    this.mailer = mailer;
  }

  @Async(AuthAsyncConfiguration.ACCOUNT_NOTICES)
  @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
  public void send(AccountSecurityNotice notice) {
    try {
      mailer.send(notice);
    } catch (RuntimeException exception) {
      logger.warn("Account security email ({}) could not be delivered.", notice.kind());
    }
  }
}
