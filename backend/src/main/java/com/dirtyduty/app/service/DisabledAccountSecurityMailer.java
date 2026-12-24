package com.dirtyduty.app.service;

import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.stereotype.Component;

/** Where no email is set up (local development), the change just isn't emailed about. */
@Component
@ConditionalOnExpression("!(" + SmtpAccountSecurityMailer.MAIL_CONFIGURED + ")")
public class DisabledAccountSecurityMailer implements AccountSecurityMailer {
  @Override
  public void send(AccountSecurityNotice notice) {}
}
