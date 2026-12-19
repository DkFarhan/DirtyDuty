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
}
