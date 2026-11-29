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
 * @param streak the member's weekly streak in this household, as of its last closed week
 */
public record ProgressMeResponse(
    long totalPoints,
    int level,
    String rank,
    long pointsIntoLevel,
    Long pointsForNextLevel,
    NextRank nextRank,
    ThisWeek thisWeek,
    Streak streak) {

  public record NextRank(String name, int level) {}

  /**
   * @param shieldProgress clean weeks towards the next shield (0–3; the 4th earns it)
   * @param currentOrb orb id from the streak ladder (matches the frontend catalog); null before
   *     week 1
   * @param nextOrb null once Eternal is held
   * @param weeksToNextOrb clean weeks still needed for {@code nextOrb}; null with it
   * @param brokenWeek the Monday of the last week the streak broke, or null
   */
  public record Streak(
      int current,
      int best,
      int shields,
      int shieldProgress,
      String currentOrb,
      String nextOrb,
      Integer weeksToNextOrb,
      LocalDate brokenWeek) {}

  /** The household-local calendar week containing today, named by its Monday. */
  public record ThisWeek(LocalDate weekStart, long points, long onTimeCount, long lateCount) {}
}
