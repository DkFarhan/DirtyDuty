package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ProgressHallOfFameResponse;
import com.dirtyduty.app.dto.progress.ProgressWallsResponse;
import com.dirtyduty.app.dto.progress.ProgressWallsResponse.Member;
import com.dirtyduty.app.dto.progress.ProgressWallsResponse.Winner;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The monthly walls as read: the Wall of Fame and Wall of Shame on Progress, and the Hall of Fame.
 * Reads only what the monthly close stored; nothing is worked out live.
 */
@Service
public class ProgressWallsService {
  static final String AWARDED = "awarded";
  static final String NOT_ENOUGH_MEMBERS = "not_enough_members";
  static final String NONE_YET = "none_yet";

  private final JdbcTemplate jdbc;
  private final ProgressService progressService;
  private final MonthSnapshotReader monthSnapshots;
  private final Clock clock;

  public ProgressWallsService(
      JdbcTemplate jdbc,
      ProgressService progressService,
      MonthSnapshotReader monthSnapshots,
      Clock clock) {
    this.jdbc = jdbc;
    this.progressService = progressService;
    this.monthSnapshots = monthSnapshots;
    this.clock = clock;
  }

  /**
   * The month the next announcement is about. Before the open month's noon close on the 1st, the
   * month before is still open too; the announcement line is about the next close either way.
   */
  private LocalDate openMonth(ZoneId zone) {
    LocalDate openMonth = MonthRules.monthOf(clock.instant().atZone(zone).toLocalDate());
    LocalDate nextToClose = MonthRules.latestClosedMonth(clock.instant(), zone).plusMonths(1);
    return nextToClose.isBefore(openMonth) ? nextToClose : openMonth;
  }

  /** One stored award row with its winner. */
  private record AwardRow(
      LocalDate month, String key, Winner winner, String jokeTitleKey, int unfinished) {}

  @Transactional(readOnly = true)
  public ProgressWallsResponse walls(UUID householdId, Authentication authentication) {
    progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    LocalDate openMonth = openMonth(zone);

    List<Map<String, Object>> latest =
        jdbc.queryForList(
            """
                SELECT month, members_qualified, shame_enabled_at_close FROM household_months
                WHERE household_id=? ORDER BY month DESC LIMIT 1
                """,
            householdId);
    boolean shameOn =
        Boolean.TRUE.equals(
            jdbc.queryForObject(
                "SELECT wall_of_shame_enabled FROM households WHERE id=?",
                Boolean.class,
                householdId));

    LocalDate month = latest.isEmpty() ? null : localDate(latest.getFirst().get("month"));
    boolean awarded =
        month != null
            && ((Number) latest.getFirst().get("members_qualified")).intValue()
                >= MonthRules.MIN_QUALIFIED;
    String fameState = month == null ? NONE_YET : awarded ? AWARDED : NOT_ENOUGH_MEMBERS;

    Map<String, AwardRow> awards = new HashMap<>();
    if (awarded) {
      for (AwardRow row : awardRows(householdId, month)) {
        awards.put(row.key(), row);
      }
    }
    ProgressWallsResponse.Fame fame =
        new ProgressWallsResponse.Fame(
            winner(awards.get(MonthRules.MVP)),
            winner(awards.get(MonthRules.MOST_RELIABLE)),
            winner(awards.get(MonthRules.BEST_TEAMMATE)));

    // The Wall of Shame shows only while the setting is on now: switching it off hides it at once.
    ProgressWallsResponse.Shame shame = null;
    if (shameOn) {
      boolean trackedAtClose =
          month != null && Boolean.TRUE.equals(latest.getFirst().get("shame_enabled_at_close"));
      AwardRow row = awards.get(MonthRules.WALL_OF_SHAME);
      if (!trackedAtClose) {
        shame = new ProgressWallsResponse.Shame("pending", null, null, null, null, null);
      } else if (!awarded) {
        shame = new ProgressWallsResponse.Shame(NOT_ENOUGH_MEMBERS, month, null, null, null, null);
      } else if (row == null || row.winner() == null) {
        shame = new ProgressWallsResponse.Shame("clean", month, null, null, null, null);
      } else {
        shame =
            new ProgressWallsResponse.Shame(
                "winner",
                month,
                row.jokeTitleKey(),
                MonthRules.jokeTitle(row.jokeTitleKey()),
                row.winner().member(),
                row.unfinished());
      }
    }

    return new ProgressWallsResponse(
        month,
        fameState,
        fame,
        openMonth,
        MonthRules.closesAt(openMonth, zone).atOffset(ZoneOffset.UTC),
        shame);
  }

  /**
   * Every awarded month newest first, and all-time wins here per person. Never the shame. One
   * REPEATABLE READ snapshot, so a month closing between the two reads can't make the months and
   * the all-time wins disagree.
   */
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public ProgressHallOfFameResponse hallOfFame(UUID householdId, Authentication authentication) {
    UUID viewerId = progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));

    List<LocalDate> months =
        jdbc.queryForList(
            """
                SELECT month FROM household_months
                WHERE household_id=? AND members_qualified >= ?
                ORDER BY month DESC
                """,
            LocalDate.class,
            householdId,
            MonthRules.MIN_QUALIFIED);
    Map<LocalDate, Map<String, Winner>> byMonth = new LinkedHashMap<>();
    months.forEach(month -> byMonth.put(month, new HashMap<>()));
    Map<UUID, int[]> wins = new LinkedHashMap<>();
    Map<UUID, Member> members = new HashMap<>();
    for (AwardRow row : awardRows(householdId, null)) {
      if (row.winner() == null || !MonthRules.FAME.contains(row.key())) {
        continue;
      }
      Map<String, Winner> month = byMonth.get(row.month());
      if (month != null) {
        month.put(row.key(), row.winner());
      }
      Member member = row.winner().member();
      members.put(member.userId(), member);
      wins.computeIfAbsent(member.userId(), id -> new int[3])[MonthRules.FAME.indexOf(row.key())]++;
    }

    List<ProgressHallOfFameResponse.Month> monthList = new ArrayList<>();
    byMonth.forEach(
        (month, winners) ->
            monthList.add(
                new ProgressHallOfFameResponse.Month(
                    month,
                    winners.get(MonthRules.MVP),
                    winners.get(MonthRules.MOST_RELIABLE),
                    winners.get(MonthRules.BEST_TEAMMATE))));
    List<ProgressHallOfFameResponse.AllTime> allTime =
        wins.entrySet().stream()
            .map(
                entry -> {
                  int[] counts = entry.getValue();
                  return new ProgressHallOfFameResponse.AllTime(
                      members.get(entry.getKey()),
                      counts[0],
                      counts[1],
                      counts[2],
                      counts[0] + counts[1] + counts[2]);
                })
            .sorted(
                Comparator.comparingInt(ProgressHallOfFameResponse.AllTime::total)
                    .reversed()
                    .thenComparing(
                        entry -> entry.member().displayName(), String.CASE_INSENSITIVE_ORDER)
                    .thenComparing(entry -> entry.member().userId()))
            .toList();
    LocalDate openMonth = openMonth(zone);
    // Only the empty Hall shows the viewer's count, so the month is read only then.
    Integer yourChores =
        months.isEmpty()
            ? monthSnapshots.read(householdId, zone, openMonth).stream()
                .filter(member -> member.userId().equals(viewerId))
                .mapToInt(MonthRules.MemberMonth::counted)
                .findFirst()
                .orElse(0)
            : null;
    return new ProgressHallOfFameResponse(
        monthList,
        allTime,
        new ProgressHallOfFameResponse.Upcoming(
            openMonth,
            MonthRules.closesAt(openMonth, zone).atOffset(ZoneOffset.UTC),
            yourChores,
            MonthRules.MIN_COUNTED));
  }

  /** The award rows of one month, or of every month when {@code month} is null. */
  private List<AwardRow> awardRows(UUID householdId, LocalDate month) {
    return jdbc.query(
        """
            SELECT a.month, a.award_key, a.user_id,
                   CASE WHEN u.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=a.household_id AND fm.user_id=u.id AND fm.status='ACTIVE' OFFSET 0) THEN u.display_name ELSE 'Former member' END display_name, u.avatar_url, a.points,
                   a.on_time_rate, a.helps, a.counted, a.done, a.unfinished, a.joke_title_key
            FROM monthly_awards a
            LEFT JOIN users u ON u.id=a.user_id
            WHERE a.household_id=? AND (?::date IS NULL OR a.month=?::date)
            ORDER BY a.month DESC, a.award_key
            """,
        (rs, row) -> {
          UUID userId = rs.getObject("user_id", UUID.class);
          Winner winner =
              userId == null
                  ? null
                  : new Winner(
                      new Member(userId, rs.getString("display_name"), rs.getString("avatar_url")),
                      rs.getInt("points"),
                      rs.getBigDecimal("on_time_rate"),
                      rs.getInt("helps"),
                      rs.getInt("counted"),
                      rs.getInt("done"));
          return new AwardRow(
              rs.getObject("month", LocalDate.class),
              rs.getString("award_key"),
              winner,
              rs.getString("joke_title_key"),
              rs.getInt("unfinished"));
        },
        householdId,
        month,
        month);
  }

  private static Winner winner(AwardRow row) {
    return row == null ? null : row.winner();
  }

  private static LocalDate localDate(Object value) {
    if (value == null) {
      return null;
    }
    return value instanceof java.sql.Date date ? date.toLocalDate() : (LocalDate) value;
  }
}
