package com.dirtyduty.app.service;

import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * For tests that insert {@code chore_completions} rows directly: the app credits every completion
 * in the same transaction ({@code completion_credits}), so such a row needs its credit too.
 */
public final class TestCompletionCredits {
  private TestCompletionCredits() {}

  /** Credits whoever completed it, for each of the household's completions with no credit yet. */
  public static void creditCompleters(JdbcTemplate jdbc, UUID householdId) {
    jdbc.update(
        """
            INSERT INTO completion_credits (completion_id, household_id, user_id, created_at)
            SELECT c.id, c.household_id, c.completed_by_user_id, c.completed_at
            FROM chore_completions c
            WHERE c.household_id=?
              AND NOT EXISTS (SELECT 1 FROM completion_credits cr WHERE cr.completion_id=c.id)
            """,
        householdId);
  }
}
