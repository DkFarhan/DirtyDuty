package com.dirtyduty.app.progress;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * The one credit rule every surface follows (week and month figures, Home, Household member stats,
 * points, streaks, quests). Pure; no Spring.
 *
 * <p>A completion is credited to a set of people ({@code completion_credits}). For one occurrence:
 *
 * <ul>
 *   <li>A credited person did it: on time when it was done at or before the deadline (always,
 *       without one), or when they weren't one of its assignees (helping is never late for the
 *       helper); late only for an assignee after the deadline.
 *   <li>An assignee not credited: when it was done after the deadline, that is missed for them,
 *       exactly like leaving it unfinished; done at or before the deadline (or without one) it is
 *       neutral, not counted at all.
 *   <li>Not done by the cutoff: unfinished for every assignee.
 * </ul>
 *
 * Away assignees (on the due date) are left out unless credited. A deadline-free When-needed copy
 * is only ever read once done (see {@link OccurrenceCredits}), so its assignee is neutral.
 */
public final class CreditRules {
  private CreditRules() {}

  /** One person's outcome for one occurrence. */
  public enum Outcome {
    DONE_ON_TIME,
    DONE_LATE,
    /** Done by someone else after the deadline: counts against them like unfinished. */
    MISSED,
    UNFINISHED,
    /** Not counted for them at all. */
    NEUTRAL;

    public boolean counted() {
      return this != NEUTRAL;
    }

    public boolean done() {
      return this == DONE_ON_TIME || this == DONE_LATE;
    }

    public boolean onTime() {
      return this == DONE_ON_TIME;
    }
  }

  /** Whether a credited person's completion is on time (see the class rules). */
  public static boolean onTime(boolean assignee, OffsetDateTime doneAt, OffsetDateTime dueAt) {
    return !assignee || dueAt == null || !doneAt.isAfter(dueAt);
  }

  /**
   * Every person's outcome for one occurrence, credited people first. {@code doneAt} is its first
   * completion before the cutoff (null while open), {@code credited} that completion's credits.
   * {@code awayOnDueDate} says whether an assignee was away on its due date.
   */
  public static Map<UUID, Outcome> outcomes(
      Set<UUID> assignees,
      OffsetDateTime dueAt,
      OffsetDateTime doneAt,
      Set<UUID> credited,
      Predicate<UUID> awayOnDueDate) {
    Map<UUID, Outcome> outcomes = new LinkedHashMap<>();
    if (doneAt != null) {
      for (UUID person : credited) {
        outcomes.put(
            person,
            onTime(assignees.contains(person), doneAt, dueAt)
                ? Outcome.DONE_ON_TIME
                : Outcome.DONE_LATE);
      }
    }
    for (UUID assignee : assignees) {
      if (outcomes.containsKey(assignee)) {
        continue;
      }
      if (awayOnDueDate.test(assignee)) {
        outcomes.put(assignee, Outcome.NEUTRAL);
      } else if (doneAt == null) {
        outcomes.put(assignee, Outcome.UNFINISHED);
      } else if (dueAt != null && doneAt.isAfter(dueAt)) {
        outcomes.put(assignee, Outcome.MISSED);
      } else {
        outcomes.put(assignee, Outcome.NEUTRAL);
      }
    }
    return outcomes;
  }
}
