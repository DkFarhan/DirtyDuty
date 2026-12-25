package com.dirtyduty.app;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

/** The separate database roles (scripts/db/least-privilege-roles.sql), when the run uses them. */
@SpringBootTest
@ActiveProfiles("ci")
@EnabledIfEnvironmentVariable(named = "DB_APP_USER", matches = ".+")
class LeastPrivilegeDatabaseTest {
  @Autowired private JdbcTemplate app;
  @Autowired private SchemaOwnerDatabase schemaOwner;

  @Test
  void theAppAndTheMigrationsUseTheirOwnPlainRoles() {
    assertThat(user(app)).isEqualTo("dirtyduty_app");
    assertThat(user(schemaOwner.jdbc())).isEqualTo("dirtyduty_migrator");
    assertThat(
            app.queryForObject(
                "SELECT COUNT(*) FROM pg_roles WHERE rolname IN ('dirtyduty_app', "
                    + "'dirtyduty_migrator') AND (rolsuper OR rolcreatedb OR rolcreaterole "
                    + "OR rolreplication OR rolbypassrls)",
                Integer.class))
        .isZero();
    assertThat(
            app.queryForList(
                "SELECT DISTINCT tableowner FROM pg_tables WHERE schemaname = 'public'",
                String.class))
        .isEqualTo(List.of("dirtyduty_migrator"));
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "CREATE TABLE not_allowed (id INT)",
        "CREATE TEMPORARY TABLE not_allowed (id INT)",
        "CREATE SCHEMA not_allowed",
        "ALTER TABLE users ADD COLUMN not_allowed INT",
        "DROP TABLE users",
        "TRUNCATE users",
        "CREATE ROLE not_allowed",
        "CREATE DATABASE not_allowed"
      })
  void theAppCannotChangeTheSchema(String statement) {
    assertThatThrownBy(() -> app.execute(statement))
        .rootCause()
        .isInstanceOfSatisfying(
            SQLException.class,
            // insufficient_privilege
            exception -> assertThat(exception.getSQLState()).isEqualTo("42501"));
  }

  @Test
  void theAppCanUseWhatALaterMigrationCreates() {
    String table = "later_" + UUID.randomUUID().toString().replace("-", "");
    schemaOwner
        .jdbc()
        .execute("CREATE TABLE " + table + " (id BIGSERIAL PRIMARY KEY, note TEXT NOT NULL)");
    try {
      app.update("INSERT INTO " + table + " (note) VALUES ('a')");
      app.update("UPDATE " + table + " SET note = 'b'");
      assertThat(app.queryForObject("SELECT note FROM " + table, String.class)).isEqualTo("b");
      assertThat(app.update("DELETE FROM " + table)).isEqualTo(1);
    } finally {
      schemaOwner.jdbc().execute("DROP TABLE " + table);
    }
  }

  private static String user(JdbcTemplate jdbc) {
    return jdbc.queryForObject("SELECT current_user", String.class);
  }
}
