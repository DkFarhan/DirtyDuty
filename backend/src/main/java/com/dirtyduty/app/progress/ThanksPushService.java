package com.dirtyduty.app.progress;

import com.dirtyduty.app.notification.NotificationEvent;
import com.dirtyduty.app.notification.NotificationEventService;
import com.dirtyduty.app.service.MemberNames;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The grouped Thanks push: at most one per recipient per local day (the household's time zone). The
 * first thanks of the day takes the day's {@code thanks_push_days} row and schedules one
 * THANKS_RECEIVED notification about an hour later through the notification engine (so the Thanks
 * switch, quiet hours, cooldown and delivery providers apply as usual). When it fires, the
 * scheduler asks {@link #compose} for the text, which counts the distinct senders so far that day;
 * later thanks that day are in-app only (they show on Home and on the chore card).
 */
@Service
public class ThanksPushService {
  public static final String TYPE = "THANKS_RECEIVED";
  public static final String REFERENCE_TYPE = "THANKS_DAY";
  static final Duration DELAY = Duration.ofMinutes(60);
  private static final Duration KEEP_DAYS = Duration.ofDays(7);

  private final JdbcTemplate jdbc;
  private final NotificationEventService notifications;
  private final Clock clock;

  public ThanksPushService(JdbcTemplate jdbc, NotificationEventService notifications, Clock clock) {
    this.jdbc = jdbc;
    this.notifications = notifications;
    this.clock = clock;
  }

  /**
   * Schedules the recipient's push for the day of this thanks, unless one is already planned for
   * that day or Progress is off. Joins the caller's transaction. Returns whether it scheduled one.
   */
  @Transactional
  public boolean scheduleFor(UUID thanksId) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            """
                SELECT t.recipient_user_id, t.household_id, t.created_at, h.timezone,
                       h.progress_enabled
                FROM thanks t JOIN households h ON h.id=t.household_id
                WHERE t.id=?
                """,
            thanksId);
    if (rows.isEmpty() || !Boolean.TRUE.equals(rows.getFirst().get("progress_enabled"))) {
      return false;
    }
    Map<String, Object> row = rows.getFirst();
    UUID recipient = (UUID) row.get("recipient_user_id");
    UUID householdId = (UUID) row.get("household_id");
    ZoneId zone = ProgressScoringService.zone((String) row.get("timezone"));
    Instant now = clock.instant();
    // The day the thanks was sent, not the day this runs (a send at 23:59:59 stays on its day).
    Instant sentAt = ((java.sql.Timestamp) row.get("created_at")).toInstant();
    LocalDate day = LocalDate.ofInstant(sentAt, zone);
    OffsetDateTime sendAt = now.plus(DELAY).atOffset(ZoneOffset.UTC);

    // Household before user, the documented lock order (the insert's foreign keys lock both).
    if (jdbc.queryForList(
            "SELECT id FROM households WHERE id=? FOR KEY SHARE", UUID.class, householdId)
        .isEmpty()) {
      return false;
    }
    // Old days, a bounded batch at a time, so concurrent sends never queue on the same rows.
    jdbc.update(
        """
            DELETE FROM thanks_push_days WHERE ctid IN (
                SELECT ctid FROM thanks_push_days WHERE created_at < ?
                LIMIT 100 FOR UPDATE SKIP LOCKED)
            """,
        now.minus(KEEP_DAYS).atOffset(ZoneOffset.UTC));
    List<UUID> taken =
        jdbc.queryForList(
            """
                INSERT INTO thanks_push_days (user_id, local_date, household_id, send_at)
                VALUES (?, ?, ?, ?)
                ON CONFLICT (user_id, local_date) DO NOTHING
                RETURNING id
                """,
            UUID.class,
            recipient,
            day,
            householdId,
            sendAt);
    if (taken.isEmpty()) {
      return false;
    }
    Map<String, String> variables = new LinkedHashMap<>();
    variables.put("scheduled_at", sendAt.toString());
    variables.put("notification_title", "Thanks");
    variables.put("notification_message", "Your housemates thanked you today");
    notifications.publish(
        new NotificationEvent(
            TYPE,
            null,
            householdId,
            REFERENCE_TYPE,
            taken.getFirst(),
            "PROGRESS",
            variables,
            List.of(recipient)));
    return true;
  }

  /** The push's text at send time. */
  public record Composed(String title, String message) {}

  /**
   * The text for a day's push, counting the distinct senders so far that day in the household that
   * started it (its time zone defines the day; another household's thanks that day show in the app
   * only, so a recipient still gets at most one push a day); empty (the push is cancelled) when the
   * day is gone, Progress is off for the household that started it, or every thanks that day has
   * since been removed.
   */
  @Transactional
  public Optional<Composed> compose(UUID dayId) {
    List<Map<String, Object>> days =
        jdbc.queryForList(
            """
                SELECT d.user_id, d.local_date, d.household_id, h.timezone, h.progress_enabled
                FROM thanks_push_days d JOIN households h ON h.id=d.household_id
                WHERE d.id=?
                """,
            dayId);
    if (days.isEmpty() || !Boolean.TRUE.equals(days.getFirst().get("progress_enabled"))) {
      return Optional.empty();
    }
    Map<String, Object> day = days.getFirst();
    ZoneId zone = ProgressScoringService.zone((String) day.get("timezone"));
    LocalDate date = ((java.sql.Date) day.get("local_date")).toLocalDate();
    Instant from = date.atStartOfDay(zone).toInstant();
    Instant until = date.plusDays(1).atStartOfDay(zone).toInstant();

    Map<UUID, String> senders = new LinkedHashMap<>();
    Set<String> titles = new LinkedHashSet<>();
    List<String> stickers = new ArrayList<>();
    jdbc.query(
        """
            SELECT t.sender_user_id,
                   -- Worded again for each retry, so someone who left meanwhile isn't named again.
                   CASE WHEN EXISTS (SELECT 1 FROM household_memberships m
                                     WHERE m.household_id=t.household_id
                                       AND m.user_id=t.sender_user_id AND m.status='ACTIVE')
                       THEN u.display_name ELSE ? END AS display_name,
                   t.sticker_key,
                   CASE t.source_type
                       WHEN 'COMPLETION' THEN (SELECT a.title_snapshot FROM chore_completions c
                                               JOIN chore_assignments a ON a.id=c.assignment_id
                                               WHERE c.id=t.source_id)
                       ELSE (SELECT p.title FROM board_posts p WHERE p.id=t.source_id)
                   END AS title
            FROM thanks t
            JOIN users u ON u.id=t.sender_user_id
            WHERE t.recipient_user_id=? AND t.household_id=?
              AND t.created_at >= ? AND t.created_at < ?
            ORDER BY t.created_at, t.id
            """,
        rs -> {
          senders.putIfAbsent(rs.getObject("sender_user_id", UUID.class), rs.getString(2));
          String title = rs.getString("title");
          if (title != null) {
            titles.add(title);
          }
          stickers.add(rs.getString("sticker_key"));
        },
        MemberNames.FORMER_MEMBER,
        day.get("user_id"),
        day.get("household_id"),
        from.atOffset(ZoneOffset.UTC),
        until.atOffset(ZoneOffset.UTC));
    return Optional.ofNullable(text(List.copyOf(senders.values()), List.copyOf(titles), stickers));
  }

  /** The words, or null with nobody. Package-private for tests. */
  static Composed text(List<String> senders, List<String> titles, List<String> stickers) {
    if (senders.isEmpty()) {
      return null;
    }
    if (senders.size() == 1) {
      String name = senders.getFirst();
      String title =
          titles.size() == 1
              ? name + " thanked you for " + titles.getFirst()
              : name + " thanked you today";
      String message =
          stickers.size() == 1
              ? "They sent you a " + StickerCatalog.stickerName(stickers.getFirst()) + " sticker."
              : "They sent you " + stickers.size() + " stickers.";
      return new Composed(title, message);
    }
    String title = senders.size() + " people thanked you today";
    String names = names(senders);
    String message =
        titles.size() == 1 ? names + ", for " + titles.getFirst() : names + ". See who on Home.";
    return new Composed(title, message);
  }

  /** "Sam and Maya", "Sam, Maya and Lee", "Sam, Maya and 3 more". */
  static String names(List<String> names) {
    if (names.size() == 1) {
      return names.getFirst();
    }
    if (names.size() <= 3) {
      return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
    }
    return names.get(0) + ", " + names.get(1) + " and " + (names.size() - 2) + " more";
  }
}
