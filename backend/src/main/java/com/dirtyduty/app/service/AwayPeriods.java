package com.dirtyduty.app.service;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Read-only questions about members' away periods (E10), shared by chore generation and the
 * notification paths. Periods are inclusive dates in the household's time zone.
 */
@Component
public class AwayPeriods {
  /**
   * Chore notifications an away member doesn't get. Board and list notifications are unaffected.
   */
  static final Set<String> CHORE_TYPES =
      Set.of(
          "CHORE_ASSIGNED",
          "CHORE_DUE_SOON",
          "CHORE_DUE_NOW",
          "CHORE_OVERDUE",
          "CHORE_NEEDS_DOING",
          "CHORE_TURN",
          "CHORE_OCCURRENCE_MOVED",
          "CHORE_OCCURRENCE_SKIPPED",
          "CHORE_DONE_WITH_YOU",
          // Membership notices about turns (a summary over several chores, so they carry the
          // household reference): not sent on an away delivery day. Unlike the other chore types
          // they are deferred to the morning the person is back (see deferUntil), then dropped if
          // a turn they name is over by then.
          "CHORE_TURN_MOVED",
          "CHORE_COVERING");

  /** Notices about turns still to come, kept for the person's return instead of dropped. */
  static final Set<String> DEFERRED_TYPES = Set.of("CHORE_TURN_MOVED", "CHORE_COVERING");

  /** When a deferred notice goes: this time on the day the person is back, household time. */
  static final java.time.LocalTime BACK_AT = java.time.LocalTime.of(8, 0);

  public record Period(
      UUID id, UUID userId, LocalDate startsOn, LocalDate endsOn, boolean levelled) {
    public LocalDate returnsOn() {
      return endsOn.plusDays(1);
    }

    public boolean covers(LocalDate day) {
      return !day.isBefore(startsOn) && !day.isAfter(endsOn);
    }
  }

  private final JdbcTemplate jdbc;

  public AwayPeriods(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Every period of the household's members, earliest first. */
  public List<Period> household(UUID householdId) {
    return jdbc.query(
        """
            SELECT id, user_id, starts_on, ends_on, levelled_at IS NOT NULL levelled
            FROM member_away_periods WHERE household_id=?
            ORDER BY starts_on, user_id
            """,
        (rs, row) ->
            new Period(
                rs.getObject("id", UUID.class),
                rs.getObject("user_id", UUID.class),
                rs.getObject("starts_on", LocalDate.class),
                rs.getObject("ends_on", LocalDate.class),
                rs.getBoolean("levelled")),
        householdId);
  }

  /** Who is away on {@code day} in this household. */
  public Set<UUID> awayOn(UUID householdId, LocalDate day) {
    return new HashSet<>(
        jdbc.queryForList(
            """
                SELECT user_id FROM member_away_periods
                WHERE household_id=? AND starts_on<=? AND ends_on>=?
                """,
            UUID.class,
            householdId,
            day,
            day));
  }

  /** As {@link #awayOn(UUID, LocalDate)}, from periods already read. */
  static Set<UUID> awayOn(List<Period> periods, LocalDate day) {
    Set<UUID> away = new HashSet<>();
    for (Period period : periods) {
      if (period.covers(day)) {
        away.add(period.userId());
      }
    }
    return away;
  }

  /** The period covering {@code day} for this member, if any. */
  public Period covering(UUID householdId, UUID userId, LocalDate day) {
    return household(householdId).stream()
        .filter(period -> period.userId().equals(userId) && period.covers(day))
        .findFirst()
        .orElse(null);
  }

  /**
   * For a covering or "your turn moved" notice (F32) to someone away on the day it would be
   * delivered: when to deliver it instead, 8:00 AM household time on the day they're back. Null
   * when it isn't such a notice or they aren't away then.
   */
  public OffsetDateTime deferUntil(
      String type, String referenceType, UUID referenceId, UUID recipient, OffsetDateTime at) {
    if (!DEFERRED_TYPES.contains(type)
        || !"HOUSEHOLD".equals(referenceType)
        || referenceId == null
        || recipient == null) {
      return null;
    }
    List<String> zones =
        jdbc.queryForList("SELECT timezone FROM households WHERE id=?", String.class, referenceId);
    if (zones.isEmpty()) {
      return null;
    }
    ZoneId zone = ZoneId.of(zones.getFirst());
    Period period = covering(referenceId, recipient, at.atZoneSameInstant(zone).toLocalDate());
    if (period == null) {
      return null;
    }
    // Back-to-back periods: the day after the last one.
    LocalDate back = period.returnsOn();
    for (Period next = covering(referenceId, recipient, back);
        next != null;
        next = covering(referenceId, recipient, back)) {
      back = next.returnsOn();
    }
    return back.atTime(BACK_AT).atZone(zone).toOffsetDateTime();
  }

  /**
   * After a member's away period changes (ended early, shortened, extended, set): their turn
   * notices kept for their return (F32) go at the new return morning, or now if they're back.
   */
  public void rescheduleDeferred(UUID householdId, UUID userId) {
    OffsetDateTime now = OffsetDateTime.now(java.time.ZoneOffset.UTC);
    List<Object[]> rows =
        jdbc.query(
            """
                SELECT id, type FROM notifications
                WHERE recipient_user_id=? AND reference_type='HOUSEHOLD' AND reference_id=?
                  AND status='PENDING' AND type IN ('CHORE_TURN_MOVED', 'CHORE_COVERING')
                  AND scheduled_at > NOW()
                """,
            (rs, row) -> new Object[] {rs.getObject("id", UUID.class), rs.getString("type")},
            userId,
            householdId);
    for (Object[] row : rows) {
      OffsetDateTime back = deferUntil((String) row[1], "HOUSEHOLD", householdId, userId, now);
      jdbc.update(
          "UPDATE notifications SET scheduled_at=? WHERE id=? AND status='PENDING'",
          back != null ? back : now,
          row[0]);
    }
  }

  /**
   * Whether a chore notification to {@code recipient} is held back because they are away: on the
   * occurrence's day, or on the day it would be delivered (so chore reminders stay off until they
   * are back). Only chore types about an occurrence, a schedule or (for membership notices about
   * turns) the household are affected.
   */
  public boolean suppresses(
      String type, String referenceType, UUID referenceId, UUID recipient, OffsetDateTime at) {
    if (type == null || !CHORE_TYPES.contains(type) || referenceId == null || recipient == null) {
      return false;
    }
    String householdSql;
    if ("CHORE_ASSIGNMENT".equals(referenceType)) {
      householdSql = "SELECT household_id, scheduled_for FROM chore_assignments WHERE id=?";
    } else if ("CHORE_SCHEDULE".equals(referenceType)) {
      householdSql =
          "SELECT household_id, NULL::date scheduled_for FROM chore_schedules WHERE id=?";
    } else if ("HOUSEHOLD".equals(referenceType)) {
      householdSql = "SELECT id household_id, NULL::date scheduled_for FROM households WHERE id=?";
    } else {
      return false;
    }
    List<Object[]> rows =
        jdbc.query(
            householdSql,
            (rs, row) ->
                new Object[] {
                  rs.getObject("household_id", UUID.class),
                  rs.getObject("scheduled_for", LocalDate.class)
                },
            referenceId);
    if (rows.isEmpty()) {
      return false;
    }
    UUID householdId = (UUID) rows.getFirst()[0];
    LocalDate occurrenceDay = (LocalDate) rows.getFirst()[1];
    String zone =
        jdbc.queryForObject(
            "SELECT timezone FROM households WHERE id=?", String.class, householdId);
    LocalDate deliveryDay = at.atZoneSameInstant(ZoneId.of(zone)).toLocalDate();
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS (
                    SELECT 1 FROM member_away_periods
                    WHERE household_id=? AND user_id=?
                      AND ((starts_on<=? AND ends_on>=?)
                           OR (?::date IS NOT NULL AND starts_on<=?::date AND ends_on>=?::date))
                )
                """,
            Boolean.class,
            householdId,
            recipient,
            deliveryDay,
            deliveryDay,
            occurrenceDay,
            occurrenceDay,
            occurrenceDay));
  }
}
