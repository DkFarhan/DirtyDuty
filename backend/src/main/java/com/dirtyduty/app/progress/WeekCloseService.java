package com.dirtyduty.app.progress;

import com.dirtyduty.app.ops.OpsSignals;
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
import org.springframework.beans.factory.annotation.Value;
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

  /**
   * Completions whose points can land in the week being closed or an earlier one ({@link
   * ProgressWeeks#scoringWeek}): chores due in or before it, and anything else done before the week
   * closes. Parameters: next week's opening instant, the week's Sunday, the week's close.
   */
  private static final String MAY_SCORE_INTO_WEEK =
      """
      ((a.due_at IS NOT NULL AND a.due_at < ?)
       OR (a.due_at IS NULL AND a.scheduled_for <= ?)
       OR c.completed_at < ?)
      """;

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
  private final QuestService questService;
  private final TransactionTemplate newTransaction;
  private final Clock clock;
  private final int maxScoring;

  public WeekCloseService(
      JdbcTemplate jdbc,
      ProgressScoringService scoringService,
      WeekSnapshotReader weekSnapshots,
      QuestService questService,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.progress.week-close.max-scoring:2000}") int maxScoring) {
    this.jdbc = jdbc;
    this.scoringService = scoringService;
    this.weekSnapshots = weekSnapshots;
    this.questService = questService;
    this.newTransaction = new TransactionTemplate(transactionManager);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.clock = clock;
    this.maxScoring = Math.max(1, maxScoring);
  }

  /**
   * One run's limits, shared by every household in it, and what the run got done. Weeks are counted
   * as each one commits, so a household that fails later still uses up what it closed.
   */
  public static final class Budget {
    private int weeksLeft;
    private int scoringLeft;
    private int closed;
    private int scoringAttempts;
    private final java.util.Set<String> attempted = new java.util.HashSet<>();

    public Budget(int maxWeeks, int maxScoring) {
      this.weeksLeft = maxWeeks;
      this.scoringLeft = maxScoring;
    }

    public int closed() {
      return closed;
    }

    public int scoringAttempts() {
      return scoringAttempts;
    }

    boolean spent() {
      return weeksLeft <= 0 || scoringLeft <= 0;
    }

    /**
     * Whether closes are left, whatever the scoring budget says: the monthly close can still close
     * a month past its scoring grace with no scoring left.
     */
    boolean closesLeft() {
      return weeksLeft > 0;
    }

    /**
     * Whether this completion was already attempted in this run (a failure isn't retried, or
     * charged, again for each later week).
     */
    boolean attempted(UUID completionId, String action) {
      return attempted.contains(completionId + action);
    }

    /** Takes one scoring attempt, or returns false when none are left. */
    boolean takeScoring(UUID completionId, String action) {
      if (scoringLeft <= 0) {
        return false;
      }
      scoringLeft--;
      scoringAttempts++;
      attempted.add(completionId + action);
      return true;
    }

    void weekClosed() {
      weeksLeft--;
      closed++;
    }
  }

  /**
   * Closes due weeks for every household, at most {@code maxWeeks} weeks and {@code max-scoring}
   * scoring attempts in all. Returns how many weeks it closed.
   */
  public int closeDueWeeks(int maxWeeks) {
    Budget budget = new Budget(maxWeeks, maxScoring);
    List<UUID> householdIds =
        jdbc.queryForList("SELECT id FROM households ORDER BY id", UUID.class);
    for (UUID householdId : householdIds) {
      if (budget.spent()) {
        break;
      }
      try {
        closeDueWeeks(householdId, budget);
      } catch (RuntimeException exception) {
        // Only ids and the exception type at WARN; the next run retries from the same week.
        log.warn(
            "Weekly close failed for household {}: {}",
            householdId,
            exception.getClass().getSimpleName());
        log.debug("Weekly close failure for household {}", householdId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
      }
    }
    return budget.closed();
  }

  /** {@link #closeDueWeeks(UUID, Budget)} with a fresh budget; returns the weeks closed. */
  public int closeDueWeeks(UUID householdId, int maxWeeks) {
    Budget budget = new Budget(maxWeeks, maxScoring);
    closeDueWeeks(householdId, budget);
    return budget.closed();
  }

  /**
   * Closes the due weeks of one household, oldest first, within {@code budget}: from the week after
   * the last closed one (or, the first time, {@link #firstWeekWithChores}) up to the latest week
   * whose close has passed.
   *
   * <p>Before each week it scores, in short separate transactions, the completions that week can
   * depend on: unscored completions that may land in it or earlier (see {@link
   * #MAY_SCORE_INTO_WEEK}), then the week's Clutch Save candidates. A failure is logged and skipped
   * and not retried again in the same run. If the scoring budget runs out first, the week is left
   * for the next run rather than closed with scoring not yet attempted.
   */
  public void closeDueWeeks(UUID householdId, Budget budget) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            """
                SELECT h.timezone, p.last_closed_week FROM households h
                LEFT JOIN household_progress p ON p.household_id=h.id
                WHERE h.id=?
                """,
            householdId);
    if (rows.isEmpty()) {
      return;
    }
    ZoneId zone = ProgressScoringService.zone((String) rows.getFirst().get("timezone"));
    LocalDate lastClosed = localDate(rows.getFirst().get("last_closed_week"));
    LocalDate next =
        lastClosed != null ? lastClosed.plusWeeks(1) : firstWeekWithChores(householdId, zone);
    if (next == null) {
      return;
    }
    LocalDate latest = ProgressWeeks.latestClosedWeek(clock.instant(), zone);
    while (!budget.spent() && !next.isAfter(latest)) {
      LocalDate week = next;
      if (!scoreBeforeClose(householdId, zone, week, budget)) {
        return;
      }
      Close result = newTransaction.execute(status -> closeWeek(householdId, week));
      if (result != Close.CLOSED) {
        return;
      }
      budget.weekClosed();
      afterClose(householdId, week);
      next = next.plusWeeks(1);
    }
  }

  /**
   * Quests after a committed close: the week's unfinished ones expire, and the new week's are
   * generated. Its own transactions, outside the household lock; a failure is logged and never
   * holds up the close (reads settle and generate lazily too).
   */
  private void afterClose(UUID householdId, LocalDate week) {
    try {
      questService.afterWeekClosed(householdId, week);
    } catch (RuntimeException exception) {
      log.warn(
          "Quests after the close of {} failed for household {}: {}",
          week,
          householdId,
          exception.getClass().getSimpleName());
      log.debug("Quests after-close failure for household {}", householdId, exception);
      OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
    }
  }

  /**
   * Scores what closing {@code weekStart} can depend on, one short transaction per completion and
   * never under the household FOR UPDATE. Returns false when the budget ran out before every
   * completion was attempted.
   */
  private boolean scoreBeforeClose(
      UUID householdId, ZoneId zone, LocalDate weekStart, Budget budget) {
    Instant closesAt = ProgressWeeks.closesAt(weekStart, zone);
    List<UUID> backlog =
        jdbc.queryForList(
            """
                SELECT c.id FROM chore_completions c
                JOIN chore_assignments a ON a.id=c.assignment_id
                WHERE c.household_id=? AND c.completed_at < ?
                  AND """
                + MAY_SCORE_INTO_WEEK
                + """
                  AND """
                + ProgressScoringService.UNSCORED
                + """
                ORDER BY c.completed_at, c.id
                """,
            UUID.class,
            householdId,
            utc(closesAt),
            utc(ProgressWeeks.opensAt(weekStart.plusWeeks(1), zone)),
            weekStart.plusDays(6),
            utc(closesAt));
    if (!attempt(backlog, budget, scoringService::scoreCompletion, "score")) {
      return false;
    }
    // Clutch Saves on this week's completions that were scored before Clutch Save existed (or whose
    // evaluation failed), so the ranking is final when the week is stored.
    List<UUID> clutch =
        jdbc.queryForList(
            """
                SELECT c.id FROM chore_completions c
                JOIN chore_assignments a ON a.id=c.assignment_id
                WHERE c.household_id=? AND %1$s >= ? AND %1$s < ?
                  AND c.completed_at > %1$s AND c.completed_at >= ? AND c.completed_at < ?
                  AND """
                    .formatted(OccurrenceCredits.DUE_AT)
                + ProgressScoringService.CREDITS_A_HELPER
                + """
                  AND EXISTS (SELECT 1 FROM progress_events e
                              WHERE e.source_type='CHORE_COMPLETION' AND e.source_id=c.id
                                AND e.event_type='CHORE_COMPLETED')
                  AND NOT EXISTS (SELECT 1 FROM progress_events e
                                  WHERE e.source_type='CHORE_COMPLETION' AND e.source_id=c.id
                                    AND e.event_type='CLUTCH_SAVE')
                  AND NOT EXISTS (SELECT 1 FROM progress_clutch_evaluations ev
                                  WHERE ev.completion_id=c.id)
                ORDER BY c.completed_at, c.id
                """,
            UUID.class,
            householdId,
            utc(ProgressWeeks.opensAt(weekStart, zone)),
            utc(ProgressWeeks.opensAt(weekStart.plusWeeks(1), zone)),
            utc(ProgressWeeks.clutchOpensAt(weekStart, zone)),
            utc(closesAt));
    return attempt(clutch, budget, scoringService::scoreClutchSave, "evaluate Clutch Save for");
  }

  /** One short transaction per completion; failures are logged and skipped. */
  private boolean attempt(
      List<UUID> completionIds,
      Budget budget,
      java.util.function.Function<UUID, Boolean> scorer,
      String action) {
    for (UUID completionId : completionIds) {
      if (budget.attempted(completionId, action)) {
        continue;
      }
      if (!budget.takeScoring(completionId, action)) {
        return false;
      }
      try {
        newTransaction.execute(status -> scorer.apply(completionId));
      } catch (RuntimeException exception) {
        log.warn(
            "Weekly close could not {} completion {}: {}",
            action,
            completionId,
            exception.getClass().getSimpleName());
        log.debug("Weekly close scoring failure for completion {}", completionId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
      }
    }
    return true;
  }

  /**
   * Closes one household week, in the caller's transaction. Locks the household row first, then
   * records the week once: a second call finds the household_weeks row and changes nothing. Does no
   * scoring (see {@link #closeDueWeeks(UUID, Budget)}).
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
    // No scoring here: it all happened before this transaction (scoreBeforeClose), so a completion
    // that can't be scored never blocks the close. Streaks and house numbers read completions
    // directly; an unscored one only leaves out its ranking points until it is scored (scoring
    // into a closed week brings its stored points and ranking up to date), so say so and carry on.
    for (UUID completionId :
        jdbc.queryForList(
            """
                SELECT c.id FROM chore_completions c
                JOIN chore_assignments a ON a.id=c.assignment_id
                WHERE c.household_id=? AND c.completed_at < ?
                  AND """
                + MAY_SCORE_INTO_WEEK
                + """
                  AND """
                + ProgressScoringService.UNSCORED
                + """
                """,
            UUID.class,
            householdId,
            utc(closesAt),
            utc(ProgressWeeks.opensAt(weekStart.plusWeeks(1), zone)),
            weekStart.plusDays(6),
            utc(closesAt))) {
      log.warn(
          "Weekly close of {} for household {} without points for unscored completion {}",
          weekStart,
          householdId,
          completionId);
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
    Map<UUID, MemberState> before = memberStates(householdId);
    // In a solo home the house orb follows the one member's own streak.
    HouseClose houseClose =
        week.members().size() == 1
            ? WeekRules.closeSoloHouse(
                houseBefore,
                WeekRules.closeMember(
                    before.getOrDefault(week.members().getFirst().userId(), MemberState.start()),
                    week.members().getFirst().counted(),
                    week.members().getFirst().unfinished(),
                    weekStart),
                week.houseDue(),
                week.houseDone(),
                week.houseOnTime())
            : WeekRules.closeHouse(
                houseBefore, week.houseDue(), week.houseDone(), week.houseOnTime());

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
   * The first week to close: the earliest of the week of the household's earliest counted-kind
   * chore (not skipped or cancelled, not a deadline-free When-needed copy), the week its earliest
   * When-needed job was done and the earliest week that has points. Null when it has none of them.
   */
  LocalDate firstWeekWithChores(UUID householdId, ZoneId zone) {
    LocalDate first = firstChoreDay(householdId, zone);
    LocalDate week = first == null ? null : ProgressWeeks.mondayOf(first);
    OffsetDateTime firstJobDone =
        jdbc.queryForObject(
            """
                SELECT MIN(c.completed_at) FROM chore_completions c
                JOIN chore_assignments a ON a.id=c.assignment_id
                WHERE c.household_id=? AND a.kind_snapshot='AS_NEEDED'
                """,
            OffsetDateTime.class,
            householdId);
    if (firstJobDone != null) {
      week =
          earlier(week, ProgressWeeks.mondayOf(firstJobDone.atZoneSameInstant(zone).toLocalDate()));
    }
    return earlier(
        week,
        jdbc.queryForObject(
            "SELECT MIN(week_start) FROM progress_events WHERE household_id=?",
            LocalDate.class,
            householdId));
  }

  private static LocalDate earlier(LocalDate a, LocalDate b) {
    return a == null || (b != null && b.isBefore(a)) ? b : a;
  }

  /**
   * The local due date of the household's earliest counted-kind chore, or null when it has none.
   * The monthly close starts from the same day.
   */
  LocalDate firstChoreDay(UUID householdId, ZoneId zone) {
    Map<String, Object> earliest =
        jdbc.queryForMap(
            """
                SELECT MIN(%s) AS first_due_at,
                       MIN(a.scheduled_for) FILTER (WHERE a.due_at IS NULL) AS first_day
                FROM chore_assignments a
                WHERE a.household_id=? AND a.status NOT IN ('SKIPPED', 'CANCELLED')
                  AND NOT (a.kind_snapshot='AS_NEEDED' AND a.due_at IS NULL)
                """
                .formatted(OccurrenceCredits.DUE_AT),
            householdId);
    LocalDate first = localDate(earliest.get("first_day"));
    Object firstDueAt = earliest.get("first_due_at");
    if (firstDueAt != null) {
      LocalDate dueDay = toInstant(firstDueAt).atZone(zone).toLocalDate();
      first = first == null || dueDay.isBefore(first) ? dueDay : first;
    }
    return first;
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
