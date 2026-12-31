package com.dirtyduty.app.service;

import java.time.OffsetDateTime;

/**
 * A create whose answer never arrived is sent again with how many seconds ago it was first sent.
 * What the same person saved under the same name since then is that request's own result. Something
 * they saved before it, even with the same name, is not.
 */
final class SentAgain {
  private static final int LONGEST_SECONDS = 24 * 60 * 60;

  /** The second request can take this much longer to arrive than the first one did. */
  private static final int MARGIN_SECONDS = 10;

  private SentAgain() {}

  static OffsetDateTime firstSentAt(int secondsAgo, OffsetDateTime now) {
    return now.minusSeconds(Math.clamp(secondsAgo, 0, LONGEST_SECONDS) + (long) MARGIN_SECONDS);
  }
}
