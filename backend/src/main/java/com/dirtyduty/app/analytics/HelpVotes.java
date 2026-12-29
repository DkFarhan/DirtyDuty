package com.dirtyduty.app.analytics;

import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * "Was this helpful?" on the help pages: totals per UTC day, answer and vote, and nothing about who
 * voted. A No counts at once; its reason, if one is given, is a second vote of its own.
 */
@Service
public class HelpVotes {
  public static final int WINDOW_DAYS = 90;

  /**
   * Different rows a day can have, so invented answer names can't fill the table. Above what the
   * real answers need: each has {@link #VOTES} rows at most.
   */
  static final int MAX_ROWS_PER_DAY = 500;

  private static final Set<String> VOTES = Set.of("YES", "NO", "UNCLEAR", "WRONG", "NOT_IT");
  private static final Pattern ANSWER = Pattern.compile("^[a-z0-9-]{1,60}$");

  /** Advisory-lock namespace ("HELP"), one lock per day. */
  private static final int LOCK_NAMESPACE = 0x48454C50;

  private final JdbcTemplate jdbc;
  private final Clock clock;

  public HelpVotes(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  public record Answer(String answer, long yes, long no, long unclear, long wrong, long notIt) {}

  /** Adds one vote; anything invalid, or a new row over the day's cap, is dropped. */
  @Transactional
  public void add(String answer, String vote) {
    if (!ANSWER.matcher(answer).matches() || !VOTES.contains(vote)) return;
    LocalDate day = today();
    int counted =
        jdbc.update(
            "UPDATE help_votes SET count = count + 1 WHERE day=? AND answer=? AND vote=?",
            day,
            answer,
            vote);
    if (counted > 0) return;
    // New rows go one after another, so two of them can't both be the last one allowed.
    jdbc.query(
        "SELECT pg_advisory_xact_lock(?, ?)", rs -> null, LOCK_NAMESPACE, (int) day.toEpochDay());
    jdbc.update(
        """
            INSERT INTO help_votes AS v (day, answer, vote, count)
            SELECT ?, ?, ?, 1
            WHERE EXISTS (SELECT 1 FROM help_votes WHERE day=? AND answer=? AND vote=?)
               OR (SELECT COUNT(*) FROM help_votes WHERE day=?) < ?
            ON CONFLICT (day, answer, vote) DO UPDATE SET count = v.count + 1
            """,
        day,
        answer,
        vote,
        day,
        answer,
        vote,
        day,
        MAX_ROWS_PER_DAY);
  }

  /** Every answer with votes in the last {@link #WINDOW_DAYS} days, most No first. */
  @Transactional(readOnly = true)
  public List<Answer> summary() {
    return jdbc.query(
        """
            SELECT answer,
                   COALESCE(SUM(count) FILTER (WHERE vote='YES'), 0) yes,
                   COALESCE(SUM(count) FILTER (WHERE vote='NO'), 0) no,
                   COALESCE(SUM(count) FILTER (WHERE vote='UNCLEAR'), 0) unclear,
                   COALESCE(SUM(count) FILTER (WHERE vote='WRONG'), 0) wrong,
                   COALESCE(SUM(count) FILTER (WHERE vote='NOT_IT'), 0) not_it
            FROM help_votes
            WHERE day > ?
            GROUP BY answer
            ORDER BY no DESC, yes DESC, answer
            LIMIT 1000
            """,
        (rs, row) ->
            new Answer(
                rs.getString("answer"),
                rs.getLong("yes"),
                rs.getLong("no"),
                rs.getLong("unclear"),
                rs.getLong("wrong"),
                rs.getLong("not_it")),
        today().minusDays(WINDOW_DAYS));
  }

  private LocalDate today() {
    return LocalDate.now(clock.withZone(ZoneOffset.UTC));
  }
}
