package com.dirtyduty.app.dto.progress;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/** The household's Progress: house streak, this week live, this week's ranking, last week. */
public record ProgressHouseholdResponse(
    House house, ThisWeek thisWeek, List<RankingEntry> ranking, LastWeek lastWeek) {

  /**
   * @param stage house orb stage id for the current streak (seed … supernova)
   * @param memberCount active members now
   */
  public record House(
      int streak,
      int best,
      int shields,
      int perfectWeeks,
      String stage,
      String bestStage,
      int memberCount) {}

  /**
   * The current calendar week, computed live the same way the close will.
   *
   * @param rate done / due, null while nothing is due
   * @param goal the house goal (0.90)
   */
  public record ThisWeek(
      LocalDate weekStart,
      OffsetDateTime closesAt,
      int due,
      int done,
      BigDecimal rate,
      BigDecimal goal) {}

  /**
   * Present members ranked by this week's points, then on-time rate, then user id.
   *
   * @param chosenTitle the title the member wears here
   */
  public record RankingEntry(
      UUID userId,
      String displayName,
      long points,
      BigDecimal onTimeRate,
      int rank,
      ProgressTitlesResponse.WornTitle chosenTitle) {}

  /**
   * The most recent closed week.
   *
   * @param you the viewer's result that week, or null if they weren't present
   */
  public record LastWeek(
      LocalDate weekStart, String outcome, BigDecimal rate, boolean shieldUsed, You you) {}

  public record You(String outcome, int points, int rank) {}
}
