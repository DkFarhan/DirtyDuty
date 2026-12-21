package com.dirtyduty.app.service;

import java.time.OffsetDateTime;

/**
 * F53: whether an open "When needed" job's deadline is the moment someone pressed "Needs doing".
 *
 * <p>Pressing it pulls the job's deadline to the flag time when that is earlier (see {@code
 * OccurrenceService.flag} and {@code replanOpenCopy}), so the job is past its deadline straight
 * away. That stays as it is for deadlines, scoring, hand-offs and reminder timing; only the wording
 * changes: such a job reads "Needs doing" rather than "Overdue". This is the one rule for that,
 * used by every assignment response ({@code deadlineFromFlag}) and by the overdue reminders.
 */
public final class FlagDeadline {

  private FlagDeadline() {}

  /**
   * @param kind the occurrence's kind snapshot (CALENDAR, AFTER_COMPLETION, AS_NEEDED)
   * @param status its stored status; PENDING and SUBMITTED are both still open
   * @param flagDueAt the deadline an earlier "Needs doing" set (metadata {@code flagDueAt}), or
   *     null: pressing it again after the repeat window moves {@code flaggedAt} on but not the
   *     deadline, which is still the first flag's
   * @return true when it is an open, flagged AS_NEEDED job whose deadline is a flag's time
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
