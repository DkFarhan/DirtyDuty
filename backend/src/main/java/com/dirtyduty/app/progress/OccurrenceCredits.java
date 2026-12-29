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
 * <p>Read: occurrences due in the period (the local date of {@code due_at}, or {@code
 * scheduled_for} without one), not skipped or cancelled. A deadline-free When-needed copy only once
 * it is done before the cutoff: a month reads it on the day it was done (its {@code
 * scheduled_for}), a week in the Progress week that was open when it was done ({@link
 * ProgressWeeks#openWeek}, the week its points score into), so a Monday-morning one counts in the
 * week before and never in two weeks.
 */
@Component
public class OccurrenceCredits {
  /** The columns every read selects, from {@code chore_assignments a}. */
  private static final String SELECT =
      """
          SELECT a.id, a.status, a.title_snapshot, cat.name AS category, a.due_at,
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
          """;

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
   * The week starting {@code weekStart}: occurrences due in it, and deadline-free When-needed
   * copies done while it was the open Progress week; completions strictly before {@code cutoff} (at
   * most the week's close). In due order.
   */
  public List<Occurrence> loadWeek(
      UUID householdId, ZoneId zone, LocalDate weekStart, Instant cutoff) {
    return query(
        """
            WHERE a.household_id=?
              AND a.status NOT IN ('SKIPPED', 'CANCELLED')
              -- The days alone first, from the row itself: the exact rule below also looks at the
              -- completion, so PostgreSQL would look that up for the household's whole history.
              AND ((a.due_at >= ? AND a.due_at < ?)
                   OR (a.due_at IS NULL AND a.scheduled_for BETWEEN ? AND ?))
              AND ((a.due_at IS NOT NULL AND a.due_at >= ? AND a.due_at < ?)
                   OR (a.due_at IS NULL AND NOT %1$s AND a.scheduled_for BETWEEN ? AND ?)
                   OR (%1$s AND a.scheduled_for BETWEEN ? AND ? AND first.completed_at >= ?))
            ORDER BY a.due_at NULLS LAST, a.scheduled_for, a.id
            """
            .formatted(UNDATED_COPY),
        utc(cutoff),
        householdId,
        utc(ProgressWeeks.opensAt(weekStart, zone)),
        utc(ProgressWeeks.opensAt(weekStart.plusWeeks(1), zone)),
        weekStart.minusDays(1),
        weekStart.plusDays(8),
        utc(ProgressWeeks.opensAt(weekStart, zone)),
        utc(ProgressWeeks.opensAt(weekStart.plusWeeks(1), zone)),
        weekStart,
        weekStart.plusDays(6),
        // A copy is dated the day it was done, so one done in this week's open stretch (Monday
        // noon to Monday noon) is dated within it, give or take a day for the schedule's zone.
        weekStart.minusDays(1),
        weekStart.plusDays(8),
        // The previous week's close: from then on this is the open week (until its own close,
        // which bounds the cutoff).
        utc(ProgressWeeks.closesAt(weekStart.minusWeeks(1), zone)));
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
              AND (NOT %s OR first.id IS NOT NULL)
              AND ((a.due_at IS NOT NULL AND a.due_at >= ? AND a.due_at < ?)
                   OR (a.due_at IS NULL AND a.scheduled_for BETWEEN ? AND ?))
            ORDER BY a.due_at NULLS LAST, a.scheduled_for, a.id
            """
            .formatted(UNDATED_COPY),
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
            ORDER BY a.due_at NULLS LAST, a.scheduled_for, a.id
            """,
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
