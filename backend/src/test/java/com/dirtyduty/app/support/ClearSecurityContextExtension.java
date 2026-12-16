package com.dirtyduty.app.support;

import org.junit.jupiter.api.extension.AfterEachCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.springframework.security.test.context.TestSecurityContextHolder;

/**
 * Clears the test thread's security context after every test (registered for the whole suite in
 * META-INF/services). A plain unit test that signs someone in through SessionCredentials leaves the
 * context set, and spring-security-test's MockMvc then sends it with every request of the next
 * Spring test, whatever that test's own session says. Surefire's class order follows the file
 * system, so such a leak fails a different test on different checkouts.
 */
public class ClearSecurityContextExtension implements AfterEachCallback {
  @Override
  public void afterEach(ExtensionContext context) {
    // Clears SecurityContextHolder too.
    TestSecurityContextHolder.clearContext();
  }
}
