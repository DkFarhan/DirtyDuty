package com.dirtyduty.app.progress;

import com.dirtyduty.app.progress.WeekRules.HouseClose;
import com.dirtyduty.app.progress.WeekRules.HouseState;
import com.dirtyduty.app.progress.WeekRules.MemberClose;
import com.dirtyduty.app.progress.WeekRules.MemberState;
import com.dirtyduty.app.progress.WeekRules.RankEntry;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Closes household weeks: member outcomes, streaks and shields, the house streak, the weekly
 * ranking and the CLEAN_WEEK bonus. Each household week is closed once, in order, in its own
 * transaction with the household row locked first. Covers every household whatever {@code
 * progress_enabled} says; the first run for a household closes its whole history.
 */
@Service
public class WeekCloseService {
  private static final Logger log = LoggerFactory.getLogger(WeekCloseService.class);

  static final String CLEAN_WEEK = "CLEAN_WEEK";
  static final String WEEKLY_RESULT = "WEEKLY_RESULT";

  /** Why closing one week stopped. */
  public enum Close {
    CLOSED,
    ALREADY_CLOSED,
    OUT_OF_ORDER,
    NOT_DUE,
    HOUSEHOLD_GONE
  }

  private final JdbcTemplate jdbc;
  private final ProgressScoringService scoringService;
  private final WeekSnapshotReader weekSnapshots;
  private final TransactionTemplate newTransaction;
  private final Clock clock;

  public WeekCloseService(
      JdbcTemplate jdbc,
      ProgressScoringService scoringService,
      WeekSnapshotReader weekSnapshots,
      PlatformTransactionManager transactionManager,
      Clock clock) {
    this.jdbc = jdbc;
    this.scoringService = scoringService;
    this.weekSnapshots = weekSnapshots;
    this.newTransaction = new TransactionTemplate(transactionManager);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.clock = clock;
  }

  /** Closes due weeks for every household, at most {@code maxWeeks} in all. Returns the count. */
  public int closeDueWeeks(int maxWeeks) {
    List<UUID> householdIds =
        jdbc.queryForList("SELECT id FROM households ORDER BY id", UUID.class);
    int closed = 0;
    for (UUID householdId : householdIds) {
      if (closed >= maxWeeks) {
        break;
      }
      try {
        closed += closeDueWeeks(householdId, maxWeeks - closed);
      } catch (RuntimeException exception) {
        // Only ids and the exception type at WARN; the next run retries from the same week.
        log.warn(
            "Weekly close failed for household {}: {}",
            householdId,
            exception.getClass().getSimpleName());
        log.debug("Weekly close failure for household {}", householdId, exception);
      }
    }
    return closed;
  }

  /**
   * Closes every due week of one household, oldest first, at most {@code maxWeeks}: from the week
   * after the last closed one (or, the first time, the week of its earliest counted chore) up to
   * the latest week whose close has passed. Returns how many it closed.
   */
  public int closeDueWeeks(UUID householdId, int maxWeeks) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            """
                SELECT h.timezone, p.last_closed_week FROM households h
                LEFT JOIN household_progress p ON p.household_id=h.id
                WHERE h.id=?
                """,
            householdId);
    if (rows.isEmpty()) {
      return 0;
    }
    ZoneId zone = ProgressScoringService.zone((String) rows.getFirst().get("timezone"));
    LocalDate lastClosed = localDate(rows.getFirst().get("last_closed_week"));
    LocalDate next =
        lastClosed != null ? lastClosed.plusWeeks(1) : firstWeekWithChores(householdId, zone);
    if (next == null) {
      return 0;
    }
    LocalDate latest = ProgressWeeks.latestClosedWeek(clock.instant(), zone);
    if (next.isAfter(latest)) {
      return 0;
    }
    scoreBacklog(householdId, ProgressWeeks.closesAt(latest, zone));
    int closed = 0;
    while (closed < maxWeeks && !next.isAfter(latest)) {
      LocalDate week = next;
      Close result = newTransaction.execute(status -> closeWeek(householdId, week));
      if (result != Close.CLOSED) {
        break;
      }
      closed++;
      next = next.plusWeeks(1);
    }
    return closed;
  }

  /**
   * Closes one household week, in the caller's transaction. Locks the household row first, scores
   * any completions not yet scored (so the ranking is complete), then records the week once: a
   * second call finds the household_weeks row and changes nothing.
   */
  Close closeWeek(UUID householdId, LocalDate weekStart) {
    List<String> zones =
        jdbc.queryForList(
            "SELECT timezone FROM households WHERE id=? FOR UPDATE", String.class, householdId);
    if (zones.isEmpty()) {
      return Close.HOUSEHOLD_GONE;
    }
    ZoneId zone = ProgressScoringService.zone(zones.getFirst());
    Map<String, Object> house = houseState(householdId);
    LocalDate lastClosed = house == null ? null : localDate(house.get("last_closed_week"));
    if (lastClosed != null && !weekStart.equals(lastClosed.plusWeeks(1))) {
      return weekStart.isAfter(lastClosed) ? Close.OUT_OF_ORDER : Close.ALREADY_CLOSED;
    }

    Instant closesAt = ProgressWeeks.closesAt(weekStart, zone);
    if (closesAt.isAfter(clock.instant())) {
      return Close.NOT_DUE;
    }
    // Stragglers only: the backlog was scored before this transaction (see scoreBacklog).
    for (UUID completionId : unscored(householdId, closesAt)) {
      scoringService.scoreCompletion(completionId);
    }
    // Clutch Saves on this week's completions that were scored before Clutch Save existed, so the
    // ranking is final when the week is stored (a closed week never gains one later).
    for (UUID completionId :
        jdbc.queryForList(
            """
                SELECT c.id FROM chore_completions c
                JOIN chore_assignments a ON a.id=c.assignment_id
                WHERE c.household_id=? AND a.due_at >= ? AND a.due_at < ?
                  AND c.completed_at > a.due_at AND c.completed_at >= ? AND c.completed_at < ?
                  AND NOT EXISTS (SELECT 1 FROM chore_assignment_assignees aa
                                  WHERE aa.assignment_id=a.id
                                    AND aa.user_id=c.completed_by_user_id)
                  AND NOT EXISTS (SELECT 1 FROM progress_events e
                                  WHERE e.source_type='CHORE_COMPLETION' AND e.source_id=c.id
                                    AND e.event_type='CLUTCH_SAVE')
                """,
            UUID.class,
            householdId,
            utc(ProgressWeeks.opensAt(weekStart, zone)),
            utc(ProgressWeeks.opensAt(weekStart.plusWeeks(1), zone)),
            utc(ProgressWeeks.clutchOpensAt(weekStart, zone)),
            utc(closesAt))) {
      scoringService.scoreClutchSave(completionId);
    }

    WeekSnapshotReader.Snapshot week = weekSnapshots.read(householdId, zone, weekStart, closesAt);
    HouseState houseBefore =
        house == null
            ? HouseState.start()
            : new HouseState(
                number(house.get("house_streak")),
                number(house.get("best_house_streak")),
                number(house.get("house_shields")),
                number(house.get("perfect_weeks")));
    HouseClose houseClose =
        WeekRules.closeHouse(houseBefore, week.houseDue(), week.houseDone(), week.houseOnTime());

    int inserted =
        jdbc.update(
            """
                INSERT INTO household_weeks
                    (household_id, week_start, closes_at, due_count, done_count, on_time_count,
                     completion_rate, perfect, outcome, house_streak_after, active_members)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (household_id, week_start) DO NOTHING
                """,
            householdId,
            weekStart,
            utc(closesAt),
            week.houseDue(),
            week.houseDone(),
            week.houseOnTime(),
            WeekRules.rate(week.houseDone(), week.houseDue()),
            houseClose.perfect(),
            houseClose.outcome().name(),
            houseClose.after().streak(),
            week.members().size());
    if (inserted == 0) {
      return Close.ALREADY_CLOSED;
    }

    Map<UUID, MemberState> before = memberStates(householdId);
    List<RankEntry> ranking =
        WeekRules.rank(
            week.members().stream()
                .map(
                    member ->
                        new RankEntry(
                            member.userId(),
                            member.points(),
                            WeekRules.rate(member.onTime(), member.done())))
                .toList());
    Map<UUID, Integer> ranks = new HashMap<>();
    for (int i = 0; i < ranking.size(); i++) {
      ranks.put(ranking.get(i).userId(), i + 1);
    }

    for (WeekSnapshotReader.MemberWeek member : week.members()) {
      MemberClose close =
          WeekRules.closeMember(
              before.getOrDefault(member.userId(), MemberState.start()),
              member.counted(),
              member.unfinished(),
              weekStart);
      MemberState after = close.after();
      UUID resultId =
          jdbc.queryForObject(
              """
                  INSERT INTO weekly_results
                      (household_id, user_id, week_start, counted, done, on_time, unfinished,
                       outcome, points, rank, completion_rate, on_time_rate, points_per_due,
                       streak_after, shields_after)
                  VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                  RETURNING id
                  """,
              UUID.class,
              householdId,
              member.userId(),
              weekStart,
              member.counted(),
              member.done(),
              member.onTime(),
              member.unfinished(),
              close.outcome().name(),
              Math.toIntExact(member.points()),
              ranks.get(member.userId()),
              WeekRules.rate(member.done(), member.counted()),
              WeekRules.rate(member.onTime(), member.done()),
              member.counted() == 0
                  ? null
                  : BigDecimal.valueOf(member.points())
                      .divide(BigDecimal.valueOf(member.counted()), 2, RoundingMode.HALF_UP),
              after.currentStreak(),
              after.shields());
      jdbc.update(
          """
              INSERT INTO member_progress
                  (household_id, user_id, current_streak, best_streak, shields, shield_progress,
                   broken_week, updated_at)
              VALUES (?, ?, ?, ?, ?, ?, ?, NOW())
              ON CONFLICT (household_id, user_id) DO UPDATE SET
                  current_streak=EXCLUDED.current_streak, best_streak=EXCLUDED.best_streak,
                  shields=EXCLUDED.shields, shield_progress=EXCLUDED.shield_progress,
                  broken_week=EXCLUDED.broken_week, updated_at=NOW()
              """,
          householdId,
          member.userId(),
          after.currentStreak(),
          after.bestStreak(),
          after.shields(),
          after.shieldProgress(),
          after.brokenWeek());
      if (close.outcome() == WeekRules.MemberOutcome.CLEAN) {
        jdbc.update(
            """
                INSERT INTO progress_events
                    (household_id, user_id, event_type, points, source_type, source_id,
                     occurred_at, week_start, details)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, jsonb_build_object('weekStart', ?::text))
                ON CONFLICT (source_type, source_id, event_type, user_id) DO NOTHING
                """,
            householdId,
            member.userId(),
            CLEAN_WEEK,
            WeekRules.CLEAN_WEEK_POINTS,
            WEEKLY_RESULT,
            resultId,
            utc(closesAt),
            weekStart,
            weekStart.toString());
      }
    }

    HouseState after = houseClose.after();
    jdbc.update(
        """
            INSERT INTO household_progress
                (household_id, house_streak, best_house_streak, house_shields, perfect_weeks,
                 last_closed_week, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, NOW())
            ON CONFLICT (household_id) DO UPDATE SET
                house_streak=EXCLUDED.house_streak, best_house_streak=EXCLUDED.best_house_streak,
                house_shields=EXCLUDED.house_shields, perfect_weeks=EXCLUDED.perfect_weeks,
                last_closed_week=EXCLUDED.last_closed_week, updated_at=NOW()
            """,
        householdId,
        after.streak(),
        after.bestStreak(),
        after.shields(),
        after.perfectWeeks(),
        weekStart);
    return Close.CLOSED;
  }

  /**
   * Scores the household's unscored completions before {@code before}, one short transaction each
   * and without the household FOR UPDATE, so a first close (or a backlog the reconciler hasn't
   * reached) never holds the household row while it works through history. A completion that fails
   * is left for the reconciler; the close scores any straggler itself.
   */
  private void scoreBacklog(UUID householdId, Instant before) {
    for (UUID completionId : unscored(householdId, before)) {
      try {
        newTransaction.execute(status -> scoringService.scoreCompletion(completionId));
      } catch (RuntimeException exception) {
        log.warn(
            "Weekly close could not score completion {}: {}",
            completionId,
            exception.getClass().getSimpleName());
        log.debug("Weekly close scoring failure for completion {}", completionId, exception);
      }
    }
  }

  private List<UUID> unscored(UUID householdId, Instant before) {
    return jdbc.queryForList(
        """
            SELECT c.id FROM chore_completions c
            WHERE c.household_id=? AND c.completed_at < ?
              AND NOT EXISTS (SELECT 1 FROM progress_events e
                              WHERE e.source_type='CHORE_COMPLETION' AND e.source_id=c.id
                                AND e.event_type='CHORE_COMPLETED')
            ORDER BY c.completed_at, c.id
            """,
        UUID.class,
        householdId,
        utc(before));
  }

  /**
   * The week of the household's earliest counted-kind chore (not skipped or cancelled, not a
   * deadline-free When-needed copy), or null when it has none.
   */
  private LocalDate firstWeekWithChores(UUID householdId, ZoneId zone) {
    Map<String, Object> earliest =
        jdbc.queryForMap(
            """
                SELECT MIN(a.due_at) AS first_due_at,
                       MIN(a.scheduled_for) FILTER (WHERE a.due_at IS NULL) AS first_day
                FROM chore_assignments a
                WHERE a.household_id=? AND a.status NOT IN ('SKIPPED', 'CANCELLED')
                  AND NOT (a.kind_snapshot='AS_NEEDED' AND a.due_at IS NULL)
                """,
            householdId);
    LocalDate first = localDate(earliest.get("first_day"));
    Object firstDueAt = earliest.get("first_due_at");
    if (firstDueAt != null) {
      LocalDate dueDay = toInstant(firstDueAt).atZone(zone).toLocalDate();
      first = first == null || dueDay.isBefore(first) ? dueDay : first;
    }
    return first == null ? null : ProgressWeeks.mondayOf(first);
  }

  private Map<String, Object> houseState(UUID householdId) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            """
                SELECT house_streak, best_house_streak, house_shields, perfect_weeks,
                       last_closed_week
                FROM household_progress WHERE household_id=?
                """,
            householdId);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private Map<UUID, MemberState> memberStates(UUID householdId) {
    Map<UUID, MemberState> states = new HashMap<>();
    jdbc.query(
        """
            SELECT user_id, current_streak, best_streak, shields, shield_progress, broken_week
            FROM member_progress WHERE household_id=?
            """,
        rs -> {
          states.put(
              rs.getObject("user_id", UUID.class),
              new MemberState(
                  rs.getInt("current_streak"),
                  rs.getInt("best_streak"),
                  rs.getInt("shields"),
                  rs.getInt("shield_progress"),
                  rs.getObject("broken_week", LocalDate.class)));
        },
        householdId);
    return states;
  }

  private static int number(Object value) {
    return ((Number) value).intValue();
  }

  private static LocalDate localDate(Object value) {
    if (value == null) {
      return null;
    }
    return value instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate) value;
  }

  private static Instant toInstant(Object value) {
    if (value instanceof OffsetDateTime offset) {
      return offset.toInstant();
    }
    return ((java.sql.Timestamp) value).toInstant();
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
