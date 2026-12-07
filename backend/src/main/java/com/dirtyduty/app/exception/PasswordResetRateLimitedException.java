package com.dirtyduty.app.exception;

/**
 * A reset confirmation refused by the rate limiter: the link may still be good, so this is kept
 * apart from "invalid or expired" (HTTP 429, not 400) and the page keeps the link to retry.
 */
public class PasswordResetRateLimitedException extends RuntimeException {
  public PasswordResetRateLimitedException() {
    super("Too many attempts. Please wait a few minutes and try again.");
  }
}
