package com.dirtyduty.app.exception;

public class WriteRateLimitException extends RuntimeException {
  public WriteRateLimitException() {
    super("You're doing that a lot. Wait a minute and try again.");
  }
}
