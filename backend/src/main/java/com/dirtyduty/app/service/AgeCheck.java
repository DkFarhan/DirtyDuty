package com.dirtyduty.app.service;

import com.dirtyduty.app.dto.auth.BirthMonth;
import com.dirtyduty.app.exception.InvalidBirthMonthException;
import java.time.Clock;
import java.time.YearMonth;
import java.time.ZoneOffset;
import org.springframework.stereotype.Component;

/**
 * Whether someone is 13 or over, from the month and year they were born. The day isn't asked, so
 * they count as 13 from the first day of the month after their 13th birthday month (UTC).
 */
@Component
public class AgeCheck {
  static final int MINIMUM_AGE = 13;
  static final int MAXIMUM_AGE = 120;

  private final Clock clock;

  public AgeCheck(Clock clock) {
    this.clock = clock;
  }

  /**
   * @throws InvalidBirthMonthException when it is missing, not a month, in the future, or makes
   *     them more than 120
   */
  public boolean isOldEnough(BirthMonth bornIn) {
    if (bornIn == null
        || bornIn.month() == null
        || bornIn.year() == null
        || bornIn.month() < 1
        || bornIn.month() > 12
        || bornIn.year() < 1
        || bornIn.year() > 9999) {
      throw new InvalidBirthMonthException();
    }
    YearMonth now = YearMonth.now(clock.withZone(ZoneOffset.UTC));
    YearMonth born = YearMonth.of(bornIn.year(), bornIn.month());
    if (born.isAfter(now) || born.plusYears(MAXIMUM_AGE + 1).isBefore(now)) {
      throw new InvalidBirthMonthException();
    }
    return born.plusYears(MINIMUM_AGE).isBefore(now);
  }
}
