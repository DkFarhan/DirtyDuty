package com.dirtyduty.app.progress;

import com.dirtyduty.app.ops.OpsSignals;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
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
 * Closes household months: the Wall of Fame awards, the Wall of Shame result and, after each close
 * commits, the monthly-wall medals. Each household month is closed once, in order, in its own
 * transaction with the household row locked first (the weekly close's order). Covers every
 * household whatever {@code progress_enabled} says; the first run for a household closes its whole
 * history, from the month of its earliest counted work.
 *
 * <p>It runs after the weekly close in the same scheduler run (see {@link WeekCloseScheduler}) and
 * waits for every week that closes by the month's close, so the month's points and Clutch Saves are
 * final when it is stored.
 */
@Service
public class MonthCloseService {
  private static final Logger log = LoggerFactory.getLogger(MonthCloseService.class);

  /** How long past its close a month waits for completions that failed to score. */
  static final java.time.Duration SCORING_GRACE = java.time.Duration.ofDays(1);

  /** Why closing one month stopped. */
  public enum Close {
    CLOSED,
    ALREADY_CLOSED,
    OUT_OF_ORDER,
    NOT_DUE,
    HOUSEHOLD_GONE
  }

  /** What closing one month did: the result and the fame winners whose medals may change. */
  record Result(Close close, List<UUID> winners) {}

  private final JdbcTemplate jdbc;
  private final WeekCloseService weekCloseService;
  private final ProgressScoringService scoringService;
  private final MonthSnapshotReader monthSnapshots;
  private final BadgeService badgeService;
  private final TransactionTemplate newTransaction;
  private final Clock clock;
  private final int maxScoring;

  public MonthCloseService(
      JdbcTemplate jdbc,
      WeekCloseService weekCloseService,
      ProgressScoringService scoringService,
      MonthSnapshotReader monthSnapshots,
      BadgeService badgeService,
      PlatformTransactionManager transactionManager,
      Clock clock,
      @Value("${app.progress.week-close.max-scoring:2000}") int maxScoring) {
    this.jdbc = jdbc;
    this.weekCloseService = weekCloseService;
    this.scoringService = scoringService;
    this.monthSnapshots = monthSnapshots;
    this.badgeService = badgeService;
    this.newTransaction = new TransactionTemplate(transactionManager);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    this.clock = clock;
    this.maxScoring = Math.max(1, maxScoring);
  }

  /**
   * Closes due months for every household, at most {@code maxMonths} months and {@code max-scoring}
   * scoring attempts in all. A failure for one household is logged and the run goes on with the
   * next; the next run retries from the same month. Returns how many months it closed.
   */
  public int closeDueMonths(int maxMonths) {
    WeekCloseService.Budget budget = new WeekCloseService.Budget(maxMonths, maxScoring);
    List<UUID> householdIds =
        jdbc.queryForList("SELECT id FROM households ORDER BY id", UUID.class);
    for (UUID householdId : householdIds) {
      // Not spent(): with no scoring left, months past their grace can still close.
      if (!budget.closesLeft()) {
        break;
      }
      try {
        closeDueMonths(householdId, budget);
      } catch (RuntimeException exception) {
        // Only ids and the exception type at WARN.
        log.warn(
            "Monthly close failed for household {}: {}",
            householdId,
            exception.getClass().getSimpleName());
        log.debug("Monthly close failure for household {}", householdId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
      }
    }
    return budget.closed();
  }

  /** {@link #closeDueMonths(UUID, WeekCloseService.Budget)} with a fresh budget. */
  public int closeDueMonths(UUID householdId, int maxMonths) {
    WeekCloseService.Budget budget = new WeekCloseService.Budget(maxMonths, maxScoring);
    closeDueMonths(householdId, budget);
    return budget.closed();
  }

  /**
   * Closes the due months of one household, oldest first, within {@code budget}: from the month
   * after the last closed one (or, the first time, the month of its earliest counted work, {@link
   * #firstCountedDay}) up to the latest month whose close has passed. Stops at a month whose weeks
   * aren't all closed yet. The medals of every winner are synced afterwards, once each, even if a
   * later month failed.
   */
  public void closeDueMonths(UUID householdId, WeekCloseService.Budget budget) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            """
                SELECT h.timezone,
                       (SELECT MAX(m.month) FROM household_months m
                        WHERE m.household_id=h.id) AS last_closed
                FROM households h WHERE h.id=?
                """,
            householdId);
    if (rows.isEmpty()) {
      return;
    }
    ZoneId zone = ProgressScoringService.zone((String) rows.getFirst().get("timezone"));
    LocalDate lastClosed = localDate(rows.getFirst().get("last_closed"));
    LocalDate latest = MonthRules.latestClosedMonth(clock.instant(), zone);
    if (lastClosed != null && lastClosed.plusMonths(1).isAfter(latest)) {
      return; // nothing due: the usual case, without the earliest-chore query
    }
    LocalDate firstDay = firstCountedDay(householdId, zone);
    LocalDate next =
        lastClosed != null
            ? lastClosed.plusMonths(1)
            : firstDay == null ? null : MonthRules.monthOf(firstDay);
    if (next == null) {
      return;
    }
    // Sorted: syncs take the users' badge keys in the same order whoever runs them.
    TreeSet<UUID> winners = new TreeSet<>();
    try {
      while (budget.closesLeft() && !next.isAfter(latest)) {
        LocalDate month = next;
        if (!weeksClosedThrough(householdId, zone, month, firstDay)) {
          return;
        }
        if (!scoreBeforeClose(householdId, zone, month, budget)) {
          return;
        }
        Result result = newTransaction.execute(status -> closeMonth(householdId, month));
        if (result == null || result.close() != Close.CLOSED) {
          return;
        }
        budget.weekClosed();
        winners.addAll(result.winners());
        next = next.plusMonths(1);
      }
    } finally {
      // After the closes have committed, each in its own transaction, never under the household
      // lock. A failure is logged; the moments request and the reconciler award it later.
      winners.forEach(badgeService::syncQuietly);
    }
  }

  /**
   * The local day of the household's earliest counted work: its earliest counted-kind chore ({@link
   * WeekCloseService#firstChoreDay}) or, when earlier, its earliest completed deadline-free
   * When-needed copy, dated as the month reader dates it (its {@code scheduled_for}, the day it was
   * done). Unfinished copies don't count. Null when it has neither.
   */
  private LocalDate firstCountedDay(UUID householdId, ZoneId zone) {
    LocalDate first = weekCloseService.firstChoreDay(householdId, zone);
    // The day the month reader dates a done copy on: its scheduled_for, rewritten to the day it
    // was done.
    LocalDate firstCopyDay =
        jdbc.queryForObject(
            """
                SELECT MIN(a.scheduled_for) FROM chore_assignments a
                WHERE a.household_id=? AND a.status NOT IN ('SKIPPED', 'CANCELLED')
                  AND a.kind_snapshot='AS_NEEDED' AND a.due_at IS NULL
                  AND EXISTS (SELECT 1 FROM chore_completions c WHERE c.assignment_id=a.id)
                """,
            LocalDate.class,
            householdId);
    if (firstCopyDay != null && (first == null || firstCopyDay.isBefore(first))) {
      first = firstCopyDay;
    }
    return first;
  }

  /**
   * Whether every week that closes at or before the month's close has closed, so the month's Clutch
   * Saves and scoring are final (the weekly close evaluates them before storing a week).
   */
  private boolean weeksClosedThrough(
      UUID householdId, ZoneId zone, LocalDate month, LocalDate firstChoreDay) {
    LocalDate needed = ProgressWeeks.latestClosedWeek(MonthRules.closesAt(month, zone), zone);
    if (firstChoreDay != null && ProgressWeeks.mondayOf(firstChoreDay).isAfter(needed)) {
      return true; // no week of this household closes by then
    }
    List<LocalDate> closed =
        jdbc.queryForList(
            "SELECT last_closed_week FROM household_progress WHERE household_id=?",
            LocalDate.class,
            householdId);
    return !closed.isEmpty() && closed.getFirst() != null && !closed.getFirst().isBefore(needed);
  }

  /**
   * Scores, one short transaction each and never under the household lock, the month's completions
   * not yet in the ledger (the completion listener or the reconciler normally has). Before the
   * month is {@link #SCORING_GRACE} past its close, returns false when the budget ran out first or
   * a completion still isn't scored (a failure is logged): the month waits for the next run rather
   * than freezing awards without those points. After the grace it always returns true, budget or
   * not, so completions that can't be scored never hold a month back for good.
   */
  private boolean scoreBeforeClose(
      UUID householdId, ZoneId zone, LocalDate month, WeekCloseService.Budget budget) {
    List<UUID> backlog =
        jdbc.queryForList(
            """
                SELECT c.id FROM chore_completions c
                WHERE c.household_id=? AND c.completed_at >= ? AND c.completed_at < ?
                  AND """
                + ProgressScoringService.UNSCORED
                + """
                ORDER BY c.completed_at, c.id
                """,
            UUID.class,
            householdId,
            utc(MonthRules.opensAt(month, zone)),
            utc(MonthRules.opensAt(month.plusMonths(1), zone)));
    // Past the grace the month closes with whatever is scored: scoring is still tried while budget
    // lasts, but neither the attempts nor the budget can hold it any longer.
    boolean pastGrace =
        clock.instant().isAfter(MonthRules.closesAt(month, zone).plus(SCORING_GRACE));
    for (UUID completionId : backlog) {
      if (budget.attempted(completionId, "score")) {
        continue;
      }
      if (!budget.takeScoring(completionId, "score")) {
        if (pastGrace) {
          break;
        }
        return false;
      }
      try {
        newTransaction.execute(status -> scoringService.scoreCompletion(completionId));
      } catch (RuntimeException exception) {
        log.warn(
            "Monthly close could not score completion {}: {}",
            completionId,
            exception.getClass().getSimpleName());
        log.debug("Monthly close scoring failure for completion {}", completionId, exception);
        OpsSignals.shared().failed(OpsSignals.Job.WEEK_CLOSE, exception);
      }
    }
    if (pastGrace) {
      return true;
    }
    Integer unscored =
        jdbc.queryForObject(
            """
                SELECT COUNT(*) FROM chore_completions c
                WHERE c.household_id=? AND c.completed_at >= ? AND c.completed_at < ?
                  AND """
                + ProgressScoringService.UNSCORED
                + """
                """,
            Integer.class,
            householdId,
            utc(MonthRules.opensAt(month, zone)),
            utc(MonthRules.opensAt(month.plusMonths(1), zone)));
    return unscored == null || unscored == 0;
  }

  /**
   * Closes one household month, in the caller's transaction. Locks the household row first (so the
   * Wall of Shame setting can't change while it is read), then records the month once: a second
   * call finds the household_months row and changes nothing.
   *
   * <p>The Wall of Shame counts for the month only if it is on now and wasn't changed after the
   * month's close: a month closing late (a backfill, a stuck week) never gets a shame its household
   * didn't have on when the month was due. When in doubt it is off, since shame is opt-in.
   */
  Result closeMonth(UUID householdId, LocalDate month) {
    List<Map<String, Object>> households =
        jdbc.queryForList(
            """
                SELECT timezone, wall_of_shame_enabled, wall_of_shame_changed_at
                FROM households WHERE id=? FOR UPDATE
                """,
            householdId);
    if (households.isEmpty()) {
      return new Result(Close.HOUSEHOLD_GONE, List.of());
    }
    ZoneId zone = ProgressScoringService.zone((String) households.getFirst().get("timezone"));
    Object changedAt = households.getFirst().get("wall_of_shame_changed_at");
    LocalDate lastClosed =
        jdbc.queryForObject(
            "SELECT MAX(month) FROM household_months WHERE household_id=?",
            LocalDate.class,
            householdId);
    if (lastClosed != null && !month.equals(lastClosed.plusMonths(1))) {
      return new Result(
          month.isAfter(lastClosed) ? Close.OUT_OF_ORDER : Close.ALREADY_CLOSED, List.of());
    }
    Instant closesAt = MonthRules.closesAt(month, zone);
    if (closesAt.isAfter(clock.instant())) {
      return new Result(Close.NOT_DUE, List.of());
    }
    boolean shameEnabled =
        Boolean.TRUE.equals(households.getFirst().get("wall_of_shame_enabled"))
            && (changedAt == null || !toInstant(changedAt).isAfter(closesAt));

    List<MonthRules.MemberMonth> members = monthSnapshots.read(householdId, zone, month);
    MonthRules.Outcome outcome = MonthRules.decide(members, shameEnabled);
    int inserted =
        jdbc.update(
            """
                INSERT INTO household_months
                    (household_id, month, closes_at, members_qualified, shame_enabled_at_close)
                VALUES (?, ?, ?, ?, ?)
                ON CONFLICT (household_id, month) DO NOTHING
                """,
            householdId,
            month,
            utc(closesAt),
            outcome.qualified(),
            shameEnabled);
    if (inserted == 0) {
      return new Result(Close.ALREADY_CLOSED, List.of());
    }
    if (!outcome.awarded()) {
      return new Result(Close.CLOSED, List.of());
    }

    List<UUID> winners = new ArrayList<>();
    outcome
        .fame()
        .forEach(
            (key, winner) -> {
              insertAward(householdId, month, key, winner, null);
              winners.add(winner.userId());
            });
    if (outcome.shameDecided()) {
      if (outcome.shame() == null) {
        insertAward(householdId, month, MonthRules.WALL_OF_SHAME, null, null);
      } else {
        List<String> previous =
            jdbc.queryForList(
                """
                    SELECT joke_title_key FROM monthly_awards
                    WHERE household_id=? AND award_key='wall_of_shame' AND month < ?
                      AND joke_title_key IS NOT NULL
                    ORDER BY month DESC LIMIT 1
                    """,
                String.class,
                householdId,
                month);
        String title =
            MonthRules.jokeTitleKey(
                householdId, month, previous.isEmpty() ? null : previous.getFirst());
        insertAward(householdId, month, MonthRules.WALL_OF_SHAME, outcome.shame(), title);
      }
    }
    return new Result(Close.CLOSED, winners);
  }

  private void insertAward(
      UUID householdId,
      LocalDate month,
      String key,
      MonthRules.MemberMonth winner,
      String jokeTitleKey) {
    jdbc.update(
        """
            INSERT INTO monthly_awards
                (household_id, month, award_key, user_id, points, counted, done, on_time,
                 unfinished, helps, on_time_rate, joke_title_key)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
        householdId,
        month,
        key,
        winner == null ? null : winner.userId(),
        winner == null ? 0 : Math.toIntExact(winner.points()),
        winner == null ? 0 : winner.counted(),
        winner == null ? 0 : winner.done(),
        winner == null ? 0 : winner.onTime(),
        winner == null ? 0 : winner.unfinished(),
        winner == null ? 0 : winner.helps(),
        winner == null || winner.counted() == 0
            ? null
            : BigDecimal.valueOf(winner.onTime())
                .divide(BigDecimal.valueOf(winner.counted()), 4, RoundingMode.HALF_UP),
        jokeTitleKey);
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
