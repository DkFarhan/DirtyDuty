package com.dirtyduty.app.notification;

/**
 * How notification and in-app copy names people: by first name ("Maya", not "Maya Member"), as the
 * app does. The full display name stays for places that must identify someone.
 */
public final class PersonNames {
  private PersonNames() {}

  /** "Maya" from "Maya Member"; the name itself when it has one word; "Someone" when blank. */
  public static String firstName(String displayName) {
    if (displayName == null || displayName.isBlank()) {
      return "Someone";
    }
    return displayName.strip().split("\\s+", 2)[0];
  }
}
