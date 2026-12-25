package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.auth.BirthMonth;
import com.dirtyduty.app.exception.InvalidBirthMonthException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class AgeCheckTest {
  @ParameterizedTest(name = "at {0}, born {1}/{2}: {3}")
  @CsvSource({
    // The 13th birthday month itself doesn't count yet; the first day of the next one does.
    "2026-06-01T00:00:00Z, 6, 2013, false",
    "2026-06-30T23:59:59Z, 6, 2013, false",
    "2026-07-01T00:00:00Z, 6, 2013, true",
    "2026-07-01T00:00:00Z, 7, 2013, false",
    // Across the year change.
    "2026-12-31T23:59:59Z, 12, 2013, false",
    "2027-01-01T00:00:00Z, 12, 2013, true",
    "2027-01-01T00:00:00Z, 1, 2014, false",
    // Leap years: February has 29 days when they turn 13, or was when they were born.
    "2028-02-29T23:59:59Z, 2, 2015, false",
    "2028-03-01T00:00:00Z, 2, 2015, true",
    "2025-02-28T23:59:59Z, 2, 2012, false",
    "2025-03-01T00:00:00Z, 2, 2012, true",
    // Born this month, and the oldest age accepted.
    "2026-06-15T12:00:00Z, 6, 2026, false",
    "2026-06-15T12:00:00Z, 6, 1905, true"
  })
  void countsAsThirteenFromTheMonthAfterTheBirthdayMonth(
      Instant now, int month, int year, boolean oldEnough) {
    assertThat(at(now, ZoneOffset.UTC).isOldEnough(new BirthMonth(month, year)))
        .isEqualTo(oldEnough);
  }

  @Test
  void theServersTimeZoneMakesNoDifference() {
    AgeCheck check = at(Instant.parse("2026-07-01T00:30:00Z"), ZoneId.of("America/Halifax"));
    assertThat(check.isOldEnough(new BirthMonth(6, 2013))).isTrue();
  }

  @ParameterizedTest(name = "born {0}/{1}")
  @CsvSource({
    "7,2026", "1,2027", "5,1905", "1,1800", "0,1990", "13,1990", "1,0", "1,99999", ",1990", "1,"
  })
  void futureTooOldAndImpossibleAnswersAreRejectedWithoutRepeatingThem(
      Integer month, Integer year) {
    AgeCheck check = at(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC);
    assertThatThrownBy(() -> check.isOldEnough(new BirthMonth(month, year)))
        .isInstanceOf(InvalidBirthMonthException.class)
        .hasMessage("Choose the month and year you were born.");
  }

  @Test
  void aMissingAnswerIsRejectedAndAnAnswerDoesNotPrintItself() {
    AgeCheck check = at(Instant.parse("2026-06-15T12:00:00Z"), ZoneOffset.UTC);
    assertThatThrownBy(() -> check.isOldEnough(null))
        .isInstanceOf(InvalidBirthMonthException.class);
    assertThat(new BirthMonth(7, 1990)).hasToString("BirthMonth[hidden]");
  }

  private static AgeCheck at(Instant now, ZoneId zone) {
    return new AgeCheck(Clock.fixed(now, zone));
  }
}
