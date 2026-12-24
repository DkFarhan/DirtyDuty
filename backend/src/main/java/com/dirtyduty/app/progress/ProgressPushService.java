package com.dirtyduty.app.progress;

import com.dirtyduty.app.notification.NotificationEvent;
import com.dirtyduty.app.notification.NotificationEventService;
import com.dirtyduty.app.ops.OpsSignals;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Progress's two opt-in pushes, both off until the person switches them on in notification
 * settings, and never while the household has Progress off.
 *
 * <ul>
 *   <li>The Monday recap: once a household's latest week has closed ({@link WeekCloseService},
 *       Monday 12:00 household time, or a catch-up run soon after), one push per person who had
 *       counted chores or points that week, from the stored weekly result (the numbers the recap
 *       stories show). Swept every 15 minutes for a while after the close, so a restart or a
 *       failure in between only delays it. History closed in a backfill gets none.
 *   <li>Streak at risk: from Saturday 18:00 household time until the week closes, one push per
 *       person whose streak would break if the week closed now, by {@link
 *       WeekRules#choresLeftToKeepStreak} (the Home banner's rule).
 * </ul>
 *
 * Both run from {@link WeekCloseScheduler} every 15 minutes, after the close and outside its lock
 * (a push's network calls never hold it up); the send row, not the lock, keeps them to once.
 *
 * <p>Each goes through the notification engine (preferences, quiet hours, cooldowns and delivery as
 * usual), so it also has an in-app entry. A {@code progress_push_sends} row per household, person,
 * week and kind keeps each to once a week; its id is the notification's reference. When a held or
 * retried push is about to go, the scheduler and the quiet-hours release ask {@link #compose}
 * again: a streak that is no longer at risk (or Progress switched off) cancels it.
 */
@Service
public class ProgressPushService {
  private static final Logger log = LoggerFactory.getLogger(ProgressPushService.class);

  public static final String RECAP_TYPE = "PROGRESS_WEEKLY_RECAP";
  public static final String STREAK_RISK_TYPE = "PROGRESS_STREAK_RISK";
  public static final String REFERENCE_TYPE = "PROGRESS_PUSH";
  static final String RECAP_KIND = "WEEKLY_RECAP";
  static final String STREAK_RISK_KIND = "STREAK_RISK";
  static final String CATEGORY = "PROGRESS";

  /** Saturday 18:00 household time of the week: when the streak-at-risk push can go. */
  static final LocalTime STREAK_RISK_AT = LocalTime.of(18, 0);

  /** A recap held (quiet hours) or retried this long after it was made is dropped. */
  static final Duration RECAP_EXPIRES = Duration.ofDays(4);

  private static final Duration KEEP = Duration.ofDays(60);

  private final JdbcTemplate jdbc;
  private final NotificationEventService notifications;
  private final WeekSnapshotReader weekSnapshots;
  private final TransactionTemplate newTransaction;
  private final TransactionTemplate reads;
  private final Clock clock;

  /**
   * A close this long after Monday noon (a catch-up after an outage) still sends its recap; later,
   * none. 48 hours by default.
   */
  private final Duration recapFresh;

  /**
   * Each sweep stops taking households once it has sent this many in a run: the pushes go out on
   * the shared scheduler thread, so a Monday-noon or Saturday-evening burst is spread over runs
   * (the send rows and the freshness window let the next run pick up the rest). 200 by default.
   */
  private final int maxPerRun;

  public ProgressPushService(
      JdbcTemplate jdbc,
      NotificationEventService notifications,
      WeekSnapshotReader weekSnapshots,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.progress.pushes.recap-fresh-hours:48}") long recapFreshHours,
      @Value("${app.progress.pushes.max-per-run:200}") int maxPerRun) {
    this.jdbc = jdbc;
    this.notifications = notifications;
    this.weekSnapshots = weekSnapshots;
    this.newTransaction = new TransactionTemplate(transactionManager);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.reads = new TransactionTemplate(transactionManager);
    this.reads.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.reads.setReadOnly(true);
    this.clock = clock;
    this.recapFresh = Duration.ofHours(Math.max(1, recapFreshHours));
    this.maxPerRun = Math.max(1, maxPerRun);
  }

  /** The push's text at send time. */
  public record Composed(String title, String message) {}

  // ---- Monday recap ----------------------------------------------------------------------------

  /**
   * Every Progress household whose latest closed week is closed and still fresh: its recaps not
   * sent yet. Returns how many were sent.
   */
  public int sendRecaps() {
    Instant now = clock.instant();
    int sent = 0;
    for (Map<String, Object> household :
        jdbc.queryForList(
            """
                SELECT h.id, h.timezone, p.last_closed_week FROM households h
                JOIN household_progress p ON p.household_id=h.id
                WHERE h.progress_enabled=TRUE ORDER BY h.id
                """)) {
      if (sent >= maxPerRun) {
        break;
      }
      UUID householdId = (UUID) household.get("id");
      ZoneId zone = ProgressScoringService.zone((String) household.get("timezone"));
      LocalDate week = ProgressWeeks.latestClosedWeek(now, zone);
      if (!week.equals(localDate(household.get("last_closed_week")))
          || now.isAfter(ProgressWeeks.closesAt(week, zone).plus(recapFresh))) {
        continue;
      }
      try {
        sent += recapAfterClose(householdId, week, maxPerRun - sent);
      } catch (RuntimeException exception) {
        log.warn(
            "Monday recap pushes failed for household {}: {}",
            householdId,
            exception.getClass().getSimpleName());
        log.debug("Monday recap push failure for household {}", householdId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
      }
    }
    return sent;
  }

  /**
   * After {@code week}'s close has committed: one recap per opted-in active member who had counted
   * chores or points that week, wasn't away all of it and hasn't had it yet. Only for the latest
   * closed week, and only within {@link #recapFresh} of its close. Each person in their own short
   * transaction; a failure is logged and the others still go. Returns how many were sent.
   */
  public int recapAfterClose(UUID householdId, LocalDate week) {
    return recapAfterClose(householdId, week, maxPerRun);
  }

  /** As above, sending at most {@code limit}; the rest stay for the next run. */
  private int recapAfterClose(UUID householdId, LocalDate week, int limit) {
    Instant now = clock.instant();
    List<Map<String, Object>> households =
        jdbc.queryForList(
            "SELECT name, timezone, progress_enabled FROM households WHERE id=?", householdId);
    if (households.isEmpty()
        || !Boolean.TRUE.equals(households.getFirst().get("progress_enabled"))) {
      return 0;
    }
    ZoneId zone = ProgressScoringService.zone((String) households.getFirst().get("timezone"));
    Instant closesAt = ProgressWeeks.closesAt(week, zone);
    if (!week.equals(ProgressWeeks.latestClosedWeek(now, zone))
        || now.isAfter(closesAt.plus(recapFresh))) {
      return 0;
    }
    String householdName = (String) households.getFirst().get("name");
    List<Map<String, Object>> results =
        jdbc.queryForList(
            """
                SELECT * FROM (
                SELECT r.user_id, r.counted, r.done, r.points, r.rank,
                       COUNT(*) OVER () AS ranked,
                       COALESCE(p.weekly_recap_push_enabled, FALSE) AS opted_in,
                       EXISTS (SELECT 1 FROM progress_push_sends s
                               WHERE s.household_id=r.household_id AND s.user_id=r.user_id
                                 AND s.week_start=r.week_start AND s.kind=?) AS sent,
                       EXISTS (SELECT 1 FROM household_memberships m
                               WHERE m.household_id=r.household_id AND m.user_id=r.user_id
                                 AND m.status='ACTIVE') AS active,
                       NOT EXISTS (
                           SELECT 1 FROM generate_series(?::date, ?::date, interval '1 day') d
                           WHERE NOT EXISTS (
                               SELECT 1 FROM member_away_periods ap
                               WHERE ap.household_id=r.household_id AND ap.user_id=r.user_id
                                 AND ap.starts_on<=d::date AND ap.ends_on>=d::date)
                       ) AS away_all_week
                FROM weekly_results r
                LEFT JOIN notification_preferences p ON p.user_id=r.user_id
                WHERE r.household_id=? AND r.week_start=?
                ) week WHERE opted_in AND NOT sent
                ORDER BY rank
                """,
            RECAP_KIND,
            week,
            week.plusDays(6),
            householdId,
            week);
    int sent = 0;
    for (Map<String, Object> row : results) {
      if (sent >= limit) {
        break;
      }
      int ranked = number(row.get("ranked"));
      int counted = number(row.get("counted"));
      int points = number(row.get("points"));
      if (!Boolean.TRUE.equals(row.get("opted_in"))
          || !Boolean.TRUE.equals(row.get("active"))
          || Boolean.TRUE.equals(row.get("away_all_week"))
          || (counted == 0 && points == 0)) {
        continue;
      }
      UUID userId = (UUID) row.get("user_id");
      Composed text =
          recapText(
              householdName,
              points,
              ranked < 2 ? null : number(row.get("rank")),
              ranked,
              number(row.get("done")),
              counted);
      try {
        Boolean published =
            newTransaction.execute(
                status ->
                    take(householdId, userId, week, RECAP_KIND)
                        .map(
                            sendId -> {
                              if (publish(
                                  RECAP_TYPE,
                                  householdId,
                                  userId,
                                  sendId,
                                  text,
                                  now.plus(RECAP_EXPIRES))) {
                                return true;
                              }
                              // Switched off (or left) meanwhile: give the week back.
                              status.setRollbackOnly();
                              return false;
                            })
                        .orElse(false));
        if (Boolean.TRUE.equals(published)) {
          sent++;
        }
      } catch (RuntimeException exception) {
        log.warn(
            "Monday recap push failed for household {}: {}",
            householdId,
            exception.getClass().getSimpleName());
        log.debug("Monday recap push failure for household {}", householdId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
      }
    }
    return sent;
  }

  /**
   * "Your week in The Flat" / "140 points · #2 of 4 · 6 of 7 chores done." A solo home (or a week
   * only one person was ranked in) has no place; a week with no counted chores no chore count.
   * Package-private for tests.
   */
  static Composed recapText(
      String householdName, int points, Integer rank, int ranked, int done, int counted) {
    StringBuilder message = new StringBuilder();
    message.append(points).append(points == 1 ? " point" : " points");
    if (rank != null) {
      message.append(" · #").append(rank).append(" of ").append(ranked);
    }
    if (counted > 0) {
      message
          .append(" · ")
          .append(done)
          .append(" of ")
          .append(counted)
          .append(counted == 1 ? " chore done" : " chores done");
    }
    return new Composed("Your week in " + householdName, message.append('.').toString());
  }

  // ---- Streak at risk --------------------------------------------------------------------------

  /**
   * Every household with Progress on whose week is between Saturday 18:00 and its close: the
   * opted-in members at risk get their push (once a week). Reads without locks; each push is its
   * own short transaction that checks the rule again. Old send rows are trimmed. Returns how many
   * were sent.
   */
  public int sendStreakRisks() {
    Instant now = clock.instant();
    trimOldSends(now);
    int sent = 0;
    List<Map<String, Object>> households =
        jdbc.queryForList(
            """
                SELECT h.id, h.timezone, p.last_closed_week FROM households h
                JOIN household_progress p ON p.household_id=h.id
                WHERE h.progress_enabled=TRUE ORDER BY h.id
                """);
    for (Map<String, Object> household : households) {
      if (sent >= maxPerRun) {
        break;
      }
      UUID householdId = (UUID) household.get("id");
      ZoneId zone = ProgressScoringService.zone((String) household.get("timezone"));
      LocalDate week = ProgressWeeks.openWeek(now, zone);
      // Last week's close still to run: the stored streaks are out of date, so wait for it.
      if (now.isBefore(streakRiskOpensAt(week, zone))
          || !now.isBefore(ProgressWeeks.closesAt(week, zone))
          || !week.minusWeeks(1).equals(localDate(household.get("last_closed_week")))) {
        continue;
      }
      try {
        sent += sendStreakRisks(householdId, zone, week, maxPerRun - sent);
      } catch (RuntimeException exception) {
        log.warn(
            "Streak-at-risk pushes failed for household {}: {}",
            householdId,
            exception.getClass().getSimpleName());
        log.debug("Streak-at-risk push failure for household {}", householdId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
      }
    }
    return sent;
  }

  /** Saturday 18:00 household time of the week. */
  static Instant streakRiskOpensAt(LocalDate week, ZoneId zone) {
    return week.plusDays(5).atTime(STREAK_RISK_AT).atZone(zone).toInstant();
  }

  private int sendStreakRisks(UUID householdId, ZoneId zone, LocalDate week, int limit) {
    Instant now = clock.instant();
    // Opted in and not sent yet first (usually nobody: it's off by default), so most households
    // never need the live week read. Each candidate is checked again in its own transaction.
    List<UUID> optedIn =
        jdbc.queryForList(
            """
                SELECT m.user_id FROM household_memberships m
                JOIN notification_preferences p ON p.user_id=m.user_id
                WHERE m.household_id=? AND m.status='ACTIVE'
                  AND p.streak_risk_push_enabled=TRUE
                  AND NOT EXISTS (
                      SELECT 1 FROM progress_push_sends s
                      WHERE s.household_id=m.household_id AND s.user_id=m.user_id
                        AND s.week_start=? AND s.kind=?)
                ORDER BY m.user_id
                """,
            UUID.class,
            householdId,
            week,
            STREAK_RISK_KIND);
    if (optedIn.isEmpty()) {
      return 0;
    }
    Map<UUID, Risk> risks = reads.execute(status -> risks(householdId, zone, week, now));
    int sent = 0;
    for (UUID userId : optedIn) {
      if (sent >= limit) {
        break;
      }
      if (risks == null || !risks.containsKey(userId)) {
        continue;
      }
      try {
        Boolean published =
            newTransaction.execute(
                status -> {
                  // A fresh clock, so a chore finished since the household's snapshot counts; and
                  // nothing once the week has closed meanwhile (a long run across Monday noon).
                  Instant at = clock.instant();
                  if (!at.isBefore(ProgressWeeks.closesAt(week, zone))) {
                    return false;
                  }
                  Optional<UUID> sendId = take(householdId, userId, week, STREAK_RISK_KIND);
                  if (sendId.isEmpty()) {
                    return false;
                  }
                  Optional<Composed> text = streakRiskText(householdId, userId, zone, week, at);
                  // Done meanwhile, or switched off: nothing goes, and the week stays open.
                  if (text.isEmpty()
                      || !publish(
                          STREAK_RISK_TYPE,
                          householdId,
                          userId,
                          sendId.get(),
                          text.get(),
                          ProgressWeeks.closesAt(week, zone))) {
                    status.setRollbackOnly();
                    return false;
                  }
                  return true;
                });
        if (Boolean.TRUE.equals(published)) {
          sent++;
        }
      } catch (RuntimeException exception) {
        // One person's failure never holds up the rest of the household.
        log.warn(
            "Streak-at-risk push failed for household {}: {}",
            householdId,
            exception.getClass().getSimpleName());
        log.debug("Streak-at-risk push failure for household {}", householdId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
      }
    }
    return sent;
  }

  /** A member at risk: their streak and the chores left. */
  private record Risk(int streak, int left) {}

  /**
   * Active members of the household whose streak is at risk in {@code week} now, by {@link
   * WeekRules#choresLeftToKeepStreak} on the live week (as /me reads it for the banner) and their
   * stored streak and shields; members away today are left out.
   */
  private Map<UUID, Risk> risks(UUID householdId, ZoneId zone, LocalDate week, Instant now) {
    WeekSnapshotReader.Snapshot snapshot = weekSnapshots.readLive(householdId, zone, week, now);
    LocalDate today = now.atZone(zone).toLocalDate();
    Map<UUID, Risk> risks = new LinkedHashMap<>();
    jdbc.query(
        """
            SELECT mp.user_id, mp.current_streak, mp.shields
            FROM member_progress mp
            JOIN household_memberships m ON m.household_id=mp.household_id
                AND m.user_id=mp.user_id AND m.status='ACTIVE'
            WHERE mp.household_id=?
              AND NOT EXISTS (SELECT 1 FROM member_away_periods ap
                              WHERE ap.household_id=mp.household_id AND ap.user_id=mp.user_id
                                AND ap.starts_on<=? AND ap.ends_on>=?)
            """,
        rs -> {
          UUID userId = rs.getObject("user_id", UUID.class);
          WeekSnapshotReader.MemberWeek member = snapshot.member(userId);
          if (member == null) {
            return;
          }
          int streak = rs.getInt("current_streak");
          int left =
              WeekRules.choresLeftToKeepStreak(
                  streak, rs.getInt("shields"), member.counted(), member.done());
          if (left > 0) {
            risks.put(userId, new Risk(streak, left));
          }
        },
        householdId,
        today,
        today);
    return risks;
  }

  private Optional<Composed> streakRiskText(
      UUID householdId, UUID userId, ZoneId zone, LocalDate week, Instant now) {
    Risk risk = risks(householdId, zone, week, now).get(userId);
    return risk == null
        ? Optional.empty()
        : Optional.of(streakRiskText(risk.streak(), risk.left()));
  }

  /** "Your 4-week streak is at risk" / "2 chores left to keep your 4-week streak." */
  static Composed streakRiskText(int streak, int left) {
    return new Composed(
        "Your " + streak + "-week streak is at risk",
        left
            + (left == 1 ? " chore" : " chores")
            + " left to keep your "
            + streak
            + "-week streak.");
  }

  // ---- Send time -------------------------------------------------------------------------------

  /**
   * The text for a push about to go (first try, retry, or release after quiet hours); empty (the
   * push is cancelled) when its row is gone, Progress is off for the household or the person left
   * it, or, for streak at risk, the week has closed or the streak is no longer at risk (finished, a
   * shield earned, away today). A recap keeps its closed week's numbers.
   */
  public Optional<Composed> compose(UUID sendId, String storedTitle, String storedMessage) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            """
                SELECT s.household_id, s.user_id, s.week_start, s.kind, h.timezone,
                       h.progress_enabled,
                       EXISTS (SELECT 1 FROM household_memberships m
                               WHERE m.household_id=s.household_id AND m.user_id=s.user_id
                                 AND m.status='ACTIVE') AS active
                FROM progress_push_sends s JOIN households h ON h.id=s.household_id
                WHERE s.id=?
                """,
            sendId);
    if (rows.isEmpty()
        || !Boolean.TRUE.equals(rows.getFirst().get("progress_enabled"))
        || !Boolean.TRUE.equals(rows.getFirst().get("active"))) {
      return Optional.empty();
    }
    Map<String, Object> row = rows.getFirst();
    if (RECAP_KIND.equals(row.get("kind"))) {
      return Optional.of(new Composed(storedTitle, storedMessage));
    }
    ZoneId zone = ProgressScoringService.zone((String) row.get("timezone"));
    LocalDate week = ((java.sql.Date) row.get("week_start")).toLocalDate();
    Instant now = clock.instant();
    if (!now.isBefore(ProgressWeeks.closesAt(week, zone))) {
      return Optional.empty();
    }
    return streakRiskText(
        (UUID) row.get("household_id"), (UUID) row.get("user_id"), zone, week, now);
  }

  // ---- Shared ----------------------------------------------------------------------------------

  /**
   * Takes the week's row for this push, or empty when it was already taken or the household has
   * Progress off now (switched off since the sweep read it). The household row is key-share locked
   * first (the documented order: households, then users), as the insert's foreign keys lock both.
   * Joins the caller's transaction.
   */
  private Optional<UUID> take(UUID householdId, UUID userId, LocalDate week, String kind) {
    if (jdbc.queryForList(
            "SELECT id FROM households WHERE id=? AND progress_enabled=TRUE FOR KEY SHARE",
            UUID.class,
            householdId)
        .isEmpty()) {
      return Optional.empty();
    }
    return jdbc
        .queryForList(
            """
                INSERT INTO progress_push_sends (household_id, user_id, week_start, kind)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (household_id, user_id, week_start, kind) DO NOTHING
                RETURNING id
                """,
            UUID.class,
            householdId,
            userId,
            week,
            kind)
        .stream()
        .findFirst();
  }

  /**
   * Publishes the push; returns whether a notification was made (none when the person switched the
   * push off meanwhile, or left), so the caller can give the send row back.
   */
  private boolean publish(
      String type, UUID householdId, UUID userId, UUID sendId, Composed text, Instant expiresAt) {
    Map<String, String> variables = new LinkedHashMap<>();
    variables.put("notification_title", text.title());
    variables.put("notification_message", text.message());
    variables.put("expires_at", expiresAt.atOffset(ZoneOffset.UTC).toString());
    notifications.publish(
        new NotificationEvent(
            type, null, householdId, REFERENCE_TYPE, sendId, CATEGORY, variables, List.of(userId)));
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS (SELECT 1 FROM notifications
                               WHERE reference_type=? AND reference_id=? AND recipient_user_id=?)
                """,
            Boolean.class,
            REFERENCE_TYPE,
            sendId,
            userId));
  }

  /** Rows older than {@link #KEEP}, a bounded batch at a time (their weeks are long closed). */
  private void trimOldSends(Instant now) {
    newTransaction.executeWithoutResult(
        status ->
            jdbc.update(
                """
                    DELETE FROM progress_push_sends WHERE ctid IN (
                        SELECT ctid FROM progress_push_sends WHERE created_at < ?
                        LIMIT 200 FOR UPDATE SKIP LOCKED)
                    """,
                OffsetDateTime.ofInstant(now.minus(KEEP), ZoneOffset.UTC)));
  }

  private static LocalDate localDate(Object value) {
    if (value == null) {
      return null;
    }
    return value instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate) value;
  }

  private static int number(Object value) {
    return value == null ? 0 : ((Number) value).intValue();
  }
}
