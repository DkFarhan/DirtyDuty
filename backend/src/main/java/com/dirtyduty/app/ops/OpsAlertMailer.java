package com.dirtyduty.app.ops;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;

/** Sends one plain-text alert through the app's SMTP server. */
@Component
class OpsAlertMailer {
  private final ObjectProvider<JavaMailSender> mailSender;
  private final String host;
  private final String fromAddress;
  private final String fromName;

  OpsAlertMailer(
      ObjectProvider<JavaMailSender> mailSender,
      @Value("${spring.mail.host:}") String host,
      @Value("${MAIL_FROM_ADDRESS:}") String fromAddress,
      @Value("${MAIL_FROM_NAME:DirtyDuty}") String fromName) {
    this.mailSender = mailSender;
    this.host = host;
    this.fromAddress = fromAddress;
    this.fromName = fromName;
  }

  boolean isConfigured() {
    return !host.isBlank() && !fromAddress.isBlank() && mailSender.getIfAvailable() != null;
  }

  void send(String to, String subject, String text) {
    try {
      JavaMailSender sender = mailSender.getObject();
      InternetAddress from =
          new InternetAddress(fromAddress, fromName, StandardCharsets.UTF_8.name());
      from.validate();
      MimeMessage message = sender.createMimeMessage();
      MimeMessageHelper helper =
          new MimeMessageHelper(message, false, StandardCharsets.UTF_8.name());
      helper.setFrom(from);
      helper.setTo(to);
      helper.setSubject(subject);
      helper.setText(text, false);
      sender.send(message);
    } catch (MessagingException | UnsupportedEncodingException exception) {
      throw new IllegalStateException("Alert delivery failed.", exception);
    }
  }
}
