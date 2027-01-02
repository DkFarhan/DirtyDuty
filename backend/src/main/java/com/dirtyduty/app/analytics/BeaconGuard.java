package com.dirtyduty.app.analytics;

import java.time.Clock;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Keeps the anonymous beacon cheap to abuse-proof: a per-IP fixed window in memory (the address is
 * only a map key for the current minute, never stored or logged) and a user-agent check that drops
 * obvious bots (the agent is not stored either). Past minutes' addresses are dropped when a new
 * minute starts and by a sweep every minute, so none outlives its window even when traffic stops.
 */
@Component
public class BeaconGuard {
  static final long WINDOW_MILLIS = 60_000;
  private static final int MAX_TRACKED = 50_000;
  private static final Pattern BOT =
      Pattern.compile(
          "bot|crawl|spider|slurp|scrape|headless|lighthouse|pagespeed|preview|monitor|curl|wget"
              + "|python|httpclient|okhttp|java/|go-http|axios|node-fetch|postman|insomnia|phantom",
          Pattern.CASE_INSENSITIVE);

  private final int perWindow;
  private final long windowMillis;
  private final Clock clock;
  private final ConcurrentHashMap<String, Window> windows = new ConcurrentHashMap<>();
  private final AtomicLong sweptWindow = new AtomicLong();

  @Autowired
  public BeaconGuard(@Value("${app.insights.beacon-per-minute:30}") int perMinute, Clock clock) {
    this(perMinute, WINDOW_MILLIS, clock);
  }

  /** With windows of another length than a minute. */
  public BeaconGuard(int perWindow, long windowMillis, Clock clock) {
    this.perWindow = perWindow;
    this.windowMillis = windowMillis;
    this.clock = clock;
  }

  /** True when this request may be recorded: under the IP's limit for the current minute. */
  public boolean allow(String ip) {
    return allow(ip, false);
  }

  /**
   * As above; {@code whenFull} is the answer for a new address once {@link #MAX_TRACKED} are held.
   * Beacons are dropped then, but requests people need to sign in are let through.
   */
  public boolean allow(String ip, boolean whenFull) {
    long now = clock.millis();
    long windowStart = now - (now % windowMillis);
    sweep(windowStart);
    String key = ip == null ? "" : ip;
    // Still full of this minute's addresses: don't grow without bound.
    if (windows.size() > MAX_TRACKED && !(whenFull && windows.containsKey(key))) return whenFull;
    Window window =
        windows.compute(
            key,
            (ignored, current) ->
                current == null || current.start != windowStart
                    ? new Window(windowStart, 1)
                    : new Window(windowStart, current.count + 1));
    return window.count <= perWindow;
  }

  /** Drops every address from a past minute, whether or not beacons are still arriving. */
  @Scheduled(fixedDelay = WINDOW_MILLIS, initialDelay = WINDOW_MILLIS)
  public void sweepExpired() {
    long now = clock.millis();
    sweep(now - (now % windowMillis));
  }

  /** Once per new minute (whoever gets there first): forget the previous minutes' addresses. */
  private void sweep(long windowStart) {
    long swept = sweptWindow.get();
    if (swept < windowStart && sweptWindow.compareAndSet(swept, windowStart)) {
      windows.values().removeIf(window -> window.start < windowStart);
    }
  }

  int trackedForTests() {
    return windows.size();
  }

  public static boolean isBot(String userAgent) {
    if (userAgent == null || userAgent.isBlank()) return true;
    return BOT.matcher(userAgent.toLowerCase(Locale.ROOT)).find();
  }

  private record Window(long start, int count) {}
}
