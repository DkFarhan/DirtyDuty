package com.dirtyduty.app.analytics;

import com.dirtyduty.app.ops.OpsSignals;
import java.net.URI;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Content-Security-Policy violation reports, counted in memory while the policy runs in Report-Only
 * mode. Keeps only the directive, the blocked host (or keyword such as inline or eval), the
 * document's path without codes, counts and first/last seen; never the reporter's IP, full URLs,
 * query strings or script samples. Bounded: past {@link #MAX_KEYS} distinct violations new ones are
 * only counted in {@link Summary#dropped()}. Reset on restart, which is fine for deciding when the
 * policy can be enforced.
 */
@Component
public class CspReports {
  static final int MAX_KEYS = 200;
  private static final int MAX_FIELD = 100;
  private static final Pattern SAFE = Pattern.compile("[^A-Za-z0-9._:/@*+-]");

  /** A word the app's own addresses are made of. Anything else may be a code. */
  private static final Pattern WORD = Pattern.compile("[a-z]+(?:[-.][a-z]+)*");

  private final Clock clock;
  private final Instant since;

  /** Per-IP limit for the collector: 20 reports a minute, IP kept only for the current minute. */
  private final BeaconGuard guard;

  private final ConcurrentHashMap<Key, Entry> entries = new ConcurrentHashMap<>();
  private final AtomicLong total = new AtomicLong();
  private final AtomicLong dropped = new AtomicLong();

  private final boolean enforced;

  public CspReports(Clock clock) {
    this(clock, false);
  }

  /**
   * {@code app.security.csp-enforced}: set it (CSP_ENFORCED=true) when frontend/proxy.ts sends the
   * enforcing header, so Insights stops saying "report-only".
   */
  @org.springframework.beans.factory.annotation.Autowired
  public CspReports(
      Clock clock,
      @org.springframework.beans.factory.annotation.Value("${app.security.csp-enforced:false}")
          boolean enforced) {
    this.enforced = enforced;
    this.clock = clock;
    this.since = clock.instant();
    this.guard = new BeaconGuard(20, clock);
  }

  boolean allow(String ip) {
    return guard.allow(ip);
  }

  @Scheduled(fixedDelay = BeaconGuard.WINDOW_MILLIS, initialDelay = BeaconGuard.WINDOW_MILLIS)
  void sweepExpired() {
    guard.sweepExpired();
  }

  /** Records one violation; inputs are untrusted report fields. */
  void record(String directive, String blocked, String document) {
    Key key = new Key(directiveName(directive), blockedHost(blocked), documentPath(document));
    if (key.directive().isEmpty()) return;
    total.incrementAndGet();
    OpsSignals.shared().count(OpsSignals.Event.CSP_REPORT);
    Instant now = clock.instant();
    if (!entries.containsKey(key) && entries.size() >= MAX_KEYS) {
      dropped.incrementAndGet();
      return;
    }
    entries.merge(
        key,
        new Entry(1, now, now),
        (current, ignored) -> new Entry(current.count() + 1, current.firstSeen(), now));
  }

  public Summary summary() {
    List<Violation> list = new ArrayList<>();
    entries.forEach(
        (key, entry) ->
            list.add(
                new Violation(
                    key.directive(),
                    key.blockedHost(),
                    key.documentPath(),
                    entry.count(),
                    entry.firstSeen(),
                    entry.lastSeen())));
    list.sort(Comparator.comparingLong(Violation::count).reversed());
    return new Summary(!enforced, since, total.get(), dropped.get(), list);
  }

  static String directiveName(String value) {
    if (value == null) return "";
    String first = value.trim().split("\\s+", 2)[0].toLowerCase(Locale.ROOT);
    return clean(first);
  }

  /** Host of a blocked URL, or the keyword browsers send instead (inline, eval, data, blob…). */
  static String blockedHost(String value) {
    if (value == null || value.isBlank()) return "(none)";
    String trimmed = value.trim();
    if (!trimmed.contains("://")) {
      // "inline", "eval", "data", "blob", "self", "wasm-eval", "trusted-types-policy"...
      String keyword = trimmed.split("[:\\s]", 2)[0].toLowerCase(Locale.ROOT);
      return WORD.matcher(keyword).matches() ? clean(keyword) : "(unknown)";
    }
    try {
      String host = URI.create(trimmed).getHost();
      return host == null ? "(unknown)" : clean(host.toLowerCase(Locale.ROOT));
    } catch (IllegalArgumentException exception) {
      return "(unknown)";
    }
  }

  /**
   * Only the path of the page (no query, no fragment): which screen hit the policy. What follows
   * /join/ (an invite link's code), and any part that isn't plain words, becomes {@code *}.
   */
  static String documentPath(String value) {
    if (value == null || value.isBlank()) return "(unknown)";
    try {
      String path = URI.create(value.trim()).getPath();
      return path == null || path.isEmpty() ? "/" : clean(withoutCodes(path));
    } catch (IllegalArgumentException exception) {
      return "(unknown)";
    }
  }

  private static String withoutCodes(String path) {
    StringBuilder kept = new StringBuilder();
    String[] parts = path.split("/");
    for (int i = 0; i < parts.length; i++) {
      if (parts[i].isEmpty()) continue;
      if (parts[i].equalsIgnoreCase("join")) {
        return kept + (i == parts.length - 1 ? "/join" : "/join/*");
      }
      kept.append('/').append(WORD.matcher(parts[i]).matches() ? parts[i] : "*");
    }
    return kept.isEmpty() ? "/" : kept.toString();
  }

  private static String clean(String value) {
    String safe = SAFE.matcher(value).replaceAll("");
    return safe.length() > MAX_FIELD ? safe.substring(0, MAX_FIELD) : safe;
  }

  private record Key(String directive, String blockedHost, String documentPath) {}

  private record Entry(long count, Instant firstSeen, Instant lastSeen) {}

  public record Violation(
      String directive,
      String blockedHost,
      String documentPath,
      long count,
      Instant firstSeen,
      Instant lastSeen) {}

  public record Summary(
      boolean reportOnly, Instant since, long total, long dropped, List<Violation> violations) {}
}
