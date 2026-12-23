package com.dirtyduty.app.analytics;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Insights funnel (C2): people who signed up in the window and how far they got, plus the
 * anonymous steps before sign-up and a small daily series. Three set-based queries, each bounded by
 * the window (at most 90 days) and served by the product_events indexes; no per-person loops.
 */
@Service
public class InsightsService {
  public static final Set<Integer> WINDOWS = Set.of(7, 30, 90);
  public static final Set<String> METHODS = Set.of("ALL", "EMAIL", "GOOGLE");
  public static final Set<String> PATHS = Set.of("ALL", "CREATED", "JOINED");

  /** The steps after sign-up, in funnel order, with the event that marks each. */
  static final List<String> STEP_KEYS =
      List.of(
          "account_created",
          "email_verified",
          "first_household",
          "first_chore_setup",
          "first_completion",
          "has_housemate",
          "returned_week");

  private final NamedParameterJdbcTemplate jdbc;

  public InsightsService(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  public record Step(
      String key,
      long count,
      Double pctOfPrevious,
      Double pctOfVisited,
      Double pctOfAccount,
      Long medianSecondsFromPrevious) {}

  public record DayPoint(LocalDate day, long signUps, long activeUsers) {}

  public record Funnel(
      int days,
      String method,
      String path,
      Instant from,
      Instant to,
      List<Step> beforeSignUp,
      long visitorsWhoSignedUp,
      List<Step> steps,
      List<DayPoint> daily) {}

  @Transactional(readOnly = true)
  public Funnel funnel(int days, String method, String path, Instant now) {
    OffsetDateTime to = now.atOffset(ZoneOffset.UTC);
    OffsetDateTime from = to.minusDays(days);
    MapSqlParameterSource params =
        new MapSqlParameterSource()
            .addValue("from", from)
            .addValue("to", to)
            .addValue("method", method)
            .addValue("path", path);

    long[] visit = jdbc.queryForObject(BEFORE_SIGN_UP_SQL, params, InsightsService::readVisits);
    long visited = visit[0];
    long started = visit[1];
    long linked = visit[2];
    Long visitToStart = visit[3] < 0 ? null : visit[3];

    List<Step> before = new ArrayList<>();
    before.add(new Step("visit", visited, null, ratio(visited, visited), null, null));
    before.add(
        new Step(
            "auth_start",
            started,
            ratio(started, visited),
            ratio(started, visited),
            null,
            visitToStart));

    Map<String, Object> row = jdbc.queryForMap(STEPS_SQL, params);
    List<Step> steps = new ArrayList<>();
    long account = number(row.get("n0"));
    long previous = -1;
    for (int index = 0; index < STEP_KEYS.size(); index++) {
      long count = number(row.get("n" + index));
      Object median = row.get("m" + index);
      steps.add(
          new Step(
              STEP_KEYS.get(index),
              count,
              index == 0 ? null : ratio(count, previous),
              ratio(count, visited),
              ratio(count, account),
              median == null ? null : Math.round(((Number) median).doubleValue())));
      previous = count;
    }

    Map<LocalDate, long[]> byDay = new HashMap<>();
    jdbc.query(
        DAILY_SQL,
        params,
        rs -> {
          byDay.put(
              rs.getObject("day", LocalDate.class),
              new long[] {rs.getLong("sign_ups"), rs.getLong("active_users")});
        });
    List<DayPoint> daily = new ArrayList<>();
    for (LocalDate day = from.toLocalDate();
        !day.isAfter(to.toLocalDate());
        day = day.plusDays(1)) {
      long[] values = byDay.getOrDefault(day, new long[] {0, 0});
      daily.add(new DayPoint(day, values[0], values[1]));
    }

    return new Funnel(
        days,
        method,
        path,
        from.toInstant(),
        to.toInstant(),
        List.copyOf(before),
        linked,
        List.copyOf(steps),
        List.copyOf(daily));
  }

  private static long[] readVisits(ResultSet rs, int row) throws SQLException {
    Object median = rs.getObject("median_to_start");
    return new long[] {
      rs.getLong("visited"),
      rs.getLong("started"),
      rs.getLong("linked"),
      median == null ? -1 : Math.round(((Number) median).doubleValue())
    };
  }

  private static long number(Object value) {
    return value == null ? 0 : ((Number) value).longValue();
  }

  private static Double ratio(long part, long whole) {
    return whole <= 0 ? null : (double) part / whole;
  }

  /**
   * Anonymous ids whose first visit falls in the window; of those, who opened sign-up or sign-in
   * after it, and who were linked to an account created after that first visit.
   */
  private static final String BEFORE_SIGN_UP_SQL =
      """
      WITH visits AS (
          SELECT v.anon_id, MIN(v.occurred_at) AS t1
          FROM product_events v
          WHERE v.name = 'visit' AND v.occurred_at >= :from AND v.occurred_at < :to
          GROUP BY v.anon_id
      ),
      firsts AS (
          SELECT f.anon_id, f.t1 FROM visits f
          WHERE NOT EXISTS (
              SELECT 1 FROM product_events p
              WHERE p.anon_id = f.anon_id AND p.name = 'visit' AND p.occurred_at < :from)
      ),
      reached AS (
          SELECT f.t1,
                 (SELECT MIN(a.occurred_at) FROM product_events a
                  WHERE a.anon_id = f.anon_id AND a.name = 'auth_start'
                    AND a.occurred_at >= f.t1) AS t2,
                 EXISTS (
                     SELECT 1 FROM product_events l
                     JOIN product_events c
                       ON c.user_id = l.user_id AND c.name = 'account_created'
                     WHERE l.anon_id = f.anon_id AND l.name = 'link_user'
                       AND c.occurred_at >= f.t1) AS linked
          FROM firsts f
      )
      SELECT COUNT(*) AS visited,
             COUNT(t2) AS started,
             COUNT(*) FILTER (WHERE linked) AS linked,
             percentile_cont(0.5) WITHIN GROUP (
                 ORDER BY GREATEST(0, EXTRACT(EPOCH FROM t2 - t1))) FILTER (WHERE t2 IS NOT NULL)
                 AS median_to_start
      FROM reached
      """;

  /**
   * People whose account was created in the window (sign-up method filter), each step's first time,
   * then the household-path filter. Medians are from the previous step, for people who reached
   * both, never below zero.
   */
  private static final String STEPS_SQL =
      """
      WITH cohort AS (
          SELECT e.user_id, e.occurred_at AS t0
          FROM product_events e
          WHERE e.name = 'account_created' AND e.user_id IS NOT NULL
            AND e.occurred_at >= :from AND e.occurred_at < :to
            AND (:method = 'ALL' OR e.props->>'method' = :method)
      ),
      reached AS (
          SELECT c.user_id, c.t0,
                 MIN(s.occurred_at) FILTER (WHERE s.name = 'email_verified') AS t1,
                 MIN(s.occurred_at) FILTER (WHERE s.name = 'first_household') AS t2,
                 MIN(s.props->>'path') FILTER (WHERE s.name = 'first_household') AS path,
                 MIN(s.occurred_at) FILTER (WHERE s.name = 'first_chore_setup') AS t3,
                 MIN(s.occurred_at) FILTER (WHERE s.name = 'first_completion') AS t4,
                 MIN(s.occurred_at) FILTER (WHERE s.name = 'has_housemate') AS t5,
                 MIN(s.occurred_at) FILTER (WHERE s.name = 'returned_week') AS t6
          FROM cohort c
          LEFT JOIN product_events s
            ON s.user_id = c.user_id
           AND s.name IN ('email_verified', 'first_household', 'first_chore_setup',
                          'first_completion', 'has_housemate', 'returned_week')
          GROUP BY c.user_id, c.t0
      ),
      filtered AS (
          SELECT * FROM reached WHERE :path = 'ALL' OR path = :path
      )
      SELECT COUNT(*) AS n0, COUNT(t1) AS n1, COUNT(t2) AS n2, COUNT(t3) AS n3,
             COUNT(t4) AS n4, COUNT(t5) AS n5, COUNT(t6) AS n6,
             NULL::double precision AS m0,
             percentile_cont(0.5) WITHIN GROUP (ORDER BY GREATEST(0, EXTRACT(EPOCH FROM t1 - t0)))
                 FILTER (WHERE t1 IS NOT NULL) AS m1,
             percentile_cont(0.5) WITHIN GROUP (ORDER BY GREATEST(0, EXTRACT(EPOCH FROM t2 - t1)))
                 FILTER (WHERE t2 IS NOT NULL AND t1 IS NOT NULL) AS m2,
             percentile_cont(0.5) WITHIN GROUP (ORDER BY GREATEST(0, EXTRACT(EPOCH FROM t3 - t2)))
                 FILTER (WHERE t3 IS NOT NULL AND t2 IS NOT NULL) AS m3,
             percentile_cont(0.5) WITHIN GROUP (ORDER BY GREATEST(0, EXTRACT(EPOCH FROM t4 - t3)))
                 FILTER (WHERE t4 IS NOT NULL AND t3 IS NOT NULL) AS m4,
             percentile_cont(0.5) WITHIN GROUP (ORDER BY GREATEST(0, EXTRACT(EPOCH FROM t5 - t4)))
                 FILTER (WHERE t5 IS NOT NULL AND t4 IS NOT NULL) AS m5,
             percentile_cont(0.5) WITHIN GROUP (ORDER BY GREATEST(0, EXTRACT(EPOCH FROM t6 - t5)))
                 FILTER (WHERE t6 IS NOT NULL AND t5 IS NOT NULL) AS m6
      FROM filtered
      """;

  /** Sign-ups and distinct active people per UTC day of the window (unfiltered). */
  private static final String DAILY_SQL =
      """
      SELECT (e.occurred_at AT TIME ZONE 'UTC')::date AS day,
             COUNT(*) FILTER (WHERE e.name = 'account_created') AS sign_ups,
             COUNT(DISTINCT e.user_id) FILTER (WHERE e.name = 'app_active') AS active_users
      FROM product_events e
      WHERE e.name IN ('account_created', 'app_active')
        AND e.occurred_at >= :from AND e.occurred_at < :to
      GROUP BY 1
      """;
}
