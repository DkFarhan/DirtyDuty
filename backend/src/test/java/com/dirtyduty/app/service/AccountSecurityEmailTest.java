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
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;

class AccountSecurityEmailTest {
  private static final String HOME = "https://dirtyduty.test";

  @ParameterizedTest
  @CsvSource({
    "PASSWORD_CHANGED,true",
    "PASSWORD_RESET,true",
    "GOOGLE_LINKED,true",
    "PASSWORD_CHANGED,false",
    "GOOGLE_LINKED,false"
  })
  void saysWhatChangedAndLinksOnlyToTheAppsHomeAndPrivacyPolicy(
      AccountSecurityNotice.Kind kind, boolean resetByEmail) throws Exception {
    JavaMailSender sender = mock(JavaMailSender.class);
    MimeMessage message = new MimeMessage(Session.getInstance(new Properties()));
    when(sender.createMimeMessage()).thenReturn(message);

    new SmtpAccountSecurityMailer(
            sender, "hello@dirtyduty.test", "DirtyDuty", HOME + "/", resetByEmail)
        .send(new AccountSecurityNotice("person@example.com", kind));

    verify(sender).send(message);
    message.saveChanges();
    assertThat(message.getAllRecipients()[0]).hasToString("person@example.com");
    assertThat(message.getSubject()).contains("DirtyDuty");
    ByteArrayOutputStream raw = new ByteArrayOutputStream();
    message.writeTo(raw);
    String body = raw.toString(StandardCharsets.UTF_8);
    var links =
        Pattern.compile("https?://[^\\s\"<]+")
            .matcher(body)
            .results()
            .map(match -> match.group())
            .distinct();
    assertThat(links).containsExactlyInAnyOrder(HOME, HOME + "/privacy");
    // Once in the text body, once as a link in the HTML one.
    assertThat(body)
        .contains("The address is in the Privacy Policy: " + HOME + "/privacy")
        .containsPattern("<a href=\"" + HOME + "/privacy\"[^>]*>Privacy Policy</a>");
    // Forgot password is only mentioned where it sends an email.
    assertThat(body.contains("Forgot password")).isEqualTo(resetByEmail);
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
