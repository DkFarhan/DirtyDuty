package com.dirtyduty.app.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalTime;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;

/** A2 item 2: reminder text uses the app's 12-hour clock ("6:00 PM"), never "18:00". */
class ClockTimeTest {
  @Test
  void formatsTheTwelveHourClockWithMinutes() {
    assertThat(ClockTime.format(LocalTime.of(18, 0))).isEqualTo("6:00 PM");
    assertThat(ClockTime.format(LocalTime.of(9, 30))).isEqualTo("9:30 AM");
    assertThat(ClockTime.format(LocalTime.MIDNIGHT)).isEqualTo("12:00 AM");
    assertThat(ClockTime.format(LocalTime.NOON)).isEqualTo("12:00 PM");
  }

  @Test
  void aReminderDueTimeIsShownInTheHouseholdZone() {
    // 21:00 UTC is 6:00 PM in Halifax (UTC-3 in summer).
    OffsetDateTime dueAt = OffsetDateTime.parse("2030-07-01T21:00:00Z");

    assertThat(NotificationScheduler.dueTime(dueAt, "America/Halifax")).isEqualTo("6:00 PM");
    assertThat(QuietHoursRelease.clock(LocalTime.of(18, 0))).isEqualTo("6:00 PM");
  }

  @Test
  void aDeadlineWithoutATimeIsTheEndOfItsDayInAReminder() {
    // Friday 23:59 in Halifax, the fallback of an open copy with no due time.
    OffsetDateTime endOfFriday = OffsetDateTime.parse("2030-07-06T02:59:00Z");
    OffsetDateTime sameDay = endOfFriday.minusHours(6);
    String zone = "America/Halifax";

    assertThat(NotificationScheduler.dueWords(endOfFriday, zone, "AS_NEEDED", sameDay))
        .isEqualTo("the end of the day");
    assertThat(
            NotificationScheduler.dueWords(
                endOfFriday, zone, "AFTER_COMPLETION", endOfFriday.minusDays(1)))
        .isEqualTo("the end of Friday");
    // A calendar chore's 11:59 PM was set by someone, and a job's own time is a real one.
    assertThat(NotificationScheduler.dueWords(endOfFriday, zone, "CALENDAR", sameDay))
        .isEqualTo("11:59 PM");
    assertThat(
            NotificationScheduler.dueWords(
                endOfFriday.minusMinutes(70), zone, "AS_NEEDED", sameDay))
        .isEqualTo("10:49 PM");
  }

  @Test
  void aReminderOnAnEarlierDayNamesTheDay() {
    OffsetDateTime fridayAtSix = OffsetDateTime.parse("2030-07-05T21:00:00Z");
    String zone = "America/Halifax";

    assertThat(
            NotificationScheduler.dueWords(fridayAtSix, zone, "CALENDAR", fridayAtSix.minusDays(2)))
        .isEqualTo("6:00 PM on Friday");
    // The same day, and a late chore's reminder on the day after, say only the time.
    assertThat(
            NotificationScheduler.dueWords(
                fridayAtSix, zone, "CALENDAR", fridayAtSix.minusHours(17)))
        .isEqualTo("6:00 PM");
    assertThat(
            NotificationScheduler.dueWords(
                fridayAtSix, zone, "CALENDAR", fridayAtSix.plusHours(10)))
        .isEqualTo("6:00 PM");
  }
}
