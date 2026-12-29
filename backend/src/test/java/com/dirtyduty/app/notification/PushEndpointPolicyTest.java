package com.dirtyduty.app.notification;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.InetAddress;
import java.net.UnknownHostException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class PushEndpointPolicyTest {

  private static PushEndpointPolicy.Resolver resolvesTo(String... ips) {
    return host -> {
      InetAddress[] addresses = new InetAddress[ips.length];
      for (int i = 0; i < ips.length; i++) addresses[i] = InetAddress.getByName(ips[i]);
      return addresses;
    };
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "https://fcm.googleapis.com/fcm/send/abc",
        "https://updates.push.services.mozilla.com/wpush/v2/abc",
        "https://web.push.apple.com/QOp1",
        "https://wns2-bl2p.notify.windows.com/w/?token=abc",
        "https://FCM.googleapis.com:443/fcm/send/abc"
      })
  void allowsTheBrowserPushServices(String endpoint) {
    assertThat(PushEndpointPolicy.isAllowedUrl(endpoint)).isTrue();
    assertThat(PushEndpointPolicy.allowsDelivery(endpoint, resolvesTo("142.250.80.10"))).isTrue();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "http://fcm.googleapis.com/fcm/send/abc",
        "https://fcm.googleapis.com:8443/fcm/send/abc",
        "https://user@fcm.googleapis.com/fcm/send/abc",
        "https://fcm.googleapis.com.evil.example/abc",
        "https://evilfcm.googleapis.com/abc",
        "https://push.services.mozilla.com.evil.example/abc",
        "https://notify.windows.com/abc",
        "https://8.8.8.8/abc",
        "https://[2001:4860:4860::8888]/abc",
        "https://localhost/abc",
        "https://metadata.google.internal/computeMetadata/v1/",
        "ftp://fcm.googleapis.com/abc",
        "not a url",
        ""
      })
  void refusesAnythingElse(String endpoint) {
    assertThat(PushEndpointPolicy.isAllowedUrl(endpoint)).isFalse();
    assertThat(PushEndpointPolicy.allowsDelivery(endpoint, resolvesTo("142.250.80.10"))).isFalse();
  }

  @Test
  void aServicesManyHostsAreOneService() {
    assertThat(PushEndpointPolicy.serviceOf("https://wns2-a.notify.windows.com/w/1"))
        .isEqualTo(PushEndpointPolicy.serviceOf("https://wns2-b.notify.windows.com/w/2"))
        .isNotEqualTo(PushEndpointPolicy.serviceOf("https://fcm.googleapis.com/fcm/send/1"));
  }

  @Test
  void refusesNullAndOverlongEndpoints() {
    assertThat(PushEndpointPolicy.isAllowedUrl(null)).isFalse();
    assertThat(PushEndpointPolicy.isAllowedUrl("https://fcm.googleapis.com/" + "a".repeat(2100)))
        .isFalse();
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "127.0.0.1",
        "10.0.0.5",
        "172.16.3.4",
        "192.168.1.1",
        "169.254.169.254",
        "100.64.0.1",
        "0.0.0.0",
        "255.255.255.255",
        "::1",
        "fd00::1",
        "fe80::1",
        "::ffff:10.0.0.1",
        "::ffff:169.254.169.254",
        "2001:db8::1"
      })
  void refusesAnAllowedHostThatResolvesToAPrivateAddress(String ip) {
    assertThat(
            PushEndpointPolicy.allowsDelivery(
                "https://fcm.googleapis.com/fcm/send/abc", resolvesTo("142.250.80.10", ip)))
        .isFalse();
  }

  @Test
  void refusesAHostThatDoesNotResolve() {
    PushEndpointPolicy.Resolver nothing =
        host -> {
          throw new UnknownHostException(host);
        };
    assertThat(PushEndpointPolicy.allowsDelivery("https://fcm.googleapis.com/fcm/send/a", nothing))
        .isFalse();
    assertThat(
            PushEndpointPolicy.allowsDelivery(
                "https://fcm.googleapis.com/fcm/send/a", host -> new InetAddress[0]))
        .isFalse();
  }
}
