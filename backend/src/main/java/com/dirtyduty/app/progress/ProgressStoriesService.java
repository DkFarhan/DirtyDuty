package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.dto.progress.ProgressRecapResponse;
import com.dirtyduty.app.dto.progress.ProgressRecapResponse.NextOrb;
import com.dirtyduty.app.dto.progress.ProgressTrophyCaseResponse;
import com.dirtyduty.app.dto.progress.ProgressWelcomeResponse;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Progress stories: the one-time Welcome (with the medal reveal), the Monday recap and the
 * streak-at-risk dismissal. Like the moments, each is derived from a "seen" mark that only moves
 * forward, so racing requests are safe; every write here touches progress_seen, then
 * progress_badge_seen, then member_progress, the moments' lock order.
 */
@Service
public class ProgressStoriesService {
  /** Weekly result outcome as the recap names it: a missed week is a broken streak. */
  static final String BROKEN = "BROKEN";

  private final JdbcTemplate jdbc;
  private final ProgressService progressService;
  private final ProgressDetailsService detailsService;
  private final ProgressMomentsService momentsService;
  private final WeekSnapshotReader weekSnapshots;
  private final QuestService questService;
  private final TransactionTemplate readOnly;
  private final Clock clock;

  public ProgressStoriesService(
      JdbcTemplate jdbc,
      ProgressService progressService,
      ProgressDetailsService detailsService,
      ProgressMomentsService momentsService,
      WeekSnapshotReader weekSnapshots,
      QuestService questService,
      PlatformTransactionManager transactionManager,
      Clock clock) {
    this.jdbc = jdbc;
    this.progressService = progressService;
    this.detailsService = detailsService;
    this.momentsService = momentsService;
    this.weekSnapshots = weekSnapshots;
    this.questService = questService;
    this.readOnly = new TransactionTemplate(transactionManager);
    this.readOnly.setReadOnly(true);
    this.clock = clock;
  }

  // ---- Welcome -------------------------------------------------------------------------------

  /**
   * The Welcome while the user hasn't seen it. Not transactional itself: the trophy case read
   * awards the user's medals first in its own transaction (failure only logged), so the counts are
   * current, then each read below runs in its own read-only transaction.
   */
  public ProgressWelcomeResponse welcome(UUID householdId, Authentication authentication) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    if (welcomeSeen(userId)) {
      return ProgressWelcomeResponse.hidden();
    }
    // Read first: a week closing while the rest loads stays after the snapshot (a moment, a recap).
    LocalDate week = momentsService.welcomeWeek(householdId, userId, zone);
    ProgressTrophyCaseResponse trophy = detailsService.trophyCase(householdId, authentication);
    ProgressMeResponse me = progressService.me(householdId, authentication);

    // By date, with the rarest (the trophy case's centrepiece) held back for last.
    List<ProgressWelcomeResponse.RevealMedal> medals = new ArrayList<>();
    ProgressWelcomeResponse.RevealMedal rarest = null;
    for (ProgressTrophyCaseResponse.Medal medal : trophy.earned()) {
      boolean isRarest =
          trophy.centrepiece() != null && trophy.centrepiece().key().equals(medal.key());
      ProgressWelcomeResponse.RevealMedal reveal = reveal(medal, isRarest);
      if (isRarest) {
        rarest = reveal;
      } else {
        medals.add(reveal);
      }
    }
    if (rarest != null) {
      medals.add(rarest);
    }

    return new ProgressWelcomeResponse(
        true,
        new ProgressWelcomeResponse.Start(
            me.records().totalChores(),
            joinedMonth(householdId, userId, zone),
            me.level(),
            me.rank(),
            me.rankTier(),
            me.totalPoints(),
            me.thisWeek().counted(),
            me.thisWeek().done(),
            me.streak().current(),
            me.streak().currentOrb(),
            trophy.earnedCount(),
            rarest,
            me.chosenTitle()),
        medals,
        trophy.earnedCount() >= 2,
        new ProgressWelcomeResponse.Cabinet(
            trophy.earnedCount(),
            trophy.toUnlockCount(),
            trophy.closestToNext().isEmpty() ? null : trophy.closestToNext().getFirst().name()),
        week);
  }

  private static ProgressWelcomeResponse.RevealMedal reveal(
      ProgressTrophyCaseResponse.Medal medal, boolean rarest) {
    BadgeCatalog.Family family = BadgeCatalog.family(medal.key());
    return new ProgressWelcomeResponse.RevealMedal(
        medal.key(),
        medal.tier(),
        medal.name(),
        family == null ? "" : family.reasonFor(medal.tier()),
        medal.earnedAt(),
        rarest);
  }

  /**
   * Marks the Welcome seen (idempotent) and baselines the recap and the moments to what it showed
   * ({@code keys}, in the moments ack format, and the closed {@code week} it covered): see {@link
   * ProgressMomentsService#markWelcomeSeen}. No award sync here: the Welcome's GET synced, and
   * anything awarded since is a moment.
   */
  public void markWelcomeSeen(
      UUID householdId, Authentication authentication, List<String> keys, LocalDate week) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    momentsService.markWelcomeSeen(householdId, userId, keys, week);
  }

  private boolean welcomeSeen(UUID userId) {
    List<Boolean> seen =
        jdbc.queryForList(
            "SELECT welcome_seen_at IS NOT NULL FROM progress_seen WHERE user_id=?",
            Boolean.class,
            userId);
    return !seen.isEmpty() && Boolean.TRUE.equals(seen.getFirst());
  }

  private LocalDate joinedMonth(UUID householdId, UUID userId, ZoneId zone) {
    OffsetDateTime joined =
        jdbc.queryForObject(
            """
                SELECT COALESCE(joined_at, created_at) FROM household_memberships
                WHERE household_id=? AND user_id=?
                """,
            OffsetDateTime.class,
            householdId,
            userId);
    return joined == null ? null : joined.atZoneSameInstant(zone).toLocalDate().withDayOfMonth(1);
  }

  // ---- Monday recap --------------------------------------------------------------------------

  /**
   * The recap of the household's latest closed week, when the viewer has a result for it (they were
   * a member that week) and hasn't seen it. A week whose close is late shows once it closes.
   */
  public ProgressRecapResponse recap(UUID householdId, Authentication authentication) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    Instant now = clock.instant();
    LocalDate week = ProgressWeeks.latestClosedWeek(now, zone);
    List<LocalDate> seen =
        jdbc.query(
            "SELECT recap_seen_week FROM member_progress WHERE household_id=? AND user_id=?",
            (rs, row) -> rs.getObject("recap_seen_week", LocalDate.class),
            householdId,
            userId);
    LocalDate seenWeek = seen.isEmpty() ? null : seen.getFirst();
    if (seenWeek != null && !week.isAfter(seenWeek)) {
      return new ProgressRecapResponse(null);
    }
    List<Map<String, Object>> results =
        jdbc.queryForList(
            """
                SELECT r.user_id, CASE WHEN u.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=r.household_id AND fm.user_id=u.id AND fm.status='ACTIVE' OFFSET 0) THEN u.display_name ELSE 'Former member' END display_name,
                       r.counted, r.done, r.on_time, r.unfinished,
                       r.outcome, r.points, r.rank, r.on_time_rate, r.streak_after
                FROM weekly_results r JOIN users u ON u.id=r.user_id
                WHERE r.household_id=? AND r.week_start=?
                ORDER BY r.rank
                """,
            householdId,
            week);
    Map<String, Object> mine =
        results.stream().filter(row -> userId.equals(row.get("user_id"))).findFirst().orElse(null);
    if (mine == null) {
      return new ProgressRecapResponse(null);
    }
    // Last week's quests settled (a missed close hook) and the new week's generated, for the quests
    // panel and "N new quests"; each in its own transaction, failures only logged. None is open
    // around them, so this request never holds one connection while it waits for another.
    questService.settleQuietly(householdId, userId);
    questService.ensureQuietly(householdId, userId);
    return readOnly.execute(status -> recapOf(householdId, userId, zone, now, week, results, mine));
  }

  private ProgressRecapResponse recapOf(
      UUID householdId,
      UUID userId,
      ZoneId zone,
      Instant now,
      LocalDate week,
      List<Map<String, Object>> results,
      Map<String, Object> mine) {
    int streakAfter = number(mine.get("streak_after"));
    String outcome = (String) mine.get("outcome");
    ProgressRecapResponse.YourWeek yourWeek =
        new ProgressRecapResponse.YourWeek(
            WeekRules.MemberOutcome.MISSED.name().equals(outcome) ? BROKEN : outcome,
            number(mine.get("points")),
            number(mine.get("done")),
            number(mine.get("unfinished")),
            (BigDecimal) mine.get("on_time_rate"),
            streakAfter,
            nextOrb(streakAfter),
            questService.recap(householdId, userId, week),
            afterTheClose(householdId, userId, week));

    return new ProgressRecapResponse(
        new ProgressRecapResponse.Recap(
            week,
            yourWeek,
            house(householdId, week, results),
            ranking(householdId, userId, zone, week, results, mine),
            records(householdId, userId, zone, now, week, mine)));
  }

  /**
   * The chores of weeks that had already closed that the viewer finished in {@code week}: their
   * points are in it, the chores aren't. Null without any.
   */
  private ProgressRecapResponse.Late afterTheClose(UUID householdId, UUID userId, LocalDate week) {
    return jdbc.queryForObject(
        """
            SELECT COUNT(*) AS chores, COALESCE(SUM(points), 0) AS points FROM progress_events
            WHERE household_id=? AND user_id=? AND week_start=? AND event_type='CHORE_COMPLETED'
              AND details->>'choreWeek' IS NOT NULL
            """,
        (rs, row) ->
            rs.getInt("chores") == 0
                ? null
                : new ProgressRecapResponse.Late(rs.getInt("chores"), rs.getInt("points")),
        householdId,
        userId,
        week);
  }

  /** Card 2, or null in a solo home (one member present that week). */
  private ProgressRecapResponse.House house(
      UUID householdId, LocalDate week, List<Map<String, Object>> results) {
    if (results.size() < 2) {
      return null;
    }
    Map<String, Object> house =
        jdbc.queryForMap(
            """
                SELECT outcome, due_count, done_count, completion_rate, house_streak_after
                FROM household_weeks WHERE household_id=? AND week_start=?
                """,
            householdId,
            week);
    int streak = number(house.get("house_streak_after"));
    return new ProgressRecapResponse.House(
        (String) house.get("outcome"),
        number(house.get("done_count")),
        number(house.get("due_count")),
        (BigDecimal) house.get("completion_rate"),
        WeekRules.HOUSE_GOAL,
        HouseStages.stageFor(streak),
        streak,
        results.stream()
            .map(
                row ->
                    new ProgressRecapResponse.MemberDone(
                        (UUID) row.get("user_id"),
                        (String) row.get("display_name"),
                        number(row.get("done"))))
            .toList());
  }

  /** Card 3, or null unless two or more people were ranked. */
  private ProgressRecapResponse.Ranking ranking(
      UUID householdId,
      UUID userId,
      ZoneId zone,
      LocalDate week,
      List<Map<String, Object>> results,
      Map<String, Object> mine) {
    if (results.size() < 2) {
      return null;
    }
    List<ProgressRecapResponse.Placed> placed =
        results.stream()
            .map(
                row ->
                    new ProgressRecapResponse.Placed(
                        (UUID) row.get("user_id"),
                        (String) row.get("display_name"),
                        number(row.get("points")),
                        number(row.get("rank"))))
            .toList();
    ProgressRecapResponse.Placed leader = placed.getFirst();
    int points = number(mine.get("points"));
    int place = number(mine.get("rank"));
    int gap = Math.max(0, leader.points() - points);

    Map<String, Object> events =
        jdbc.queryForMap(
            """
                SELECT COALESCE(SUM(points) FILTER (WHERE event_type='CHORE_COMPLETED'
                                    AND (details->>'onTime')::boolean), 0) AS on_time_points,
                       COUNT(*) FILTER (WHERE event_type='CHORE_COMPLETED'
                                          AND (details->>'onTime')::boolean) AS on_time_chores,
                       COUNT(*) FILTER (WHERE event_type='CHORE_COMPLETED'
                                          AND (details->>'wasAssigned')::boolean IS FALSE
                                          AND jsonb_array_length(COALESCE(details->'assigneeIds',
                                                                          '[]'::jsonb)) > 0)
                           AS takeovers,
                       COALESCE(SUM(points) FILTER (WHERE event_type='CLEAN_WEEK'), 0)
                           AS clean_bonus
                FROM progress_events
                WHERE household_id=? AND user_id=? AND week_start=?
                """,
            householdId,
            userId,
            week);
    int thanks =
        jdbc.queryForObject(
            """
                SELECT COUNT(*) FROM thanks
                WHERE household_id=? AND recipient_user_id=? AND created_at >= ? AND created_at < ?
                """,
            Integer.class,
            householdId,
            userId,
            utc(ProgressWeeks.opensAt(week, zone)),
            utc(ProgressWeeks.opensAt(week.plusWeeks(1), zone)));

    return new ProgressRecapResponse.Ranking(
        place,
        results.size(),
        points,
        leader,
        gap,
        place == 1
            ? null
            : choresToClose(
                gap,
                ((Number) events.get("on_time_points")).longValue(),
                ((Number) events.get("on_time_chores")).longValue()),
        placed.subList(0, Math.min(3, placed.size())),
        thanks,
        number(events.get("takeovers")),
        number(events.get("clean_bonus")));
  }

  /**
   * On-time chores that would have closed {@code gap}: ceil(gap ÷ average on-time points per
   * chore). Null when there is no gap or no on-time chore to average.
   */
  static Integer choresToClose(int gap, long onTimePoints, long onTimeChores) {
    if (gap <= 0 || onTimeChores <= 0 || onTimePoints <= 0) {
      return null;
    }
    // ceil(gap / (points / chores)) = ceil(gap * chores / points), in integers.
    return Math.toIntExact((gap * onTimeChores + onTimePoints - 1) / onTimePoints);
  }

  /** Card 4: records set that week (against the viewer's earlier weeks here) and this week. */
  private ProgressRecapResponse.Records records(
      UUID householdId,
      UUID userId,
      ZoneId zone,
      Instant now,
      LocalDate week,
      Map<String, Object> mine) {
    Map<String, Object> before =
        jdbc.queryForMap(
            """
                SELECT COUNT(*) AS weeks, MAX(points) AS points, MAX(done) AS done,
                       MAX(streak_after) AS streak
                FROM weekly_results WHERE household_id=? AND user_id=? AND week_start < ?
                """,
            householdId,
            userId,
            week);
    List<ProgressRecapResponse.NewRecord> records = new ArrayList<>();
    if (((Number) before.get("weeks")).longValue() > 0) {
      record(records, "POINTS", number(mine.get("points")), before.get("points"));
      record(records, "CHORES", number(mine.get("done")), before.get("done"));
      record(records, "STREAK", number(mine.get("streak_after")), before.get("streak"));
    }

    LocalDate thisWeek = week.plusWeeks(1);
    int chores =
        weekSnapshots.read(householdId, zone, thisWeek, now).members().stream()
            .filter(member -> member.userId().equals(userId))
            .mapToInt(WeekSnapshotReader.MemberWeek::counted)
            .findFirst()
            .orElse(0);
    int streak =
        jdbc
            .query(
                """
                    SELECT current_streak FROM member_progress
                    WHERE household_id=? AND user_id=?
                    """,
                (rs, row) -> rs.getInt("current_streak"),
                householdId,
                userId)
            .stream()
            .findFirst()
            .orElse(0);
    return new ProgressRecapResponse.Records(
        records,
        new ProgressRecapResponse.ThisWeek(
            chores, firstDue(householdId, userId, zone, thisWeek), nextOrb(streak)));
  }

  private static void record(
      List<ProgressRecapResponse.NewRecord> records, String key, int value, Object previousBest) {
    if (value > 0 && value > (previousBest == null ? 0 : number(previousBest))) {
      records.add(new ProgressRecapResponse.NewRecord(key, value));
    }
  }

  /** The local due date of the viewer's first chore still to do in {@code week}, or null. */
  private LocalDate firstDue(UUID householdId, UUID userId, ZoneId zone, LocalDate week) {
    return jdbc
        .query(
            """
                SELECT %1$s AS due_at, a.scheduled_for FROM chore_assignments a
                JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id
                WHERE a.household_id=? AND aa.user_id=?
                  AND a.status NOT IN ('SKIPPED', 'CANCELLED')
                  AND NOT (a.kind_snapshot='AS_NEEDED' AND a.due_at IS NULL)
                  AND ((%1$s >= ? AND %1$s < ?)
                       OR (a.due_at IS NULL AND a.scheduled_for BETWEEN ? AND ?))
                  AND NOT EXISTS (SELECT 1 FROM chore_completions c WHERE c.assignment_id=a.id)
                """
                .formatted(OccurrenceCredits.DUE_AT),
            (rs, row) ->
                ProgressWeeks.dueDate(
                    rs.getObject("due_at", OffsetDateTime.class),
                    rs.getObject("scheduled_for", LocalDate.class),
                    zone),
            householdId,
            userId,
            utc(ProgressWeeks.opensAt(week, zone)),
            utc(ProgressWeeks.opensAt(week.plusWeeks(1), zone)),
            week,
            week.plusDays(6))
        .stream()
        .min(LocalDate::compareTo)
        .orElse(null);
  }

  /**
   * Marks the recap of {@code week} seen: GREATEST(current, week), capped at the viewer's latest
   * closed week here. A date that isn't a Monday counts as its week's Monday; null does nothing.
   */
  @Transactional
  public void markRecapSeen(UUID householdId, Authentication authentication, LocalDate week) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    progressService.requireEnabled(householdId);
    if (week == null) {
      return;
    }
    // LEAST/GREATEST ignore NULL, so with no closed week at all nothing is written (WHERE).
    jdbc.update(
        """
            INSERT INTO member_progress (household_id, user_id, recap_seen_week)
            SELECT ?, ?, LEAST(?::date, MAX(week_start)) FROM weekly_results
            WHERE household_id=? AND user_id=?
            HAVING MAX(week_start) IS NOT NULL
            ON CONFLICT (household_id, user_id) DO UPDATE
                SET recap_seen_week =
                    GREATEST(member_progress.recap_seen_week, EXCLUDED.recap_seen_week)
            """,
        householdId,
        userId,
        ProgressWeeks.mondayOf(week),
        householdId,
        userId);
  }

  // ---- Streak at risk ------------------------------------------------------------------------

  /** Dismisses the streak-at-risk banner for the week now open (the next one to close). */
  @Transactional
  public void dismissRisk(UUID householdId, Authentication authentication) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    LocalDate week = ProgressWeeks.openWeek(clock.instant(), zone);
    jdbc.update(
        """
            INSERT INTO member_progress (household_id, user_id, risk_dismissed_week)
            VALUES (?, ?, ?)
            ON CONFLICT (household_id, user_id) DO UPDATE
                SET risk_dismissed_week =
                    GREATEST(member_progress.risk_dismissed_week, EXCLUDED.risk_dismissed_week)
            """,
        householdId,
        userId,
        week);
  }

  // ---- Helpers -------------------------------------------------------------------------------

  private static NextOrb nextOrb(int streak) {
    OrbLadder.Step next = OrbLadder.next(streak);
    return next == null
        ? null
        : new NextOrb(next.orb(), next.weeks() - streak, streak, next.weeks());
  }

  private static int number(Object value) {
    return ((Number) value).intValue();
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }
}
