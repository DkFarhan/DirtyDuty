package com.dirtyduty.app.notification;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/**
 * What one push for several chores says, in each style (the single reminders' texts, which say "is"
 * and "it", are in the database: V9). The chores always come first, then a short line in the tone
 * of the style. Funny is about the chores, never about the person.
 */
final class GroupedReminderTexts {
  enum Kind {
    DUE_SOON("Chores due soon"),
    DUE_NOW("Chores due now"),
    OVERDUE("Chores overdue");

    final String title;

    Kind(String title) {
      this.title = title;
    }

    static Kind of(String type) {
      return switch (type) {
        case "CHORE_DUE_SOON" -> DUE_SOON;
        case "CHORE_DUE_NOW" -> DUE_NOW;
        case "CHORE_OVERDUE" -> OVERDUE;
        default -> throw new IllegalArgumentException("Not a chore reminder: " + type);
      };
    }
  }

  /**
   * {@code together}: "{chores} are due at {time}." {@code apart}, for a "due soon" with different
   * deadlines, names the earliest: "{first} by {time}, and {more}." {@code from}: only for this
   * many chores or more.
   */
  record Text(String together, String apart, int from) {}

  private static final String NOW = "{chores} are due now.";
  private static final String LATE = "{chores} are overdue.";
  private static final String SOON = "{chores} are due at {time}.";
  private static final String APART = "{first} by {time}, and {more}.";

  private static final Map<String, Map<Kind, List<Text>>> TEXTS =
      Map.of(
          "NORMAL",
          Map.of(
              Kind.DUE_NOW,
              List.of(
                  text(NOW),
                  text("{chores} are due now. Check them off when you're done."),
                  text("{chores} are due now and still open."),
                  text("{chores} are ready to be done now.")),
              Kind.OVERDUE,
              List.of(
                  text(LATE),
                  text("{chores} are overdue. Check them off when you're done."),
                  text("{chores} are overdue and still open."),
                  text("{chores} are past their due time.")),
              Kind.DUE_SOON,
              List.of(
                  text(SOON, APART),
                  text("{chores} are coming up, due at {time}.", APART + " They are coming up."),
                  text(
                      "{chores} are still open and due at {time}.",
                      APART + " They are still open."),
                  text(
                      "{chores} are next on your list, due at {time}.",
                      APART + " They are next on your list."))),
          "MINIMAL",
          Map.of(
              Kind.DUE_NOW,
              List.of(
                  text("{chores}: due now."),
                  text(NOW),
                  text("{chores}: now due."),
                  text("{chores} are due.")),
              Kind.OVERDUE,
              List.of(
                  text("{chores}: overdue."),
                  text(LATE),
                  text("{chores}: past due."),
                  text("{chores}: still open.")),
              Kind.DUE_SOON,
              List.of(
                  text("{chores}: due at {time}.", "{first} by {time}, {more}."),
                  text("{chores} due at {time}.", "{first} by {time}. {more}."),
                  text("{chores}: by {time}.", "{first} by {time}, then {more}."),
                  text("{chores} by {time}.", APART))),
          "FUNNY",
          Map.of(
              Kind.DUE_NOW,
              tails(
                  NOW,
                  "They have started a support group.",
                  "They arrived together and brought no snacks.",
                  "They have formed a very polite queue.",
                  "They planned this. There were meetings.",
                  "They are arguing about who goes first.",
                  "They have synchronized their watches.",
                  "The couch would like to stay out of this.",
                  "They are standing in the hallway, humming.",
                  "4+ This is no longer a list, it's a movement."),
              Kind.OVERDUE,
              tails(
                  LATE,
                  "They have stopped whispering.",
                  "They are writing a memoir together.",
                  "They now have matching T-shirts.",
                  "They have ordered pizza and plan to stay.",
                  "They gave up on punctuality and took up knitting.",
                  "They still believe in a happy ending.",
                  "They have unpacked their bags.",
                  "They are practising a dramatic sigh.",
                  "4+ They are holding elections."),
              Kind.DUE_SOON,
              apartTails(
                  "They are carpooling.",
                  "They have booked the group rate.",
                  "They are warming up backstage.",
                  "They are choosing a team name.",
                  "They saw the calendar and got excited.",
                  "The sponge has been briefed.",
                  "They promise to act surprised.",
                  "They are already taking group photos.",
                  "4+ They have asked for a bigger room.")),
          "MOTIVATIONAL",
          Map.of(
              Kind.DUE_NOW,
              tails(
                  NOW,
                  "One at a time, and you're through.",
                  "Start with the easiest and build from there.",
                  "A short burst now, and the rest of the day is yours.",
                  "You've got this, one after the other."),
              Kind.OVERDUE,
              tails(
                  LATE,
                  "Pick one, and the rest gets easier.",
                  "A fresh start takes just one of them.",
                  "Each one you finish makes the home lighter.",
                  "There is still time for a good finish."),
              Kind.DUE_SOON,
              apartTails(
                  "An early start makes this easy.",
                  "A little now saves a lot later.",
                  "Finish the first one early and keep going.",
                  "You have time to do this calmly.")),
          "COMPETITIVE",
          Map.of(
              Kind.DUE_NOW,
              tails(
                  NOW,
                  "Clear the board in one round.",
                  "Beat the clock on all of them.",
                  "Back-to-back wins are waiting.",
                  "Combo time: finish them in one go."),
              Kind.OVERDUE,
              tails(
                  LATE,
                  "Time for a comeback.",
                  "Turn the score around, one by one.",
                  "This is extra time. Finish strong.",
                  "Win them back in one round."),
              Kind.DUE_SOON,
              apartTails(
                  "Finish early and take the lead.",
                  "Beat the clock to every one of them.",
                  "Get ahead before the buzzer.",
                  "A clean sweep is on the table.")));

  /** After the facts of the grouped push at the end of quiet hours. Normal and Minimal: none. */
  private static final Map<String, List<String>> AFTER_QUIET_HOURS =
      Map.of(
          "FUNNY",
          List.of(
              "They kept quiet as long as they could.",
              "They tiptoed the whole time.",
              "They used the quiet to plan a parade.",
              "They have been rehearsing this moment.",
              "Quiet hours are over, and they noticed first.",
              "They held this in for hours.",
              "Snacks first, heroics second.",
              "They would like credit for waiting."),
          "MOTIVATIONAL",
          List.of(
              "A calm start, one at a time.",
              "Begin with one and build from there.",
              "A good start makes a good day.",
              "You've got this."),
          "COMPETITIVE",
          List.of(
              "The first one done sets the pace.",
              "A new round starts now.",
              "Get on the board early.",
              "Clear the list and take the lead."));

  private GroupedReminderTexts() {}

  /** Every text for this many chores (at least two). */
  static List<Text> texts(Kind kind, String style, int chores) {
    return TEXTS.getOrDefault(style, TEXTS.get("NORMAL")).get(kind).stream()
        .filter(text -> chores >= text.from())
        .toList();
  }

  static Text pick(Kind kind, String style, int chores) {
    return any(texts(kind, style, chores));
  }

  static List<String> afterQuietHours(String style) {
    return AFTER_QUIET_HOURS.getOrDefault(style, List.of());
  }

  /** The facts as they are, then a line in the person's style. */
  static String afterQuietHours(String style, String facts) {
    List<String> lines = afterQuietHours(style);
    return lines.isEmpty() ? facts : facts + ". " + any(lines);
  }

  private static <T> T any(List<T> choices) {
    return choices.get(ThreadLocalRandom.current().nextInt(choices.size()));
  }

  private static Text text(String together) {
    return text(together, null);
  }

  private static Text text(String together, String apart) {
    return new Text(together, apart, 2);
  }

  /** The facts with each of these lines after them ("4+ ": only for four chores or more). */
  private static List<Text> tails(String facts, String... lines) {
    return withLines(facts, null, lines);
  }

  private static List<Text> apartTails(String... lines) {
    return withLines(SOON, APART, lines);
  }

  private static List<Text> withLines(String together, String apart, String... lines) {
    List<Text> texts = new ArrayList<>();
    for (String line : lines) {
      boolean many = line.startsWith("4+ ");
      String tail = " " + (many ? line.substring(3) : line);
      texts.add(new Text(together + tail, apart == null ? null : apart + tail, many ? 4 : 2));
    }
    return List.copyOf(texts);
  }
}
