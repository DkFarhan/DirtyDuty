package com.dirtyduty.app.progress;

import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Loads a household's occurrences due in a period with what {@link CreditRules} needs: current
 * assignees, the first completion before a cutoff and who it is credited to. The week reader, the
 * month reader and Clean Sweep quests all read through this, so they always agree.
 *
 * <p>Read: occurrences due in the period (the local date of the {@link #DUE_AT deadline}, or {@code
 * scheduled_for} without one), not skipped or cancelled. A week reads a finished When-needed copy
 * in the week it was done, the one its points go to ({@link ProgressWeeks#scoringWeek}), and an
 * unfinished one in the week of its deadline. A deadline-free copy counts only once it is done; a
 * month reads it on the day it was done (its {@code scheduled_for}).
 */
@Component
public class OccurrenceCredits {
  /**
   * The deadline an occurrence aliased {@code a} is judged by: its own, or, when it was already
   * overdue as it was moved, the one it missed ({@code lateDueAt}). Moving a late chore leaves it
   * late, and in its old week.
   */
  public static final String DUE_AT =
      "COALESCE(CAST(a.metadata->>'lateDueAt' AS timestamptz), a.due_at)";

  /** The columns every read selects, from {@code chore_assignments a}. */
  private static final String SELECT =
      """
          SELECT a.id, a.status, a.title_snapshot, cat.name AS category, %s AS due_at,
                 a.scheduled_for,
                 ARRAY(SELECT aa.user_id FROM chore_assignment_assignees aa
                       WHERE aa.assignment_id=a.id ORDER BY aa.user_id) AS assignees,
                 first.id AS completion_id, first.completed_at,
                 ARRAY(SELECT cr.user_id FROM completion_credits cr
                       WHERE cr.completion_id=first.id ORDER BY cr.user_id) AS credited
          FROM chore_assignments a
          LEFT JOIN chores ch ON ch.id=a.chore_id
          LEFT JOIN chore_categories cat ON cat.id=ch.category_id
          LEFT JOIN LATERAL (SELECT c.id, c.completed_at FROM chore_completions c
                             WHERE c.assignment_id=a.id AND c.completed_at < ?
                             ORDER BY c.completed_at, c.id LIMIT 1) first ON TRUE
          """
          .formatted(DUE_AT);

  /** A deadline-free When-needed copy, on an occurrence aliased {@code a}. */
  private static final String UNDATED_COPY = "(a.kind_snapshot='AS_NEEDED' AND a.due_at IS NULL)";

  private final JdbcTemplate jdbc;

  public OccurrenceCredits(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * One occurrence. {@code doneAt}, {@code completionId} and {@code credited} describe its first
   * completion before the cutoff (null, null and empty while it is open).
   */
  public record Occurrence(
      UUID id,
      String status,
      String title,
      String category,
      OffsetDateTime dueAt,
      LocalDate scheduledFor,
      Set<UUID> assignees,
      UUID completionId,
      OffsetDateTime doneAt,
      Set<UUID> credited) {}

  /**
   * The week starting {@code weekStart}: occurrences due in it, When-needed copies by the day they
   * were done (or, unfinished, their deadline); completions strictly before {@code cutoff} (at most
   * the week's close). In due order.
   */
  public List<Occurrence> loadWeek(
      UUID householdId, ZoneId zone, LocalDate weekStart, Instant cutoff) {
    OffsetDateTime opens = utc(ProgressWeeks.opensAt(weekStart, zone));
    OffsetDateTime nextOpens = utc(ProgressWeeks.opensAt(weekStart.plusWeeks(1), zone));
    return query(
        """
            WHERE a.household_id=?
              AND a.status NOT IN ('SKIPPED', 'CANCELLED')
              -- From the row itself first: the last rule also looks at the completion, so
              -- PostgreSQL would look that up for the household's whole history.
              AND ((%1$s >= ? AND %1$s < ?)
                   OR (%1$s IS NULL AND a.kind_snapshot IS DISTINCT FROM 'AS_NEEDED'
                       AND a.scheduled_for BETWEEN ? AND ?)
                   OR (a.kind_snapshot='AS_NEEDED'
                       AND a.id = ANY(ARRAY(SELECT done.assignment_id FROM chore_completions done
                                            WHERE done.household_id=? AND done.completed_at >= ?
                                              AND done.completed_at < ? AND done.completed_at < ?))))
              AND (a.kind_snapshot IS DISTINCT FROM 'AS_NEEDED'
                   OR (first.id IS NULL AND a.due_at IS NOT NULL)
                   OR (first.completed_at >= ? AND first.completed_at < ?))
            ORDER BY %1$s NULLS LAST, a.scheduled_for, a.id
            """
            .formatted(DUE_AT),
        utc(cutoff),
        householdId,
        opens,
        nextOpens,
        weekStart,
        weekStart.plusDays(6),
        householdId,
        opens,
        nextOpens,
        utc(cutoff),
        opens,
        nextOpens);
  }

  /**
   * Occurrences due from {@code opens} (inclusive) to {@code nextOpens} (exclusive), or, without a
   * deadline, dated {@code firstDay} to {@code lastDay} (a When-needed copy only once done);
   * completions strictly before {@code cutoff}. In due order.
   */
  public List<Occurrence> loadMonth(
      UUID householdId,
      Instant opens,
      Instant nextOpens,
      LocalDate firstDay,
      LocalDate lastDay,
      Instant cutoff) {
    return query(
        """
            WHERE a.household_id=?
              AND a.status NOT IN ('SKIPPED', 'CANCELLED')
              AND (NOT %1$s OR first.id IS NOT NULL)
              AND ((%2$s >= ? AND %2$s < ?)
                   OR (%2$s IS NULL AND a.scheduled_for BETWEEN ? AND ?))
            ORDER BY %2$s NULLS LAST, a.scheduled_for, a.id
            """
            .formatted(UNDATED_COPY, DUE_AT),
        utc(cutoff),
        householdId,
        utc(opens),
        utc(nextOpens),
        firstDay,
        lastDay);
  }

  /**
   * Exactly the household's occurrences with these ids that still exist, whatever their status,
   * with completions strictly before {@code cutoff}. In due order.
   */
  public List<Occurrence> loadIds(UUID householdId, Collection<UUID> ids, Instant cutoff) {
    if (ids.isEmpty()) {
      return List.of();
    }
    return query(
        """
            WHERE a.household_id=? AND a.id = ANY(CAST(? AS uuid[]))
            ORDER BY %s NULLS LAST, a.scheduled_for, a.id
            """
            .formatted(DUE_AT),
        utc(cutoff),
        householdId,
        ThanksService.uuidArray(ids));
  }

  private List<Occurrence> query(String where, Object... args) {
    List<Occurrence> occurrences = new ArrayList<>();
    jdbc.query(
        SELECT + where,
        rs -> {
          occurrences.add(
              new Occurrence(
                  rs.getObject("id", UUID.class),
                  rs.getString("status"),
                  rs.getString("title_snapshot"),
                  rs.getString("category"),
                  rs.getObject("due_at", OffsetDateTime.class),
                  rs.getObject("scheduled_for", LocalDate.class),
                  uuids(rs.getArray("assignees")),
                  rs.getObject("completion_id", UUID.class),
                  rs.getObject("completed_at", OffsetDateTime.class),
                  uuids(rs.getArray("credited"))));
        },
        args);
    return occurrences;
  }

  private static Set<UUID> uuids(Array array) throws SQLException {
    Set<UUID> ids = new LinkedHashSet<>();
    if (array != null) {
      for (Object id : (Object[]) array.getArray()) {
        ids.add((UUID) id);
      }
    }
    return ids;
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
