package com.dirtyduty.app.service;

import com.dirtyduty.app.ops.OpsSignals;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The nightly account clean-up: expired codes and abandoned email sign-ups, abandoned Google
 * sign-ups, and accounts refused by the age check 30 days ago. One stage failing doesn't stop the
 * others, but the run then counts as failed.
 */
@Component
public class AccountCleanupJob {
  private static final Logger log = LoggerFactory.getLogger(AccountCleanupJob.class);

  private final EmailVerificationService emailVerification;
  private final UnfinishedAccountService unfinishedAccounts;
  private final RefusedAccountService refusedAccounts;

  public AccountCleanupJob(
      EmailVerificationService emailVerification,
      UnfinishedAccountService unfinishedAccounts,
      RefusedAccountService refusedAccounts) {
    this.emailVerification = emailVerification;
    this.unfinishedAccounts = unfinishedAccounts;
    this.refusedAccounts = refusedAccounts;
  }

  @Scheduled(cron = "${app.auth.email-verification.cleanup-cron:0 20 3 * * *}")
  public void run() {
    OpsSignals.shared().track(OpsSignals.Job.ACCOUNT_RETENTION, this::cleanUp);
  }

  private void cleanUp() {
    RuntimeException failure = null;
    failure = stage(emailVerification::cleanupExpiredCodesAndAbandonedRegistrations, failure);
    failure = stage(unfinishedAccounts::deleteAbandoned, failure);
    failure = stage(refusedAccounts::deleteDue, failure);
    if (failure != null) throw failure;
  }

  private static RuntimeException stage(Runnable work, RuntimeException earlier) {
    try {
      work.run();
      return earlier;
    } catch (RuntimeException exception) {
      log.warn("Account clean-up stage failed: {}", exception.getClass().getSimpleName());
      return earlier == null ? exception : earlier;
    }
  }
}
