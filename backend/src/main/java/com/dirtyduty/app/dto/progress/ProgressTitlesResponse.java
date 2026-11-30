package com.dirtyduty.app.dto.progress;

import java.util.List;

/**
 * The title picker: what the member wears, what is suggested, and every title in its group.
 *
 * @param chosenKey the member's chosen title here while it is unlocked; null wears {@code
 *     suggested}
 * @param worn the title housemates see (chosen, else suggested)
 * @param suggested the default: the top speciality of the last 30 days, else the rank
 * @param groups suggested, awards, specialities and rank, in that order
 */
public record ProgressTitlesResponse(
    String chosenKey,
    WornTitle worn,
    WornTitle suggested,
    int level,
    String rank,
    List<Group> groups) {

  /**
   * @param kind SPECIALITY, AWARD (gold chip) or RANK
   */
  public record WornTitle(String key, String name, String kind) {}

  /**
   * @param key suggested, awards, specialities or rank
   */
  public record Group(String key, String name, List<Title> titles) {}

  /**
   * @param current progress towards a locked title (null when unlocked)
   * @param target the count that unlocks it (null when unlocked)
   * @param detail "25 floor chores", "Won October 2026", "Level 15", or how to earn it
   */
  public record Title(
      String key,
      String name,
      String kind,
      boolean unlocked,
      Integer current,
      Integer target,
      String detail) {}
}
