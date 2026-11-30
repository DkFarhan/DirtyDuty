package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse.LevelUp;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse.OrbUnlocked;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse.ProgressMoment;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Progress moments (streak orb unlocks, level-ups, rank-ups), derived from "seen" marks rather than
 * stored events. A moment is whatever the member has now that is past their seen mark; an ack moves
 * the mark forward. Marks only increase (GREATEST), and the first request sets them to the present
 * so nobody gets a backlog when Progress is switched on.
 */
@Service
public class ProgressMomentsService {
  static final String ORB_UNLOCKED = "ORB_UNLOCKED";
  static final String LEVEL_UP = "LEVEL_UP";
  static final String RANK_UP = "RANK_UP";

  /** More keys than any client sends in one ack; the rest are ignored. */
  static final int MAX_ACK_KEYS = 20;

  private static final Pattern LEVEL_KEY = Pattern.compile("level:(\\d{1,2})");
  private static final Pattern ORB_KEY = Pattern.compile("orb:(\\d{4}-\\d{2}-\\d{2})");

  private final JdbcTemplate jdbc;
  private final ProgressService progressService;
  private final Clock clock;

  public ProgressMomentsService(JdbcTemplate jdbc, ProgressService progressService, Clock clock) {
    this.jdbc = jdbc;
    this.progressService = progressService;
    this.clock = clock;
  }

  @Transactional
  public ProgressMomentsResponse moments(UUID householdId, Authentication authentication) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    LocalDate weekStart = ProgressScoringService.currentWeekStart(clock.instant(), zone);

    // The same lock order as ack: progress_seen (the user's row) before member_progress.
    LevelUp level = levelMoment(householdId, userId, weekStart);
    OrbUnlocked orb = orbMoment(householdId, userId, weekStart);
    List<ProgressMoment> moments = new ArrayList<>();
    if (orb != null) {
      moments.add(orb);
    }
    if (level != null) {
      moments.add(level);
    }
    return new ProgressMomentsResponse(moments);
  }

  /** Moves the seen marks forward for the keys given; unknown or malformed keys are ignored. */
  @Transactional
  public void ack(UUID householdId, Authentication authentication, List<String> keys) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    progressService.requireEnabled(householdId);
    if (keys == null) {
      return;
    }
    Integer level = null;
    LocalDate orbWeek = null;
    for (String key : keys.stream().limit(MAX_ACK_KEYS).toList()) {
      if (key == null) {
        continue;
      }
      Matcher levelKey = LEVEL_KEY.matcher(key);
      Matcher orbKey = ORB_KEY.matcher(key);
      if (levelKey.matches()) {
        int n = Integer.parseInt(levelKey.group(1));
        if (n >= 1 && n <= ProgressLevels.MAX_LEVEL) {
          level = level == null ? n : Math.max(level, n);
        }
      } else if (orbKey.matches()) {
        try {
          LocalDate week = LocalDate.parse(orbKey.group(1));
          orbWeek = orbWeek == null || week.isAfter(orbWeek) ? week : orbWeek;
        } catch (DateTimeParseException ignored) {
          // Not a real date: ignored like any other malformed key.
        }
      }
    }
    if (level != null) {
      // Never past the level actually reached.
      int seen = Math.min(level, ProgressLevels.levelFor(totalPoints(userId)));
      jdbc.update(
          """
              INSERT INTO progress_seen (user_id, seen_level) VALUES (?, ?)
              ON CONFLICT (user_id) DO UPDATE
                  SET seen_level = GREATEST(progress_seen.seen_level, EXCLUDED.seen_level),
                      updated_at = NOW()
              """,
          userId,
          seen);
    }
    if (orbWeek != null) {
      LocalDate latest = latestClosedWeek(householdId, userId);
      if (latest != null) {
        LocalDate seen = orbWeek.isAfter(latest) ? latest : orbWeek;
        // GREATEST ignores NULL, so an unset mark simply takes the acked week.
        jdbc.update(
            """
                UPDATE member_progress SET seen_orb_week = GREATEST(seen_orb_week, ?)
                WHERE household_id=? AND user_id=?
                """,
            seen,
            householdId,
            userId);
      }
    }
  }

  /**
   * The newest unseen ladder orb, or null. The first request only sets the mark: to the member's
   * latest closed week, or, before they have one, to the week before last (a week that has already
   * closed), so the first orb they earn after that is still shown.
   */
  private OrbUnlocked orbMoment(UUID householdId, UUID userId, LocalDate weekStart) {
    LocalDate latest = latestClosedWeek(householdId, userId);
    LocalDate baseline = latest != null ? latest : weekStart.minusWeeks(2);
    // Creates the member's row if the weekly close hasn't yet (its upsert leaves this column
    // alone), or sets an unset mark. Neither statement locks the row once the mark is set (an
    // ON CONFLICT DO UPDATE would, even with a false WHERE), so a steady-state read takes no lock.
    // Of two concurrent first requests one wins and the other changes nothing.
    int baselined =
        jdbc.update(
            """
                INSERT INTO member_progress (household_id, user_id, seen_orb_week)
                VALUES (?, ?, ?)
                ON CONFLICT (household_id, user_id) DO NOTHING
                """,
            householdId,
            userId,
            baseline);
    if (baselined == 0) {
      baselined =
          jdbc.update(
              """
                  UPDATE member_progress SET seen_orb_week = ?
                  WHERE household_id=? AND user_id=? AND seen_orb_week IS NULL
                  """,
              baseline,
              householdId,
              userId);
    }
    if (baselined > 0 || latest == null) {
      return null;
    }
    LocalDate seen =
        jdbc.queryForObject(
            "SELECT seen_orb_week FROM member_progress WHERE household_id=? AND user_id=?",
            LocalDate.class,
            householdId,
            userId);
    Integer[] ladder = OrbLadder.STEPS.stream().map(OrbLadder.Step::weeks).toArray(Integer[]::new);
    List<OrbUnlocked> found =
        jdbc.query(
            con -> {
              var statement =
                  con.prepareStatement(
                      """
                          SELECT week_start, streak_after, shields_after, previous_shields
                          FROM (SELECT week_start, outcome, streak_after, shields_after,
                                       LAG(shields_after) OVER (ORDER BY week_start)
                                           AS previous_shields
                                FROM weekly_results
                                WHERE household_id=? AND user_id=?) results
                          WHERE week_start > ? AND outcome='CLEAN'
                            AND streak_after = ANY (?)
                          ORDER BY week_start DESC LIMIT 1
                          """);
              statement.setObject(1, householdId);
              statement.setObject(2, userId);
              statement.setObject(3, seen);
              statement.setArray(4, con.createArrayOf("integer", ladder));
              return statement;
            },
            (rs, row) -> {
              LocalDate week = rs.getObject("week_start", LocalDate.class);
              int weeks = rs.getInt("streak_after");
              int shields = rs.getInt("shields_after");
              Integer previous = (Integer) rs.getObject("previous_shields");
              OrbLadder.Step step = OrbLadder.current(weeks);
              OrbLadder.Step next = OrbLadder.next(weeks);
              return new OrbUnlocked(
                  ORB_UNLOCKED,
                  "orb:" + week,
                  step.orb(),
                  weeks,
                  previous == null ? shields > 0 : shields > previous,
                  next == null ? null : next.orb(),
                  next == null ? null : next.weeks() - weeks);
            });
    return found.isEmpty() ? null : found.getFirst();
  }

  /**
   * A level-up or rank-up past the seen level, or null. The first request records the current level
   * and returns nothing.
   */
  private LevelUp levelMoment(UUID householdId, UUID userId, LocalDate weekStart) {
    long total = totalPoints(userId);
    int level = ProgressLevels.levelFor(total);
    int inserted =
        jdbc.update(
            "INSERT INTO progress_seen (user_id, seen_level) VALUES (?, ?) "
                + "ON CONFLICT (user_id) DO NOTHING",
            userId,
            level);
    if (inserted > 0) {
      return null;
    }
    int seen =
        jdbc.queryForObject(
            "SELECT seen_level FROM progress_seen WHERE user_id=?", Integer.class, userId);
    if (level <= seen) {
      return null;
    }
    ProgressLevels.Rank rank = ProgressLevels.rankFor(level);
    ProgressLevels.Rank previousRank = ProgressLevels.rankFor(seen);
    ProgressLevels.Rank next = ProgressLevels.nextRank(level);
    long pointsThisWeek =
        jdbc.queryForObject(
            """
                SELECT COALESCE(SUM(points), 0) FROM progress_events
                WHERE household_id=? AND user_id=? AND week_start=?
                """,
            Long.class,
            householdId,
            userId,
            weekStart);
    return new LevelUp(
        rank == previousRank ? LEVEL_UP : RANK_UP,
        "level:" + level,
        seen,
        level,
        rank.displayName(),
        previousRank.displayName(),
        next == null
            ? null
            : new ProgressMeResponse.NextRank(next.displayName(), next.firstLevel()),
        ProgressLevels.ringTier(level),
        ProgressLevels.ringTier(seen),
        pointsThisWeek,
        level < ProgressLevels.MAX_LEVEL ? ProgressLevels.pointsToReach(level + 1) - total : null);
  }

  private long totalPoints(UUID userId) {
    return jdbc.queryForObject(
        "SELECT COALESCE(SUM(points), 0) FROM progress_events WHERE user_id=?", Long.class, userId);
  }

  /** The member's latest closed week here (the Monday), or null before their first. */
  private LocalDate latestClosedWeek(UUID householdId, UUID userId) {
    return jdbc.queryForObject(
        "SELECT MAX(week_start) FROM weekly_results WHERE household_id=? AND user_id=?",
        LocalDate.class,
        householdId,
        userId);
  }
}
