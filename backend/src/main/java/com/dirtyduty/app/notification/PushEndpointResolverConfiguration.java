package com.dirtyduty.app.notification;

import java.net.InetAddress;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * How a push endpoint's host is resolved when a subscription is saved. Production uses DNS. The
 * test suite sets {@code app.notifications.push-endpoint-resolver=test-public}, so saving an
 * allowlisted endpoint doesn't depend on the machine's network; PushEndpointPolicyTest covers the
 * address checks with its own resolvers.
 */
@Configuration
public class PushEndpointResolverConfiguration {
  @Bean
  public PushEndpointPolicy.Resolver pushEndpointResolver(
      @Value("${app.notifications.push-endpoint-resolver:dns}") String mode) {
    if ("test-public".equals(mode)) {
      return host -> new InetAddress[] {InetAddress.getByAddress(host, new byte[] {8, 8, 8, 8})};
    }
    return InetAddress::getAllByName;
  }
}
