package com.dirtyduty.app.security;

import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Security event log lines (logger {@code security.events}): a fixed event name plus, at most, a
 * user id and the request path. Never emails, passwords, tokens, codes or IP addresses.
 */
public final class SecurityEvents {
  private static final Logger log = LoggerFactory.getLogger("security.events");

  private SecurityEvents() {}

  public static void loginSucceeded(UUID userId) {
    log.info("event=login.success user={}", userId);
  }

  /** A wrong password at sign-in or at a password re-check (e.g. before deleting the account). */
  public static void authenticationFailed() {
    log.warn("event=auth.failure");
  }

  public static void loginThrottled() {
    log.warn("event=login.throttled");
  }

  public static void rateLimited(String rule) {
    log.warn("event=rate.limited rule={}", rule);
  }

  public static void accessDenied(String path) {
    log.warn("event=access.denied path={}", path);
  }
}
