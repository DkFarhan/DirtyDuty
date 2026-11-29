package com.dirtyduty.app.progress;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ProgressLevelsTest {

  @Test
  void rankBoundariesMatchThePointsTable() {
    assertThat(ProgressLevels.pointsToReach(1)).isZero();
    assertThat(ProgressLevels.pointsToReach(2)).isEqualTo(100);
    assertThat(ProgressLevels.pointsToReach(5)).isEqualTo(640);
    assertThat(ProgressLevels.pointsToReach(10)).isEqualTo(2_340);
    assertThat(ProgressLevels.pointsToReach(15)).isEqualTo(5_040);
    assertThat(ProgressLevels.pointsToReach(45)).isEqualTo(42_240);

    assertThat(ProgressLevels.levelFor(639)).isEqualTo(4);
    assertThat(ProgressLevels.levelFor(640)).isEqualTo(5);
    assertThat(ProgressLevels.rankFor(4)).isEqualTo(ProgressLevels.Rank.ROOKIE);
    assertThat(ProgressLevels.rankFor(ProgressLevels.levelFor(640)))
        .isEqualTo(ProgressLevels.Rank.RECRUIT);
    assertThat(ProgressLevels.rankFor(ProgressLevels.levelFor(2_340)))
        .isEqualTo(ProgressLevels.Rank.REGULAR);
    assertThat(ProgressLevels.rankFor(ProgressLevels.levelFor(5_039)))
        .isEqualTo(ProgressLevels.Rank.REGULAR);
    assertThat(ProgressLevels.rankFor(ProgressLevels.levelFor(5_040)))
        .isEqualTo(ProgressLevels.Rank.VETERAN);
    assertThat(ProgressLevels.rankFor(ProgressLevels.levelFor(42_239)))
        .isEqualTo(ProgressLevels.Rank.LEGEND);
    assertThat(ProgressLevels.rankFor(ProgressLevels.levelFor(42_240)))
        .isEqualTo(ProgressLevels.Rank.MYTHIC);

    assertThat(ProgressLevels.costOfLevel(1)).isEqualTo(100);
    assertThat(ProgressLevels.costOfLevel(5)).isEqualTo(260);
    assertThat(ProgressLevels.nextRank(4)).isEqualTo(ProgressLevels.Rank.RECRUIT);
    assertThat(ProgressLevels.nextRank(45)).isNull();
  }

  @Test
  void levelIsCappedAtFiftyWhilePointsKeepCounting() {
    long reachFifty = ProgressLevels.pointsToReach(50);
    assertThat(ProgressLevels.levelFor(0)).isEqualTo(1);
    assertThat(ProgressLevels.levelFor(-30)).isEqualTo(1);
    assertThat(ProgressLevels.levelFor(reachFifty - 1)).isEqualTo(49);
    assertThat(ProgressLevels.levelFor(reachFifty)).isEqualTo(50);
    assertThat(ProgressLevels.levelFor(reachFifty * 10)).isEqualTo(50);
    assertThat(ProgressLevels.rankFor(50)).isEqualTo(ProgressLevels.Rank.MYTHIC);
  }
}
