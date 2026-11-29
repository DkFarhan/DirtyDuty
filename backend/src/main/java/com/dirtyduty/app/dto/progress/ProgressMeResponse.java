package com.dirtyduty.app.dto.progress;

import java.time.LocalDate;

/**
 * The viewer's Progress summary. Points, level and rank belong to the user (summed over every
 * household); {@code thisWeek} is for the requested household only.
 *
 * @param pointsIntoLevel points earned since reaching the current level
 * @param pointsForNextLevel the size of the current level (points from it to the next); null at the
 *     cap, where {@code pointsIntoLevel} keeps counting
 * @param nextRank the next rank up and the level it starts at; null at the top rank
 */
public record ProgressMeResponse(
    long totalPoints,
    int level,
    String rank,
    long pointsIntoLevel,
    Long pointsForNextLevel,
    NextRank nextRank,
    ThisWeek thisWeek) {

  public record NextRank(String name, int level) {}

  /** The current scoring week (Monday noon to Monday noon, household time), named by its Monday. */
  public record ThisWeek(LocalDate weekStart, long points, long onTimeCount, long lateCount) {}
}
