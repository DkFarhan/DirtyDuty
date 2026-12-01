package com.dirtyduty.app.progress;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Weekly quests: how many a member gets, which types they can be offered, the plain-English text,
 * and the pick. Pure; no Spring. {@link QuestService} reads the inputs and stores the result.
 */
public final class QuestRules {
  public enum Type {
    ROOM_DUTY,
    AHEAD,
    LEND_A_HAND,
    STEADY,
    THANKS,
    CLEAN_SWEEP
  }

  static final int ROOM_REWARD = 20;
  static final int AHEAD_REWARD = 20;
  static final int LEND_A_HAND_REWARD = 30;
  static final int STEADY_REWARD = 10;
  static final int THANKS_REWARD = 10;
  static final int CLEAN_SWEEP_REWARD = 20;

  /** A room nobody has done for this long is the one to offer first. */
  static final int STALE_DAYS = 7;

  /** Early Bird's rule: done this long before the deadline. */
  public static final Duration EARLY = Duration.ofHours(12);

  static final String LIGHT_WEEK = "A light week, so just one quest.";
  static final String LEND_A_HAND_REASON = "Helping out counts toward Best Teammate.";

  private QuestRules() {}

  /**
   * A room quest's wording for one speciality.
   *
   * @param stale the "nobody has done it" line; {@code %d} is the days
   */
  public record Room(String title, String singular, String plural, String stale) {}

  /** Every speciality except All-rounder, keyed as in {@link SpecialityCatalog}. */
  static final Map<String, Room> ROOMS = new LinkedHashMap<>();

  static {
    room("dishes", "Dish duty", "dish chore", "The dishes haven't been done in %d days.");
    room(
        "bathroom",
        "Bathroom duty",
        "bathroom chore",
        "The bathroom hasn't been cleaned in %d days.");
    room("floors", "Floor duty", "floor chore", "The floors haven't been done in %d days.");
    room("laundry", "Laundry duty", "laundry chore", "The laundry hasn't been done in %d days.");
    room("trash", "Trash duty", "trash chore", "The trash hasn't gone out in %d days.");
    room("cooking", "Kitchen duty", "cooking chore", "Nobody has cooked in %d days.");
    room(
        "plants",
        "Garden duty",
        "garden chore",
        "The plants haven't been looked after in %d days.");
    room("shopping", "Supply run", "shopping chore", "Nobody has done a supply run in %d days.");
    room("pets", "Pet duty", "pet chore", "The pet chores haven't been done in %d days.");
    room("dusting", "Tidy-up duty", "tidying chore", "The house hasn't been tidied in %d days.");
    room("windows", "Window duty", "window chore", "The windows haven't been cleaned in %d days.");
    room("beds", "Bedroom duty", "bed chore", "The beds haven't been done in %d days.");
    room("outdoor", "Yard duty", "outdoor chore", "The yard hasn't been done in %d days.");
    room(
        "deep_clean",
        "Deep clean duty",
        "deep clean",
        "The fridge and oven haven't been cleaned in %d days.");
    room("repairs", "Fix-it duty", "fix-it job", "Nothing has been fixed in %d days.");
    room("car", "Car duty", "car chore", "The car hasn't been looked after in %d days.");
    room("bills", "House admin", "admin chore", "The house admin hasn't been done in %d days.");
  }

  private static void room(String key, String title, String singular, String stale) {
    ROOMS.put(key, new Room(title, singular, singular + "s", stale));
  }

  /** Quests for a member's counted chores this week: 0 → none, 1–2 → 1, 3–5 → 2, 6+ → 3. */
  public static int questCount(int chores) {
    if (chores <= 0) {
      return 0;
    }
    return chores <= 2 ? 1 : chores <= 5 ? 2 : 3;
  }

  /** A quest as generated, ready to store. */
  public record Candidate(
      Type type,
      Map<String, String> params,
      int target,
      int reward,
      String title,
      String rule,
      String reason) {}

  /**
   * One of the member's chores this week, as generation sees it.
   *
   * @param speciality the matched speciality key
   * @param doneAt the first completion, by anyone; null while open
   * @param doneByMember whether that completion is the member's
   */
  public record Chore(
      String speciality, Instant dueAt, LocalDate dueDate, Instant doneAt, boolean doneByMember) {}

  /**
   * Everything generation reads.
   *
   * @param chores the member's counted chores this week (for a member who joined mid-week, only
   *     those still planned)
   * @param housemates other active members
   * @param housematesHaveChores whether anyone else has counted chores this week
   * @param housematesFinishedRecently whether anyone else finished a chore in the last 7 days
   * @param daysSinceRoomDone per speciality, whole days since anyone here last finished one; absent
   *     when never
   * @param specialityTotals the member's completions per speciality, over all households
   */
  public record Inputs(
      UUID userId,
      LocalDate weekStart,
      Instant now,
      ZoneId zone,
      List<Chore> chores,
      int housemates,
      boolean housematesHaveChores,
      boolean housematesFinishedRecently,
      Map<String, Long> daysSinceRoomDone,
      Map<String, Long> specialityTotals,
      Set<Type> lastWeek) {}

  /** The member's quests for the week, in display order; empty with no counted chores. */
  public static List<Candidate> generate(Inputs in) {
    int count = questCount(in.chores().size());
    if (count == 0) {
      return List.of();
    }
    if (count == 1) {
      return List.of(cleanSweep(in.chores().size(), LIGHT_WEEK));
    }
    List<Candidate> offered = new ArrayList<>();
    addIfPresent(offered, roomDuty(in));
    addIfPresent(offered, ahead(in));
    addIfPresent(offered, lendAHand(in));
    addIfPresent(offered, steady(in));
    addIfPresent(offered, thanks(in));
    offered.sort(
        Comparator.<Candidate>comparingInt(c -> in.lastWeek().contains(c.type()) ? 1 : 0)
            .thenComparingInt(c -> tieBreak(in.userId(), in.weekStart(), c.type())));
    List<Candidate> picked = new ArrayList<>(offered.subList(0, Math.min(count, offered.size())));
    if (picked.size() < count) {
      picked.add(
          cleanSweep(
              in.chores().size(),
              "All " + in.chores().size() + " done keeps your streak growing."));
    }
    picked.sort(Comparator.comparingInt(c -> c.type().ordinal()));
    return picked;
  }

  /** Deterministic per user, week and type, so a re-run picks the same quests. */
  static int tieBreak(UUID userId, LocalDate weekStart, Type type) {
    return (userId + "|" + weekStart + "|" + type.name()).hashCode();
  }

  private static void addIfPresent(List<Candidate> list, Candidate candidate) {
    if (candidate != null) {
      list.add(candidate);
    }
  }

  /**
   * The room the household has gone longest without (7+ days), else the member's speciality closest
   * to its next title tier (reachable this week), else the room with most of their chores.
   */
  static Candidate roomDuty(Inputs in) {
    Map<String, Integer> perRoom = new LinkedHashMap<>();
    for (String key : ROOMS.keySet()) {
      for (Chore chore : in.chores()) {
        if (key.equals(chore.speciality())) {
          perRoom.merge(key, 1, Integer::sum);
        }
      }
    }
    if (perRoom.isEmpty()) {
      return null;
    }
    String pick = null;
    String reason = null;
    long staleDays = -1;
    for (String key : perRoom.keySet()) {
      Long days = in.daysSinceRoomDone().get(key);
      if (days != null && days >= STALE_DAYS && days > staleDays) {
        staleDays = days;
        pick = key;
        reason = ROOMS.get(key).stale().formatted(days);
      }
    }
    if (pick == null) {
      long closest = Long.MAX_VALUE;
      for (Map.Entry<String, Integer> room : perRoom.entrySet()) {
        long total = in.specialityTotals().getOrDefault(room.getKey(), 0L);
        Integer next = nextThreshold(total);
        int target = Math.min(room.getValue(), 3);
        if (next != null && next - total <= target && next - total < closest) {
          closest = next - total;
          pick = room.getKey();
          int tier = SpecialityCatalog.THRESHOLDS.indexOf(next) + 1;
          reason =
              closest
                  + " more to reach "
                  + SpecialityCatalog.speciality(room.getKey()).title(tier)
                  + ".";
        }
      }
    }
    if (pick == null) {
      int most = 0;
      for (Map.Entry<String, Integer> room : perRoom.entrySet()) {
        if (room.getValue() > most) {
          most = room.getValue();
          pick = room.getKey();
        }
      }
      Room room = ROOMS.get(pick);
      reason =
          "You have " + most + " " + (most == 1 ? room.singular() : room.plural()) + " this week.";
    }
    Room room = ROOMS.get(pick);
    int target = Math.min(perRoom.get(pick), 3);
    return new Candidate(
        Type.ROOM_DUTY,
        Map.of("speciality", pick),
        target,
        ROOM_REWARD,
        room.title(),
        "Do " + target + " " + (target == 1 ? room.singular() : room.plural()),
        reason);
  }

  private static Integer nextThreshold(long total) {
    for (int threshold : SpecialityCatalog.THRESHOLDS) {
      if (total < threshold) {
        return threshold;
      }
    }
    return null;
  }

  /** Chores with a deadline that can still be (or already were) finished 12+ hours early. */
  static Candidate ahead(Inputs in) {
    int possible = 0;
    for (Chore chore : in.chores()) {
      if (chore.dueAt() == null) {
        continue;
      }
      Instant early = chore.dueAt().minus(EARLY);
      boolean stillPossible = chore.doneAt() == null && in.now().isBefore(early);
      boolean alreadyEarly =
          chore.doneAt() != null && chore.doneByMember() && !chore.doneAt().isAfter(early);
      if (stillPossible || alreadyEarly) {
        possible++;
      }
    }
    if (possible == 0) {
      return null;
    }
    int target = Math.min(3, possible);
    return new Candidate(
        Type.AHEAD,
        Map.of(),
        target,
        AHEAD_REWARD,
        "Ahead of the game",
        "Finish "
            + target
            + (target == 1 ? " chore before it's due" : " chores before they're due"),
        "12+ hours early counts, and it builds Early Bird.");
  }

  static Candidate lendAHand(Inputs in) {
    if (in.housemates() < 1 || !in.housematesHaveChores()) {
      return null;
    }
    return new Candidate(
        Type.LEND_A_HAND,
        Map.of(),
        1,
        LEND_A_HAND_REWARD,
        "Lend a hand",
        "Cover 1 chore for a housemate",
        LEND_A_HAND_REASON);
  }

  /** Days still ahead with the member's open chores, plus days they already did one. */
  static Candidate steady(Inputs in) {
    LocalDate today = in.now().atZone(in.zone()).toLocalDate();
    Set<LocalDate> days = new TreeSet<>();
    for (Chore chore : in.chores()) {
      if (chore.doneAt() == null) {
        if (!chore.dueDate().isBefore(today)) {
          days.add(chore.dueDate());
        }
      } else if (chore.doneByMember()) {
        days.add(chore.doneAt().atZone(in.zone()).toLocalDate());
      }
    }
    if (days.size() < 3) {
      return null;
    }
    int target = Math.min(4, days.size());
    return new Candidate(
        Type.STEADY,
        Map.of(),
        target,
        STEADY_REWARD,
        "Steady week",
        "Do chores on " + target + " different days",
        "Your chores are spread over " + days.size() + " days this week.");
  }

  static Candidate thanks(Inputs in) {
    if (in.housemates() < 1 || !in.housematesFinishedRecently()) {
      return null;
    }
    int target = in.housemates() == 1 ? 1 : 2;
    return new Candidate(
        Type.THANKS,
        Map.of(),
        target,
        THANKS_REWARD,
        "Spread the thanks",
        target == 1 ? "Thank your housemate" : "Thank " + target + " housemates",
        target == 1
            ? "Your housemate finished chores this week."
            : "Your housemates finished chores this week.");
  }

  static Candidate cleanSweep(int chores, String reason) {
    return new Candidate(
        Type.CLEAN_SWEEP,
        Map.of(),
        chores,
        CLEAN_SWEEP_REWARD,
        "Clean sweep",
        "Finish every chore you have this week",
        reason);
  }

  /** The icon key the client maps to a glyph: the speciality for a room quest, else the type. */
  public static String icon(Type type, Map<String, String> params) {
    if (type == Type.ROOM_DUTY && params != null && params.get("speciality") != null) {
      return params.get("speciality");
    }
    return switch (type) {
      case ROOM_DUTY -> "room";
      case AHEAD -> "ahead";
      case LEND_A_HAND -> "lend_a_hand";
      case STEADY -> "steady";
      case THANKS -> "thanks";
      case CLEAN_SWEEP -> "clean_sweep";
    };
  }

  /** Whole days from {@code then} to {@code now}. */
  static long daysBetween(Instant then, Instant now) {
    return Duration.between(then, now).toDays();
  }
}
