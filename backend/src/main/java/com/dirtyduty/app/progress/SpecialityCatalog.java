package com.dirtyduty.app.progress;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The speciality families behind titles (system plan §5), with fixed keys. Adding one is one entry
 * here; nothing is stored per completion, so every completion is re-matched on the next read and a
 * new family can unlock straight away. Pure; no Spring.
 *
 * <p>A completion matches the first family (in catalog order) with a keyword at the start of a word
 * in the chore's name ("dish" matches "Dishes", "car" doesn't match "Scarf"), then the first whose
 * keyword starts a word in its category's name, and otherwise All-rounder.
 */
public final class SpecialityCatalog {
  public static final String ALL_ROUNDER = "all_rounder";

  /** Total completions that unlock tiers 1, 2 and 3. */
  public static final List<Integer> THRESHOLDS = List.of(10, 25, 50);

  /**
   * @param label short name for "{label} {is|are} your top chore" ("Floors")
   * @param plural whether {@code label} takes "are"
   * @param unit the counted chores, for "25 floor chores"
   * @param categoryKeywords extra words that match only a category name (e.g. "kitchen")
   */
  public record Speciality(
      String key,
      String label,
      boolean plural,
      String unit,
      List<String> keywords,
      List<String> categoryKeywords,
      List<String> titles) {

    /** The title for tier 1–3. */
    public String title(int tier) {
      return titles.get(tier - 1);
    }
  }

  // Floors comes before Car so "carpet" and "rug" are floors, and Dishes before Dusting so "wipe
  // the sink" is dishes.
  public static final List<Speciality> SPECIALITIES =
      List.of(
          new Speciality(
              "dishes",
              "Dishes",
              true,
              "dish chores",
              List.of("dish", "plate", "sink"),
              List.of("kitchen"),
              List.of("Dish Rookie", "Dish Wizard", "Dish Legend")),
          new Speciality(
              "bathroom",
              "Bathrooms",
              true,
              "bathroom chores",
              List.of("bathroom", "toilet", "shower", "tub", "bath"),
              List.of(),
              List.of("Bathroom Rookie", "Bathroom Hero", "Bathroom Legend")),
          new Speciality(
              "floors",
              "Floors",
              true,
              "floor chores",
              List.of("mop", "vacuum", "sweep", "floor", "carpet", "rug", "hoover"),
              List.of(),
              List.of("Mop Rookie", "Mop Master", "Floor Legend")),
          new Speciality(
              "laundry",
              "Laundry",
              false,
              "laundry chores",
              List.of("laundry", "wash clothes", "fold", "iron", "towels"),
              List.of(),
              List.of("Laundry Rookie", "Laundry Pro", "Laundry Legend")),
          new Speciality(
              "trash",
              "Trash",
              false,
              "trash chores",
              List.of("trash", "garbage", "bin", "recycl", "rubbish", "compost"),
              List.of(),
              List.of("Bin Runner", "Trash Titan", "Trash Legend")),
          new Speciality(
              "cooking",
              "Cooking",
              false,
              "cooking chores",
              List.of("cook", "dinner", "meal", "lunch", "breakfast", "bake"),
              List.of(),
              List.of("Line Cook", "Head Chef", "Kitchen Legend")),
          new Speciality(
              "plants",
              "Plants and garden",
              true,
              "garden chores",
              List.of("water plants", "plant", "garden", "lawn", "weed", "mow"),
              List.of(),
              List.of("Green Thumb", "Plant Whisperer", "Garden Legend")),
          new Speciality(
              "shopping",
              "Shopping",
              false,
              "shopping chores",
              List.of("shopping", "groceries", "grocery", "buy", "pick up"),
              List.of(),
              List.of("Supply Runner", "Shopping Pro", "Supply Legend")),
          new Speciality(
              "pets",
              "Pets",
              true,
              "pet chores",
              List.of("dog", "cat", "litter", "feed pet", "walk dog", "pet", "fish tank"),
              List.of(),
              List.of("Pet Pal", "Pet Hero", "Pet Legend")),
          new Speciality(
              "dusting",
              "Dusting and tidying",
              false,
              "tidying chores",
              List.of("dust", "tidy", "declutter", "wipe", "organi", "clean up"),
              List.of("cleaning", "tidy"),
              List.of("Dust Buster", "Dust Slayer", "Dust Legend")),
          new Speciality(
              "windows",
              "Windows",
              true,
              "window chores",
              List.of("window", "glass", "mirror"),
              List.of(),
              List.of("Window Wiper", "Glass Pro", "Window Legend")),
          new Speciality(
              "beds",
              "Beds",
              true,
              "bed chores",
              List.of("bed", "sheets", "pillow", "linen"),
              List.of(),
              List.of("Bed Maker", "Bed Pro", "Bedroom Legend")),
          new Speciality(
              "outdoor",
              "Outdoor chores",
              true,
              "outdoor chores",
              List.of("snow", "shovel", "yard", "driveway", "leaves", "porch", "patio", "gutter"),
              List.of("outdoor", "garden"),
              List.of("Yard Rookie", "Snow Warrior", "Yard Legend")),
          new Speciality(
              "deep_clean",
              "Deep cleans",
              true,
              "deep cleans",
              List.of("fridge", "oven", "microwave", "stove", "freezer"),
              List.of(),
              List.of("Fridge Fixer", "Oven Pro", "Deep Clean Legend")),
          new Speciality(
              "repairs",
              "Repairs",
              true,
              "repairs",
              List.of("fix", "repair", "bulb", "filter", "batter", "smoke alarm"),
              List.of("repair", "maintenance"),
              List.of("Fix-It Rookie", "Handy Hero", "Fix-It Legend")),
          new Speciality(
              "car",
              "Car care",
              false,
              "car chores",
              List.of("car", "vehicle", "gas", "tire", "tyre"),
              List.of(),
              List.of("Car Wash Rookie", "Car Care Pro", "Car Legend")),
          new Speciality(
              "bills",
              "Bills",
              true,
              "admin chores",
              List.of("rent", "bill", "pay", "utilit", "mail"),
              List.of("admin", "bills"),
              List.of("Bill Rookie", "Money Manager", "Bills Legend")),
          new Speciality(
              ALL_ROUNDER,
              "All-round chores",
              true,
              "other chores",
              List.of(),
              List.of(),
              List.of("Handy Helper", "Jack of All Chores", "House Legend")));

  private static final Map<String, Speciality> BY_KEY = new LinkedHashMap<>();

  static {
    SPECIALITIES.forEach(speciality -> BY_KEY.put(speciality.key(), speciality));
  }

  private SpecialityCatalog() {}

  public static Speciality speciality(String key) {
    return BY_KEY.get(key);
  }

  /** The speciality key for a chore name and its category name (either may be null). */
  public static String match(String choreName, String categoryName) {
    String name = normalise(choreName);
    for (Speciality speciality : SPECIALITIES) {
      if (speciality.keywords().stream().anyMatch(keyword -> startsAWord(name, keyword))) {
        return speciality.key();
      }
    }
    String category = normalise(categoryName);
    for (Speciality speciality : SPECIALITIES) {
      if (speciality.categoryKeywords().stream().anyMatch(keyword -> startsAWord(category, keyword))
          || speciality.keywords().stream().anyMatch(keyword -> startsAWord(category, keyword))) {
        return speciality.key();
      }
    }
    return ALL_ROUNDER;
  }

  /** The tier {@code total} completions reach (0–3). */
  public static int tierFor(long total) {
    int tier = 0;
    for (int threshold : THRESHOLDS) {
      if (total >= threshold) {
        tier++;
      }
    }
    return tier;
  }

  private static String normalise(String value) {
    return value == null ? "" : value.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
  }

  /** Whether {@code keyword} occurs in {@code text} at the start of a word. */
  static boolean startsAWord(String text, String keyword) {
    int from = 0;
    while (true) {
      int at = text.indexOf(keyword, from);
      if (at < 0) {
        return false;
      }
      if (at == 0 || !Character.isLetterOrDigit(text.charAt(at - 1))) {
        return true;
      }
      from = at + 1;
    }
  }
}
