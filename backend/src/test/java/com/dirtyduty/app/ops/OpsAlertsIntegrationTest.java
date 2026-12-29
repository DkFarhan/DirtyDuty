package com.dirtyduty.app.ops;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.ops.OpsSignals.Event;
import com.dirtyduty.app.ops.OpsSignals.Job;
import com.dirtyduty.app.security.SecurityEvents;
import com.dirtyduty.app.service.BoardPostService;
import com.dirtyduty.app.service.ChoreRequestService;
import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;
import java.time.Instant;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.PlatformTransactionManager;

/** The settings bind, and the jobs and log points really report to the shared counts. */
@SpringBootTest
@DirtiesContext
class OpsAlertsIntegrationTest {
  @Autowired private OpsAlertSettings settings;
  @Autowired private NotificationScheduler scheduler;
  @MockitoSpyBean private BoardPostService boardPosts;

  private final OpsSignals signals = OpsSignals.shared();

  @Test
  void theDefaultsAreTheDocumentedOnes() {
    assertThat(settings).isEqualTo(new OpsAlertSettings("", 80, 90, 200, 100, 500, 500, 1000, 20));
  }

  @Test
  void aFinishedCleanupIsNotedAndAFailingOneIsNotedAndPassedOn() {
    Instant before = Instant.now().minusMillis(1);
    scheduler.cleanupOldNotifications();
    assertThat(signals.status(Job.NOTIFICATION_RETENTION).lastSuccess()).isAfter(before);

    int failures = signals.status(Job.NOTIFICATION_RETENTION).failures();
    doThrow(new IllegalStateException("retention")).when(boardPosts).runRetention(any());
    assertThatThrownBy(scheduler::cleanupOldNotifications)
        .isInstanceOf(IllegalStateException.class);
    assertThat(signals.status(Job.NOTIFICATION_RETENTION).failures()).isEqualTo(failures + 1);
  }

  @Test
  void aHouseholdWhoseRequestsCannotBeTidiedIsNotedAndTheRestGoOn() {
    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    when(jdbc.queryForList(anyString(), eq(UUID.class)))
        .thenReturn(List.of(UUID.randomUUID(), UUID.randomUUID()));
    PlatformTransactionManager transactions = mock(PlatformTransactionManager.class);
    when(transactions.getTransaction(any())).thenThrow(new IllegalStateException("database"));
    int failures = signals.status(Job.NOTIFICATIONS).failures();
    assertThat(new ChoreRequestService(jdbc, null, null, transactions, null).maintain()).isZero();
    assertThat(signals.status(Job.NOTIFICATIONS).failures()).isEqualTo(failures + 2);
  }

  @Test
  void securityLogLinesAreCounted() {
    long before = signals.lastHour(Event.LOGIN_FAILED);
    SecurityEvents.authenticationFailed();
    assertThat(signals.lastHour(Event.LOGIN_FAILED)).isGreaterThan(before);
  }

  @Test
  void theEmailIsPlainText() throws Exception {
    JavaMailSender sender = mock(JavaMailSender.class);
    when(sender.createMimeMessage())
        .thenReturn(new MimeMessage(Session.getInstance(new Properties())));
    @SuppressWarnings("unchecked")
    ObjectProvider<JavaMailSender> provider = mock(ObjectProvider.class);
    when(provider.getObject()).thenReturn(sender);
    new OpsAlertMailer(provider, "smtp.example.test", "noreply@example.test", "DirtyDuty")
        .send("owner@example.test", "Subject", "Text");
    ArgumentCaptor<MimeMessage> message = ArgumentCaptor.forClass(MimeMessage.class);
    verify(sender).send(message.capture());
    message.getValue().saveChanges();
    assertThat(message.getValue().getContentType()).startsWith("text/plain");
    assertThat(message.getValue().getContent()).isEqualTo("Text");
  }
}
