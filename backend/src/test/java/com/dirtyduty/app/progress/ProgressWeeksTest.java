package com.dirtyduty.app.progress;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ProgressWeeksTest {
  private static final ZoneId LONDON = ZoneId.of("Europe/London");
  private static final ZoneId HALIFAX = ZoneId.of("America/Halifax");
  // London moves to BST on Sunday 2026-03-29; Halifax to ADT on Sunday 2026-03-08.
  private static final LocalDate MON_23_MARCH = LocalDate.of(2026, 3, 23);

  @Test
  void dueDateIsTheLocalDateOfTheDeadlineOrTheScheduledDay() {
    LocalDate scheduled = LocalDate.of(2026, 7, 12);
    // 01:30 UTC on Monday is still Sunday evening in Halifax.
    OffsetDateTime dueAt = OffsetDateTime.parse("2026-07-13T01:30:00Z");
    assertThat(ProgressWeeks.dueDate(dueAt, scheduled, HALIFAX)).isEqualTo(scheduled);
    assertThat(ProgressWeeks.dueDate(dueAt, scheduled, ZoneOffset.UTC))
        .isEqualTo(LocalDate.of(2026, 7, 13));
    assertThat(ProgressWeeks.dueDate(null, scheduled, HALIFAX)).isEqualTo(scheduled);
  }

  @Test
  void weekBoundsAreLocalAcrossTheClockChange() {
    // The week of 23 March starts in GMT and closes on Monday 30 March at noon BST (11:00 UTC).
    assertThat(ProgressWeeks.opensAt(MON_23_MARCH, LONDON))
        .isEqualTo(Instant.parse("2026-03-23T00:00:00Z"));
    assertThat(ProgressWeeks.closesAt(MON_23_MARCH, LONDON))
        .isEqualTo(Instant.parse("2026-03-30T11:00:00Z"));
    assertThat(ProgressWeeks.clutchOpensAt(MON_23_MARCH, LONDON))
        .isEqualTo(Instant.parse("2026-03-29T17:00:00Z"));
    // Halifax: noon ADT is 15:00 UTC.
    assertThat(ProgressWeeks.closesAt(MON_23_MARCH, HALIFAX))
        .isEqualTo(Instant.parse("2026-03-30T15:00:00Z"));
  }

  @Test
  void latestClosedWeekTurnsOverAtMondayNoonLocal() {
    LocalDate mon30 = LocalDate.of(2026, 3, 30);
    Instant beforeNoon = LocalDateTime.of(2026, 3, 30, 11, 59).atZone(HALIFAX).toInstant();
    Instant atNoon = LocalDateTime.of(2026, 3, 30, 12, 0).atZone(HALIFAX).toInstant();
    assertThat(ProgressWeeks.latestClosedWeek(beforeNoon, HALIFAX)).isEqualTo(mon30.minusWeeks(2));
    assertThat(ProgressWeeks.latestClosedWeek(atNoon, HALIFAX)).isEqualTo(mon30.minusWeeks(1));
    // Same instant in UTC (15:00) is already past noon there too; at 14:59 UTC, Halifax is 11:59.
    assertThat(ProgressWeeks.latestClosedWeek(beforeNoon, ZoneOffset.UTC))
        .isEqualTo(mon30.minusWeeks(1));
  }
}
