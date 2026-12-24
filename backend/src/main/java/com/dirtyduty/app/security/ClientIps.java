package com.dirtyduty.app.security;

import jakarta.servlet.http.HttpServletRequest;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.regex.Pattern;

/**
 * The key every per-IP limit counts a client under: an IPv4 address as is, an IPv6 address by its
 * /64 (one home or device usually has a whole /64), and an IPv4-mapped IPv6 address as its IPv4
 * address.
 */
public final class ClientIps {
  // Only literals with a colon are parsed, so InetAddress never does a DNS lookup.
  private static final Pattern IPV6_LITERAL = Pattern.compile("[0-9a-fA-F:.]*:[0-9a-fA-F:.]*");

  private ClientIps() {}

  /** The limit key for the client that sent this request. */
  public static String of(HttpServletRequest request) {
    return key(request.getRemoteAddr());
  }

  /** The limit key for an address; anything that isn't an IP address is only trimmed. */
  public static String key(String address) {
    if (address == null || address.isBlank()) return "unknown";
    String value = address.trim();
    String literal = value;
    // Forwarded IPv6 addresses arrive as "[2001:db8::1]"; link-local ones may carry a zone.
    if (literal.startsWith("[") && literal.endsWith("]")) {
      literal = literal.substring(1, literal.length() - 1);
    }
    int zone = literal.indexOf('%');
    if (zone >= 0) literal = literal.substring(0, zone);
    if (!IPV6_LITERAL.matcher(literal).matches()) return value;
    InetAddress parsed;
    try {
      parsed = InetAddress.getByName(literal);
    } catch (UnknownHostException exception) {
      return value;
    }
    // Java turns an IPv4-mapped address (::ffff:a.b.c.d) into an Inet4Address.
    if (parsed instanceof Inet4Address) return parsed.getHostAddress();
    byte[] bytes = parsed.getAddress();
    StringBuilder network = new StringBuilder();
    for (int i = 0; i < 8; i += 2) {
      network.append(Integer.toHexString((bytes[i] & 0xff) << 8 | (bytes[i + 1] & 0xff)));
      network.append(':');
    }
    return network.append(":/64").toString();
  }
}
