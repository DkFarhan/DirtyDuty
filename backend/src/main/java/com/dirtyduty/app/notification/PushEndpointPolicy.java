package com.dirtyduty.app.notification;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.URI;
import java.net.UnknownHostException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Which Web Push endpoints the server will send to. A subscription's endpoint is a URL the browser
 * hands us, so without a check the server could be made to POST to any host (SSRF). Only the
 * browsers' push services are allowed: HTTPS on 443, a host name (never an IP literal) on the
 * allowlist, and every address it resolves to public. Checked when a subscription is saved and
 * again before every send, so a host that later resolves somewhere private is still refused.
 */
public final class PushEndpointPolicy {

  /** Chrome/Edge/Opera/Samsung (FCM), Firefox (Mozilla autopush), Safari, Windows (WNS). */
  private static final List<String> EXACT_HOSTS =
      List.of("fcm.googleapis.com", "web.push.apple.com");

  private static final List<String> HOST_SUFFIXES =
      List.of(".push.services.mozilla.com", ".notify.windows.com");

  private static final Pattern HOST_NAME =
      Pattern.compile("^(?=.{1,253}$)([a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?\\.)+[a-z]{2,63}$");

  /** Resolves a host name to its addresses; tests pass their own. */
  @FunctionalInterface
  public interface Resolver {
    InetAddress[] resolve(String host) throws UnknownHostException;
  }

  private PushEndpointPolicy() {}

  /** Whether the URL itself (scheme, port, host) is an allowed push service. No DNS lookup. */
  public static boolean isAllowedUrl(String endpoint) {
    return allowedHost(endpoint) != null;
  }

  /**
   * The push service behind an endpoint: its host, or the suffix that a service's many hosts share.
   * All that aren't allowed are one, unnamed.
   */
  static String serviceOf(String endpoint) {
    String host = allowedHost(endpoint);
    if (host == null) return "";
    return HOST_SUFFIXES.stream().filter(host::endsWith).findFirst().orElse(host);
  }

  /** Allowed URL whose host resolves only to public addresses. */
  public static boolean allowsDelivery(String endpoint, Resolver resolver) {
    String host = allowedHost(endpoint);
    if (host == null) return false;
    try {
      InetAddress[] addresses = resolver.resolve(host);
      if (addresses == null || addresses.length == 0) return false;
      for (InetAddress address : addresses) {
        if (!isPublic(address)) return false;
      }
      return true;
    } catch (UnknownHostException exception) {
      return false;
    }
  }

  private static String allowedHost(String endpoint) {
    if (endpoint == null || endpoint.length() > 2048) return null;
    URI uri;
    try {
      uri = URI.create(endpoint);
    } catch (IllegalArgumentException exception) {
      return null;
    }
    if (!"https".equalsIgnoreCase(uri.getScheme())
        || uri.getRawUserInfo() != null
        || (uri.getPort() != -1 && uri.getPort() != 443)
        || uri.getHost() == null) {
      return null;
    }
    String host = uri.getHost().toLowerCase(Locale.ROOT);
    // Rejects IP literals (v4 dotted and [v6]) as well as anything that isn't a plain DNS name.
    if (!HOST_NAME.matcher(host).matches()) return null;
    if (EXACT_HOSTS.contains(host)) return host;
    for (String suffix : HOST_SUFFIXES) {
      if (host.endsWith(suffix)) return host;
    }
    return null;
  }

  static boolean isPublic(InetAddress address) {
    if (address.isAnyLocalAddress()
        || address.isLoopbackAddress()
        || address.isLinkLocalAddress()
        || address.isSiteLocalAddress()
        || address.isMulticastAddress()) {
      return false;
    }
    byte[] b = address.getAddress();
    if (address instanceof Inet4Address) {
      int first = b[0] & 0xff;
      int second = b[1] & 0xff;
      return first != 0 // "this" network
          && !(first == 100 && second >= 64 && second <= 127) // carrier-grade NAT
          && !(first == 192 && second == 0 && (b[2] & 0xff) == 0) // IETF protocol assignments
          && !(first == 198 && (second == 18 || second == 19)) // benchmarking
          && first < 240; // reserved, broadcast
    }
    if (address instanceof Inet6Address) {
      int first = b[0] & 0xff;
      if ((first & 0xfe) == 0xfc) return false; // unique local fc00::/7
      if (first == 0x20 && (b[1] & 0xff) == 0x01 && (b[2] & 0xff) == 0x0d && (b[3] & 0xff) == 0xb8)
        return false; // documentation 2001:db8::/32
      boolean mapped = true; // ::ffff:a.b.c.d carries an IPv4 address
      for (int i = 0; i < 10; i++) mapped &= b[i] == 0;
      if (mapped && (b[10] & 0xff) == 0xff && (b[11] & 0xff) == 0xff) {
        try {
          return isPublic(InetAddress.getByAddress(new byte[] {b[12], b[13], b[14], b[15]}));
        } catch (UnknownHostException exception) {
          return false;
        }
      }
    }
    return true;
  }
}
