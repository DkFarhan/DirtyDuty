package com.dirtyduty.app.dto.progress;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * The viewer's Progress summary. Points, level and rank belong to the user (summed over every
 * household); {@code thisWeek} is for the requested household only.
 *
 * @param rankTier the avatar ring's rank rim: 0 Rookie–Regular, 1 Veteran–Elite, 2
 *     Guardian–Champion, 3 Master–Mythic
 * @param pointsIntoLevel points earned since reaching the current level
 * @param pointsForNextLevel the size of the current level (points from it to the next); null at the
 *     cap, where {@code pointsIntoLevel} keeps counting
 * @param nextRank the next rank up and the level it starts at; null at the top rank
 * @param streak the member's weekly streak in this household, as of its last closed week
 * @param history the viewer's last 12 closed weeks in this household, oldest first; weeks with no
 *     result are absent
 * @param records the viewer's personal records in this household
 * @param chosenTitle the title the viewer wears here (chosen, else suggested)
 * @param risk the week that closes next, for the streak-at-risk banner on Home
 */
public record ProgressMeResponse(
    long totalPoints,
    int level,
    String rank,
    int rankTier,
    long pointsIntoLevel,
    Long pointsForNextLevel,
    NextRank nextRank,
    ThisWeek thisWeek,
    Streak streak,
    List<HistoryWeek> history,
    Records records,
    ProgressTitlesResponse.WornTitle chosenTitle,
    Risk risk) {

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

  /**
   * The household-local calendar week containing today, named by its Monday.
   *
   * @param counted the viewer's counted chores this week (the weekly close's rules)
   * @param done how many of those are done so far
   */
  public record ThisWeek(
      LocalDate weekStart, long points, long onTimeCount, long lateCount, int counted, int done) {}

  /** One closed week: CLEAN, SHIELD_USED, MISSED or FROZEN. */
  public record HistoryWeek(LocalDate weekStart, String outcome) {}

  /**
   * @param bestWeekChores the most chores done in one closed week
   * @param longestStreak the best weekly streak
   * @param totalChores chores the viewer completed in this household
   * @param onTimeRate on-time share of those (0–1), null before any
   */
  public record Records(
      int bestWeekChores, int longestStreak, long totalChores, BigDecimal onTimeRate) {}

  /**
   * The week that closes next (last week on Monday before noon, else this week) as the
   * streak-at-risk banner needs it. The banner shows from {@code opensAt} until {@code closesAt}
   * while the streak is at least 1, no shield is left, something counted is unfinished and it
   * wasn't dismissed for this week.
   *
   * @param opensAt Saturday 00:00 household time of that week
   * @param closesAt the following Monday 12:00 household time
   * @param counted the viewer's counted chores that week so far
   * @param done how many of those are done
   * @param dismissedWeek the week (its Monday) the banner was last dismissed, or null
   */
  public record Risk(
      LocalDate weekStart,
      OffsetDateTime opensAt,
      OffsetDateTime closesAt,
      int counted,
      int done,
      LocalDate dismissedWeek) {}
}
