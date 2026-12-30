package com.dirtyduty.app.service;

import java.time.OffsetDateTime;

/**
 * F53: whether an open "When needed" job is waiting on a "Needs doing".
 *
 * <p>Pressing it gives the job 12 hours, or less when its own deadline is sooner (see {@code
 * OccurrenceService.flag} and {@code replanOpenCopy}), and notes the resulting deadline as {@code
 * flagDueAt}. Everything follows that deadline as for any chore: scoring, hand-offs, reminders and,
 * once it has passed, "Overdue". Until then the job reads "Needs doing". This is the one rule for
 * where a deadline came from, used by every assignment response ({@code deadlineFromFlag}) and by
 * later taps and edits, which never give more time.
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

  /**
   * Whether the deadline's time is the one the tap itself gave (12 hours), not the job's own: a tap
   * at 11:59 AM gives a real 11:59 PM, while the job's own 23:59 stands for a day without a time.
   *
   * @param flagGaveDueAt the deadline the tap set (metadata {@code flagGaveDueAt}), or null when it
   *     kept the job's own
   */
  public static boolean timeFromFlag(
      String kind,
      String status,
      OffsetDateTime flaggedAt,
      OffsetDateTime flagGaveDueAt,
      OffsetDateTime dueAt) {
    return "AS_NEEDED".equals(kind)
        && ("PENDING".equals(status) || "SUBMITTED".equals(status))
        && flaggedAt != null
        && dueAt != null
        && flagGaveDueAt != null
        && dueAt.isEqual(flagGaveDueAt);
  }

  /** A metadata value ({@code flagDueAt}, an ISO instant) as a time, or null. */
  public static OffsetDateTime parse(String flagDueAt) {
    return flagDueAt == null || flagDueAt.isBlank() ? null : OffsetDateTime.parse(flagDueAt);
  }
}
