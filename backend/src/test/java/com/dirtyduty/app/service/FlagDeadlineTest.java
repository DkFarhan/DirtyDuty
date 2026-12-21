package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

/** F53: the one rule for "the deadline came from Needs doing". */
class FlagDeadlineTest {
  private static final OffsetDateTime FLAG = OffsetDateTime.parse("2026-12-21T09:30:00Z");

  @Test
  void anOpenWhenNeededJobWhoseDeadlineIsTheFlagTime() {
    assertThat(FlagDeadline.fromFlag("AS_NEEDED", "PENDING", FLAG, null, FLAG)).isTrue();
    assertThat(FlagDeadline.fromFlag("AS_NEEDED", "SUBMITTED", FLAG, null, FLAG)).isTrue();
    // The same instant in another offset is the same deadline.
    assertThat(
            FlagDeadline.fromFlag(
                "AS_NEEDED",
                "PENDING",
                FLAG,
                null,
                FLAG.withOffsetSameInstant(ZoneOffset.ofHours(-4))))
        .isTrue();
  }

  @Test
  void aLaterFlagKeepsTheDeadlineTheFirstOneSet() {
    OffsetDateTime again = FLAG.plusHours(2).plusMinutes(30);
    assertThat(FlagDeadline.fromFlag("AS_NEEDED", "PENDING", again, FLAG, FLAG)).isTrue();
    // A replanned deadline that is neither flag's is not from a flag.
    assertThat(FlagDeadline.fromFlag("AS_NEEDED", "PENDING", again, FLAG, FLAG.minusHours(1)))
        .isFalse();
  }

  @Test
  void notWhenThePlannedDeadlineWasEarlierOrItIsNotAnOpenFlaggedJob() {
    assertThat(FlagDeadline.fromFlag("AS_NEEDED", "PENDING", FLAG, null, FLAG.minusHours(1)))
        .isFalse();
    assertThat(FlagDeadline.fromFlag("AS_NEEDED", "PENDING", null, null, FLAG)).isFalse();
    assertThat(FlagDeadline.fromFlag("AS_NEEDED", "PENDING", FLAG, null, null)).isFalse();
    assertThat(FlagDeadline.fromFlag("AS_NEEDED", "COMPLETED", FLAG, null, FLAG)).isFalse();
    assertThat(FlagDeadline.fromFlag("CALENDAR", "PENDING", FLAG, null, FLAG)).isFalse();
    assertThat(FlagDeadline.fromFlag("AFTER_COMPLETION", "PENDING", FLAG, null, FLAG)).isFalse();
  }
}
