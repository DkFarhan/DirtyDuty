package com.dirtyduty.app.service;

import java.time.OffsetDateTime;

/**
 * F53: whether an open "When needed" job is waiting on a "Needs doing".
 *
 * <p>Pressing it gives the job 24 hours, or less when its own deadline is sooner (see {@code
 * OccurrenceService.flag} and {@code replanOpenCopy}), and notes the resulting deadline as {@code
 * flagDueAt}. Scoring, hand-offs and reminder timing follow the deadline as for any chore; only the
 * wording changes: such a job reads "Needs doing" from the tap on, also past that deadline, rather
 * than "Overdue". One that was already late when it was asked for stays "Overdue". This is the one
 * rule for that, used by every assignment response ({@code deadlineFromFlag}) and by the overdue
 * reminders.
 */
public final class FlagDeadline {

  private FlagDeadline() {}

  /**
   * @param kind the occurrence's kind snapshot (CALENDAR, AFTER_COMPLETION, AS_NEEDED)
   * @param status its stored status; PENDING and SUBMITTED are both still open
   * @param flagDueAt the deadline "Needs doing" left it with (metadata {@code flagDueAt}), or null.
   *     Jobs flagged before there was a marker have the time of the flag itself as their deadline
   * @return true when it is an open, flagged AS_NEEDED job with the deadline "Needs doing" gave
   */
  public static boolean fromFlag(
      String kind,
      String status,
      OffsetDateTime flaggedAt,
      OffsetDateTime flagDueAt,
      OffsetDateTime dueAt) {
    return "AS_NEEDED".equals(kind)
        && ("PENDING".equals(status) || "SUBMITTED".equals(status))
        && flaggedAt != null
        && dueAt != null
        && (dueAt.isEqual(flaggedAt) || (flagDueAt != null && dueAt.isEqual(flagDueAt)));
  }

  /** The metadata value ({@code flagDueAt}, an ISO instant) as a time, or null. */
  public static OffsetDateTime parse(String flagDueAt) {
    return flagDueAt == null || flagDueAt.isBlank() ? null : OffsetDateTime.parse(flagDueAt);
  }
}
