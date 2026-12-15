package com.dirtyduty.app.progress;

import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Loads a household's occurrences due in a period with what {@link CreditRules} needs: current
 * assignees, the first completion before a cutoff and who it is credited to. The week reader and
 * the month reader both read through this, so the two always agree.
 *
 * <p>Read: occurrences due in the period (the local date of {@code due_at}, or {@code
 * scheduled_for} without one), not skipped or cancelled. A deadline-free When-needed copy only once
 * it is done before the cutoff (it is then dated on the day it was done).
 */
@Component
public class OccurrenceCredits {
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
      String title,
      String category,
      OffsetDateTime dueAt,
      LocalDate scheduledFor,
      Set<UUID> assignees,
      UUID completionId,
      OffsetDateTime doneAt,
      Set<UUID> credited) {}

  /**
   * Occurrences due from {@code opens} (inclusive) to {@code nextOpens} (exclusive), or, without a
   * deadline, dated {@code firstDay} to {@code lastDay}; completions strictly before {@code
   * cutoff}. In due order.
   */
  public List<Occurrence> load(
      UUID householdId,
      Instant opens,
      Instant nextOpens,
      LocalDate firstDay,
      LocalDate lastDay,
      Instant cutoff) {
    List<Occurrence> occurrences = new ArrayList<>();
    jdbc.query(
        """
            SELECT a.id, a.title_snapshot, cat.name AS category, a.due_at, a.scheduled_for,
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
            WHERE a.household_id=?
              AND a.status NOT IN ('SKIPPED', 'CANCELLED')
              AND (NOT (a.kind_snapshot='AS_NEEDED' AND a.due_at IS NULL) OR first.id IS NOT NULL)
              AND ((a.due_at IS NOT NULL AND a.due_at >= ? AND a.due_at < ?)
                   OR (a.due_at IS NULL AND a.scheduled_for BETWEEN ? AND ?))
            ORDER BY a.due_at NULLS LAST, a.scheduled_for, a.id
            """,
        rs -> {
          occurrences.add(
              new Occurrence(
                  rs.getObject("id", UUID.class),
                  rs.getString("title_snapshot"),
                  rs.getString("category"),
                  rs.getObject("due_at", OffsetDateTime.class),
                  rs.getObject("scheduled_for", LocalDate.class),
                  uuids(rs.getArray("assignees")),
                  rs.getObject("completion_id", UUID.class),
                  rs.getObject("completed_at", OffsetDateTime.class),
                  uuids(rs.getArray("credited"))));
        },
        utc(cutoff),
        householdId,
        utc(opens),
        utc(nextOpens),
        firstDay,
        lastDay);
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
