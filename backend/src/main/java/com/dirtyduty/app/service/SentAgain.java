package com.dirtyduty.app.service;

import java.time.OffsetDateTime;

/**
 * A create whose answer never arrived is sent again with how many seconds ago it was first sent.
 * What the same person saved under the same name since then is that request's own result. Something
 * they saved before it, even with the same name, is not.
 */
final class SentAgain {
  private static final int LONGEST_SECONDS = 600;

  /** The second request can take this much longer to arrive than the first one did. */
  private static final int MARGIN_SECONDS = 10;

  private SentAgain() {}

  /**
   * Null if this is no second request. Ask before waiting for a lock: {@code now} is its arrival.
   */
  static OffsetDateTime firstSentAt(Integer secondsAgo, OffsetDateTime now) {
    if (secondsAgo == null) {
      return null;
    }
    return now.minusSeconds(Math.clamp(secondsAgo, 0, LONGEST_SECONDS) + (long) MARGIN_SECONDS);
  }
}
