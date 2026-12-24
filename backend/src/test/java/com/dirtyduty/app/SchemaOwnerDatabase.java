package com.dirtyduty.app;

import org.springframework.core.env.Environment;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.stereotype.Component;

/**
 * The test database as the user that runs the migrations. Tests that build a schema of their own
 * need it: the app's own user may not be allowed to.
 */
@Component
public class SchemaOwnerDatabase {
  private final JdbcTemplate jdbc;

  SchemaOwnerDatabase(Environment environment) {
    jdbc =
        new JdbcTemplate(
            new DriverManagerDataSource(
                environment.getRequiredProperty("spring.datasource.url"),
                environment.getRequiredProperty("spring.flyway.user"),
                environment.getRequiredProperty("spring.flyway.password")));
  }

  public JdbcTemplate jdbc() {
    return jdbc;
  }
}
