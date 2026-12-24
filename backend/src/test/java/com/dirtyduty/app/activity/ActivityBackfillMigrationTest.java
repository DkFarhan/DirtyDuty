package com.dirtyduty.app.activity;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.notification.WebPushClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** V56 adds the completions of the last 12 months, once, in the shape the recorder writes. */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class ActivityBackfillMigrationTest {
  @Autowired private JdbcTemplate jdbc;
  @MockitoBean private WebPushClient webPushClient;

  private final String schema = "activity_upgrade_" + UUID.randomUUID().toString().replace("-", "");
  private final OffsetDateTime now =
      OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);
  private UUID household;
  private UUID chore;
  private UUID assignee;

  @Test
  void v56BackfillsRecentCompletionsOnceAndNothingElse() throws Exception {
    jdbc.execute("CREATE SCHEMA " + schema);
    try {
      migrate("55");
      assignee = user();
      UUID helper = user();
      household = UUID.randomUUID();
      chore = UUID.randomUUID();
      sql(
          "INSERT INTO %s.households (id, name, timezone, created_by_user_id)"
              + " VALUES (?, 'Birch Lane', 'UTC', ?)",
          household, assignee);
      for (UUID person : List.of(assignee, helper)) {
        sql(
            "INSERT INTO %s.household_memberships (household_id, user_id, role, status, joined_at)"
                + " VALUES (?, ?, 'MEMBER', 'ACTIVE', NOW())",
            household, person);
      }
      sql(
          "INSERT INTO %s.chores (id, household_id, title, created_by_user_id)"
              + " VALUES (?, ?, 'Bins', ?)",
          chore, household, assignee);
      OffsetDateTime due = now.minusDays(5);
      UUID late = completion(assignee, due, due.plusDays(2));
      UUID helped = completion(helper, due, due.plusDays(2));
      completion(assignee, now.minusMonths(13), now.minusMonths(13));

      migrate("56");

      List<Map<String, Object>> rows =
          jdbc.queryForList(
              "SELECT *, metadata::text AS details FROM %s.activity_events".formatted(schema));
      assertThat(rows)
          .extracting(row -> row.get("event_key"))
          .containsExactlyInAnyOrder("CHORE_COMPLETED:" + late, "CHORE_COMPLETED:" + helped);
      for (Map<String, Object> row : rows) {
        boolean byHelper = row.get("event_key").equals("CHORE_COMPLETED:" + helped);
        assertThat(row.get("actor_user_id")).isEqualTo(byHelper ? helper : assignee);
        assertThat(row.get("entity_id")).isEqualTo(chore);
        assertThat(((java.sql.Timestamp) row.get("occurred_at")).toInstant())
            .isEqualTo(due.plusDays(2).toInstant());
        JsonNode details = new ObjectMapper().readTree((String) row.get("details"));
        assertThat(details.path("backfilled").asBoolean()).isTrue();
        assertThat(details.path("onTime").asBoolean()).isEqualTo(byHelper);
        assertThat(details.path("dueAt").asText()).isEqualTo(due.toInstant().toString());
        assertThat(details.path("assignees").toString()).isEqualTo("[\"" + assignee + "\"]");
      }

      // The migration's own INSERT, run again.
      String script =
          new ClassPathResource("db/migration/V56__activity_engine.sql")
              .getContentAsString(StandardCharsets.UTF_8)
              .replaceAll("(?m)^\\s*--.*$", "");
      int start = script.indexOf("INSERT INTO activity_events");
      String backfill = script.substring(start, script.indexOf(';', start));
      Integer added =
          jdbc.execute(
              (java.sql.Connection connection) -> {
                try (java.sql.Statement statement = connection.createStatement()) {
                  statement.execute("SET search_path TO " + schema);
                  try {
                    return statement.executeUpdate(backfill);
                  } finally {
                    statement.execute("RESET search_path");
                  }
                }
              });
      assertThat(added).isZero();
    } finally {
      jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
    }
  }

  private UUID completion(UUID by, OffsetDateTime due, OffsetDateTime doneAt) {
    UUID occurrence = UUID.randomUUID();
    UUID completion = UUID.randomUUID();
    sql(
        "INSERT INTO %s.chore_assignments (id, household_id, chore_id, scheduled_for, due_at,"
            + " status, title_snapshot, priority_snapshot, difficulty_snapshot)"
            + " VALUES (?, ?, ?, ?, ?, 'COMPLETED', 'Bins', 'NORMAL', 2)",
        occurrence, household, chore, due.toLocalDate(), due);
    sql(
        "INSERT INTO %s.chore_assignment_assignees (household_id, assignment_id, user_id)"
            + " VALUES (?, ?, ?)",
        household, occurrence, assignee);
    sql(
        "INSERT INTO %s.chore_completions (id, household_id, assignment_id, completed_by_user_id,"
            + " completed_at, effort_points) VALUES (?, ?, ?, ?, ?, 2)",
        completion, household, occurrence, by, doneAt);
    return completion;
  }

  private UUID user() {
    UUID id = UUID.randomUUID();
    sql(
        "INSERT INTO %s.users (id, email, password_hash, display_name) VALUES (?, ?, 'h', 'U')",
        id, "activity-backfill-" + id + "@example.test");
    return id;
  }

  private void sql(String statement, Object... args) {
    jdbc.update(statement.formatted(schema), args);
  }

  private void migrate(String version) {
    Flyway.configure()
        .dataSource(Objects.requireNonNull(jdbc.getDataSource()))
        .schemas(schema)
        .defaultSchema(schema)
        .target(MigrationVersion.fromVersion(version))
        .load()
        .migrate();
  }
}
