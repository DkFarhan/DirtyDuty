package com.dirtyduty.app.dto.progress;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * GET /progress/quests: the viewer's quests for the Progress week now open.
 *
 * @param week the week's Monday
 * @param quests in display order; empty in a week with no counted chores
 * @param nudge the ACTIVE quest closest to done (the Home nudge); null when none is active
 * @param medal the Quest medal's next tier (its top tier once every tier is earned)
 */
public record ProgressQuestsResponse(
    LocalDate week, List<Quest> quests, Summary summary, Quest nudge, Medal medal) {

  /**
   * @param type ROOM_DUTY, AHEAD, LEND_A_HAND, STEADY, THANKS or CLEAN_SWEEP
   * @param progress live progress, 0 to {@code target}
   * @param status ACTIVE, DONE or EXPIRED
   * @param completedAt when it was done; null otherwise
   * @param icon the speciality key for a room quest, else the type in lower case
   */
  public record Quest(
      UUID id,
      String type,
      String title,
      String rule,
      String reason,
      int target,
      int progress,
      int reward,
      String status,
      OffsetDateTime completedAt,
      String icon) {}

  /**
   * @param pointsEarned rewards of the quests done
   * @param pointsAvailable rewards of every quest this week
   */
  public record Summary(int done, int total, int pointsEarned, int pointsAvailable) {}

  /**
   * @param name the tier being worked toward ("Go-Getter")
   * @param current quests finished so far, over every household
   * @param target that tier's threshold
   * @param earnedTier the highest tier earned (0 for none)
   * @param maxTier the family's top tier
   */
  public record Medal(String name, long current, int target, int earnedTier, int maxTier) {}
}
