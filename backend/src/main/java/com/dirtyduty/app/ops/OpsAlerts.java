package com.dirtyduty.app.ops;

import com.dirtyduty.app.ops.OpsSignals.Event;
import com.dirtyduty.app.ops.OpsSignals.Job;
import com.dirtyduty.app.ops.OpsSignals.JobStatus;
import com.dirtyduty.app.service.RefusedAccountService;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Component;

/**
 * Emails the owner when the server needs a look: a full disk, unusual security counts, a scheduled
 * job that fails or stops finishing, or pushes that mostly fail. Reads a few numbers every five
 * minutes on a thread of its own ({@link OpsAlertScheduler}), and sends at most one email per kind
 * of alert every six hours (a restart may repeat one). The emails hold numbers and job names only,
 * never anything about a person beyond, for the age check, an account's id.
 */
@Component
@EnableConfigurationProperties(OpsAlertSettings.class)
public class OpsAlerts {
  private static final Logger log = LoggerFactory.getLogger(OpsAlerts.class);
  static final Duration COOL_DOWN = Duration.ofHours(6);

  /** After a mail failure, so a mail server that is down doesn't hold up every run. */
  static final Duration RETRY_AFTER = Duration.ofMinutes(30);

  /** How long a refusal is news: long enough to outlast a mail server or app that is down. */
  static final Duration REFUSAL_NEWS = Duration.ofDays(1);

  private static final DateTimeFormatter MINUTE =
      DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT);
  private static final ZoneId HALIFAX = ZoneId.of("America/Halifax");

  private final OpsSignals signals;
  private final OpsAlertSettings settings;
  private final OpsAlertMailer mailer;
  private final JdbcTemplate jdbc;
  private final Clock clock;
  private final Supplier<Disk> disk;
  private final List<String> recipients;
  private final Map<Job, Boolean> enabledJobs = new HashMap<>();
  private final Instant startedAt;

  /** Only touched in {@link #run()}. */
  private final Map<String, Instant> lastSent = new HashMap<>();

  /** Refusals already emailed about, by alert type, account and time: a second one is news. */
  private final Set<String> refusalsSent = new HashSet<>();

  private Instant mailPausedUntil = Instant.MIN;

  /** Space on the disk that holds this container, as {@code df} counts it. */
  record Disk(long used, long free) {
    /** Rounded up, like df: never shows less than is used. */
    int percentUsed() {
      long usable = used + free;
      return usable <= 0 ? 0 : (int) Math.ceil(used * 100.0 / usable);
    }
  }

  /** {@code sent} runs once the email is out. */
  private record Alert(
      String type, String what, String value, String threshold, String check, Runnable sent) {}

  @Autowired
  OpsAlerts(
      OpsAlertSettings settings,
      OpsAlertMailer mailer,
      JdbcTemplate jdbc,
      Clock clock,
      @Value("${app.insights.admin-emails:}") String adminEmails,
      @Value("${app.chores.generation.enabled:true}") boolean turnPlanning,
      @Value("${app.progress.reconcile.enabled:true}") boolean pointsCheck,
      @Value("${app.board.series.enabled:true}") boolean boardSeries,
      @Value("${app.progress.week-close.enabled:true}") boolean weekClose,
      @Value("${app.insights.rollup.enabled:true}") boolean rollup,
      @Value("${app.activity.retention.enabled:true}") boolean activityRetention,
      @Value("${app.sent-requests.retention.enabled:true}") boolean sentRequestRetention) {
    this(OpsSignals.shared(), settings, mailer, jdbc, clock, OpsAlerts::rootDisk, adminEmails);
    enabledJobs.put(Job.TURN_PLANNING, turnPlanning);
    enabledJobs.put(Job.POINTS_CHECK, pointsCheck);
    enabledJobs.put(Job.BOARD_SERIES, boardSeries);
    enabledJobs.put(Job.WEEK_CLOSE, weekClose);
    enabledJobs.put(Job.USAGE_ROLLUP, rollup);
    enabledJobs.put(Job.ACTIVITY_RETENTION, activityRetention);
    enabledJobs.put(Job.SENT_REQUEST_RETENTION, sentRequestRetention);
  }

  OpsAlerts(
      OpsSignals signals,
      OpsAlertSettings settings,
      OpsAlertMailer mailer,
      JdbcTemplate jdbc,
      Clock clock,
      Supplier<Disk> disk,
      String adminEmails) {
    this.signals = signals;
    this.settings = settings;
    this.mailer = mailer;
    this.jdbc = jdbc;
    this.clock = clock;
    this.disk = disk;
    this.startedAt = clock.instant();
    List<String> own = addresses(settings.emails());
    this.recipients = own.isEmpty() ? addresses(adminEmails) : own;
    log.info("Operational alerts are {}.", isOn() ? "on" : "off (no address or no mail server)");
  }

  /** Synchronized for a restart while the last email is still under way. */
  synchronized void run() {
    if (!isOn()) return;
    List<Alert> alerts = new ArrayList<>();
    collect("disk", () -> diskAlert(alerts));
    collect("security", () -> securityAlerts(alerts));
    collect("jobs", () -> jobAlerts(alerts));
    collect("push", () -> pushAlert(alerts));
    collect("age", () -> refusedAccountAlerts(alerts));
    for (Alert alert : alerts) {
      Instant now = clock.instant();
      if (now.isBefore(mailPausedUntil)) return;
      Instant last = lastSent.get(alert.type());
      if (last != null && now.isBefore(last.plus(COOL_DOWN))) continue;
      if (send(alert, now)) {
        lastSent.put(alert.type(), now);
        alert.sent().run();
      } else {
        mailPausedUntil = now.plus(RETRY_AFTER);
      }
    }
  }

  boolean isOn() {
    return !recipients.isEmpty() && mailer.isConfigured();
  }

  /** One check that can't be read never stops the others. */
  private static void collect(String name, Runnable check) {
    try {
      check.run();
    } catch (RuntimeException exception) {
      log.warn("Alert check {} failed: {}", name, exception.getClass().getSimpleName());
    }
  }

  private void diskAlert(List<Alert> alerts) {
    Disk now = disk.get();
    int percent = now.percentUsed();
    if (percent < settings.diskPercent()) return;
    boolean critical = percent >= settings.diskCriticalPercent();
    alerts.add(
        new Alert(
            critical ? "disk-critical" : "disk",
            critical ? "The server disk is almost full." : "The server disk is filling up.",
            "%d%% used, %s free. Database: %s."
                .formatted(percent, size(now.free()), databaseSize()),
            (critical ? settings.diskCriticalPercent() : settings.diskPercent()) + "% used",
            "df -h, docker system df, and the sizes of the logs and of old backups on the server.",
            // The lower alert says nothing new for a while after this one.
            () -> lastSent.put("disk", clock.instant())));
  }

  private String databaseSize() {
    try {
      Long bytes = jdbc.queryForObject("SELECT pg_database_size(current_database())", Long.class);
      return bytes == null ? "unknown" : size(bytes);
    } catch (RuntimeException exception) {
      return "unknown";
    }
  }

  private void securityAlerts(List<Alert> alerts) {
    String logs = "The backend log, lines with security.events, around this time.";
    countAlert(alerts, Event.LOGIN_FAILED, settings.loginFailures(), "wrong passwords", logs);
    countAlert(
        alerts, Event.LOGIN_THROTTLED, settings.loginThrottles(), "sign-ins held back", logs);
    countAlert(
        alerts, Event.RATE_LIMITED, settings.rateLimited(), "requests over a rate limit", logs);
    countAlert(alerts, Event.ACCESS_DENIED, settings.accessDenied(), "requests refused", logs);
    countAlert(
        alerts,
        Event.CSP_REPORT,
        settings.cspReports(),
        "content security policy reports",
        "Insights, content security policy section: which page and which rule.");
  }

  private void countAlert(
      List<Alert> alerts, Event event, long threshold, String what, String check) {
    long count = signals.lastHour(event);
    if (count < threshold) return;
    alerts.add(
        new Alert(
            event.name(),
            "Unusually many " + what + ".",
            count + " in the last hour",
            threshold + " an hour",
            check,
            () -> {}));
  }

  private void jobAlerts(List<Alert> alerts) {
    Instant now = clock.instant();
    Map<Job, Integer> failed = new EnumMap<>(Job.class);
    List<String> failures = new ArrayList<>();
    List<String> overdue = new ArrayList<>();
    for (Job job : Job.values()) {
      if (!enabledJobs.getOrDefault(job, true)) continue;
      JobStatus status = signals.status(job);
      if (status.failures() > 0) {
        failed.put(job, status.failures());
        failures.add(
            "%s: %d (last: %s)".formatted(job.label, status.failures(), status.lastError()));
      }
      Instant since = status.lastSuccess() == null ? startedAt : status.lastSuccess();
      if (now.isAfter(since.plus(job.window))) {
        overdue.add(
            "%s: %s %s UTC, limit %s"
                .formatted(
                    job.label,
                    status.lastSuccess() == null ? "not since the start at" : "last finished",
                    MINUTE.format(since.atOffset(ZoneOffset.UTC)),
                    hours(job.window)));
      }
    }
    if (!failed.isEmpty()) {
      alerts.add(
          new Alert(
              "job-failed",
              "A scheduled job failed.",
              "failures since the last alert: " + String.join("; ", failures),
              "1 failure",
              "The backend log for this job around this time.",
              () -> failed.forEach(signals::failuresReported)));
    }
    if (!overdue.isEmpty()) {
      alerts.add(
          new Alert(
              "job-overdue",
              "A scheduled job hasn't finished when it should have.",
              String.join("; ", overdue),
              "the limit after each job",
              "The backend log for this job, and that the database answers.",
              () -> {}));
    }
  }

  private void pushAlert(List<Alert> alerts) {
    long failed = signals.lastHour(Event.PUSH_FAILED);
    long all = failed + signals.lastHour(Event.PUSH_SENT);
    if (all < settings.pushMinimum() || failed * 2 <= all) return;
    alerts.add(
        new Alert(
            "push",
            "Most push notifications are failing.",
            "%d of %d failed in the last hour".formatted(failed, all),
            "more than half, from " + settings.pushMinimum() + " sends",
            "The backend log for Web Push, and the WEB_PUSH_ settings.",
            () -> {}));
  }

  /**
   * Accounts the age check locked, read from the table so a restart loses none (it may repeat one):
   * each once when refused, and once more, 7 days before the 30 days end, if it owns a household,
   * since those are never deleted automatically.
   */
  private void refusedAccountAlerts(List<Alert> alerts) {
    OffsetDateTime now = OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    refusedAccountAlert(
        alerts,
        "age-refused",
        "An existing account was refused by the age check and is locked.",
        "each refusal",
        "It is deleted after 30 days unless it owns a household. Undo a mistake before then.",
        jdbc.query(
            """
            SELECT id, age_refused_at FROM users
            WHERE account_status='ACTIVE' AND age_refused_at > ? ORDER BY age_refused_at, id
            """,
            REFUSAL,
            now.minus(REFUSAL_NEWS)));
    refusedAccountAlert(
        alerts,
        "age-refused-owner",
        "A refused account still owns a household and won't be deleted automatically.",
        "7 days before the 30 days end",
        "Whether the household was transferred or should be deleted, then the account.",
        jdbc.query(
            """
            SELECT u.id, u.age_refused_at FROM users u
            WHERE u.account_status='ACTIVE' AND u.age_refused_at <= ? AND u.age_refused_at > ?
              AND EXISTS (SELECT 1 FROM household_memberships m
                          WHERE m.user_id=u.id AND m.status='ACTIVE' AND m.role='OWNER')
            ORDER BY u.age_refused_at, u.id
            """,
            REFUSAL,
            now.minus(RefusedAccountService.KEPT.minusDays(7)),
            now.minus(RefusedAccountService.KEPT)));
  }

  record Refusal(UUID account, Instant at) {}

  private static final RowMapper<Refusal> REFUSAL =
      (rs, row) ->
          new Refusal(
              rs.getObject("id", UUID.class),
              rs.getObject("age_refused_at", OffsetDateTime.class).toInstant());

  private void refusedAccountAlert(
      List<Alert> alerts,
      String type,
      String what,
      String threshold,
      String check,
      List<Refusal> refusals) {
    List<Refusal> news =
        refusals.stream().filter(refusal -> !refusalsSent.contains(type + ":" + refusal)).toList();
    if (news.isEmpty()) return;
    alerts.add(
        new Alert(
            type,
            what,
            "account "
                + news.stream()
                    .map(refusal -> refusal.account().toString())
                    .collect(Collectors.joining(", ")),
            threshold,
            check,
            () -> news.forEach(refusal -> refusalsSent.add(type + ":" + refusal))));
  }

  /** True once at least one address got it. Never throws. */
  private boolean send(Alert alert, Instant now) {
    String text =
        """
        What: %s
        When: %s UTC (%s America/Halifax)
        Now: %s
        Alert from: %s
        What to check: %s

        You get at most one email for each kind of alert every %d hours.
        """
            .formatted(
                alert.what(),
                MINUTE.format(now.atOffset(ZoneOffset.UTC)),
                MINUTE.format(now.atZone(HALIFAX)),
                alert.value(),
                alert.threshold(),
                alert.check(),
                COOL_DOWN.toHours());
    boolean sent = false;
    for (String recipient : recipients) {
      try {
        mailer.send(recipient, "DirtyDuty alert: " + alert.what(), text);
        sent = true;
      } catch (RuntimeException exception) {
        log.warn(
            "Alert email {} could not be sent: {}",
            alert.type(),
            exception.getClass().getSimpleName());
      }
    }
    if (sent) log.info("Alert email sent: {}", alert.type());
    return sent;
  }

  private static Disk rootDisk() {
    try {
      FileStore store = Files.getFileStore(Path.of("/"));
      return new Disk(store.getTotalSpace() - store.getUnallocatedSpace(), store.getUsableSpace());
    } catch (IOException exception) {
      throw new UncheckedIOException(exception);
    }
  }

  private static List<String> addresses(String value) {
    return Arrays.stream(value == null ? new String[0] : value.split(","))
        .map(String::trim)
        .filter(address -> !address.isEmpty())
        .distinct()
        .toList();
  }

  private static String size(long bytes) {
    return bytes >= 1L << 30
        ? String.format(Locale.ROOT, "%.1f GB", bytes / (double) (1L << 30))
        : String.format(Locale.ROOT, "%d MB", bytes >> 20);
  }

  private static String hours(Duration duration) {
    return duration.toHours() > 0 ? duration.toHours() + " h" : duration.toMinutes() + " min";
  }
}
