package com.dirtyduty.app.dto.progress;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * The Hall of Fame: every awarded month's winners, newest first, and all-time wins per person in
 * this household. The Wall of Shame is never part of it.
 */
public record ProgressHallOfFameResponse(
    List<Month> months, List<AllTime> allTime, Upcoming upcoming) {

  /**
   * The month that closes next, for the empty Hall (before the first awards).
   *
   * @param month the 1st of the month
   * @param closesAt when it closes (the 1st of the next month, 12:00 household time)
   * @param yourChores the viewer's counted chores in it so far; null once the Hall has a month
   * @param qualifyAt the counted chores a member needs to qualify (3)
   */
  public record Upcoming(
      LocalDate month, OffsetDateTime closesAt, Integer yourChores, int qualifyAt) {}

  public record Month(
      LocalDate month,
      ProgressWallsResponse.Winner mvp,
      ProgressWallsResponse.Winner mostReliable,
      ProgressWallsResponse.Winner bestTeammate) {}

  /** One person's wins here, most first. */
  public record AllTime(
      ProgressWallsResponse.Member member,
      int mvp,
      int mostReliable,
      int bestTeammate,
      int total) {}
}
