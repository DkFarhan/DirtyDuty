package com.dirtyduty.app.dto.progress;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * GET /progress/recap. {@code recap} is null when there is nothing to show: the latest closed week
 * was already seen, or the viewer wasn't a member that week.
 */
public record ProgressRecapResponse(Recap recap) {

  /**
   * The Monday recap of one closed week. {@code house} is null in a solo home and {@code ranking}
   * when fewer than two people were ranked; the cards are shown in field order.
   */
  public record Recap(
      LocalDate weekStart, YourWeek yourWeek, House house, Ranking ranking, Records records) {}

  /**
   * Card 1.
   *
   * @param outcome CLEAN, SHIELD_USED, BROKEN or FROZEN
   * @param points the week's ranking points (chores and Clutch Saves; the clean bonus is on card 3)
   * @param chores chores done that week
   * @param unfinished counted chores left unfinished at the close
   * @param onTimeRate on time ÷ done, 0–1; null with nothing done
   * @param streakAfter the streak after the close
   * @param nextOrb the next streak orb from there; null once Eternal is held
   * @param quests the week's quests; null when the viewer had none
   * @param late chores of earlier weeks finished after those had closed; null without any
   */
  public record YourWeek(
      String outcome,
      int points,
      int chores,
      int unfinished,
      BigDecimal onTimeRate,
      int streakAfter,
      NextOrb nextOrb,
      Quests quests,
      Late late) {}

  /**
   * Chores that stay unfinished in the closed week they were due in, whose points count this week.
   *
   * @param chores how many
   * @param points what they earned, part of the week's points but not of its chores
   */
  public record Late(int chores, int points) {}

  /**
   * The recap's quests panel.
   *
   * @param points bonus points the finished quests paid
   * @param results each quest, in display order
   * @param newQuests quests waiting in the week now open
   */
  public record Quests(int done, int total, int points, List<QuestResult> results, int newQuests) {}

  public record QuestResult(String title, boolean done) {}

  /**
   * @param orb the orb id
   * @param weeksToGo clean weeks still needed
   * @param current the streak now (the bar's count)
   * @param target the weeks the orb needs
   */
  public record NextOrb(String orb, int weeksToGo, int current, int target) {}

  /**
   * Card 2.
   *
   * @param outcome MET, SHIELD_USED, MISSED or FROZEN
   * @param rate done ÷ due, 0–1; null when nothing was due
   * @param goal the house goal (0.90)
   * @param stage the house orb stage after the close
   * @param streak the house streak after the close
   * @param members each member's chores done, in ranking order
   */
  public record House(
      String outcome,
      int done,
      int due,
      BigDecimal rate,
      BigDecimal goal,
      String stage,
      int streak,
      List<MemberDone> members) {}

  public record MemberDone(UUID userId, String displayName, int done) {}

  /**
   * Card 3.
   *
   * @param place the viewer's place
   * @param gap the leader's points minus the viewer's (0 when the viewer won)
   * @param choresToClose on-time chores that would have closed the gap: ceil(gap ÷ the viewer's
   *     average on-time points per chore that week); null when the viewer came first or had no
   *     on-time chore to average
   * @param top the first three, in place order, for the mini podium
   * @param thanks thanks the viewer received that week
   * @param takeovers chores the viewer took over that week
   * @param cleanBonus the clean-week bonus that week (0 or 25)
   */
  public record Ranking(
      int place,
      int ranked,
      int points,
      Placed leader,
      int gap,
      Integer choresToClose,
      List<Placed> top,
      int thanks,
      int takeovers,
      int cleanBonus) {}

  public record Placed(UUID userId, String displayName, int points, int place) {}

  /**
   * Card 4.
   *
   * @param newRecords personal records set that week here (gold tags)
   * @param thisWeek the week now open
   */
  public record Records(List<NewRecord> newRecords, ThisWeek thisWeek) {}

  /**
   * @param key POINTS (most points in a week), CHORES (most chores in a week) or STREAK (longest
   *     streak)
   */
  public record NewRecord(String key, int value) {}

  /**
   * @param chores the viewer's counted chores this week
   * @param firstDue the household-local date of the first one still to do; null when none is left
   * @param nextOrb the next streak orb to keep it clean for; null once Eternal is held
   */
  public record ThisWeek(int chores, LocalDate firstDue, NextOrb nextOrb) {}
}
