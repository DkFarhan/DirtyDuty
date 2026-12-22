package com.dirtyduty.app.progress;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;

/** Weekly outcomes, streak and shield transitions, and the weekly ranking. Pure; no Spring. */
public final class WeekRules {
  /** The house goal: at least 90% of the week's counted chores done. */
  public static final BigDecimal HOUSE_GOAL = new BigDecimal("0.90");

  public static final int CLEAN_WEEK_POINTS = 25;
  static final int MAX_SHIELDS = 2;
  static final int CLEAN_WEEKS_PER_SHIELD = 4;
  static final int MAX_HOUSE_SHIELDS = 1;
  static final int PERFECT_WEEKS_PER_HOUSE_SHIELD = 3;

  private WeekRules() {}

  // ---- Members -------------------------------------------------------------------------------

  public enum MemberOutcome {
    CLEAN,
    SHIELD_USED,
    MISSED,
    FROZEN
  }

  public record MemberState(
      int currentStreak, int bestStreak, int shields, int shieldProgress, LocalDate brokenWeek) {
    public static MemberState start() {
      return new MemberState(0, 0, 0, 0, null);
    }
  }

  public record MemberClose(MemberOutcome outcome, MemberState after) {}

  /**
   * One member's week. No counted chores: FROZEN, nothing changes. All done: CLEAN, the streak
   * grows and every 4th clean week earns a shield (at most 2). Something unfinished: a shield is
   * spent if there is one (the streak holds), otherwise the streak breaks. Either way shield
   * progress resets.
   */
  public static MemberClose closeMember(
      MemberState before, int counted, int unfinished, LocalDate weekStart) {
    if (counted == 0) {
      return new MemberClose(MemberOutcome.FROZEN, before);
    }
    if (unfinished == 0) {
      int streak = before.currentStreak() + 1;
      int progress = before.shieldProgress() + 1;
      int shields = before.shields();
      if (progress >= CLEAN_WEEKS_PER_SHIELD) {
        shields = Math.min(MAX_SHIELDS, shields + 1);
        progress = 0;
      }
      return new MemberClose(
          MemberOutcome.CLEAN,
          new MemberState(
              streak,
              Math.max(before.bestStreak(), streak),
              shields,
              progress,
              before.brokenWeek()));
    }
    if (before.shields() > 0) {
      return new MemberClose(
          MemberOutcome.SHIELD_USED,
          new MemberState(
              before.currentStreak(),
              before.bestStreak(),
              before.shields() - 1,
              0,
              before.brokenWeek()));
    }
    return new MemberClose(
        MemberOutcome.MISSED,
        new MemberState(0, before.bestStreak(), before.shields(), 0, weekStart));
  }

  /**
   * The streak-at-risk rule, as Home's banner applies it to /me's {@code risk} (riskBanner in
   * frontend lib/progress/stories.ts) and the Saturday push applies it on the server: how many
   * counted chores are left when closing the week now would break the streak, else 0. At risk means
   * a streak of at least 1, no shield left to cover the week ({@link #closeMember} spends one
   * first) and something counted still unfinished. The banner's window and dismissal are its own.
   */
  public static int choresLeftToKeepStreak(int streak, int shields, int counted, int done) {
    int left = counted - done;
    return streak >= 1 && shields == 0 && left >= 1 ? left : 0;
  }

  // ---- House ---------------------------------------------------------------------------------

  public enum HouseOutcome {
    MET,
    SHIELD_USED,
    MISSED,
    FROZEN
  }

  public record HouseState(int streak, int bestStreak, int shields, int perfectWeeks) {
    public static HouseState start() {
      return new HouseState(0, 0, 0, 0);
    }
  }

  public record HouseClose(HouseOutcome outcome, boolean perfect, HouseState after) {}

  /**
   * The house's week over all counted chores (deduplicated). Nothing due: FROZEN. At least 90%
   * done: MET. Otherwise the house shield is spent if there is one, else the house streak breaks. A
   * perfect week (everything done, all on time) counts towards a house shield: the third one earns
   * it (it can't exceed one) and the count restarts.
   */
  public static HouseClose closeHouse(HouseState before, int due, int done, int onTime) {
    if (due == 0) {
      return new HouseClose(HouseOutcome.FROZEN, false, before);
    }
    int streak = before.streak();
    int best = before.bestStreak();
    int shields = before.shields();
    HouseOutcome outcome;
    if (meetsGoal(done, due)) {
      outcome = HouseOutcome.MET;
      streak++;
      best = Math.max(best, streak);
    } else if (shields > 0) {
      outcome = HouseOutcome.SHIELD_USED;
      shields--;
    } else {
      outcome = HouseOutcome.MISSED;
      streak = 0;
    }
    boolean perfect = done == due && onTime == due;
    int perfectWeeks = before.perfectWeeks();
    if (perfect) {
      perfectWeeks++;
      if (perfectWeeks >= PERFECT_WEEKS_PER_HOUSE_SHIELD) {
        shields = MAX_HOUSE_SHIELDS;
        perfectWeeks = 0;
      }
    }
    return new HouseClose(outcome, perfect, new HouseState(streak, best, shields, perfectWeeks));
  }

  /**
   * The house's week in a solo home (one member present): the house orb follows the member's own
   * streak (system plan section 6), so the house streak becomes the member's streak after their
   * close and the outcome mirrors theirs. The house shield isn't spent (the member's own shield
   * already decided the week) and perfect weeks don't build one.
   */
  public static HouseClose closeSoloHouse(
      HouseState before, MemberClose member, int due, int done, int onTime) {
    HouseOutcome outcome =
        switch (member.outcome()) {
          case CLEAN -> HouseOutcome.MET;
          case SHIELD_USED -> HouseOutcome.SHIELD_USED;
          case MISSED -> HouseOutcome.MISSED;
          case FROZEN -> HouseOutcome.FROZEN;
        };
    int streak = member.after().currentStreak();
    boolean perfect = due > 0 && done == due && onTime == due;
    return new HouseClose(
        outcome,
        perfect,
        new HouseState(
            streak,
            Math.max(before.bestStreak(), streak),
            before.shields(),
            before.perfectWeeks()));
  }

  /** done / due >= 0.90, in integers so 9 of 10 is exactly on the goal. */
  public static boolean meetsGoal(int done, int due) {
    return due > 0 && done * 10L >= due * 9L;
  }

  // ---- Ranking -------------------------------------------------------------------------------

  public record RankEntry(UUID userId, long points, BigDecimal onTimeRate) {}

  /** Points high to low, then on-time rate high to low (none last), then user id for stability. */
  public static final Comparator<RankEntry> RANKING =
      Comparator.comparingLong(RankEntry::points)
          .reversed()
          .thenComparing(
              RankEntry::onTimeRate, Comparator.nullsLast(Comparator.<BigDecimal>reverseOrder()))
          .thenComparing(entry -> entry.userId().toString());

  /** The entries in ranking order; position + 1 is the rank (no shared ranks). */
  public static List<RankEntry> rank(List<RankEntry> entries) {
    List<RankEntry> ranked = new ArrayList<>(entries);
    ranked.sort(RANKING);
    return ranked;
  }

  // ---- Rates ---------------------------------------------------------------------------------

  /** numerator / denominator to 4 places, or null when there is nothing to divide by. */
  public static BigDecimal rate(long numerator, long denominator) {
    return denominator == 0
        ? null
        : BigDecimal.valueOf(numerator)
            .divide(BigDecimal.valueOf(denominator), 4, RoundingMode.HALF_UP);
  }
}
