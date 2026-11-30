package com.dirtyduty.app.dto.progress;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * A housemate's public card. No points history: only this week's total.
 *
 * @param rankTier the avatar ring's rank rim (0–3)
 * @param title the title they wear
 * @param medals each earned medal family at its highest tier, rarest first
 * @param monthlyAwards monthly wall wins here, one per award with its count (never the Wall of
 *     Shame)
 */
public record ProgressHousemateResponse(
    UUID userId,
    String displayName,
    int level,
    String rank,
    int rankTier,
    ProgressTitlesResponse.WornTitle title,
    Stats stats,
    List<MedalChip> medals,
    List<AwardChip> monthlyAwards) {

  /**
   * @param streak their current weekly streak here
   * @param streakOrb the orb for it, or null before week 1
   * @param weekDone chores done this week, of {@code weekCounted}
   * @param weekPoints points this week here
   * @param onTimeRate on-time share of their chores here this calendar month, null before any
   */
  public record Stats(
      int streak,
      String streakOrb,
      int weekDone,
      int weekCounted,
      long weekPoints,
      BigDecimal onTimeRate) {}

  public record MedalChip(String key, int tier, String name) {}

  /**
   * @param count how many times they won it
   */
  public record AwardChip(String key, String name, int count) {}
}
