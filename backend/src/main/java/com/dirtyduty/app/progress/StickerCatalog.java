package com.dirtyduty.app.progress;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Thanks sticker sets (system plan §8), with fixed keys. Adding a set later is one entry in {@link
 * #SETS} plus, when a speciality should use it, one line in {@link #setFor}; the client draws each
 * sticker key. Pure; no Spring.
 */
public final class StickerCatalog {
  public static final String HOUSE = "house";

  /**
   * @param key the set's fixed key ("kitchen")
   * @param name what the sheet calls it ("Kitchen set")
   * @param stickers the four sticker keys, in the sheet's order
   */
  public record StickerSet(String key, String name, List<String> stickers) {}

  public static final List<StickerSet> SETS =
      List.of(
          new StickerSet(
              "bathroom",
              "Bathroom set",
              List.of("sparkling", "lifesaver", "squeaky_clean", "appreciated")),
          new StickerSet(
              "kitchen",
              "Kitchen set",
              List.of("chefs_kiss", "spotless", "lifesaver", "appreciated")),
          new StickerSet(
              "laundry",
              "Laundry set",
              List.of("fresh", "folded_to_perfection", "lifesaver", "appreciated")),
          new StickerSet(
              "outdoor",
              "Outdoor set",
              List.of("hero_of_the_cold", "lifesaver", "strong_work", "appreciated")),
          new StickerSet(
              HOUSE, "House set", List.of("sparkling", "lifesaver", "strong_work", "appreciated")));

  /** Display names, for the push and the "Send …" button. */
  public static final Map<String, String> STICKER_NAMES =
      Map.ofEntries(
          Map.entry("sparkling", "Sparkling"),
          Map.entry("lifesaver", "Lifesaver"),
          Map.entry("squeaky_clean", "Squeaky clean"),
          Map.entry("appreciated", "Appreciated"),
          Map.entry("chefs_kiss", "Chef's kiss"),
          Map.entry("spotless", "Spotless"),
          Map.entry("fresh", "Fresh"),
          Map.entry("folded_to_perfection", "Folded to perfection"),
          Map.entry("hero_of_the_cold", "Hero of the cold"),
          Map.entry("strong_work", "Strong work"));

  private static final Map<String, StickerSet> BY_KEY = new LinkedHashMap<>();

  static {
    SETS.forEach(set -> BY_KEY.put(set.key(), set));
    for (StickerSet set : SETS) {
      for (String sticker : set.stickers()) {
        if (!STICKER_NAMES.containsKey(sticker)) {
          throw new IllegalStateException("Sticker without a name: " + sticker);
        }
      }
    }
  }

  private static final Set<String> KITCHEN = Set.of("dishes", "cooking", "deep_clean");
  private static final Set<String> LAUNDRY = Set.of("laundry", "beds");
  private static final Set<String> OUTDOOR = Set.of("outdoor", "plants");

  private StickerCatalog() {}

  /** The set for a key; the house set for anything unknown. */
  public static StickerSet set(String key) {
    return BY_KEY.getOrDefault(key, BY_KEY.get(HOUSE));
  }

  /** A chore's set, from its speciality (chore name keywords, then category). */
  public static StickerSet forChore(String choreName, String categoryName) {
    return set(setFor(SpecialityCatalog.match(choreName, categoryName)));
  }

  /** Board fixes always use the house set. */
  public static StickerSet forBoardFix() {
    return set(HOUSE);
  }

  /** The set key for a speciality key. */
  static String setFor(String specialityKey) {
    if ("bathroom".equals(specialityKey)) {
      return "bathroom";
    }
    if (KITCHEN.contains(specialityKey)) {
      return "kitchen";
    }
    if (LAUNDRY.contains(specialityKey)) {
      return "laundry";
    }
    if (OUTDOOR.contains(specialityKey)) {
      return "outdoor";
    }
    return HOUSE;
  }

  public static String stickerName(String key) {
    return STICKER_NAMES.getOrDefault(key, key);
  }
}
