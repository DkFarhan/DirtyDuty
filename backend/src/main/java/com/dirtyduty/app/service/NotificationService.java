package com.dirtyduty.app.service;

import com.dirtyduty.app.config.RequestDates;
import com.dirtyduty.app.dto.notification.NotificationPageResponse;
import com.dirtyduty.app.dto.notification.NotificationPreferencesRequest;
import com.dirtyduty.app.dto.notification.NotificationPreferencesResponse;
import com.dirtyduty.app.dto.notification.NotificationResponse;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.repository.UserRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class NotificationService {
  static final int PAGE_SIZE = 30;
  static final int LEGACY_LIST_LIMIT = 100;

  private static final String DELIVERED_AT = "COALESCE(d.sent_at, n.sent_at, n.created_at)";
  private static final String LIST_SELECT =
      """
      SELECT n.id, n.type, n.category, n.priority, n.title, n.message, n.reference_type,
             n.reference_id, n.status, n.scheduled_at,
             COALESCE(d.sent_at, n.sent_at, n.created_at) AS delivered_at, n.read_at, n.created_at
      FROM notifications n
      LEFT JOIN notification_deliveries d ON d.notification_id = n.id AND d.channel = 'IN_APP'
      WHERE n.recipient_user_id=? AND n.status='SENT'
      """;

  /** Without the asks about these requests (a uuid[] literal). */
  private static final String NOT_WAITING =
      " AND NOT (n.type IN ('REQUEST_HANDOFF_ASK', 'REQUEST_SWAP_ASK')"
          + " AND n.reference_id = ANY(CAST(? AS uuid[])))";

  /** The id settles equal times, so a page never repeats or skips one. */
  private static final String LIST_ORDER = " ORDER BY " + DELIVERED_AT + " DESC, n.id DESC LIMIT ?";

  private final JdbcTemplate jdbc;
  private final UserRepository userRepository;
  private final ChoreRequestService choreRequests;

  public NotificationService(
      JdbcTemplate jdbc, UserRepository userRepository, ChoreRequestService choreRequests) {
    this.jdbc = jdbc;
    this.userRepository = userRepository;
    this.choreRequests = choreRequests;
  }

  /** A place in the list: delivered time and id, as "2026-01-31T09:30:00.123456Z_[id]". */
  private record Cursor(OffsetDateTime deliveredAt, UUID id) {
    static String of(NotificationResponse item) {
      return item.deliveredAt().toInstant() + "_" + item.id();
    }

    static Cursor parse(String value) {
      try {
        int split = value.indexOf('_');
        OffsetDateTime deliveredAt =
            Instant.parse(value.substring(0, split)).atOffset(ZoneOffset.UTC);
        if (!RequestDates.isReal(deliveredAt.toLocalDate())) {
          throw new IllegalArgumentException("Not a time a notification can have");
        }
        return new Cursor(deliveredAt, UUID.fromString(value.substring(split + 1)));
      } catch (DateTimeException | IllegalArgumentException | IndexOutOfBoundsException e) {
        throw new InvalidHouseholdException("That place in the list isn't valid.");
      }
    }
  }

  /**
   * What had been delivered when a page was read: its newest notification, and the database
   * snapshot it was read in. Delivered times alone don't tell: one stamped a moment earlier can be
   * committed after the page was read, and a grouped one can be reworded, and both are still new.
   */
  private record ReadCutoff(Cursor newest, String snapshot) {
    private static final Pattern SNAPSHOT = Pattern.compile("\\d{1,19}:\\d{1,19}:[\\d,]*");

    static String of(NotificationResponse newest, String snapshot) {
      return Cursor.of(newest) + "_" + snapshot;
    }

    static ReadCutoff parse(String value) {
      int split = value.lastIndexOf('_');
      if (split < 0 || !SNAPSHOT.matcher(value.substring(split + 1)).matches()) {
        throw new InvalidHouseholdException("That place in the list isn't valid.");
      }
      return new ReadCutoff(Cursor.parse(value.substring(0, split)), value.substring(split + 1));
    }
  }

  private static NotificationResponse mapNotification(ResultSet rs, int row) throws SQLException {
    OffsetDateTime deliveredAt = rs.getObject("delivered_at", OffsetDateTime.class);
    return new NotificationResponse(
        rs.getObject("id", UUID.class),
        rs.getString("type"),
        rs.getString("category"),
        rs.getString("priority"),
        rs.getString("title"),
        rs.getString("message"),
        rs.getString("reference_type"),
        rs.getObject("reference_id", UUID.class),
        rs.getString("status"),
        rs.getObject("scheduled_at", OffsetDateTime.class),
        deliveredAt,
        deliveredAt,
        rs.getObject("read_at", OffsetDateTime.class),
        rs.getObject("created_at", OffsetDateTime.class));
  }

  /** The newest notifications, for installed apps from before {@link #page}: they read them all. */
  @Transactional(readOnly = true)
  public List<NotificationResponse> list(Authentication authentication) {
    return jdbc.query(
        LIST_SELECT + LIST_ORDER,
        NotificationService::mapNotification,
        currentUserId(authentication),
        LEGACY_LIST_LIMIT);
  }

  /**
   * One page of the list, newest delivery first, after {@code cursor} (the first page without one).
   * An ask whose request still needs this person's answer is left out: it is in {@code waiting}.
   */
  @Transactional(readOnly = true)
  public NotificationPageResponse page(String cursor, Authentication authentication) {
    UUID userId = currentUserId(authentication);
    boolean first = cursor == null || cursor.isBlank();
    // The snapshot first, so one that arrives while this reads is never marked as read unseen.
    String readUpTo = null;
    if (first) {
      String snapshot = jdbc.queryForObject("SELECT pg_current_snapshot()::text", String.class);
      readUpTo =
          jdbc
              .query(LIST_SELECT + LIST_ORDER, NotificationService::mapNotification, userId, 1)
              .stream()
              .findFirst()
              .map(newest -> ReadCutoff.of(newest, snapshot))
              .orElse(null);
    }
    List<NotificationPageResponse.WaitingRequest> waiting = choreRequests.waitingFor(userId);
    String waitingIds =
        waiting.stream()
            .map(request -> request.id().toString())
            .collect(Collectors.joining(",", "{", "}"));
    List<Object> args = new ArrayList<>(List.of(userId, waitingIds));
    String after = "";
    if (!first) {
      Cursor from = Cursor.parse(cursor);
      after = " AND (" + DELIVERED_AT + ", n.id) < (?, ?)";
      args.add(from.deliveredAt());
      args.add(from.id());
    }
    args.add(PAGE_SIZE + 1);
    List<NotificationResponse> rows =
        jdbc.query(
            LIST_SELECT + NOT_WAITING + after + LIST_ORDER,
            NotificationService::mapNotification,
            args.toArray());
    boolean more = rows.size() > PAGE_SIZE;
    List<NotificationResponse> items = more ? List.copyOf(rows.subList(0, PAGE_SIZE)) : rows;
    String next = more ? Cursor.of(items.getLast()) : null;
    if (!first) {
      return new NotificationPageResponse(items, next, null, null, null);
    }
    Long newCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM notifications n WHERE n.recipient_user_id=? AND n.status='SENT'"
                + " AND n.read_at IS NULL"
                + NOT_WAITING,
            Long.class,
            userId,
            waitingIds);
    return new NotificationPageResponse(items, next, readUpTo, newCount, waiting);
  }

  /**
   * Marks everything delivered up to a page's {@code readUpTo} as read; later ones stay new. A
   * row's xmin is the transaction that last wrote it, as 32 bits: "written" gives it back its epoch
   * by counting back from the newest transaction, and a row written after the page was read (which
   * counts back further than half the range, or isn't visible in its snapshot) is left alone.
   */
  @Transactional
  public OffsetDateTime markReadUpTo(String upTo, Authentication authentication) {
    UUID userId = currentUserId(authentication);
    ReadCutoff cutoff = ReadCutoff.parse(upTo);
    OffsetDateTime readAt = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.MICROS);
    jdbc.update(
        """
            UPDATE notifications SET read_at=?
            FROM (SELECT pg_snapshot_xmax(pg_current_snapshot())::text::bigint AS xid) newest
            WHERE recipient_user_id=? AND status='SENT' AND read_at IS NULL
              AND ((newest.xid - notifications.xmin::text::bigint) & 4294967295) < 2147483648
              AND pg_visible_in_snapshot(
                  (newest.xid - ((newest.xid - notifications.xmin::text::bigint) & 4294967295))
                      ::text::xid8,
                  ?::pg_snapshot)
              AND id IN (
                  SELECT n.id FROM notifications n
                  LEFT JOIN notification_deliveries d
                      ON d.notification_id=n.id AND d.channel='IN_APP'
                  WHERE n.recipient_user_id=? AND n.status='SENT' AND n.read_at IS NULL
                    AND (COALESCE(d.sent_at, n.sent_at, n.created_at), n.id) <= (?, ?))
            """,
        readAt,
        userId,
        cutoff.snapshot(),
        userId,
        cutoff.newest().deliveredAt(),
        cutoff.newest().id());
    return readAt;
  }

  /**
   * Whether what a notification opens is still there. Only records can go: one that opens a screen
   * (a household update, a recap) always has it. A Board post or list is gone for someone who is no
   * longer in its household, as on the Board itself.
   */
  @Transactional(readOnly = true)
  public boolean targetAvailable(UUID notificationId, Authentication authentication) {
    List<Boolean> found =
        jdbc.queryForList(
            """
                SELECT CASE
                    WHEN n.reference_type='BOARD_POST' THEN EXISTS (
                        SELECT 1 FROM board_posts p
                        JOIN household_memberships m ON m.household_id=p.household_id
                          AND m.user_id=n.recipient_user_id AND m.status='ACTIVE'
                        WHERE p.id=n.reference_id)
                    WHEN n.reference_type='BOARD_LIST' THEN EXISTS (
                        SELECT 1 FROM board_lists l
                        JOIN household_memberships m ON m.household_id=l.household_id
                          AND m.user_id=n.recipient_user_id AND m.status='ACTIVE'
                        WHERE l.id=n.reference_id AND l.archived_at IS NULL)
                    WHEN n.type IN ('REQUEST_HANDOFF_ASK', 'REQUEST_SWAP_ASK', 'REQUEST_UNCLAIMED')
                        THEN EXISTS (
                        SELECT 1 FROM chore_requests r
                        WHERE r.id=n.reference_id AND r.status='OPEN')
                    WHEN n.reference_type='CHORE_ASSIGNMENT' THEN EXISTS (
                        SELECT 1 FROM chore_assignments a JOIN chores c ON c.id=a.chore_id
                        WHERE a.id=n.reference_id AND a.status<>'CANCELLED'
                          AND (a.status NOT IN ('PENDING', 'SUBMITTED')
                               OR (c.is_active AND c.archived_at IS NULL)))
                    WHEN n.reference_type='CHORE_SCHEDULE' THEN EXISTS (
                        SELECT 1 FROM chore_schedules s JOIN chores c ON c.id=s.chore_id
                        WHERE s.id=n.reference_id AND c.is_active AND c.archived_at IS NULL)
                    ELSE TRUE END
                FROM notifications n
                WHERE n.id=? AND n.recipient_user_id=? AND n.status='SENT'
                """,
            Boolean.class,
            notificationId,
            currentUserId(authentication));
    if (found.isEmpty()) {
      throw new ResourceNotFoundException("Notification was not found.");
    }
    return found.getFirst();
  }

  @Transactional(readOnly = true)
  public long unreadCount(Authentication authentication) {
    UUID userId = currentUserId(authentication);
    return jdbc.queryForObject(
        """
                SELECT COUNT(*) FROM notifications
                WHERE recipient_user_id=? AND status='SENT' AND read_at IS NULL
                """,
        Long.class,
        userId);
  }

  @Transactional
  public void markRead(UUID notificationId, Authentication authentication) {
    UUID userId = currentUserId(authentication);
    int updated =
        jdbc.update(
            """
                UPDATE notifications SET read_at=COALESCE(read_at, ?)
                WHERE id=? AND recipient_user_id=? AND status='SENT'
                """,
            OffsetDateTime.now(ZoneOffset.UTC),
            notificationId,
            userId);
    if (updated == 0) {
      throw new ResourceNotFoundException("Notification was not found.");
    }
  }

  @Transactional
  public void markAllRead(Authentication authentication) {
    UUID userId = currentUserId(authentication);
    jdbc.update(
        """
                UPDATE notifications SET read_at=?
                WHERE recipient_user_id=? AND status='SENT' AND read_at IS NULL
                """,
        OffsetDateTime.now(ZoneOffset.UTC),
        userId);
  }

  @Transactional(readOnly = true)
  public NotificationPreferencesResponse preferences(Authentication authentication) {
    UUID userId = currentUserId(authentication);
    return jdbc.queryForObject(
        """
                SELECT COALESCE(chore_reminders_enabled, TRUE) AS chore_reminders_enabled,
                       COALESCE(chore_assigned_enabled, TRUE) AS chore_assigned_enabled,
                       COALESCE(overdue_enabled, TRUE) AS overdue_enabled,
                       COALESCE(chore_completion_enabled, TRUE) AS chore_completion_enabled,
                       COALESCE(household_updates_enabled, TRUE) AS household_updates_enabled,
                       quiet_hours_start, quiet_hours_end,
                       COALESCE(quiet_hours_enabled, FALSE) AS quiet_hours_enabled,
                       notification_style_override,
                       COALESCE(household_default.notification_style, 'NORMAL') AS household_notification_style,
                       COALESCE(funny_notifications_enabled, FALSE) AS funny_notifications_enabled,
                       COALESCE(competitive_notifications_enabled, TRUE) AS competitive_notifications_enabled,
                       COALESCE(push_enabled, FALSE) AS push_enabled,
                       COALESCE(thanks_enabled, TRUE) AS thanks_enabled,
                       COALESCE(weekly_recap_push_enabled, FALSE) AS weekly_recap_push_enabled,
                       COALESCE(streak_risk_push_enabled, FALSE) AS streak_risk_push_enabled
                FROM users LEFT JOIN notification_preferences ON users.id=notification_preferences.user_id
                LEFT JOIN LATERAL (
                    SELECT h.notification_style
                    FROM household_memberships hm
                    JOIN households h ON h.id=hm.household_id
                    WHERE hm.user_id=users.id AND hm.status='ACTIVE'
                    ORDER BY hm.joined_at DESC NULLS LAST
                    LIMIT 1
                ) household_default ON TRUE
                WHERE users.id=?
                """,
        (rs, row) ->
            new NotificationPreferencesResponse(
                rs.getBoolean("chore_assigned_enabled"),
                rs.getBoolean("chore_reminders_enabled"),
                rs.getBoolean("overdue_enabled"),
                rs.getBoolean("chore_completion_enabled"),
                rs.getBoolean("household_updates_enabled"),
                rs.getObject("quiet_hours_start", java.time.LocalTime.class),
                rs.getObject("quiet_hours_end", java.time.LocalTime.class),
                rs.getBoolean("quiet_hours_enabled"),
                rs.getString("notification_style_override"),
                rs.getString("household_notification_style"),
                rs.getBoolean("funny_notifications_enabled"),
                rs.getBoolean("competitive_notifications_enabled"),
                rs.getBoolean("push_enabled"),
                rs.getBoolean("thanks_enabled"),
                rs.getBoolean("weekly_recap_push_enabled"),
                rs.getBoolean("streak_risk_push_enabled")),
        userId);
  }

  @Transactional
  public NotificationPreferencesResponse updatePreferences(
      NotificationPreferencesRequest request, Authentication authentication) {
    if ((request.quietHoursStart() == null) != (request.quietHoursEnd() == null)) {
      throw new InvalidHouseholdException("Both quiet hours start and end must be provided.");
    }
    java.time.LocalTime quietStart = request.quietHoursStart();
    java.time.LocalTime quietEnd = request.quietHoursEnd();
    boolean quietEnabled =
        request.quietHoursEnabled() == null ? quietStart != null : request.quietHoursEnabled();
    if (quietEnabled && quietStart == null) {
      // Turned on without times: 10 PM to 8 AM.
      quietStart = java.time.LocalTime.of(22, 0);
      quietEnd = java.time.LocalTime.of(8, 0);
    }
    if (quietStart != null && quietStart.equals(quietEnd)) {
      throw new InvalidHouseholdException("Quiet hours can't start and end at the same time.");
    }
    UUID userId = currentUserId(authentication);
    jdbc.update(
        """
                INSERT INTO notification_preferences
                    (user_id, chore_assigned_enabled, chore_reminders_enabled, overdue_enabled,
                     chore_completion_enabled, household_updates_enabled, quiet_hours_start, quiet_hours_end,
                     quiet_hours_enabled, notification_style_override, funny_notifications_enabled,
                     competitive_notifications_enabled, push_enabled, thanks_enabled,
                     weekly_recap_push_enabled, streak_risk_push_enabled, updated_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, COALESCE(CAST(? AS boolean), TRUE),
                        COALESCE(CAST(? AS boolean), FALSE), COALESCE(CAST(? AS boolean), FALSE),
                        NOW())
                ON CONFLICT (user_id) DO UPDATE SET
                    chore_assigned_enabled=EXCLUDED.chore_assigned_enabled,
                    chore_reminders_enabled=EXCLUDED.chore_reminders_enabled,
                    overdue_enabled=EXCLUDED.overdue_enabled,
                    chore_completion_enabled=EXCLUDED.chore_completion_enabled,
                    household_updates_enabled=EXCLUDED.household_updates_enabled,
                    quiet_hours_start=EXCLUDED.quiet_hours_start,
                    quiet_hours_end=EXCLUDED.quiet_hours_end,
                    quiet_hours_enabled=EXCLUDED.quiet_hours_enabled,
                    notification_style_override=EXCLUDED.notification_style_override,
                    funny_notifications_enabled=EXCLUDED.funny_notifications_enabled,
                    competitive_notifications_enabled=EXCLUDED.competitive_notifications_enabled,
                    push_enabled=EXCLUDED.push_enabled,
                    thanks_enabled=CASE WHEN CAST(? AS boolean) IS NULL THEN notification_preferences.thanks_enabled
                                        ELSE EXCLUDED.thanks_enabled END,
                    weekly_recap_push_enabled=CASE WHEN CAST(? AS boolean) IS NULL
                                        THEN notification_preferences.weekly_recap_push_enabled
                                        ELSE EXCLUDED.weekly_recap_push_enabled END,
                    streak_risk_push_enabled=CASE WHEN CAST(? AS boolean) IS NULL
                                        THEN notification_preferences.streak_risk_push_enabled
                                        ELSE EXCLUDED.streak_risk_push_enabled END,
                    updated_at=NOW()
                """,
        userId,
        request.choreAssignedEnabled(),
        request.choreRemindersEnabled(),
        request.overdueEnabled(),
        request.choreCompletionEnabled(),
        request.householdUpdatesEnabled(),
        quietStart,
        quietEnd,
        quietEnabled,
        request.notificationStyleOverride(),
        request.funnyNotificationsEnabled(),
        request.competitiveNotificationsEnabled(),
        request.pushEnabled(),
        request.thanksEnabled(),
        request.weeklyRecapPushEnabled(),
        request.streakRiskPushEnabled(),
        request.thanksEnabled(),
        request.weeklyRecapPushEnabled(),
        request.streakRiskPushEnabled());
    if (!quietEnabled) {
      // Turned off overnight: what was held goes now, cleaned up and grouped as in the morning.
      jdbc.update(
          """
              UPDATE notification_deliveries d SET next_attempt_at=NOW()
              FROM notifications n
              WHERE d.notification_id=n.id AND n.recipient_user_id=?
                AND d.quiet_held_until IS NOT NULL AND d.status IN ('PENDING', 'FAILED')
              """,
          userId);
    }
    return preferences(authentication);
  }

  @Transactional
  public void updateHouseholdStyle(UUID householdId, String style, Authentication authentication) {
    UUID userId = currentUserId(authentication);
    int updated =
        jdbc.update(
            """
                UPDATE households h SET notification_style=?, updated_at=NOW()
                WHERE h.id=? AND EXISTS (
                    SELECT 1 FROM household_memberships hm
                    WHERE hm.household_id=h.id AND hm.user_id=?
                      AND hm.status='ACTIVE' AND hm.role IN ('OWNER', 'ADMIN')
                )
                """,
            style,
            householdId,
            userId);
    if (updated == 0) {
      throw new HouseholdAccessDeniedException(
          "Only a household owner or admin may update its notification style.");
    }
  }

  private UUID currentUserId(Authentication authentication) {
    if (authentication == null || authentication.getName() == null) {
      throw new ResourceNotFoundException("Authenticated user was not found.");
    }
    return userRepository
        .findByEmailIgnoreCase(authentication.getName())
        .map(user -> user.getId())
        .orElseThrow(() -> new ResourceNotFoundException("Authenticated user was not found."));
  }
}
