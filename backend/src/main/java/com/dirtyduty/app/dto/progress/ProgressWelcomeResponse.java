package com.dirtyduty.app.dto.progress;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * The one-time Welcome to Progress. While {@code show} is false everything else is null: the
 * Welcome was already finished or skipped (once per user, across households).
 *
 * @param start Welcome 2, where the viewer starts
 * @param medals Welcome 3, the earned medals in the order they are revealed: by date, with the
 *     rarest held back for last
 * @param revealMedals whether Welcome 3 shows (two or more medals earned)
 * @param cabinet the closing line of Welcome 3
 * @param week the closed week this Welcome covers; sent back with the seen request, which caps the
 *     orb and recap marks to it
 */
public record ProgressWelcomeResponse(
    boolean show,
    Start start,
    List<RevealMedal> medals,
    Boolean revealMedals,
    Cabinet cabinet,
    LocalDate week) {

  public static ProgressWelcomeResponse hidden() {
    return new ProgressWelcomeResponse(false, null, null, null, null, null);
  }

  /**
   * @param totalChores chores the viewer completed in this household (the ledger)
   * @param joinedMonth the 1st of the household-local month the viewer joined this household
   * @param weekCounted the viewer's counted chores this week, for the avatar ring
   * @param weekDone how many of those are done
   * @param streak the viewer's current streak here
   * @param orb the streak orb held now; null before week 1
   * @param medalsUnlocked earned medal families (each at its highest tier)
   * @param rarest the rarest earned medal; null before the first
   * @param title the title the viewer wears here (chosen, else suggested)
   */
  public record Start(
      long totalChores,
      LocalDate joinedMonth,
      int level,
      String rank,
      int rankTier,
      long totalPoints,
      int weekCounted,
      int weekDone,
      int streak,
      String orb,
      int medalsUnlocked,
      RevealMedal rarest,
      ProgressTitlesResponse.WornTitle title) {}

  /**
   * One earned medal at its highest tier.
   *
   * @param reason the reason line ("You took over a chore for a housemate.")
   * @param rarest true for the rarest one (the gold sunburst)
   */
  public record RevealMedal(
      String key, int tier, String name, String reason, OffsetDateTime earnedAt, boolean rarest) {}

  /**
   * @param earnedCount medals earned
   * @param toUnlock medal families not earned yet
   * @param closestNext the closest next tier's name, or null when there is none
   */
  public record Cabinet(int earnedCount, int toUnlock, String closestNext) {}
}
