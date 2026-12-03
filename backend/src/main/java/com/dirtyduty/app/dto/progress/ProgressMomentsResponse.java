package com.dirtyduty.app.dto.progress;

import java.util.List;

/**
 * The viewer's unseen Progress moments, in the order they should be shown: quest-done toasts
 * (newest first), then a streak orb unlock, then medal unlocks (oldest first), then a level-up or
 * rank-up. Each has a {@code key} the client acks once it was shown.
 */
public record ProgressMomentsResponse(List<ProgressMoment> moments) {

  /** One moment. Serialised with its runtime type's fields; {@code type} tells them apart. */
  public sealed interface ProgressMoment permits QuestDone, OrbUnlocked, MedalUnlocked, LevelUp {
    String type();

    String key();
  }

  /**
   * A weekly quest finished (a toast, not a full-screen moment).
   *
   * @param key {@code quest:{questId}}
   * @param questType ROOM_DUTY, AHEAD, LEND_A_HAND, STEADY, THANKS or CLEAN_SWEEP
   * @param reward the bonus points it paid
   * @param icon as on the Quests card
   */
  public record QuestDone(
      String type,
      String key,
      java.util.UUID questId,
      String questType,
      String title,
      int reward,
      String icon)
      implements ProgressMoment {}

  /**
   * A new streak orb, from a closed CLEAN week whose streak reached a ladder step.
   *
   * @param key {@code orb:{weekStart}}
   * @param orb orb id (matches the frontend catalog)
   * @param weeks the streak that week
   * @param shieldEarned the week also earned a shield
   * @param nextOrb null once Eternal is held
   * @param weeksToNextOrb clean weeks still needed for {@code nextOrb}; null with it
   */
  public record OrbUnlocked(
      String type,
      String key,
      String orb,
      int weeks,
      boolean shieldEarned,
      String nextOrb,
      Integer weeksToNextOrb)
      implements ProgressMoment {}

  /**
   * A level reached since the last one seen: RANK_UP when the rank changed, otherwise LEVEL_UP.
   *
   * @param key {@code level:{toLevel}}
   * @param ringTier the avatar ring's rank rim at {@code toLevel} (0–3)
   * @param previousRingTier the rim at {@code fromLevel}
   * @param pointsThisWeek the viewer's points this week in this household (as /me)
   * @param pointsToNext points still needed for the next level; null at the cap
   * @param nextRank null at the top rank
   */
  public record LevelUp(
      String type,
      String key,
      int fromLevel,
      int toLevel,
      String rank,
      String previousRank,
      ProgressMeResponse.NextRank nextRank,
      int ringTier,
      int previousRingTier,
      long pointsThisWeek,
      Long pointsToNext)
      implements ProgressMoment {}

  /**
   * A medal tier earned since the last one seen in its family.
   *
   * @param key {@code medal:{badgeKey}:{tier}}
   * @param medal the family key (the frontend picks the icon from it)
   * @param family the family's name
   * @param name the tier's name
   * @param reason what earned it ("You took over 10 chores for your housemates.")
   * @param count events counted so far; for a one-tier monthly award, how many times it was won
   * @param next the next tier and progress towards it; null at the top tier
   */
  public record MedalUnlocked(
      String type,
      String key,
      String medal,
      String family,
      String name,
      String reason,
      int tier,
      int maxTier,
      long count,
      NextMedal next)
      implements ProgressMoment {}

  /**
   * @param remaining "15 more takeovers"
   * @param current events counted so far
   * @param target the next tier's threshold
   */
  public record NextMedal(String name, String remaining, long current, int target) {}
}
