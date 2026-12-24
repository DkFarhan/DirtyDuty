package com.dirtyduty.app.service;

/**
 * Published in the transaction that made the change; the email goes out once it has committed.
 *
 * @param email the account's address
 */
public record AccountSecurityNotice(String email, Kind kind) {
  public enum Kind {
    PASSWORD_CHANGED,
    PASSWORD_RESET,
    GOOGLE_LINKED
  }
}
