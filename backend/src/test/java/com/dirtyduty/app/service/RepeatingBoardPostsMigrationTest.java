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
 * V53 moves "Grouped into <id>" from in-app deliveries' last_error to
 * notifications.grouped_into_id, touching nothing else, and removes the INVITE_ACCEPTED template.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.chores.generation.enabled=false"
    })
class RepeatingBoardPostsMigrationTest {
  @Autowired private SchemaOwnerDatabase schemaOwner;
  private JdbcTemplate jdbc;
  @MockitoBean private WebPushClient webPushClient;

  private String schema;

  @Test
  void v53BackfillsGroupedNoticesFromLastErrorAndDropsTheInviteAcceptedTemplate() {
    schema = "repeating_posts_upgrade_" + UUID.randomUUID().toString().replace("-", "");
    jdbc = schemaOwner.jdbc();
    jdbc.execute("CREATE SCHEMA " + schema);
    try {
      migrate("52");
      assertThat(
              count(
                  "SELECT COUNT(*) FROM %s.notification_templates"
                      + " WHERE event_type='INVITE_ACCEPTED'"))
          .isOne();
      UUID user = UUID.randomUUID();
      sql(
          "INSERT INTO %s.users (id, email, password_hash, display_name) VALUES (?, ?, 'h', 'U')",
          user, "repeating-posts-" + user + "@example.test");
      UUID leader = notification(user, "SENT");
      UUID follower = notification(user, "CANCELLED");
      UUID orphan = notification(user, "CANCELLED");
      UUID unrelated = notification(user, "CANCELLED");
      delivery(leader, "IN_APP", null);
      delivery(leader, "WEB_PUSH", "Grouped into the morning push.");
      delivery(follower, "IN_APP", "Grouped into " + leader);
      // Its leader is gone: nothing to link, but the old marker still goes.
      delivery(orphan, "IN_APP", "Grouped into " + UUID.randomUUID());
      delivery(unrelated, "IN_APP", "Grouped into something else");

      migrate("53");

      assertThat(groupedInto(follower)).isEqualTo(leader);
      assertThat(groupedInto(orphan)).isNull();
      assertThat(groupedInto(leader)).isNull();
      assertThat(groupedInto(unrelated)).isNull();
      assertThat(lastError(follower, "IN_APP")).isNull();
      assertThat(lastError(orphan, "IN_APP")).isNull();
      assertThat(lastError(unrelated, "IN_APP")).isEqualTo("Grouped into something else");
      assertThat(lastError(leader, "WEB_PUSH")).isEqualTo("Grouped into the morning push.");
      assertThat(
              count(
                  "SELECT COUNT(*) FROM %s.notification_templates"
                      + " WHERE event_type='INVITE_ACCEPTED'"))
          .isZero();
      // The Board columns exist and start empty.
      assertThat(count("SELECT COUNT(*) FROM %s.board_post_series")).isZero();
    } finally {
      jdbc.execute("DROP SCHEMA " + schema + " CASCADE");
    }
  }

  private UUID notification(UUID recipient, String status) {
    UUID id = UUID.randomUUID();
    sql(
        """
            INSERT INTO %s.notifications
                (id, recipient_user_id, type, category, title, message, status, deduplication_key)
            VALUES (?, ?, 'CHORE_ASSIGNED', 'CHORE', 'T', 'M', ?, ?)
            """,
        id, recipient, status, "migration-" + id);
    return id;
  }

  private void delivery(UUID notification, String channel, String lastError) {
    sql(
        "INSERT INTO %s.notification_deliveries (notification_id, channel, status, last_error)"
            + " VALUES (?, ?, 'CANCELLED', ?)",
        notification, channel, lastError);
  }

  private UUID groupedInto(UUID notification) {
    return jdbc.queryForObject(
        "SELECT grouped_into_id FROM %s.notifications WHERE id=?".formatted(schema),
        UUID.class,
        notification);
  }

  private String lastError(UUID notification, String channel) {
    return jdbc.queryForObject(
        "SELECT last_error FROM %s.notification_deliveries WHERE notification_id=? AND channel=?"
            .formatted(schema),
        String.class,
        notification,
        channel);
  }

  private int count(String query) {
    Integer value = jdbc.queryForObject(query.formatted(schema), Integer.class);
    return value == null ? 0 : value;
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
