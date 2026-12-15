package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ProgressHouseholdResponse;
import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.dto.progress.ProgressTitlesResponse;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.entity.enums.MembershipStatus;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.repository.HouseholdMembershipRepository;
import com.dirtyduty.app.repository.UserRepository;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads Progress summaries live from the ledger; there is no totals table. */
@Service
public class ProgressService {
  static final String NOT_ENABLED = "Progress is not enabled for this household.";

  private final JdbcTemplate jdbc;
  private final UserRepository userRepository;
  private final HouseholdMembershipRepository membershipRepository;
  private final ProgressScoringService scoringService;
  private final WeekSnapshotReader weekSnapshots;
  private final TitleService titleService;
  private final Clock clock;

  public ProgressService(
      JdbcTemplate jdbc,
      UserRepository userRepository,
      HouseholdMembershipRepository membershipRepository,
      ProgressScoringService scoringService,
      WeekSnapshotReader weekSnapshots,
      TitleService titleService,
      Clock clock) {
    this.jdbc = jdbc;
    this.userRepository = userRepository;
    this.membershipRepository = membershipRepository;
    this.scoringService = scoringService;
    this.weekSnapshots = weekSnapshots;
    this.titleService = titleService;
    this.clock = clock;
  }

  @Transactional(readOnly = true)
  public ProgressMeResponse me(UUID householdId, Authentication authentication) {
    UUID userId = requireActiveMember(householdId, authentication);
    String timezone = requireEnabled(householdId);

    long total =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(points), 0) FROM progress_events WHERE user_id=?",
            Long.class,
            userId);
    int level = ProgressLevels.levelFor(total);
    ProgressLevels.Rank next = ProgressLevels.nextRank(level);

    ZoneId zone = ProgressScoringService.zone(timezone);
    Instant now = clock.instant();
    LocalDate weekStart = ProgressWeeks.openWeek(now, zone);
    // The live read, like Home, Household member stats and the house figure, so all agree.
    WeekSnapshotReader.MemberWeek viewerWeek =
        weekSnapshots.readLive(householdId, zone, weekStart, now).members().stream()
            .filter(member -> member.userId().equals(userId))
            .findFirst()
            .orElse(null);
    int counted = viewerWeek == null ? 0 : viewerWeek.counted();
    int done = viewerWeek == null ? 0 : viewerWeek.done();
    ProgressMeResponse.Streak streak = streak(householdId, userId);
    ProgressMeResponse.ThisWeek thisWeek =
        jdbc.queryForObject(
            """
                SELECT COALESCE(SUM(points), 0) AS points,
                       COUNT(*) FILTER (WHERE event_type='CHORE_COMPLETED'
                                          AND (details->>'onTime')::boolean) AS on_time,
                       COUNT(*) FILTER (WHERE event_type='CHORE_COMPLETED'
                                          AND NOT (details->>'onTime')::boolean) AS late
                FROM progress_events
                WHERE household_id=? AND user_id=? AND week_start=?
                  AND event_type <> 'QUEST_COMPLETED'
                """,
            (rs, row) ->
                new ProgressMeResponse.ThisWeek(
                    weekStart,
                    rs.getLong("points"),
                    rs.getLong("on_time"),
                    rs.getLong("late"),
                    counted,
                    done),
            householdId,
            userId,
            weekStart);

    return new ProgressMeResponse(
        total,
        level,
        ProgressLevels.rankFor(level).displayName(),
        ProgressLevels.ringTier(level),
        total - ProgressLevels.pointsToReach(level),
        level < ProgressLevels.MAX_LEVEL ? ProgressLevels.costOfLevel(level) : null,
        next == null
            ? null
            : new ProgressMeResponse.NextRank(next.displayName(), next.firstLevel()),
        thisWeek,
        streak,
        history(householdId, userId),
        records(householdId, userId, streak.best()),
        wornTitle(householdId, userId),
        risk(householdId, userId, zone, now, weekStart, viewerWeek));
  }

  /**
   * The week that closes next for the streak-at-risk banner. On Monday before noon that is last
   * week, which is read separately; otherwise it is this week, already read for {@code thisWeek}.
   */
  private ProgressMeResponse.Risk risk(
      UUID householdId,
      UUID userId,
      ZoneId zone,
      Instant now,
      LocalDate weekStart,
      WeekSnapshotReader.MemberWeek viewerWeek) {
    LocalDate open = ProgressWeeks.openWeek(now, zone);
    WeekSnapshotReader.MemberWeek week =
        open.equals(weekStart)
            ? viewerWeek
            : weekSnapshots.read(householdId, zone, open, now).members().stream()
                .filter(member -> member.userId().equals(userId))
                .findFirst()
                .orElse(null);
    List<LocalDate> dismissed =
        jdbc.query(
            "SELECT risk_dismissed_week FROM member_progress WHERE household_id=? AND user_id=?",
            (rs, row) -> rs.getObject("risk_dismissed_week", LocalDate.class),
            householdId,
            userId);
    return new ProgressMeResponse.Risk(
        open,
        ProgressWeeks.riskOpensAt(open, zone).atOffset(ZoneOffset.UTC),
        ProgressWeeks.closesAt(open, zone).atOffset(ZoneOffset.UTC),
        week == null ? 0 : week.counted(),
        week == null ? 0 : week.done(),
        dismissed.isEmpty() ? null : dismissed.getFirst());
  }

  /** The viewer's last 12 closed weeks here, oldest first. */
  private List<ProgressMeResponse.HistoryWeek> history(UUID householdId, UUID userId) {
    List<ProgressMeResponse.HistoryWeek> newestFirst =
        jdbc.query(
            """
                SELECT week_start, outcome FROM weekly_results
                WHERE household_id=? AND user_id=?
                ORDER BY week_start DESC LIMIT 12
                """,
            (rs, row) ->
                new ProgressMeResponse.HistoryWeek(
                    rs.getObject("week_start", LocalDate.class), rs.getString("outcome")),
            householdId,
            userId);
    return newestFirst.reversed();
  }

  private ProgressMeResponse.Records records(UUID householdId, UUID userId, int longestStreak) {
    Integer bestWeek =
        jdbc.queryForObject(
            "SELECT MAX(done) FROM weekly_results WHERE household_id=? AND user_id=?",
            Integer.class,
            householdId,
            userId);
    return jdbc.queryForObject(
        """
            SELECT COUNT(*) AS total,
                   COUNT(*) FILTER (WHERE (details->>'onTime')::boolean) AS on_time
            FROM progress_events
            WHERE household_id=? AND user_id=? AND event_type='CHORE_COMPLETED'
            """,
        (rs, row) ->
            new ProgressMeResponse.Records(
                bestWeek == null ? 0 : bestWeek,
                longestStreak,
                rs.getLong("total"),
                WeekRules.rate(rs.getLong("on_time"), rs.getLong("total"))),
        householdId,
        userId);
  }

  private ProgressMeResponse.Streak streak(UUID householdId, UUID userId) {
    List<ProgressMeResponse.Streak> rows =
        jdbc.query(
            """
                SELECT current_streak, best_streak, shields, shield_progress, broken_week
                FROM member_progress WHERE household_id=? AND user_id=?
                """,
            (rs, row) ->
                streak(
                    rs.getInt("current_streak"),
                    rs.getInt("best_streak"),
                    rs.getInt("shields"),
                    rs.getInt("shield_progress"),
                    rs.getObject("broken_week", LocalDate.class)),
            householdId,
            userId);
    return rows.isEmpty() ? streak(0, 0, 0, 0, null) : rows.getFirst();
  }

  private static ProgressMeResponse.Streak streak(
      int current, int best, int shields, int shieldProgress, LocalDate brokenWeek) {
    OrbLadder.Step orb = OrbLadder.current(current);
    OrbLadder.Step next = OrbLadder.next(current);
    return new ProgressMeResponse.Streak(
        current,
        best,
        shields,
        shieldProgress,
        orb == null ? null : orb.orb(),
        next == null ? null : next.orb(),
        next == null ? null : next.weeks() - current,
        brokenWeek);
  }

  /** The household's Progress page: house streak, this week live, ranking and last week. */
  @Transactional(readOnly = true)
  public ProgressHouseholdResponse household(UUID householdId, Authentication authentication) {
    UUID viewerId = requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(requireEnabled(householdId));
    Instant now = clock.instant();

    List<Map<String, Object>> progress =
        jdbc.queryForList(
            """
                SELECT house_streak, best_house_streak, house_shields, perfect_weeks
                FROM household_progress WHERE household_id=?
                """,
            householdId);
    int streak = progress.isEmpty() ? 0 : number(progress.getFirst().get("house_streak"));
    int best = progress.isEmpty() ? 0 : number(progress.getFirst().get("best_house_streak"));
    int memberCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
            Integer.class,
            householdId);
    if (memberCount == 1) {
      // A solo home: the house orb follows the member's own streak (weeks closed before the solo
      // rule, or while someone else was still here, may have stored a different house streak).
      ProgressMeResponse.Streak own = streak(householdId, viewerId);
      streak = own.current();
      best = Math.max(best, own.best());
    }
    ProgressHouseholdResponse.House house =
        new ProgressHouseholdResponse.House(
            streak,
            best,
            progress.isEmpty() ? 0 : number(progress.getFirst().get("house_shields")),
            progress.isEmpty() ? 0 : number(progress.getFirst().get("perfect_weeks")),
            HouseStages.stageFor(streak),
            HouseStages.stageFor(best),
            memberCount);

    LocalDate weekStart = ProgressWeeks.openWeek(now, zone);
    WeekSnapshotReader.Snapshot week = weekSnapshots.readLive(householdId, zone, weekStart, now);
    ProgressHouseholdResponse.ThisWeek thisWeek =
        new ProgressHouseholdResponse.ThisWeek(
            weekStart,
            week.closesAt().atOffset(ZoneOffset.UTC),
            week.houseDue(),
            week.houseDone(),
            WeekRules.rate(week.houseDone(), week.houseDue()),
            WeekRules.HOUSE_GOAL);

    Map<UUID, WeekSnapshotReader.MemberWeek> members = new HashMap<>();
    week.members().forEach(member -> members.put(member.userId(), member));
    // The ranking lists current members only; work by people who left still counts in the house
    // totals above.
    java.util.Set<UUID> active =
        new java.util.HashSet<>(
            jdbc.queryForList(
                "SELECT user_id FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
                UUID.class,
                householdId));
    List<WeekRules.RankEntry> ranked =
        WeekRules.rank(
            week.members().stream()
                .filter(member -> active.contains(member.userId()))
                .map(
                    member ->
                        new WeekRules.RankEntry(
                            member.userId(),
                            member.points(),
                            WeekRules.rate(member.onTime(), member.done())))
                .toList());
    // One title read per member: households are small (the ranking is a handful of rows).
    List<ProgressHouseholdResponse.RankingEntry> ranking = new ArrayList<>();
    for (int i = 0; i < ranked.size(); i++) {
      WeekRules.RankEntry entry = ranked.get(i);
      ranking.add(
          new ProgressHouseholdResponse.RankingEntry(
              entry.userId(),
              members.get(entry.userId()).displayName(),
              entry.points(),
              entry.onTimeRate(),
              i + 1,
              wornTitle(householdId, entry.userId())));
    }

    return new ProgressHouseholdResponse(house, thisWeek, ranking, lastWeek(householdId, viewerId));
  }

  private ProgressHouseholdResponse.LastWeek lastWeek(UUID householdId, UUID viewerId) {
    List<Map<String, Object>> weeks =
        jdbc.queryForList(
            """
                SELECT week_start, outcome, completion_rate FROM household_weeks
                WHERE household_id=? ORDER BY week_start DESC LIMIT 1
                """,
            householdId);
    if (weeks.isEmpty()) {
      return null;
    }
    Map<String, Object> week = weeks.getFirst();
    LocalDate weekStart = ((java.sql.Date) week.get("week_start")).toLocalDate();
    List<ProgressHouseholdResponse.You> you =
        jdbc.query(
            """
                SELECT outcome, points, rank FROM weekly_results
                WHERE household_id=? AND user_id=? AND week_start=?
                """,
            (rs, row) ->
                new ProgressHouseholdResponse.You(
                    rs.getString("outcome"), rs.getInt("points"), rs.getInt("rank")),
            householdId,
            viewerId,
            weekStart);
    String outcome = (String) week.get("outcome");
    return new ProgressHouseholdResponse.LastWeek(
        weekStart,
        outcome,
        (BigDecimal) week.get("completion_rate"),
        WeekRules.HouseOutcome.SHIELD_USED.name().equals(outcome),
        you.isEmpty() ? null : you.getFirst());
  }

  private ProgressTitlesResponse.WornTitle wornTitle(UUID householdId, UUID userId) {
    TitleService.Worn worn = titleService.worn(householdId, userId);
    return new ProgressTitlesResponse.WornTitle(worn.key(), worn.name(), worn.kind());
  }

  /**
   * The household's time zone; 404 (the usual error shape) while Progress is switched off. Public
   * so the moments service shares the gate (a non-public method called through this bean's proxy
   * would not reach the target).
   */
  public String requireEnabled(UUID householdId) {
    List<Map<String, Object>> households =
        jdbc.queryForList(
            "SELECT progress_enabled, timezone FROM households WHERE id=?", householdId);
    if (households.isEmpty()
        || !Boolean.TRUE.equals(households.getFirst().get("progress_enabled"))) {
      throw new ResourceNotFoundException(NOT_ENABLED);
    }
    return (String) households.getFirst().get("timezone");
  }

  private static int number(Object value) {
    return ((Number) value).intValue();
  }

  /** The same active-member check the chore endpoints use (403 for anyone else). */
  public UUID requireActiveMember(UUID householdId, Authentication authentication) {
    if (authentication == null || authentication.getName() == null) {
      throw new HouseholdAccessDeniedException("You are not authorized to view this household.");
    }
    User user =
        userRepository
            .findByEmailIgnoreCase(authentication.getName())
            .filter(found -> found.getAccountStatus() == AccountStatus.ACTIVE)
            .orElseThrow(
                () ->
                    new HouseholdAccessDeniedException(
                        "You are not authorized to view this household."));
    membershipRepository
        .findByHousehold_IdAndUser_Id(householdId, user.getId())
        .filter(membership -> membership.getStatus() == MembershipStatus.ACTIVE)
        .orElseThrow(
            () -> new HouseholdAccessDeniedException("You are not an ACTIVE household member."));
    return user.getId();
  }
}
