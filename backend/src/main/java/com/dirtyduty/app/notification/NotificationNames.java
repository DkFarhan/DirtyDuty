package com.dirtyduty.app.notification;

import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Takes a person's name out of a notification that was already sent. Only the places where our own
 * wording puts a name are touched, each told by the words around it, so a chore or post that
 * happens to contain the name keeps the text its author typed. A new template that names someone
 * needs its words here (a test goes through all the stored templates).
 */
public final class NotificationNames {
  /** What follows a name that starts a title or message. */
  private static final List<String> AFTER_LEADING_NAME =
      List.of(
          " completed ",
          " joined your household",
          " accepted your invitation",
          " posted",
          " asked you to read: ",
          " needs ",
          " asks for a hand",
          " wants to swap",
          " said yes",
          " can't this time",
          " is taking ",
          " marked ",
          " is no longer in ",
          " is now the owner of ",
          " asked for ",
          " thanked you ");

  /** Titles that start with something people typed: a list's or a chore's name. */
  private static final Set<String> TYPED_TITLES =
      Set.of(
          "BOARD_LIST_NEEDED_TODAY",
          "CHORE_NEEDS_DOING",
          "CHORE_DUE_SOON",
          "CHORE_DUE_NOW",
          "CHORE_OVERDUE",
          // The templates of a CHORE_OVERDUE whose deadline is when someone asked for it.
          "CHORE_OVERDUE_NEEDS_DOING");

  /** Messages that are something people typed: a post's title. */
  private static final Set<String> TYPED_MESSAGES = Set.of("BOARD_POST_NEW");

  private NotificationNames() {}

  /** {@link #replace} for the title of a notification of this type. */
  public static String replaceInTitle(
      String type, String title, String displayName, String replacement) {
    return TYPED_TITLES.contains(type) ? title : replace(title, displayName, replacement);
  }

  /** {@link #replace} for the message of a notification of this type. */
  public static String replaceInMessage(
      String type, String message, String displayName, String replacement) {
    if (TYPED_MESSAGES.contains(type)) {
      return message;
    }
    return "THANKS_RECEIVED".equals(type)
        ? replaceInThanksList(message, displayName, replacement)
        : replace(message, displayName, replacement);
  }

  /** {@code text} with {@code displayName}, in full or as the first name, replaced. */
  static String replace(String text, String displayName, String replacement) {
    if (text == null || displayName == null || displayName.isBlank()) {
      return text;
    }
    String name =
        "(?:"
            + Pattern.quote(displayName.strip())
            + "|"
            + Pattern.quote(PersonNames.firstName(displayName))
            + ")";
    String leading = String.join("|", AFTER_LEADING_NAME.stream().map(Pattern::quote).toList());
    Pattern places =
        Pattern.compile(
            "(?:^"
                + name
                + "(?="
                + leading
                + ")"
                + "|(?<=^Reminder: )"
                + name
                + "(?= asked for )"
                // "You do Dishes (Thu), Maya does your Bins (Fri)."
                + "|(?<=\\), )"
                + name
                + "(?= does )"
                + "|(?<= someone now that )"
                + name
                + "(?= has left\\.$)"
                + "|(?<= while )"
                + name
                + "(?= is away\\.$))");
    return places.matcher(text).replaceAll(Matcher.quoteReplacement(replacement));
  }

  /**
   * The grouped thanks push names its senders in full, in a list: "Sam Lee, Maya and 2 more. See
   * who on Home." One entry is replaced, since each sender is listed once.
   */
  private static String replaceInThanksList(String text, String displayName, String replacement) {
    if (text == null || displayName == null || displayName.isBlank()) {
      return text;
    }
    return Pattern.compile(
            "(?<=^|, | and )"
                + Pattern.quote(displayName.strip())
                + "(?=, | and |\\. See who on Home\\.$)")
        .matcher(text)
        .replaceFirst(Matcher.quoteReplacement(replacement));
  }
}
