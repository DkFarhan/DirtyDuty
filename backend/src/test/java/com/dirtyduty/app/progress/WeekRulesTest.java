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
  void theStreakIsAtRiskOnlyWithAStreakNoShieldAndSomethingLeft() {
    // The banner's cases (lib/progress/stories.ts riskBanner): 2 of 4 left on a 4-week streak.
    assertThat(WeekRules.choresLeftToKeepStreak(4, 0, 4, 2)).isEqualTo(2);
    assertThat(WeekRules.choresLeftToKeepStreak(1, 0, 1, 0)).isEqualTo(1);
    // No streak to lose, a shield would cover the week, or everything is done: not at risk.
    assertThat(WeekRules.choresLeftToKeepStreak(0, 0, 4, 2)).isZero();
    assertThat(WeekRules.choresLeftToKeepStreak(4, 1, 4, 2)).isZero();
    assertThat(WeekRules.choresLeftToKeepStreak(4, 0, 4, 4)).isZero();
    assertThat(WeekRules.choresLeftToKeepStreak(4, 0, 0, 0)).isZero();
    // A shield really does hold it: the same week closes as SHIELD_USED, streak kept.
    MemberState shielded = new MemberState(4, 4, 1, 0, null);
    assertThat(WeekRules.closeMember(shielded, 4, 2, EARLIER).after().currentStreak()).isEqualTo(4);
    MemberState bare = new MemberState(4, 4, 0, 0, null);
    assertThat(WeekRules.closeMember(bare, 4, 2, EARLIER).after().currentStreak()).isZero();
  }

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

  @Test
  void aSoloHouseFollowsTheMembersOwnStreakNotTheNinetyPercentGoal() {
    HouseState house = new HouseState(5, 5, 1, 0);
    // 9 of 10 done meets the house goal, but the member left one unfinished with no shield.
    MemberClose missed = WeekRules.closeMember(new MemberState(5, 5, 0, 1, null), 10, 1, WEEK);
    HouseClose broken = WeekRules.closeSoloHouse(house, missed, 10, 9, 9);
    assertThat(broken.outcome()).isEqualTo(HouseOutcome.MISSED);
    assertThat(broken.after()).isEqualTo(new HouseState(0, 5, 1, 0)); // the house shield is kept

    MemberClose clean = WeekRules.closeMember(new MemberState(5, 5, 0, 1, null), 3, 0, WEEK);
    HouseClose grown = WeekRules.closeSoloHouse(house, clean, 3, 3, 3);
    assertThat(grown.outcome()).isEqualTo(HouseOutcome.MET);
    assertThat(grown.perfect()).isTrue();
    assertThat(grown.after().streak()).isEqualTo(6);
    assertThat(grown.after().bestStreak()).isEqualTo(6);

    MemberClose shielded = WeekRules.closeMember(new MemberState(5, 5, 1, 1, null), 3, 1, WEEK);
    assertThat(WeekRules.closeSoloHouse(house, shielded, 3, 2, 2).outcome())
        .isEqualTo(HouseOutcome.SHIELD_USED);
    MemberClose frozen = WeekRules.closeMember(new MemberState(5, 5, 0, 1, null), 0, 0, WEEK);
    HouseClose quiet = WeekRules.closeSoloHouse(house, frozen, 0, 0, 0);
    assertThat(quiet.outcome()).isEqualTo(HouseOutcome.FROZEN);
    assertThat(quiet.after().streak()).isEqualTo(5);
  }

  @Test
  void choresToCloseTheGapRoundUpAndNeedAGapAndAnOnTimeAverage() {
    assertThat(ProgressStoriesService.choresToClose(80, 60, 2)).isEqualTo(3); // 80 / 30
    assertThat(ProgressStoriesService.choresToClose(60, 60, 2)).isEqualTo(2); // exactly 2
    assertThat(ProgressStoriesService.choresToClose(1, 50, 1)).isEqualTo(1);
    assertThat(ProgressStoriesService.choresToClose(0, 60, 2)).isNull(); // first, or tied
    assertThat(ProgressStoriesService.choresToClose(80, 0, 0)).isNull(); // nothing on time
  }
}
