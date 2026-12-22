package com.dirtyduty.app.notification;

/**
 * How notification and in-app copy names people: by first name ("Maya", not "Maya Member"), as the
 * app does. The full display name stays for places that must identify someone.
 */
public final class PersonNames {
  /** Unicode white space (no-break and em spaces included), as the frontend's {@code \s} splits. */
  private static final java.util.regex.Pattern SPACE =
      java.util.regex.Pattern.compile("\\s+", java.util.regex.Pattern.UNICODE_CHARACTER_CLASS);

  private PersonNames() {}

  /** "Maya" from "Maya Member"; the name itself when it has one word; "Someone" when blank. */
  public static String firstName(String displayName) {
    if (displayName == null) {
      return "Someone";
    }
    for (String word : SPACE.split(displayName)) {
      if (!word.isEmpty()) {
        return word;
      }
    }
    return "Someone";
  }
}
