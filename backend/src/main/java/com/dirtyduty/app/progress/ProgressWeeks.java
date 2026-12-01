package com.dirtyduty.app.progress;

import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.TemporalAdjusters;

/**
 * Week arithmetic in a household's time zone. Pure; no Spring.
 *
 * <p>A week runs Monday to Sunday and is named by its Monday. It closes at Monday 12:00 local time
 * the following week. A chore's due date is the local date of its {@code due_at}, or its {@code
 * scheduled_for} when it has no deadline, and it belongs to the week containing that date.
 */
public final class ProgressWeeks {
  /** When a week closes, on the following Monday. */
  public static final LocalTime CLOSE_TIME = LocalTime.NOON;

  /** Clutch Save opens at this time on the Sunday of the chore's week. */
  public static final LocalTime CLUTCH_OPENS = LocalTime.of(18, 0);

  private ProgressWeeks() {}

  public static LocalDate mondayOf(LocalDate day) {
    return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
  }

  /** Monday 00:00 local: the start of the week. */
  public static Instant opensAt(LocalDate weekStart, ZoneId zone) {
    return weekStart.atStartOfDay(zone).toInstant();
  }

  /** The following Monday at 12:00 local. */
  public static Instant closesAt(LocalDate weekStart, ZoneId zone) {
    return weekStart.plusDays(7).atTime(CLOSE_TIME).atZone(zone).toInstant();
  }

  /** Sunday 18:00 local of the week. */
  public static Instant clutchOpensAt(LocalDate weekStart, ZoneId zone) {
    return weekStart.plusDays(6).atTime(CLUTCH_OPENS).atZone(zone).toInstant();
  }

  /** The local date of {@code dueAt}, or {@code scheduledFor} when there is no deadline. */
  public static LocalDate dueDate(OffsetDateTime dueAt, LocalDate scheduledFor, ZoneId zone) {
    return dueAt == null ? scheduledFor : dueAt.atZoneSameInstant(zone).toLocalDate();
  }

  /**
   * The week that closes next: the calendar week, except on Monday before noon, when last week is
   * still open.
   */
  public static LocalDate openWeek(Instant now, ZoneId zone) {
    return latestClosedWeek(now, zone).plusWeeks(1);
  }

  /** Saturday 00:00 local of the week: when its streak-at-risk banner can start. */
  public static Instant riskOpensAt(LocalDate weekStart, ZoneId zone) {
    return weekStart.plusDays(5).atStartOfDay(zone).toInstant();
  }

  /** The most recent week whose close is at or before {@code now}. */
  public static LocalDate latestClosedWeek(Instant now, ZoneId zone) {
    LocalDate lastWeek = mondayOf(now.atZone(zone).toLocalDate()).minusWeeks(1);
    return closesAt(lastWeek, zone).isAfter(now) ? lastWeek.minusWeeks(1) : lastWeek;
  }
}
