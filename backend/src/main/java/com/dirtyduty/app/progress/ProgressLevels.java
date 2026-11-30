package com.dirtyduty.app.progress;

/**
 * Levels and ranks from a points total. Pure; no Spring.
 *
 * <p>Going from level L to L+1 costs {@code 100 + 40 × (L − 1)} points, so reaching level L takes
 * {@code 100(L−1) + 20(L−1)(L−2)} in total. Level 1 is the start and 50 is the cap; points keep
 * counting past it.
 */
public final class ProgressLevels {
  public static final int MAX_LEVEL = 50;

  /** Ranks in order, each starting at {@link Rank#firstLevel()}. */
  public enum Rank {
    ROOKIE("Rookie", 1),
    RECRUIT("Recruit", 5),
    REGULAR("Regular", 10),
    VETERAN("Veteran", 15),
    ELITE("Elite", 20),
    GUARDIAN("Guardian", 25),
    CHAMPION("Champion", 30),
    MASTER("Master", 35),
    LEGEND("Legend", 40),
    MYTHIC("Mythic", 45);

    private final String displayName;
    private final int firstLevel;

    Rank(String displayName, int firstLevel) {
      this.displayName = displayName;
      this.firstLevel = firstLevel;
    }

    public String displayName() {
      return displayName;
    }

    public int firstLevel() {
      return firstLevel;
    }
  }

  private ProgressLevels() {}

  /** Total points needed to reach {@code level} (0 for level 1). */
  public static long pointsToReach(int level) {
    requireLevel(level);
    long l = level - 1L;
    return 100 * l + 20 * l * (l - 1);
  }

  /** Points needed to go from {@code level} to the next one. */
  public static long costOfLevel(int level) {
    requireLevel(level);
    return 100 + 40L * (level - 1);
  }

  /** The level a total reaches, from 1 to {@link #MAX_LEVEL}. Totals below 0 are level 1. */
  public static int levelFor(long totalPoints) {
    int level = 1;
    while (level < MAX_LEVEL && totalPoints >= pointsToReach(level + 1)) {
      level++;
    }
    return level;
  }

  public static Rank rankFor(int level) {
    requireLevel(level);
    Rank current = Rank.ROOKIE;
    for (Rank rank : Rank.values()) {
      if (level >= rank.firstLevel()) {
        current = rank;
      }
    }
    return current;
  }

  /**
   * The avatar ring's rank rim for a level: 0 for Rookie to Regular, 1 for Veteran and Elite, 2 for
   * Guardian and Champion, 3 for Master to Mythic.
   */
  public static int ringTier(int level) {
    return switch (rankFor(level)) {
      case ROOKIE, RECRUIT, REGULAR -> 0;
      case VETERAN, ELITE -> 1;
      case GUARDIAN, CHAMPION -> 2;
      case MASTER, LEGEND, MYTHIC -> 3;
    };
  }

  /** The next rank up, or null at the top rank. */
  public static Rank nextRank(int level) {
    Rank current = rankFor(level);
    Rank[] ranks = Rank.values();
    return current.ordinal() + 1 < ranks.length ? ranks[current.ordinal() + 1] : null;
  }

  private static void requireLevel(int level) {
    if (level < 1 || level > MAX_LEVEL) {
      throw new IllegalArgumentException("Level must be between 1 and " + MAX_LEVEL + ".");
    }
  }
}
