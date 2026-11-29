package com.dirtyduty.app.progress;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.progress.WeekRules.HouseClose;
import com.dirtyduty.app.progress.WeekRules.HouseOutcome;
import com.dirtyduty.app.progress.WeekRules.HouseState;
import com.dirtyduty.app.progress.WeekRules.MemberClose;
import com.dirtyduty.app.progress.WeekRules.MemberOutcome;
import com.dirtyduty.app.progress.WeekRules.MemberState;
import com.dirtyduty.app.progress.WeekRules.RankEntry;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class WeekRulesTest {
  private static final LocalDate WEEK = LocalDate.of(2026, 11, 23);
  private static final LocalDate EARLIER = LocalDate.of(2026, 10, 5);

  @Test
  void aCleanWeekGrowsTheStreakAndEveryFourthEarnsAShieldUpToTwo() {
    MemberClose first = WeekRules.closeMember(MemberState.start(), 3, 0, WEEK);
    assertThat(first.outcome()).isEqualTo(MemberOutcome.CLEAN);
    assertThat(first.after()).isEqualTo(new MemberState(1, 1, 0, 1, null));

    MemberClose fourth = WeekRules.closeMember(new MemberState(3, 7, 0, 3, EARLIER), 2, 0, WEEK);
    assertThat(fourth.after()).isEqualTo(new MemberState(4, 7, 1, 0, EARLIER));

    MemberClose capped = WeekRules.closeMember(new MemberState(11, 11, 2, 3, null), 1, 0, WEEK);
    assertThat(capped.after()).isEqualTo(new MemberState(12, 12, 2, 0, null));
  }

  @Test
  void anUnfinishedChoreSpendsAShieldOrBreaksTheStreak() {
    MemberClose shielded = WeekRules.closeMember(new MemberState(6, 9, 2, 2, null), 4, 1, WEEK);
    assertThat(shielded.outcome()).isEqualTo(MemberOutcome.SHIELD_USED);
    assertThat(shielded.after()).isEqualTo(new MemberState(6, 9, 1, 0, null));

    MemberClose missed = WeekRules.closeMember(new MemberState(6, 9, 0, 2, EARLIER), 4, 4, WEEK);
    assertThat(missed.outcome()).isEqualTo(MemberOutcome.MISSED);
    assertThat(missed.after()).isEqualTo(new MemberState(0, 9, 0, 0, WEEK));
  }

  @Test
  void aWeekWithNothingCountedIsFrozen() {
    MemberState before = new MemberState(5, 8, 1, 2, EARLIER);
    MemberClose frozen = WeekRules.closeMember(before, 0, 0, WEEK);
    assertThat(frozen.outcome()).isEqualTo(MemberOutcome.FROZEN);
    assertThat(frozen.after()).isEqualTo(before);
  }

  @Test
  void theHouseMeetsItsGoalAtNinetyPercentOrSpendsItsShieldOrMisses() {
    HouseClose met = WeekRules.closeHouse(new HouseState(3, 5, 0, 0), 10, 9, 5);
    assertThat(met.outcome()).isEqualTo(HouseOutcome.MET);
    assertThat(met.perfect()).isFalse();
    assertThat(met.after()).isEqualTo(new HouseState(4, 5, 0, 0));

    HouseClose shielded = WeekRules.closeHouse(new HouseState(3, 5, 1, 2), 10, 8, 8);
    assertThat(shielded.outcome()).isEqualTo(HouseOutcome.SHIELD_USED);
    assertThat(shielded.after()).isEqualTo(new HouseState(3, 5, 0, 2));

    HouseClose missed = WeekRules.closeHouse(new HouseState(3, 5, 0, 1), 10, 8, 8);
    assertThat(missed.outcome()).isEqualTo(HouseOutcome.MISSED);
    assertThat(missed.after()).isEqualTo(new HouseState(0, 5, 0, 1));

    HouseState before = new HouseState(2, 2, 1, 1);
    HouseClose frozen = WeekRules.closeHouse(before, 0, 0, 0);
    assertThat(frozen.outcome()).isEqualTo(HouseOutcome.FROZEN);
    assertThat(frozen.after()).isEqualTo(before);
  }

  @Test
  void everyThirdPerfectWeekEarnsTheHouseShieldWhichCapsAtOne() {
    HouseClose second = WeekRules.closeHouse(new HouseState(1, 1, 0, 1), 4, 4, 4);
    assertThat(second.perfect()).isTrue();
    assertThat(second.after()).isEqualTo(new HouseState(2, 2, 0, 2));

    HouseClose third = WeekRules.closeHouse(second.after(), 4, 4, 4);
    assertThat(third.after()).isEqualTo(new HouseState(3, 3, 1, 0));

    // Already holding one: it stays one and the count still restarts.
    HouseClose capped = WeekRules.closeHouse(new HouseState(7, 7, 1, 2), 5, 5, 5);
    assertThat(capped.after()).isEqualTo(new HouseState(8, 8, 1, 0));

    // All done but one late: met, not perfect.
    HouseClose late = WeekRules.closeHouse(new HouseState(0, 0, 0, 2), 5, 5, 4);
    assertThat(late.perfect()).isFalse();
    assertThat(late.after().perfectWeeks()).isEqualTo(2);
  }

  @Test
  void rankingBreaksTiesByOnTimeRateThenUserId() {
    UUID a = UUID.fromString("00000000-0000-0000-0000-00000000000a");
    UUID b = UUID.fromString("00000000-0000-0000-0000-00000000000b");
    UUID c = UUID.fromString("00000000-0000-0000-0000-00000000000c");
    UUID d = UUID.fromString("00000000-0000-0000-0000-00000000000d");
    List<RankEntry> ranked =
        WeekRules.rank(
            List.of(
                new RankEntry(d, 40, null),
                new RankEntry(c, 40, new BigDecimal("0.5000")),
                new RankEntry(b, 40, new BigDecimal("1.0000")),
                new RankEntry(a, 40, new BigDecimal("0.5000")),
                new RankEntry(UUID.randomUUID(), 90, null)));
    assertThat(ranked.stream().skip(1).map(RankEntry::userId)).containsExactly(b, a, c, d);
    assertThat(ranked.getFirst().points()).isEqualTo(90);
  }
}
