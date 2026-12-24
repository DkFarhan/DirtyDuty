package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ClientIpsTest {
  @Test
  void ipv4StaysAsIsAndMappedAddressesCountAsIpv4() {
    assertThat(ClientIps.key("203.0.113.7")).isEqualTo("203.0.113.7");
    assertThat(ClientIps.key(" 203.0.113.7 ")).isEqualTo("203.0.113.7");
    assertThat(ClientIps.key("::ffff:203.0.113.7")).isEqualTo("203.0.113.7");
    assertThat(ClientIps.key("[::ffff:cb00:7107]")).isEqualTo("203.0.113.7");
  }

  @Test
  void ipv6IsGroupedByItsFirst64Bits() {
    String key = ClientIps.key("2001:db8:1:2:aaaa:bbbb:cccc:dddd");
    assertThat(key).isEqualTo("2001:db8:1:2::/64");
    assertThat(ClientIps.key("[2001:0DB8:1:2::1]")).isEqualTo(key);
    assertThat(ClientIps.key("2001:db8:1:3::1")).isNotEqualTo(key);
    assertThat(ClientIps.key("fe80::1%en0")).isEqualTo("fe80:0:0:0::/64");
    // Applying it twice changes nothing.
    assertThat(ClientIps.key(key)).isEqualTo(key);
  }

  @Test
  void anythingElseIsOnlyTrimmed() {
    assertThat(ClientIps.key(null)).isEqualTo("unknown");
    assertThat(ClientIps.key("  ")).isEqualTo("unknown");
    assertThat(ClientIps.key("not-an-ip")).isEqualTo("not-an-ip");
    assertThat(ClientIps.key("1:2:3")).isEqualTo("1:2:3");
  }
}
