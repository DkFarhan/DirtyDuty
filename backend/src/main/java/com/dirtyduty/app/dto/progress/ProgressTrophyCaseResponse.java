package com.dirtyduty.app.dto.progress;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * The trophy case's medals: one medal per family earned, shown at its highest tier.
 *
 * @param earnedCount families with at least one tier earned
 * @param toUnlockCount families that can be earned now and have no tier yet
 * @param centrepiece the rarest earned medal, or null before the first
 * @param earned every earned family at its highest tier, oldest first
 * @param closestToNext families with a next tier and some progress, closest first
 * @param stillToEarn families that can be earned now with no progress yet
 */
public record ProgressTrophyCaseResponse(
    int earnedCount,
    int toUnlockCount,
    Medal centrepiece,
    List<Medal> earned,
    List<NextTier> closestToNext,
    List<Locked> stillToEarn) {

  /**
   * @param key the family key (the frontend picks the icon from it)
   * @param family the family's name
   * @param name the tier's name
   * @param count events counted so far
   * @param unit what is counted, for "7 perfect weeks so far"
   */
  public record Medal(
      String key,
      String family,
      int tier,
      int maxTier,
      String name,
      OffsetDateTime earnedAt,
      long count,
      String unit) {}

  /**
   * @param tier the tier earned so far (0 for none)
   * @param name the next tier's name
   * @param previousName the tier earned so far, or null
   * @param current events counted so far
   * @param target the next tier's threshold
   */
  public record NextTier(
      String key,
      String family,
      int tier,
      int maxTier,
      String name,
      String previousName,
      long current,
      int target) {}

  /**
   * @param name the first tier's name
   * @param howToEarn the earn rule, in plain words
   */
  public record Locked(String key, String family, String name, String howToEarn, int target) {}
}
