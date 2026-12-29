package com.dirtyduty.app.notification;

import java.util.UUID;

/**
 * How one device's push went; a null status releases the claim without an attempt.
 *
 * @param deactivate the subscription will never work again
 */
record PushResult(
    UUID subscriptionId, String status, String error, boolean accepted, boolean deactivate) {
  static PushResult released(UUID subscriptionId) {
    return new PushResult(subscriptionId, null, null, false, false);
  }

  static PushResult sent(UUID subscriptionId) {
    return new PushResult(subscriptionId, "SENT", null, true, false);
  }

  static PushResult failed(UUID subscriptionId, String error) {
    return new PushResult(subscriptionId, "FAILED", error, false, false);
  }

  static PushResult gone(UUID subscriptionId, String error) {
    return new PushResult(subscriptionId, "CANCELLED", error, false, true);
  }

  boolean isReleased() {
    return status == null;
  }
}
