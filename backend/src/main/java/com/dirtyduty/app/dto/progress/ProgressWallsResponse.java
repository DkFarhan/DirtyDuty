package com.dirtyduty.app.dto.progress;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * The Progress tab's monthly walls: the latest closed month's Wall of Fame and, only while the
 * household has it on, the Wall of Shame.
 *
 * @param month the latest closed month (its 1st), or null before the first close
 * @param fameState "awarded", "not_enough_members" (fewer than 2 people had 3+ chores) or
 *     "none_yet" (no month has closed)
 * @param openMonth the month still open, whose winners are announced at {@code openMonthClosesAt}
 * @param shame null while the Wall of Shame is off
 */
public record ProgressWallsResponse(
    LocalDate month,
    String fameState,
    Fame fame,
    LocalDate openMonth,
    OffsetDateTime openMonthClosesAt,
    Shame shame) {

  /** The three awards; a null one had no winner. */
  public record Fame(Winner mvp, Winner mostReliable, Winner bestTeammate) {}

  /** A member as the walls show them (their face colour is worked out by the client). */
  public record Member(UUID userId, String displayName, String avatarUrl) {}

  /**
   * A winner and the stats it was won on.
   *
   * @param onTimeRate on time ÷ counted, 0–1
   * @param helps takeovers, Clutch Saves and thanks received that month
   */
  public record Winner(
      Member member, int points, BigDecimal onTimeRate, int helps, int counted, int done) {}

  /**
   * @param state "winner", "clean" (nobody qualified), "not_enough_members" (fewer than 2 people
   *     had 3+ chores) or "pending" (no month has closed with the wall on yet)
   * @param month the month it is for; null when pending
   */
  public record Shame(
      String state,
      LocalDate month,
      String jokeTitleKey,
      String jokeTitle,
      Member member,
      Integer unfinished) {}
}
