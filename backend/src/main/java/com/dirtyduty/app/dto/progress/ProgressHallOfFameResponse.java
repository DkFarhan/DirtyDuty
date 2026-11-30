package com.dirtyduty.app.dto.progress;

import java.time.LocalDate;
import java.util.List;

/**
 * The Hall of Fame: every awarded month's winners, newest first, and all-time wins per person in
 * this household. The Wall of Shame is never part of it.
 */
public record ProgressHallOfFameResponse(List<Month> months, List<AllTime> allTime) {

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
