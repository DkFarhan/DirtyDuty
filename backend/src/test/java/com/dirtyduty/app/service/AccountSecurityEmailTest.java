package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.regex.Pattern;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

class AccountSecurityEmailTest {
  private static final String HOME = "https://dirtyduty.test";

  @ParameterizedTest
  @EnumSource(AccountSecurityNotice.Kind.class)
  void saysWhatChangedAndLinksOnlyToTheAppsHome(AccountSecurityNotice.Kind kind) throws Exception {
    JavaMailSender sender = mock(JavaMailSender.class);
    MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
    when(sender.createMimeMessage()).thenReturn(message);

    new SmtpAccountSecurityMailer(sender, "hello@dirtyduty.test", "DirtyDuty", HOME + "/")
        .send(new AccountSecurityNotice("person@example.com", kind));

    verify(sender).send(message);
    message.saveChanges();
    assertThat(message.getAllRecipients()[0]).hasToString("person@example.com");
    assertThat(message.getSubject()).contains("DirtyDuty");
    ByteArrayOutputStream raw = new ByteArrayOutputStream();
    message.writeTo(raw);
    var links =
        Pattern.compile("https?://[^\\s\"<]+")
            .matcher(raw.toString(StandardCharsets.UTF_8))
            .results()
            .map(match -> match.group())
            .distinct();
    assertThat(links).containsExactly(HOME);
  }

  @ParameterizedTest
  @EnumSource(AccountSecurityNotice.Kind.class)
  void aFailedEmailIsSwallowed(AccountSecurityNotice.Kind kind) {
    AccountSecurityMailer mailer = mock(AccountSecurityMailer.class);
    doThrow(new MailSendException("smtp down")).when(mailer).send(any());
    assertThatCode(
            () ->
                new AccountSecurityEmailListener(mailer)
                    .send(new AccountSecurityNotice("person@example.com", kind)))
        .doesNotThrowAnyException();
  }
}
