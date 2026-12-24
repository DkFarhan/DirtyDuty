package com.dirtyduty.app.service;

import jakarta.mail.MessagingException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.io.UnsupportedEncodingException;
import java.nio.charset.StandardCharsets;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

/**
 * Plain notices: what changed and what to do if it wasn't you. The only links are the app's home
 * and its public Privacy Policy, which has the support address.
 */
@Component
@ConditionalOnExpression(SmtpAccountSecurityMailer.MAIL_CONFIGURED)
public class SmtpAccountSecurityMailer implements AccountSecurityMailer {
  /** Either feature being on means SMTP is set up (AuthFeatureConfiguration checks it). */
  static final String MAIL_CONFIGURED =
      "${app.auth.password-reset.enabled:false}"
          + " or ${app.auth.email-verification.delivery-enabled:false}";

  private final JavaMailSender mailSender;
  private final String fromAddress;
  private final String fromName;
  private final String homeUrl;
  private final String privacyUrl;
  private final boolean resetByEmail;

  public SmtpAccountSecurityMailer(
      JavaMailSender mailSender,
      @Value("${MAIL_FROM_ADDRESS:}") String fromAddress,
      @Value("${MAIL_FROM_NAME:DirtyDuty}") String fromName,
      @Value("${app.base-url}") String appBaseUrl,
      @Value("${app.auth.password-reset.enabled:false}") boolean resetByEmail) {
    this.mailSender = mailSender;
    this.fromAddress = fromAddress;
    this.fromName = fromName;
    this.homeUrl = appBaseUrl.replaceAll("/+$", "");
    this.privacyUrl = homeUrl + "/privacy";
    this.resetByEmail = resetByEmail;
  }

  /** {@code ifNotYou} ends where the Privacy Policy and its link follow. */
  private record Copy(String subject, String happened, String ifNotYou) {}

  private Copy copy(AccountSecurityNotice.Kind kind) {
    // Only what this server offers someone who may be signed out.
    String support = "contact DirtyDuty support. The address is in the ";
    String ifNotYou =
        resetByEmail
            ? "If it wasn't, open DirtyDuty, choose Forgot password and set a new password right"
                + " away. Then "
                + support
            : "If it wasn't, " + support;
    return switch (kind) {
      case PASSWORD_CHANGED ->
          new Copy(
              "Your DirtyDuty password was changed",
              "The password for your DirtyDuty account was changed, and every device was signed"
                  + " out.",
              ifNotYou);
      case PASSWORD_RESET ->
          new Copy(
              "Your DirtyDuty password was reset",
              "A new password was set for your DirtyDuty account from an email we sent you, and"
                  + " every device was signed out.",
              ifNotYou);
      case GOOGLE_LINKED ->
          new Copy(
              "Google sign-in was added to your DirtyDuty account",
              "You can now sign in to your DirtyDuty account with Google as well as your"
                  + " password.",
              ifNotYou);
    };
  }

  @Override
  public void send(AccountSecurityNotice notice) {
    Copy copy = copy(notice.kind());
    String ifYou = "If this was you, there's nothing to do.";
    try {
      InternetAddress from =
          new InternetAddress(fromAddress, fromName, StandardCharsets.UTF_8.name());
      from.validate();
      MimeMessage message = mailSender.createMimeMessage();
      MimeMessageHelper helper =
          new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
      helper.setFrom(from);
      helper.setTo(notice.email());
      helper.setSubject(copy.subject());
      helper.setText(
          copy.happened()
              + "\n\n"
              + ifYou
              + " "
              + copy.ifNotYou()
              + "Privacy Policy: "
              + privacyUrl
              + "\n\n"
              + homeUrl,
          """
          <!doctype html><html><head><meta name="color-scheme" content="light dark">
          <style>:root{color-scheme:light dark}
          @media (prefers-color-scheme:dark){body{color:#e2e8f0!important}
          h1,a{color:#2dd4bf!important}}</style></head>
          <body style="font-family:Arial,sans-serif;color:#1e293b">
          <h1 style="color:#0f766e">DirtyDuty</h1>
          <p>%s</p>
          <p>%s %s<a href="%s" style="color:#0f766e">Privacy Policy</a>.</p>
          <p><a href="%s" style="color:#0f766e">Open DirtyDuty</a></p>
          </body></html>
          """
              .formatted(
                  HtmlUtils.htmlEscape(copy.happened()),
                  HtmlUtils.htmlEscape(ifYou),
                  HtmlUtils.htmlEscape(copy.ifNotYou()),
                  HtmlUtils.htmlEscape(privacyUrl),
                  HtmlUtils.htmlEscape(homeUrl)));
      mailSender.send(message);
    } catch (MessagingException | UnsupportedEncodingException exception) {
      throw new IllegalStateException("Account security email delivery failed.", exception);
    }
  }
}
