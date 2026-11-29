package com.dirtyduty.app.progress;

import static com.dirtyduty.app.progress.ProgressScoringService.currentWeekStart;
import static com.dirtyduty.app.progress.ProgressScoringService.weekStartFor;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The scoring week a completion counts towards (household-local Mondays). */
class WeekStartForTest {
  private static final ZoneId LONDON = ZoneId.of("Europe/London");
  private static final ZoneId HALIFAX = ZoneId.of("America/Halifax");

  // 2026-03-23 and 2026-03-30 are Mondays; London moves to BST on Sunday 2026-03-29.
  private static final LocalDate MON_23 = LocalDate.of(2026, 3, 23);
  private static final LocalDate MON_30 = LocalDate.of(2026, 3, 30);

  private static Instant at(String localDateTime, ZoneId zone) {
    return LocalDateTime.parse(localDateTime).atZone(zone).toInstant();
  }

  @Test
  void doneOnTimeInItsOwnWeekCountsForThatWeek() {
    LocalDate wednesday = MON_23.plusDays(2);
    assertThat(weekStartFor(at("2026-03-25T18:00", ZoneOffset.UTC), wednesday, ZoneOffset.UTC))
        .isEqualTo(MON_23);
  }

  @Test
  void doneBeforeItsWeekStartsCountsForTheWeekItWasDone() {
    // Due Tuesday of next week, done this Sunday evening.
    assertThat(
            weekStartFor(
                at("2026-03-29T20:00", ZoneOffset.UTC), MON_30.plusDays(1), ZoneOffset.UTC))
        .isEqualTo(MON_23);
  }

  @Test
  void doneByMondayNoonStillCountsForTheWeekItWasDue() {
    LocalDate sunday = MON_23.plusDays(6);
    assertThat(weekStartFor(at("2026-03-30T11:59", ZoneOffset.UTC), sunday, ZoneOffset.UTC))
        .isEqualTo(MON_23);
  }

  @Test
  void doneAfterTheMondayNoonCloseCountsForTheWeekItWasDone() {
    LocalDate sunday = MON_23.plusDays(6);
    assertThat(weekStartFor(at("2026-03-30T12:00", ZoneOffset.UTC), sunday, ZoneOffset.UTC))
        .isEqualTo(MON_30);
    assertThat(weekStartFor(at("2026-04-08T09:00", ZoneOffset.UTC), sunday, ZoneOffset.UTC))
        .isEqualTo(LocalDate.of(2026, 4, 6));
  }

  @Test
  void theCloseIsNoonLocalTimeAcrossTheClockChange() {
    // After the spring-forward Sunday, Monday noon in London is 11:00 UTC, not 12:00.
    LocalDate sunday = MON_23.plusDays(6);
    assertThat(weekStartFor(at("2026-03-30T11:59", LONDON), sunday, LONDON)).isEqualTo(MON_23);
    assertThat(weekStartFor(Instant.parse("2026-03-30T11:00:00Z"), sunday, LONDON))
        .isEqualTo(MON_30);
    assertThat(weekStartFor(Instant.parse("2026-03-30T10:59:59Z"), sunday, LONDON))
        .isEqualTo(MON_23);
  }

  @Test
  void usesTheHouseholdsZoneNotUtc() {
    // Sunday 22:00 in Halifax (UTC-3 in summer) is already Monday 01:00 UTC.
    LocalDate julyMonday = LocalDate.of(2026, 7, 6);
    LocalDate dueTuesday = julyMonday.plusDays(8);
    Instant sundayEvening = at("2026-07-12T22:00", HALIFAX);
    assertThat(weekStartFor(sundayEvening, dueTuesday, HALIFAX)).isEqualTo(julyMonday);
    assertThat(weekStartFor(sundayEvening, dueTuesday, ZoneOffset.UTC))
        .isEqualTo(julyMonday.plusDays(7));
    // Monday 11:30 Halifax is 14:30 UTC: still inside the grace in Halifax.
    LocalDate dueSunday = julyMonday.plusDays(6);
    Instant mondayLateMorning = at("2026-07-13T11:30", HALIFAX);
    assertThat(weekStartFor(mondayLateMorning, dueSunday, HALIFAX)).isEqualTo(julyMonday);
    assertThat(weekStartFor(mondayLateMorning, dueSunday, ZoneOffset.UTC))
        .isEqualTo(julyMonday.plusDays(7));
  }

  @Test
  void thisWeekIsTheLocalCalendarWeekEvenBeforeMondayNoon() {
    // The grace above only decides where a late weekend chore counts; "this week" turns over at
    // Monday 00:00 local. Monday 10:00 in Halifax is still Monday locally (and in UTC).
    assertThat(currentWeekStart(at("2026-03-30T10:00", HALIFAX), HALIFAX)).isEqualTo(MON_30);
    assertThat(currentWeekStart(at("2026-03-30T00:00", LONDON), LONDON)).isEqualTo(MON_30);
    assertThat(currentWeekStart(at("2026-03-29T23:59", LONDON), LONDON)).isEqualTo(MON_23);
    // Sunday 22:00 Halifax is already Monday in UTC; the household's zone decides.
    assertThat(currentWeekStart(at("2026-03-29T22:00", HALIFAX), HALIFAX)).isEqualTo(MON_23);
  }
}
