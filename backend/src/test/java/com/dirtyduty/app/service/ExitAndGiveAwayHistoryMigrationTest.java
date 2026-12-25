package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.SchemaOwnerDatabase;
import com.dirtyduty.app.notification.WebPushClient;
import java.util.Objects;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * V52 keeps each user's last household exit on users and each give-away per occurrence, backfilled
 * from what the old reads derived (A2.2).
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.chores.generation.enabled=false"
    })
class ExitAndGiveAwayHistoryMigrationTest {
  @Autowired private SchemaOwnerDatabase schemaOwner;
  private JdbcTemplate jdbc;
  @MockitoBean private WebPushClient webPushClient;

  private String schema;

  @Test
  void v52BackfillsLastExitsAndGiveAwaysFromExistingRows() {
    jdbc = schemaOwner.jdbc();
    schema = "exit_history_upgrade_" + UUID.randomUUID().toString().replace("-", "");
    jdbc.execute("CREATE SCHEMA " + schema);
    try {
      migrate("51");
      UUID removed = user();
      UUID removedThenLeft = user();
      UUID removedThenJoined = user();
      UUID stayed = user();
      UUID first = household("Birch Lane", stayed);
      UUID second = household("Cedar Court", stayed);
      member(first, stayed, "ACTIVE", null);
      member(first, removed, "REMOVED", "2026-11-01T10:00:00Z");
      member(first, removedThenLeft, "REMOVED", "2026-11-01T10:00:00Z");
      member(second, removedThenLeft, "LEFT", "2026-11-05T10:00:00Z");
      member(first, removedThenJoined, "REMOVED", "2026-11-01T10:00:00Z");
      member(second, removedThenJoined, "ACTIVE", null);
      member(second, stayed, "ACTIVE", null);

      // Accepted: a hand-off from stayed, and a swap stayed asked for that removedThenJoined
      // accepted. A declined request gave nothing away.
      UUID chore = UUID.randomUUID();
      sql(
          "INSERT INTO %s.chores (id, household_id, title, created_by_user_id) VALUES (?, ?, 'C', ?)",
          chore, second, stayed);
      UUID handedOff = occurrence(second, chore);
      UUID swappedMine = occurrence(second, chore);
      UUID swappedTheirs = occurrence(second, chore);
      UUID declined = occurrence(second, chore);
      request(second, "HANDOFF", "ACCEPTED", stayed, null, handedOff, null, removedThenJoined);
      request(
          second,
          "SWAP",
          "ACCEPTED",
          stayed,
          removedThenJoined,
          swappedMine,
          swappedTheirs,
          removedThenJoined);
      request(second, "HANDOFF", "DECLINED", stayed, null, declined, null, removedThenJoined);

      migrate("52");

      assertThat(lastExit(removed)).isEqualTo("REMOVED Birch Lane");
      // Their latest exit was leaving Cedar Court, after the removal.
      assertThat(lastExit(removedThenLeft)).isEqualTo("LEFT Cedar Court");
      // Kept, but they are in a household, so nothing is shown.
      assertThat(lastExit(removedThenJoined)).isEqualTo("REMOVED Birch Lane");
      assertThat(lastExit(stayed)).isNull();

      assertThat(
              jdbc.queryForList(
                  "SELECT occurrence_id || ' ' || user_id FROM %s.occurrence_give_aways"
                      .formatted(schema),
                  String.class))
          .containsExactlyInAnyOrder(
              handedOff + " " + stayed,
              swappedMine + " " + stayed,
              swappedTheirs + " " + removedThenJoined);
      // Owned by its own occurrence only: deleting the other side of the swap keeps it.
      sql("DELETE FROM %s.chore_assignments WHERE id=?", swappedTheirs);
      assertThat(
              jdbc.queryForList(
                  "SELECT occurrence_id FROM %s.occurrence_give_aways WHERE user_id=?"
                      .formatted(schema),
                  UUID.class,
                  stayed))
          .containsExactlyInAnyOrder(handedOff, swappedMine);
    } finally {
      jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
    }
  }

  private UUID user() {
    UUID id = UUID.randomUUID();
    sql(
        "INSERT INTO %s.users (id, email, password_hash, display_name) VALUES (?, ?, 'h', 'U')",
        id, "exit-history-" + id + "@example.test");
    return id;
  }

  private UUID household(String name, UUID createdBy) {
    UUID id = UUID.randomUUID();
    sql(
        "INSERT INTO %s.households (id, name, timezone, created_by_user_id) VALUES (?, ?, 'UTC', ?)",
        id, name, createdBy);
    return id;
  }

  private void member(UUID household, UUID user, String status, String leftAt) {
    sql(
        "INSERT INTO %s.household_memberships (household_id, user_id, role, status, joined_at,"
            + " left_at) VALUES (?, ?, 'MEMBER', ?, TIMESTAMPTZ '2026-10-01T10:00:00Z',"
            + " CAST(? AS timestamptz))",
        household, user, status, leftAt);
  }

  private UUID occurrence(UUID household, UUID chore) {
    UUID id = UUID.randomUUID();
    sql(
        "INSERT INTO %s.chore_assignments (id, household_id, chore_id, scheduled_for, status,"
            + " title_snapshot, priority_snapshot, difficulty_snapshot)"
            + " VALUES (?, ?, ?, CURRENT_DATE + 1, 'PENDING', 'C', 'NORMAL', 2)",
        id, household, chore);
    return id;
  }

  private void request(
      UUID household,
      String type,
      String status,
      UUID requester,
      UUID target,
      UUID occurrence,
      UUID swapOccurrence,
      UUID resolvedBy) {
    boolean swap = swapOccurrence != null;
    sql(
        "INSERT INTO %s.chore_requests (household_id, type, status, requester_user_id,"
            + " target_user_id, occurrence_id, swap_occurrence_id, occurrence_day,"
            + " occurrence_people, swap_day, swap_people, expires_at, resolved_at,"
            + " resolved_by_user_id) VALUES (?, ?, ?, ?, ?, ?, ?, CURRENT_DATE + 1,"
            + " ARRAY[?]::uuid[], CAST(? AS date), CAST(? AS uuid[]), NOW() + INTERVAL '1 day',"
            + " NOW(), ?)",
        household,
        type,
        status,
        requester,
        target,
        occurrence,
        swapOccurrence,
        requester,
        swap ? "2099-01-01" : null,
        swap ? "{" + target + "}" : null,
        resolvedBy);
  }

  /** "kind name" for the user's last exit, or null. */
  private String lastExit(UUID user) {
    return jdbc.queryForObject(
        "SELECT last_exit_kind || ' ' || last_exit_household_name FROM %s.users WHERE id=?"
            .formatted(schema),
        String.class,
        user);
  }

  private void sql(String statement, Object... args) {
    jdbc.update(statement.formatted(schema), args);
  }

  private void migrate(String version) {
    Flyway.configure()
        .dataSource(Objects.requireNonNull(jdbc.getDataSource()))
        .schemas(schema)
        .defaultSchema(schema)
        .locations("classpath:db/migration")
        .target(MigrationVersion.fromVersion(version))
        .load()
        .migrate();
  }
}
