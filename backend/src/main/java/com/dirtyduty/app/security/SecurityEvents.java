package com.dirtyduty.app.security;

import com.dirtyduty.app.ops.OpsSignals;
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
    OpsSignals.shared().count(OpsSignals.Event.LOGIN_FAILED);
  }

  public static void loginThrottled() {
    log.warn("event=login.throttled");
    OpsSignals.shared().count(OpsSignals.Event.LOGIN_THROTTLED);
  }

  public static void rateLimited(String rule) {
    log.warn("event=rate.limited rule={}", rule);
    OpsSignals.shared().count(OpsSignals.Event.RATE_LIMITED);
  }

  public static void accessDenied(String path) {
    log.warn("event=access.denied path={}", path);
    OpsSignals.shared().count(OpsSignals.Event.ACCESS_DENIED);
  }
}
