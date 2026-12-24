package com.dirtyduty.app.security;

import com.dirtyduty.app.analytics.BeaconGuard;
import java.time.Clock;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Per-IP limits on the two requests that start a session for someone signed out: fetching a CSRF
 * token and starting Google sign-in. Generous, because a home or a campus can share one address. In
 * memory, one-minute windows; no address outlives its window.
 */
@Component
public class SignedOutRequestLimits {
  private final BeaconGuard csrf;
  private final BeaconGuard oauthStart;

  public SignedOutRequestLimits(
      @Value("${app.auth.signed-out-limits.csrf-per-minute:600}") int csrfPerMinute,
      @Value("${app.auth.signed-out-limits.oauth-start-per-minute:120}") int oauthStartPerMinute,
      Clock clock) {
    this.csrf = new BeaconGuard(csrfPerMinute, clock);
    this.oauthStart = new BeaconGuard(oauthStartPerMinute, clock);
  }

  boolean allowCsrf(String clientIp) {
    return csrf.allow(clientIp, true);
  }

  boolean allowOauthStart(String clientIp) {
    return oauthStart.allow(clientIp, true);
  }

  @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
  void sweepExpired() {
    csrf.sweepExpired();
    oauthStart.sweepExpired();
  }
}
