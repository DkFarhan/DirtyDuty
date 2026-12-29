package com.dirtyduty.app.security;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Behind the proxy every request comes from the proxy's address; the limits count the visitor it
 * names in X-Forwarded-For. The proxy writes that header itself and drops a visitor's own
 * (caddy/Caddyfile.production, scripts/test_caddy_client_address.py).
 */
@SpringBootTest(properties = "app.auth.signed-out-limits.csrf-per-minute=2")
@AutoConfigureMockMvc
@DirtiesContext
class VisitorAddressIntegrationTest {
  @Autowired private MockMvc mockMvc;
  @TestBean private Clock clock;

  /** The limits count per minute: none may end halfway. */
  static Clock clock() {
    return Clock.fixed(Instant.now(), ZoneOffset.UTC);
  }

  @Test
  void twoVisitorsBehindTheProxyAreCountedAsTwo() throws Exception {
    for (int i = 0; i < 2; i++) {
      visit("198.51.100.21", 200);
      visit("198.51.100.22", 200);
    }
    visit("198.51.100.21", 429);
    visit("198.51.100.22", 429);
    visit("198.51.100.23", 200);
  }

  @Test
  void aVisitorCannotInventAnAddress() throws Exception {
    // What the proxy passes on as the visitor sent it.
    String[] invented = {"X-Real-IP", "CF-Connecting-IP", "True-Client-IP", "Client-IP"};
    for (int i = 0; i < 3; i++) {
      var request = get("/api/auth/csrf").header("X-Forwarded-For", "198.51.100.31");
      for (String header : invented) {
        request.header(header, "198.51.100.4" + i);
      }
      mockMvc.perform(request).andExpect(status().is(i < 2 ? 200 : 429));
    }
  }

  private void visit(String address, int expected) throws Exception {
    mockMvc
        .perform(get("/api/auth/csrf").header("X-Forwarded-For", address))
        .andExpect(status().is(expected));
  }
}
