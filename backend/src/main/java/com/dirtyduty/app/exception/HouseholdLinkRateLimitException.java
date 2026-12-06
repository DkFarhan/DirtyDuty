package com.dirtyduty.app.exception;

public class HouseholdLinkRateLimitException extends RuntimeException {

  public HouseholdLinkRateLimitException() {
    super("Too many attempts. Please wait a moment and try again.");
  }
}
