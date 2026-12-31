package com.dirtyduty.app.dto.chore;

import com.dirtyduty.app.dto.progress.ThanksSummary;
import com.dirtyduty.app.entity.enums.ChorePriority;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * One chore occurrence as the viewer sees it.
 *
 * <p>{@code status} is PENDING (also covering submitted work), COMPLETED, SKIPPED or CANCELLED.
 * {@code originalDate} is set when the occurrence was moved to another day; {@code moved} also
 * covers a changed due time. {@code actions} says what the viewer may do, so clients do not repeat
 * the permission rules.
 *
 * <p>For AFTER_COMPLETION and AS_NEEDED chores ({@code kind}), {@code turn} is whose turn the open
 * occurrence is, {@code lastDone} the latest completion of the chore before this occurrence, {@code
 * flag} the current "Needs doing" or "Remind" flag (open only), and {@code repeat} the interval or
 * backstop setting. These are null for calendar chores.
 *
 * <p>{@code awayFrom} is the member whose slot this pending occurrence covers because they are away
 * (Away mode); the card says "{awayFrom} is away, so it skipped to {first assignee}".
 *
 * <p>{@code recurrenceRule} is a calendar chore's repeat rule (RRULE), for its short label ("every
 * day", "Mondays"); null for other kinds.
 *
 * <p>{@code requests} covers hand-off and swap requests (E11).
 *
 * <p>{@code week} is set on a pending occurrence of a Week by week chore: whose week (or weeks) it
 * falls in and the last day of that period.
 *
 * <p>{@code reminderMode} is the chore's reminder level (E13): OFF, FRIENDLY, STANDARD, AGGRESSIVE
 * or INTENSE.
 *
 * <p>{@code completedByUserId} is who completed it (with {@code completedByDisplayName}), on a
 * COMPLETED occurrence.
 *
 * <p>{@code thanks} (Progress phase 7) is set on a COMPLETED occurrence while the household has
 * Progress on, and null otherwise.
 *
 * <p>{@code credited} (C-b) is everyone a COMPLETED occurrence is credited to, the person who
 * marked it first ("Done by you and Ben"); empty otherwise. {@code awayAssigneeIds} are the
 * assignees of a pending occurrence away on its due date, whom "Who did it?" doesn't offer.
 *
 * <p>{@code deadlineFromFlag} (F53) is set on an open When needed job someone asked for before it
 * was late, with "Needs doing" ({@link com.dirtyduty.app.service.FlagDeadline}): clients label it
 * "Needs doing" from the tap on, until it is {@code overdue}.
 *
 * <p>{@code dueTimeFromFlag}: that tap gave the time of its deadline (12 hours), so clients show it
 * even at 23:59, which on an open copy otherwise stands for a day without a time.
 *
 * <p>{@code lateFrom} is the moment after which finishing it is late (half points): its deadline,
 * the one it missed if it was moved while overdue, or the close of its week without one. Null is
 * never.
 */
public record AssignmentResponse(
    UUID id,
    UUID householdId,
    UUID choreId,
    String categoryName,
    String categoryIcon,
    String title,
    LocalDate scheduledFor,
    OffsetDateTime dueAt,
    String status,
    ChorePriority priority,
    short difficulty,
    Integer estimatedMinutes,
    List<AssigneeResponse> assignees,
    boolean canComplete,
    boolean overdue,
    boolean deadlineFromFlag,
    boolean dueTimeFromFlag,
    OffsetDateTime completedAt,
    String completedByDisplayName,
    UUID completedByUserId,
    LocalDate originalDate,
    boolean moved,
    boolean reassigned,
    Actions actions,
    String kind,
    Person turn,
    LastDone lastDone,
    Flag flag,
    Repeat repeat,
    Person awayFrom,
    Requests requests,
    Week week,
    Steps steps,
    String reminderMode,
    ThanksSummary thanks,
    List<Person> credited,
    List<UUID> awayAssigneeIds,
    String recurrenceRule,
    OffsetDateTime lateFrom) {

  /** This occurrence with its thanks summary (null leaves it without one). */
  public AssignmentResponse withThanks(ThanksSummary summary) {
    return new AssignmentResponse(
        id,
        householdId,
        choreId,
        categoryName,
        categoryIcon,
        title,
        scheduledFor,
        dueAt,
        status,
        priority,
        difficulty,
        estimatedMinutes,
        assignees,
        canComplete,
        overdue,
        deadlineFromFlag,
        dueTimeFromFlag,
        completedAt,
        completedByDisplayName,
        completedByUserId,
        originalDate,
        moved,
        reassigned,
        actions,
        kind,
        turn,
        lastDone,
        flag,
        repeat,
        awayFrom,
        requests,
        week,
        steps,
        reminderMode,
        summary,
        credited,
        awayAssigneeIds,
        recurrenceRule,
        lateFrom);
  }

  /**
   * The chore's checklist on this occurrence (E12), or null when it has none. While it is to do,
   * {@code items} lists every step with who ticked it; ticks are shared by everyone doing it. A
   * done occurrence keeps only its counts ("4 of 5 steps"), and {@code items} is null. {@code
   * canTick}: the viewer may tick (its assignees; anyone in the rotation for When needed).
   */
  public record Steps(int total, int ticked, boolean canTick, List<StepItem> items) {}

  /**
   * @param tickedBy who ticked it ("Former member" once they have left), or null when unticked
   */
  public record StepItem(
      UUID id, String text, boolean ticked, Person tickedBy, OffsetDateTime tickedAt) {}

  /** Week by week: {@code owner} has the chore every time until {@code until} (inclusive). */
  public record Week(Person owner, LocalDate until) {}

  /**
   * Hand-off and swap requests (E11) for this viewer. {@code canAsk}: they do it and may ask
   * someone to take it ("Pass my turn" when {@code passTurn}, a When needed chore); {@code
   * canSwap}: they may offer a trade. {@code open} is the open request it is in; {@code note} says
   * it was taken over from, or swapped with, someone.
   */
  public record Requests(
      boolean canAsk, boolean canSwap, boolean passTurn, OpenRequest open, Note note) {}

  /**
   * @param mine whether the viewer made it
   * @param waitingFor who it was asked of, or null for anyone
   */
  public record OpenRequest(
      UUID id, String type, boolean mine, Person waitingFor, Person requester) {}

  /**
   * @param type TAKEN_OVER or SWAPPED
   */
  public record Note(String type, Person with) {}

  public record Person(UUID userId, String displayName) {}

  /**
   * @param completionId that completion, for Thanks
   * @param thanks its thanks summary while Progress is on (the household job card's Thanks)
   */
  public record LastDone(
      OffsetDateTime at,
      UUID byUserId,
      String byDisplayName,
      UUID completionId,
      ThanksSummary thanks) {
    public LastDone withThanks(ThanksSummary summary) {
      return new LastDone(at, byUserId, byDisplayName, completionId, summary);
    }
  }

  /** This occurrence with its last completion's thanks summary. */
  public AssignmentResponse withLastDoneThanks(ThanksSummary summary) {
    return new AssignmentResponse(
        id,
        householdId,
        choreId,
        categoryName,
        categoryIcon,
        title,
        scheduledFor,
        dueAt,
        status,
        priority,
        difficulty,
        estimatedMinutes,
        assignees,
        canComplete,
        overdue,
        deadlineFromFlag,
        dueTimeFromFlag,
        completedAt,
        completedByDisplayName,
        completedByUserId,
        originalDate,
        moved,
        reassigned,
        actions,
        kind,
        turn,
        lastDone == null ? null : lastDone.withThanks(summary),
        flag,
        repeat,
        awayFrom,
        requests,
        week,
        steps,
        reminderMode,
        thanks,
        credited,
        awayAssigneeIds,
        recurrenceRule,
        lateFrom);
  }

  public record Flag(OffsetDateTime at, UUID byUserId, String byDisplayName) {}

  /**
   * @param intervalCount AFTER_COMPLETION: every N units after it's done
   * @param intervalUnit DAY or WEEK
   * @param backstopDays AS_NEEDED: at least every N days, or null when the backstop is off
   * @param dueTime the chore's due time ("HH:mm"), or null
   */
  public record Repeat(
      Integer intervalCount, String intervalUnit, Integer backstopDays, String dueTime) {}

  /**
   * @param moveEarliest first date the viewer may move to (inclusive), when {@code canMove}
   * @param moveLatest last date the viewer may move to (inclusive), or null for no limit
   * @param maxAssignees how many people a reassign may choose (the chore's people needed)
   * @param canFlag whether the viewer may press "Needs doing" (any member, AS_NEEDED, open) or on a
   *     housemate's other chore (open and overdue)
   * @param canUndo whether the viewer may undo its completion (they did it, today)
   */
  public record Actions(
      boolean canMove,
      boolean canSkip,
      boolean canUnskip,
      boolean canReassign,
      LocalDate moveEarliest,
      LocalDate moveLatest,
      int maxAssignees,
      boolean canFlag,
      boolean canUndo) {

    public Actions(
        boolean canMove,
        boolean canSkip,
        boolean canUnskip,
        boolean canReassign,
        LocalDate moveEarliest,
        LocalDate moveLatest,
        int maxAssignees,
        boolean canFlag) {
      this(
          canMove,
          canSkip,
          canUnskip,
          canReassign,
          moveEarliest,
          moveLatest,
          maxAssignees,
          canFlag,
          false);
    }

    /** These actions with {@code canFlag} and {@code canUndo} set. */
    public Actions with(boolean flag, boolean undo) {
      return new Actions(
          canMove,
          canSkip,
          canUnskip,
          canReassign,
          moveEarliest,
          moveLatest,
          maxAssignees,
          flag,
          undo);
    }
  }
}
