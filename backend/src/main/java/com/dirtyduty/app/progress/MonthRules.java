package com.dirtyduty.app.progress;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;

/**
 * The monthly walls' rules (system plan §7). Pure; no Spring.
 *
 * <p>A month is a calendar month in the household's time zone, named by its 1st, and closes on the
 * 1st of the next month at 12:00 local. A member qualifies with at least {@value #MIN_COUNTED}
 * counted chores; awards are only given when at least {@value #MIN_QUALIFIED} members qualify.
 */
public final class MonthRules {
  public static final int MIN_COUNTED = 3;
  public static final int MIN_QUALIFIED = 2;
  public static final LocalTime CLOSE_TIME = LocalTime.NOON;

  public static final String MVP = "mvp";
  public static final String MOST_RELIABLE = "most_reliable";
  public static final String BEST_TEAMMATE = "best_teammate";
  public static final String WALL_OF_SHAME = "wall_of_shame";

  /** The Wall of Fame awards, in display order. Each is also a medal family (BadgeCatalog). */
  public static final List<String> FAME = List.of(MVP, MOST_RELIABLE, BEST_TEAMMATE);

  /**
   * The Wall of Shame's joke titles, with fixed keys. Adding one later is one entry here (and in
   * the frontend's setting pool, lib/progress/walls.ts).
   */
  public static final Map<String, String> JOKE_TITLES = new LinkedHashMap<>();

  static {
    JOKE_TITLES.put("dust_bunny", "Dust Bunny of the Month");
    JOKE_TITLES.put("couch_tester", "Professional Couch Tester");
    JOKE_TITLES.put("laundry_mountain", "Laundry Mountain Climber");
    JOKE_TITLES.put("sink_archaeologist", "Sink Archaeologist");
    JOKE_TITLES.put("procrastination_officer", "Chief Procrastination Officer");
    JOKE_TITLES.put("crumb_collector", "Crumb Collector");
    JOKE_TITLES.put("master_of_later", "Master of “Later”");
    JOKE_TITLES.put("dish_pile_architect", "Dish Pile Architect");
    JOKE_TITLES.put("champion_napper", "Champion Napper");
    JOKE_TITLES.put("lost_sock_explorer", "Lost Sock Explorer");
  }

  private MonthRules() {}

  /** The 1st of the month containing {@code day}. */
  public static LocalDate monthOf(LocalDate day) {
    return day.withDayOfMonth(1);
  }

  /** The 1st at 00:00 local (the start of the day, so a DST gap at midnight is handled). */
  public static Instant opensAt(LocalDate month, ZoneId zone) {
    return month.atStartOfDay(zone).toInstant();
  }

  /** The 1st of the next month at 12:00 local. */
  public static Instant closesAt(LocalDate month, ZoneId zone) {
    return month.plusMonths(1).atTime(CLOSE_TIME).atZone(zone).toInstant();
  }

  /** The most recent month whose close is at or before {@code now}. */
  public static LocalDate latestClosedMonth(Instant now, ZoneId zone) {
    LocalDate lastMonth = monthOf(now.atZone(zone).toLocalDate()).minusMonths(1);
    return closesAt(lastMonth, zone).isAfter(now) ? lastMonth.minusMonths(1) : lastMonth;
  }

  /**
   * One member's month.
   *
   * @param lastDoneAt when they completed the last of their counted chores, or null with none done
   */
  public record MemberMonth(
      UUID userId, int counted, int done, int onTime, long points, int helps, Instant lastDoneAt) {
    public int unfinished() {
      return counted - done;
    }

    public boolean qualifies() {
      return counted >= MIN_COUNTED;
    }
  }

  /** The winner of each award; a null entry means nobody won it. */
  public record Outcome(
      int qualified,
      MemberMonth mvp,
      MemberMonth mostReliable,
      MemberMonth bestTeammate,
      boolean shameDecided,
      MemberMonth shame) {
    public boolean awarded() {
      return qualified >= MIN_QUALIFIED;
    }

    /** The fame winners by award key, in display order, skipping awards nobody won. */
    public Map<String, MemberMonth> fame() {
      Map<String, MemberMonth> fame = new LinkedHashMap<>();
      if (mvp != null) {
        fame.put(MVP, mvp);
      }
      if (mostReliable != null) {
        fame.put(MOST_RELIABLE, mostReliable);
      }
      if (bestTeammate != null) {
        fame.put(BEST_TEAMMATE, bestTeammate);
      }
      return fame;
    }
  }

  /**
   * Picks the month's winners. {@code shameEnabled} is the household setting at the close; when it
   * is off, or fewer than two qualify, the Wall of Shame isn't decided at all.
   */
  public static Outcome decide(List<MemberMonth> members, boolean shameEnabled) {
    List<MemberMonth> qualified = members.stream().filter(MemberMonth::qualifies).toList();
    if (qualified.size() < MIN_QUALIFIED) {
      return new Outcome(qualified.size(), null, null, null, false, null);
    }
    MemberMonth mvp = best(qualified, MemberMonth::points, member -> member.points() > 0);
    MemberMonth reliable = pick(qualified, member -> member.onTime() > 0, MonthRules::byOnTimeRate);
    MemberMonth teammate = best(qualified, MemberMonth::helps, member -> member.helps() > 0);
    MemberMonth shame = null;
    if (shameEnabled) {
      shame = pick(qualified, member -> member.unfinished() > 0, MonthRules::shameOrder);
    }
    return new Outcome(qualified.size(), mvp, reliable, teammate, shameEnabled, shame);
  }

  /**
   * The joke title for a shame winner: picked from (household, month), never the same key as the
   * household's previous one ({@code previousKey}, may be null).
   */
  public static String jokeTitleKey(UUID householdId, LocalDate month, String previousKey) {
    List<String> keys = new ArrayList<>(JOKE_TITLES.keySet());
    // String.hashCode is fixed by the language spec, so the pick is stable across runs.
    int index = Math.floorMod((householdId.toString() + "|" + month).hashCode(), keys.size());
    if (keys.get(index).equals(previousKey)) {
      index = (index + 1) % keys.size();
    }
    return keys.get(index);
  }

  /** The joke title's text; a key no longer in the catalog falls back to the first title. */
  public static String jokeTitle(String key) {
    String title = JOKE_TITLES.get(key);
    return title != null ? title : JOKE_TITLES.values().iterator().next();
  }

  /** Highest {@code score} first, then the shared tie-breaks. */
  private static MemberMonth best(
      List<MemberMonth> qualified, ToLongFunction<MemberMonth> score, Predicate<MemberMonth> wins) {
    Comparator<MemberMonth> order =
        Comparator.comparingLong(score).reversed().thenComparing(MonthRules::tieBreak);
    return pick(qualified, wins, order);
  }

  private static MemberMonth pick(
      List<MemberMonth> qualified, Predicate<MemberMonth> eligible, Comparator<MemberMonth> order) {
    return qualified.stream().filter(eligible).min(order).orElse(null);
  }

  /** Most Reliable: the best on-time ÷ counted, then the shared tie-breaks. */
  private static int byOnTimeRate(MemberMonth a, MemberMonth b) {
    int rate = compareRates(b.onTime(), b.counted(), a.onTime(), a.counted());
    return rate != 0 ? rate : tieBreak(a, b);
  }

  /**
   * Ties, in order: the better on-time rate, more chores done, whoever completed their last counted
   * chore earlier (nobody done sorts last), then the user id so there is always one winner.
   */
  static int tieBreak(MemberMonth a, MemberMonth b) {
    int rate = compareRates(b.onTime(), b.counted(), a.onTime(), a.counted());
    if (rate != 0) {
      return rate;
    }
    if (a.done() != b.done()) {
      return Integer.compare(b.done(), a.done());
    }
    int last = compareLastDone(a.lastDoneAt(), b.lastDoneAt(), false);
    return last != 0 ? last : a.userId().compareTo(b.userId());
  }

  /**
   * Wall of Shame: the most unfinished; ties go to the lower done ÷ counted, then whoever finished
   * their last chore earlier (nobody done counts as earliest), then the user id.
   */
  private static int shameOrder(MemberMonth a, MemberMonth b) {
    if (a.unfinished() != b.unfinished()) {
      return Integer.compare(b.unfinished(), a.unfinished());
    }
    int rate = compareRates(a.done(), a.counted(), b.done(), b.counted());
    if (rate != 0) {
      return rate;
    }
    int last = compareLastDone(a.lastDoneAt(), b.lastDoneAt(), true);
    return last != 0 ? last : a.userId().compareTo(b.userId());
  }

  /** Compares aN/aD with bN/bD exactly (cross-multiplied); a zero denominator is a rate of 0. */
  static int compareRates(long aN, long aD, long bN, long bD) {
    if (aD == 0 || bD == 0) {
      return Long.compare(aD == 0 ? 0 : Long.signum(aN), bD == 0 ? 0 : Long.signum(bN));
    }
    return Long.compare(aN * bD, bN * aD);
  }

  private static int compareLastDone(Instant a, Instant b, boolean nullsFirst) {
    if (a == null || b == null) {
      return a == b ? 0 : (a == null) == nullsFirst ? -1 : 1;
    }
    return a.compareTo(b);
  }
}
