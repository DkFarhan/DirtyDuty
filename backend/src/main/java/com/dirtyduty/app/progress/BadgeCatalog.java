package com.dirtyduty.app.progress;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The medal families (system plan §5), with fixed keys. Adding a family later is one entry here
 * plus, when it earns from an existing source, its query in {@link BadgeService}. Pure; no Spring.
 *
 * <p>A family whose events don't exist yet ({@link Family#earnsNow()} false: Needs doing answered)
 * is defined so the catalog and the keys are final, but nothing awards it and the trophy case
 * doesn't offer it as something to earn.
 */
public final class BadgeCatalog {
  public record Tier(int tier, String name, int threshold) {}

  /**
   * @param name the family's display name ("Takeovers")
   * @param earnRule how to earn it, for a locked card
   * @param singular the counted unit, one ("takeover")
   * @param plural the counted unit, many ("takeovers")
   * @param reason the unlock screen's line; {@code %d} is the tier's threshold, {@code %s} the
   *     unit. "one|many" gives a separate line for a threshold of 1
   * @param award a monthly-wall medal whose wins are also award titles
   */
  public record Family(
      String key,
      String name,
      List<Tier> tiers,
      String earnRule,
      String singular,
      String plural,
      String reason,
      boolean earnsNow,
      boolean award) {

    public int maxTier() {
      return tiers.size();
    }

    public Tier tier(int tier) {
      return tiers.get(tier - 1);
    }

    /** The next tier above {@code earnedTier}, or null at the top. */
    public Tier next(int earnedTier) {
      return earnedTier < tiers.size() ? tiers.get(earnedTier) : null;
    }

    public String unit(long count) {
      return count == 1 ? singular : plural;
    }

    public String reasonFor(int tier) {
      int threshold = tier(tier).threshold();
      String[] forms = reason.split("\\|", 2);
      String template = forms.length == 2 && threshold != 1 ? forms[1] : forms[0];
      return template.formatted(threshold, unit(threshold));
    }
  }

  public static final List<Family> FAMILIES =
      List.of(
          new Family(
              "takeovers",
              "Takeovers",
              List.of(
                  new Tier(1, "Sidekick", 1),
                  new Tier(2, "Backup Hero", 10),
                  new Tier(3, "Savior", 25)),
              "Do a housemate's When-needed job for them.",
              "takeover",
              "takeovers",
              "You did a When-needed job for a housemate.|You did %d When-needed jobs for your housemates.",
              true,
              false),
          new Family(
              "clutch_saves",
              "Clutch Saves",
              List.of(
                  new Tier(1, "Clutch Player", 1),
                  new Tier(2, "Clutch Veteran", 5),
                  new Tier(3, "Clutch Legend", 15)),
              "Rescue a housemate's overdue When-needed job on Sunday night when the house is behind.",
              "clutch save",
              "clutch saves",
              "You made %d %s when the house was behind.",
              true,
              false),
          new Family(
              "early_bird",
              "Early Bird",
              List.of(new Tier(1, "Early Bird", 10), new Tier(2, "Ahead of Time", 50)),
              "Finish chores 12 hours or more before they're due.",
              "early chore",
              "early chores",
              "You finished %d %s, 12+ hours before they were due.",
              true,
              false),
          new Family(
              "flawless",
              "Flawless",
              List.of(
                  new Tier(1, "Flawless", 1),
                  new Tier(2, "Flawless ×5", 5),
                  new Tier(3, "Flawless ×20", 20)),
              "Finish a week with every chore done on time.",
              "perfect week",
              "perfect weeks",
              "You had %d %s with nothing late.",
              true,
              false),
          new Family(
              "comeback_kid",
              "Comeback Kid",
              List.of(new Tier(1, "Comeback Kid", 1)),
              "Rebuild a lost streak to 3 weeks.",
              "comeback",
              "comebacks",
              "You rebuilt a lost streak to 3 weeks.",
              true,
              false),
          // Phase 7 (Thanks): counted from the thanks table.
          new Family(
              "thanks_received",
              "Thanks received",
              List.of(
                  new Tier(1, "Appreciated", 5),
                  new Tier(2, "Beloved", 25),
                  new Tier(3, "House Favorite", 100)),
              "Get thanked by your housemates.",
              "thanks",
              "thanks",
              "Your housemates sent you %d %s.",
              true,
              false),
          new Family(
              "thanks_given",
              "Thanks given",
              List.of(new Tier(1, "Grateful", 10), new Tier(2, "Big Heart", 50)),
              "Thank your housemates for their chores.",
              "thanks",
              "thanks",
              "You sent your housemates %d %s.",
              true,
              false),
          // No "Needs doing answered" event exists yet (the flag is state on the occurrence, not
          // a ledger row): defined, earning nothing.
          new Family(
              "first_responder",
              "First Responder",
              List.of(new Tier(1, "First Responder", 1), new Tier(2, "On Call", 10)),
              "Answer a Needs doing within 2 hours.",
              "quick answer",
              "quick answers",
              "You gave %d %s to a Needs doing.",
              false,
              false),
          // Monthly walls (phase 6): each win in monthly_awards counts; one tier, so the first win
          // unlocks the medal and the award title.
          new Family(
              "mvp",
              "MVP",
              List.of(new Tier(1, "MVP", 1)),
              "Earn the most points in your house in a month (3+ chores to qualify).",
              "win",
              "wins",
              "You were the house MVP.",
              true,
              true),
          new Family(
              "most_reliable",
              "Most Reliable",
              List.of(new Tier(1, "Most Reliable", 1)),
              "Have the best on-time rate in your house in a month (3+ chores to qualify).",
              "win",
              "wins",
              "You were the most reliable in the house.",
              true,
              true),
          new Family(
              "best_teammate",
              "Best Teammate",
              List.of(new Tier(1, "Best Teammate", 1)),
              "Help your housemates the most in a month: takeovers, Clutch Saves and thanks count (3+ chores to qualify).",
              "win",
              "wins",
              "You were the best teammate in the house.",
              true,
              true),
          // Quests: every weekly quest finished, over all households.
          new Family(
              QuestService.MEDAL,
              "Quests",
              List.of(
                  new Tier(1, "Go-Getter", 5),
                  new Tier(2, "On a Mission", 25),
                  new Tier(3, "Quest Legend", 75)),
              "Finish your weekly quests.",
              "quest",
              "quests",
              "You finished %d %s.",
              true,
              false));

  private static final Map<String, Family> BY_KEY = new LinkedHashMap<>();

  static {
    FAMILIES.forEach(family -> BY_KEY.put(family.key(), family));
  }

  private BadgeCatalog() {}

  /** The family for a key, or null. */
  public static Family family(String key) {
    return BY_KEY.get(key);
  }
}
