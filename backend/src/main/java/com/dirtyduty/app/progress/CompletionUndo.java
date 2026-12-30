package com.dirtyduty.app.progress;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Progress half of undoing a completion ({@code OccurrenceService.uncomplete}), in the undo's
 * own transaction, which holds the household row (FOR UPDATE) the whole time. So scoring, quest
 * settling and the weekly close, which all take that row first, run wholly before or after it.
 *
 * <p>What a completion caused, and how each goes:
 *
 * <ul>
 *   <li>Points: its CHORE_COMPLETED and CLUTCH_SAVE ledger rows, everyone's, are deleted (the
 *       completion row itself is deleted by the caller, which drops its credits and Clutch Save
 *       evaluation by cascade and its thanks by the V36 trigger).
 *   <li>Weekly progress and the streak: derived from the ledger and the chores until the week
 *       closes, and the undo is refused once it has ({@link #scoringWeekClosed}), so nothing is
 *       stored to change. The month always closes later than the undo's midnight cutoff.
 *   <li>Quests: {@link QuestService#revertUnearned} for the completer, everyone credited, the
 *       chore's assignees (a takeover counts toward theirs too) and anyone who thanked it (Thanks
 *       quests).
 *   <li>Medals: {@link BadgeService#reconcile} for the same people after commit (in this household
 *       only), outside the household lock.
 * </ul>
 */
@Component
public class CompletionUndo {
  private final JdbcTemplate jdbc;
  private final QuestService questService;
  private final ApplicationEventPublisher events;

  public CompletionUndo(
      JdbcTemplate jdbc, QuestService questService, ApplicationEventPublisher events) {
    this.jdbc = jdbc;
    this.questService = questService;
    this.events = events;
  }

  /** Published by an undo; medals are reconciled once it commits. */
  public record Undone(UUID householdId, List<UUID> userIds) {}

  /**
   * Whether any week this completion counts for has been closed by the weekly close: its ledger
   * rows' weeks, or, when it hasn't been scored yet, the week scoring would credit. A closed week's
   * results are final, so such a completion can't be undone.
   */
  @Transactional
  public boolean scoringWeekClosed(UUID householdId, UUID completionId, ZoneId zone) {
    List<LocalDate> weeks =
        jdbc.queryForList(
            """
                SELECT week_start FROM progress_events
                WHERE source_type=? AND source_id=?
                """,
            LocalDate.class,
            ProgressScoringService.CHORE_COMPLETION,
            completionId);
    if (weeks.isEmpty()) {
      weeks =
          jdbc.query(
              """
                  SELECT c.completed_at, %s AS due_at, a.scheduled_for, a.kind_snapshot
                  FROM chore_completions c JOIN chore_assignments a ON a.id=c.assignment_id
                  WHERE c.id=?
                  """
                  .formatted(OccurrenceCredits.DUE_AT),
              (rs, row) ->
                  ProgressWeeks.scoringWeek(
                      rs.getObject("completed_at", OffsetDateTime.class).toInstant(),
                      rs.getObject("due_at", OffsetDateTime.class),
                      rs.getObject("scheduled_for", LocalDate.class),
                      rs.getString("kind_snapshot"),
                      zone),
              completionId);
    }
    // A "When needed" job counts in the week it is done, but open it counts in its deadline's
    // week: once that one has closed without it, it can't be open again.
    List<LocalDate> closable = new ArrayList<>(weeks);
    jdbc.query(
        """
            SELECT c.completed_at, a.due_at
            FROM chore_completions c JOIN chore_assignments a ON a.id=c.assignment_id
            WHERE c.id=? AND a.kind_snapshot='AS_NEEDED' AND a.due_at IS NOT NULL
            """,
        rs -> {
          LocalDate dueWeek =
              ProgressWeeks.mondayOf(
                  rs.getObject("due_at", OffsetDateTime.class)
                      .atZoneSameInstant(zone)
                      .toLocalDate());
          if (rs.getObject("completed_at", OffsetDateTime.class)
              .toInstant()
              .isBefore(ProgressWeeks.closesAt(dueWeek, zone))) {
            closable.add(dueWeek);
          }
        },
        completionId);
    for (LocalDate week : closable) {
      if (Boolean.TRUE.equals(
          jdbc.queryForObject(
              "SELECT EXISTS (SELECT 1 FROM household_weeks WHERE household_id=? AND week_start=?)",
              Boolean.class,
              householdId,
              week))) {
        return true;
      }
    }
    return false;
  }

  /**
   * Everyone credited with this completion; read before the completion (and its credits, by
   * cascade) goes.
   */
  @Transactional
  public List<UUID> credited(UUID completionId) {
    return jdbc.queryForList(
        "SELECT user_id FROM completion_credits WHERE completion_id=? ORDER BY user_id",
        UUID.class,
        completionId);
  }

  /** Who thanked this completion; read before the completion (and so its thanks) goes. */
  @Transactional
  public List<UUID> thankers(UUID completionId) {
    return jdbc.queryForList(
        """
            SELECT DISTINCT sender_user_id FROM thanks
            WHERE source_type='COMPLETION' AND source_id=? ORDER BY sender_user_id
            """,
        UUID.class,
        completionId);
  }

  /** Deletes the completion's ledger rows (its points and any Clutch Save). */
  @Transactional
  public void removePoints(UUID completionId) {
    jdbc.update(
        "DELETE FROM progress_events WHERE source_type=? AND source_id=?",
        ProgressScoringService.CHORE_COMPLETION,
        completionId);
  }

  /**
   * Once the completion, its ledger rows and its thanks are gone: takes back the quests they paid
   * for each of {@code users}, in a fixed order, and has their medals reconciled after commit.
   */
  @Transactional
  public void settle(UUID householdId, Collection<UUID> users) {
    List<UUID> ordered = users.stream().distinct().sorted().toList();
    for (UUID user : ordered) {
      questService.revertUnearned(householdId, user);
    }
    events.publishEvent(new Undone(householdId, ordered));
  }

  /**
   * Whoever has a finished quest this week that counts this occurrence (a Clean Sweep counts it
   * done by anyone), so their quest is checked too.
   */
  @Transactional
  public List<UUID> questOwnersCounting(UUID householdId, UUID assignmentId) {
    return jdbc.queryForList(
        """
            SELECT DISTINCT user_id FROM quests
            WHERE household_id=? AND status='DONE'
              AND params->'occurrences' @> jsonb_build_array(CAST(? AS text))
            """,
        UUID.class,
        householdId,
        assignmentId.toString());
  }
}
