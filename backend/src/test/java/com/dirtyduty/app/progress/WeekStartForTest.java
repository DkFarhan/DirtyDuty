package com.dirtyduty.app.progress;

import static com.dirtyduty.app.progress.ProgressScoringService.weekStartFor;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The scoring week a completion counts towards: the week open when it is done. */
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
    assertThat(weekStartFor(at("2026-03-25T18:00", ZoneOffset.UTC), ZoneOffset.UTC))
        .isEqualTo(MON_23);
  }

  @Test
  void doneBeforeItsWeekStartsCountsForTheWeekItWasDone() {
    // Due Tuesday of next week, done this Sunday evening.
    assertThat(weekStartFor(at("2026-03-29T20:00", ZoneOffset.UTC), ZoneOffset.UTC))
        .isEqualTo(MON_23);
  }

  @Test
  void doneByMondayNoonStillCountsForTheWeekItWasDue() {
    assertThat(weekStartFor(at("2026-03-30T11:59", ZoneOffset.UTC), ZoneOffset.UTC))
        .isEqualTo(MON_23);
  }

  @Test
  void doneAfterTheMondayNoonCloseCountsForTheWeekItWasDone() {
    assertThat(weekStartFor(at("2026-03-30T12:00", ZoneOffset.UTC), ZoneOffset.UTC))
        .isEqualTo(MON_30);
    assertThat(weekStartFor(at("2026-04-08T09:00", ZoneOffset.UTC), ZoneOffset.UTC))
        .isEqualTo(LocalDate.of(2026, 4, 6));
  }

  @Test
  void theCloseIsNoonLocalTimeAcrossTheClockChange() {
    // After the spring-forward Sunday, Monday noon in London is 11:00 UTC, not 12:00.
    assertThat(weekStartFor(at("2026-03-30T11:59", LONDON), LONDON)).isEqualTo(MON_23);
    assertThat(weekStartFor(Instant.parse("2026-03-30T11:00:00Z"), LONDON)).isEqualTo(MON_30);
    assertThat(weekStartFor(Instant.parse("2026-03-30T10:59:59Z"), LONDON)).isEqualTo(MON_23);
  }

  @Test
  void usesTheHouseholdsZoneNotUtc() {
    // Sunday 22:00 in Halifax (UTC-3 in summer) is already Monday 01:00 UTC.
    LocalDate julyMonday = LocalDate.of(2026, 7, 6);
    Instant sundayEvening = at("2026-07-12T22:00", HALIFAX);
    assertThat(weekStartFor(sundayEvening, HALIFAX)).isEqualTo(julyMonday);
    // In UTC that is Monday 01:00, before the noon close: last week is still open.
    assertThat(weekStartFor(sundayEvening, ZoneOffset.UTC)).isEqualTo(julyMonday);
    // Monday 11:30 Halifax is 14:30 UTC: still inside the grace in Halifax.
    Instant mondayLateMorning = at("2026-07-13T11:30", HALIFAX);
    assertThat(weekStartFor(mondayLateMorning, HALIFAX)).isEqualTo(julyMonday);
    assertThat(weekStartFor(mondayLateMorning, ZoneOffset.UTC)).isEqualTo(julyMonday.plusDays(7));
  }

  @Test
  void aChoreDueInTheNewWeekDoneOnMondayMorningCountsForTheWeekStillOpen() {
    // Due Monday 30 March, done that morning in Halifax: last week closes at noon, so it counts
    // there, the week Quests and the house figures show until the close.
    assertThat(weekStartFor(at("2026-03-30T11:59", HALIFAX), HALIFAX)).isEqualTo(MON_23);
    assertThat(weekStartFor(at("2026-03-30T12:00", HALIFAX), HALIFAX)).isEqualTo(MON_30);
  }

  @Test
  void theOpenWeekTurnsOverAtMondayNoonLocalTime() {
    // Halifax (UTC-3 in summer, UTC-4 in March): the open week changes at 12:00 local, not at
    // midnight and not at noon UTC.
    assertThat(ProgressWeeks.openWeek(at("2026-03-30T00:00", HALIFAX), HALIFAX)).isEqualTo(MON_23);
    assertThat(ProgressWeeks.openWeek(at("2026-03-30T11:59", HALIFAX), HALIFAX)).isEqualTo(MON_23);
    assertThat(ProgressWeeks.openWeek(at("2026-03-30T12:00", HALIFAX), HALIFAX)).isEqualTo(MON_30);
    // Noon UTC is 08:00 or 09:00 in Halifax: still last week there.
    assertThat(ProgressWeeks.openWeek(Instant.parse("2026-03-30T12:00:00Z"), HALIFAX))
        .isEqualTo(MON_23);
  }
}
