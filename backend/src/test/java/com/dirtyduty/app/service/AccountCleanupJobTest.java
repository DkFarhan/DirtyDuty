package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;

class AccountCleanupJobTest {
  @Test
  void aFailingStageLeavesTheOthersToRunAndFailsTheRun() {
    EmailVerificationService email = mock(EmailVerificationService.class);
    UnfinishedAccountService unfinished = mock(UnfinishedAccountService.class);
    RefusedAccountService refused = mock(RefusedAccountService.class);
    doThrow(new IllegalStateException("first"))
        .when(email)
        .cleanupExpiredCodesAndAbandonedRegistrations();
    when(unfinished.deleteAbandoned()).thenThrow(new IllegalStateException("second"));

    assertThatThrownBy(new AccountCleanupJob(email, unfinished, refused)::run).hasMessage("first");

    verify(refused).deleteDue();
  }
}
