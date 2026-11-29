package com.dirtyduty.app.progress;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.function.Supplier;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * Runs a background job under a Postgres session advisory lock, so two instances never run it at
 * once. Session locks belong to one connection, so it is held on one connection for the whole run;
 * the job's own transactions use other connections through the transaction manager.
 */
final class ProgressJobLock {
  private ProgressJobLock() {}

  /** Runs {@code job} and returns its result, or null when another instance holds the lock. */
  static <T> T runExclusively(JdbcTemplate jdbc, String lockName, Supplier<T> job) {
    return jdbc.execute(
        (ConnectionCallback<T>)
            connection -> {
              if (!advisoryLock(connection, "pg_try_advisory_lock", lockName)) {
                return null;
              }
              try {
                return job.get();
              } finally {
                advisoryLock(connection, "pg_advisory_unlock", lockName);
              }
            });
  }

  private static boolean advisoryLock(Connection connection, String function, String lockName)
      throws SQLException {
    try (PreparedStatement statement =
        connection.prepareStatement("SELECT " + function + "(hashtextextended(?, 0))")) {
      statement.setString(1, lockName);
      try (ResultSet rs = statement.executeQuery()) {
        return rs.next() && rs.getBoolean(1);
      }
    }
  }
}
