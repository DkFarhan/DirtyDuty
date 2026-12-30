package com.dirtyduty.app.progress;

import static com.dirtyduty.app.progress.ProgressWeeks.scoringWeek;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** The week a finished chore and its points count in: the chore's own, while that is open. */
class WeekStartForTest {
  private static final ZoneId LONDON = ZoneId.of("Europe/London");
  private static final ZoneId HALIFAX = ZoneId.of("America/Halifax");

  // 2026-03-23 and 2026-03-30 are Mondays; London moves to BST on Sunday 2026-03-29.
  private static final LocalDate MON_23 = LocalDate.of(2026, 3, 23);
  private static final LocalDate MON_30 = LocalDate.of(2026, 3, 30);
  private static final LocalDate APR_6 = LocalDate.of(2026, 4, 6);

  private static Instant at(String localDateTime, ZoneId zone) {
    return LocalDateTime.parse(localDateTime).atZone(zone).toInstant();
  }

  /** The week of a calendar chore with this local deadline, done at this local time. */
  private static LocalDate week(String due, String done, ZoneId zone) {
    return week(due, done, "CALENDAR", zone);
  }

  private static LocalDate week(String due, String done, String kind, ZoneId zone) {
    OffsetDateTime dueAt = at(due, zone).atOffset(ZoneOffset.UTC);
    return scoringWeek(at(done, zone), dueAt, LocalDateTime.parse(due).toLocalDate(), kind, zone);
  }

  @Test
  void aSundayChoreDoneByMondayNoonIsLastWeeks() {
    assertThat(week("2026-03-29T18:00", "2026-03-29T17:00", HALIFAX)).isEqualTo(MON_23);
    assertThat(week("2026-03-29T23:59", "2026-03-30T00:00", HALIFAX)).isEqualTo(MON_23);
    assertThat(week("2026-03-29T18:00", "2026-03-30T09:00", HALIFAX)).isEqualTo(MON_23);
    assertThat(week("2026-03-29T18:00", "2026-03-30T11:59", HALIFAX)).isEqualTo(MON_23);
  }

  @Test
  void aMondayChoreDoneOnMondayMorningIsThisWeeks() {
    assertThat(week("2026-03-30T18:00", "2026-03-30T00:00", HALIFAX)).isEqualTo(MON_30);
    assertThat(week("2026-03-30T18:00", "2026-03-30T09:00", HALIFAX)).isEqualTo(MON_30);
  }

  @Test
  void aChoreDoneEarlyIsStillItsOwnWeeks() {
    assertThat(week("2026-04-01T18:00", "2026-03-28T10:00", HALIFAX)).isEqualTo(MON_30);
    assertThat(week("2026-04-08T18:00", "2026-03-28T10:00", HALIFAX)).isEqualTo(APR_6);
  }

  @Test
  void aChoreWhoseWeekHasClosedIsTheWeeksItIsDoneIn() {
    assertThat(week("2026-03-29T18:00", "2026-03-30T12:00", HALIFAX)).isEqualTo(MON_30);
    assertThat(week("2026-03-27T18:00", "2026-04-05T23:59", HALIFAX)).isEqualTo(MON_30);
    // The calendar week, also on a Monday morning.
    assertThat(week("2026-03-27T18:00", "2026-04-06T09:00", HALIFAX)).isEqualTo(APR_6);
  }

  @Test
  void aWhenNeededJobIsTheWeeksItIsDoneInWhateverItsDeadline() {
    String done = "2026-03-30T09:00";
    assertThat(week("2026-03-29T18:00", done, "AS_NEEDED", HALIFAX)).isEqualTo(MON_30);
    assertThat(week("2026-04-20T18:00", done, "AS_NEEDED", HALIFAX)).isEqualTo(MON_30);
    assertThat(scoringWeek(at(done, HALIFAX), null, MON_23, "AS_NEEDED", HALIFAX))
        .isEqualTo(MON_30);
  }

  @Test
  void aChoreWithoutADeadlineGoesByItsDay() {
    LocalDate sunday = LocalDate.of(2026, 3, 29);
    assertThat(scoringWeek(at("2026-03-30T09:00", HALIFAX), null, sunday, null, HALIFAX))
        .isEqualTo(MON_23);
    // It is late only once its week has closed.
    assertThat(ProgressWeeks.lateFrom(null, sunday, null, HALIFAX).toInstant())
        .isBetween(at("2026-03-30T11:59", HALIFAX), at("2026-03-30T12:00", HALIFAX));
    assertThat(ProgressWeeks.lateFrom(null, sunday, "AS_NEEDED", HALIFAX)).isNull();
  }

  @Test
  void midnightAndTheCloseAreLocalTimeAcrossTheClockChange() {
    // After the spring-forward Sunday, Monday noon in London is 11:00 UTC, not 12:00.
    OffsetDateTime sunday = OffsetDateTime.parse("2026-03-29T17:00:00Z");
    LocalDate day = LocalDate.of(2026, 3, 29);
    assertThat(scoringWeek(Instant.parse("2026-03-30T10:59:59Z"), sunday, day, null, LONDON))
        .isEqualTo(MON_23);
    assertThat(scoringWeek(Instant.parse("2026-03-30T11:00:00Z"), sunday, day, null, LONDON))
        .isEqualTo(MON_30);
    // Due Sunday 22:30 in London is still Sunday; 23:30 UTC is already Monday there.
    assertThat(
            scoringWeek(
                Instant.parse("2026-03-29T20:00:00Z"),
                OffsetDateTime.parse("2026-03-29T23:30:00Z"),
                MON_30,
                null,
                LONDON))
        .isEqualTo(MON_30);
    // Sunday 22:00 in Halifax is already Monday 01:00 UTC.
    assertThat(week("2026-07-12T22:00", "2026-07-12T21:00", HALIFAX))
        .isEqualTo(LocalDate.of(2026, 7, 6));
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
