package com.dirtyduty.app.progress;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MonthRulesTest {
  private static final UUID A = UUID.fromString("00000000-0000-0000-0000-00000000000a");
  private static final UUID B = UUID.fromString("00000000-0000-0000-0000-00000000000b");
  private static final UUID C = UUID.fromString("00000000-0000-0000-0000-00000000000c");
  private static final Instant T = Instant.parse("2026-10-20T10:00:00Z");

  private static MonthRules.MemberMonth member(
      UUID id, int counted, int done, int onTime, long points, int helps, Instant lastDoneAt) {
    return new MonthRules.MemberMonth(id, counted, done, onTime, points, helps, lastDoneAt);
  }

  @Test
  void awardsNeedTwoMembersWithThreeChoresEach() {
    MonthRules.Outcome solo =
        MonthRules.decide(
            List.of(member(A, 5, 5, 5, 100, 2, T), member(B, 2, 2, 2, 40, 1, T)), true);
    assertThat(solo.qualified()).isEqualTo(1);
    assertThat(solo.awarded()).isFalse();
    assertThat(solo.fame()).isEmpty();
    assertThat(solo.shameDecided()).isFalse();

    MonthRules.Outcome pair =
        MonthRules.decide(
            List.of(member(A, 3, 3, 3, 60, 0, T), member(B, 3, 2, 1, 40, 0, T)), false);
    assertThat(pair.awarded()).isTrue();
    assertThat(pair.mvp().userId()).isEqualTo(A);
    assertThat(pair.mostReliable().userId()).isEqualTo(A);
    assertThat(pair.bestTeammate()).as("no helps, no Best Teammate").isNull();
    assertThat(pair.shameDecided()).isFalse();
  }

  @Test
  void aNonQualifierNeverWinsEvenWithTheMostPoints() {
    MonthRules.Outcome outcome =
        MonthRules.decide(
            List.of(
                member(A, 3, 3, 3, 60, 0, T),
                member(B, 3, 3, 3, 50, 1, T),
                member(C, 2, 2, 2, 500, 9, T)),
            false);
    assertThat(outcome.mvp().userId()).isEqualTo(A);
    assertThat(outcome.bestTeammate().userId()).isEqualTo(B);
  }

  @Test
  void mvpTiesGoToOnTimeRateThenDoneThenTheEarlierLastChore() {
    // Same points: the better on-time rate (on time ÷ counted) wins.
    assertThat(
            MonthRules.decide(
                    List.of(member(A, 4, 4, 3, 80, 0, T), member(B, 4, 4, 4, 80, 0, T)), false)
                .mvp()
                .userId())
        .isEqualTo(B);
    // Same rate (2/3 = 4/6): more chores done wins.
    assertThat(
            MonthRules.decide(
                    List.of(member(A, 3, 2, 2, 80, 0, T), member(B, 6, 5, 4, 80, 0, T)), false)
                .mvp()
                .userId())
        .isEqualTo(B);
    // Same rate and done: whoever finished their last chore earlier.
    assertThat(
            MonthRules.decide(
                    List.of(
                        member(A, 3, 3, 3, 80, 0, T),
                        member(B, 3, 3, 3, 80, 0, T.minusSeconds(60))),
                    false)
                .mvp()
                .userId())
        .isEqualTo(B);
    // Everything equal: exactly one winner, by id.
    assertThat(
            MonthRules.decide(
                    List.of(member(B, 3, 3, 3, 80, 0, T), member(A, 3, 3, 3, 80, 0, T)), false)
                .mvp()
                .userId())
        .isEqualTo(A);
  }

  @Test
  void mostReliableAndBestTeammateUseTheSameTieBreaks() {
    MonthRules.Outcome outcome =
        MonthRules.decide(
            List.of(
                member(A, 4, 4, 4, 10, 2, T),
                member(B, 3, 3, 3, 10, 2, T.minusSeconds(5)),
                member(C, 5, 4, 4, 10, 1, T)),
            false);
    // A and B are both 100% on time: A has done more.
    assertThat(outcome.mostReliable().userId()).isEqualTo(A);
    // A and B both helped twice, both 100%: A has done more.
    assertThat(outcome.bestTeammate().userId()).isEqualTo(A);
  }

  @Test
  void shameGoesToTheMostUnfinishedThenTheLowerDoneRateThenTheEarlierLastChore() {
    MonthRules.Outcome mostUnfinished =
        MonthRules.decide(List.of(member(A, 5, 3, 3, 0, 0, T), member(B, 3, 2, 2, 0, 0, T)), true);
    assertThat(mostUnfinished.shame().userId()).isEqualTo(A);

    // Both left 1: 2/3 done is lower than 4/5.
    MonthRules.Outcome lowerRate =
        MonthRules.decide(List.of(member(A, 5, 4, 4, 0, 0, T), member(B, 3, 2, 2, 0, 0, T)), true);
    assertThat(lowerRate.shame().userId()).isEqualTo(B);

    // Same unfinished and rate: the one who stopped earlier (did nothing at all counts earliest).
    MonthRules.Outcome idle =
        MonthRules.decide(
            List.of(member(A, 3, 0, 0, 0, 0, null), member(B, 3, 0, 0, 0, 0, null)), true);
    assertThat(idle.shame().userId()).isEqualTo(A);
    MonthRules.Outcome earlier =
        MonthRules.decide(
            List.of(
                member(A, 3, 2, 2, 0, 0, T),
                member(B, 3, 2, 2, 0, 0, T.minusSeconds(3600)),
                member(C, 3, 3, 3, 0, 0, T)),
            true);
    assertThat(earlier.shame().userId()).isEqualTo(B);
  }

  @Test
  void aCleanMonthDecidesShameWithNobody() {
    MonthRules.Outcome clean =
        MonthRules.decide(
            List.of(member(A, 3, 3, 3, 60, 0, T), member(B, 3, 3, 1, 45, 0, T)), true);
    assertThat(clean.shameDecided()).isTrue();
    assertThat(clean.shame()).isNull();
  }

  @Test
  void theJokeTitleIsStableAndNeverRepeatsThePreviousOne() {
    UUID household = UUID.randomUUID();
    LocalDate month = LocalDate.of(2026, 10, 1);
    String first = MonthRules.jokeTitleKey(household, month, null);
    assertThat(MonthRules.jokeTitleKey(household, month, null)).isEqualTo(first);
    assertThat(MonthRules.JOKE_TITLES).containsKey(first).hasSize(10);
    assertThat(MonthRules.jokeTitleKey(household, month, first)).isNotEqualTo(first);
    assertThat(MonthRules.jokeTitle("gone_from_the_catalog")).isEqualTo("Dust Bunny of the Month");
  }

  @Test
  void aMonthClosesOnTheFirstAtNoonLocal() {
    ZoneId toronto = ZoneId.of("America/Toronto");
    LocalDate october = LocalDate.of(2026, 10, 1);
    assertThat(MonthRules.closesAt(october, toronto))
        .isEqualTo(Instant.parse("2026-11-01T17:00:00Z")); // EST: DST ended at 2 AM that day
    assertThat(MonthRules.latestClosedMonth(Instant.parse("2026-11-01T16:59:59Z"), toronto))
        .isEqualTo(LocalDate.of(2026, 9, 1));
    assertThat(MonthRules.latestClosedMonth(Instant.parse("2026-11-01T17:00:00Z"), toronto))
        .isEqualTo(october);
    assertThat(MonthRules.opensAt(october, ZoneOffset.UTC))
        .isEqualTo(Instant.parse("2026-10-01T00:00:00Z"));
  }
}
