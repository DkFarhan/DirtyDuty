package com.dirtyduty.app.exception;

/** One answer for a malformed, unknown, reset or blocked link, so tokens cannot be probed. */
public class InvalidHouseholdLinkException extends RuntimeException {

  public InvalidHouseholdLinkException() {
    super("This invite link doesn't work.");
  }
}
