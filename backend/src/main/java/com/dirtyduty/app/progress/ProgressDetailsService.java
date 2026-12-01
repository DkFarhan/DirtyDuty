package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ProgressHousemateResponse;
import com.dirtyduty.app.dto.progress.ProgressTitlesResponse;
import com.dirtyduty.app.dto.progress.ProgressTrophyCaseResponse;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** The Progress detail screens: trophy case, title picker and a housemate's card. */
@Service
public class ProgressDetailsService {
  private final JdbcTemplate jdbc;
  private final ProgressService progressService;
  private final BadgeService badgeService;
  private final TitleService titleService;
  private final WeekSnapshotReader weekSnapshots;
  private final Clock clock;
  private final TransactionTemplate snapshot;

  public ProgressDetailsService(
      JdbcTemplate jdbc,
      ProgressService progressService,
      BadgeService badgeService,
      TitleService titleService,
      WeekSnapshotReader weekSnapshots,
      Clock clock,
      PlatformTransactionManager transactionManager) {
    this.jdbc = jdbc;
    this.progressService = progressService;
    this.badgeService = badgeService;
    this.titleService = titleService;
    this.weekSnapshots = weekSnapshots;
    this.clock = clock;
    this.snapshot = new TransactionTemplate(transactionManager);
    this.snapshot.setReadOnly(true);
    this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
  }

  /**
   * The viewer's medals. Awards anything the viewer has reached first (idempotent, and the only
   * lock it takes is on the new award keys), so the case never shows a count past a tier that isn't
   * on the shelf. Not transactional itself: the award sync commits in its own transaction, then the
   * awards and the counts are read from one REPEATABLE READ snapshot, so a completion committing
   * between the two reads can't tear them apart.
   */
  public ProgressTrophyCaseResponse trophyCase(UUID householdId, Authentication authentication) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    progressService.requireEnabled(householdId);
    badgeService.syncQuietly(userId);
    List<BadgeService.FamilyState> states = snapshot.execute(status -> badgeService.states(userId));

    List<ProgressTrophyCaseResponse.Medal> earned = new ArrayList<>();
    ProgressTrophyCaseResponse.Medal centrepiece = null;
    double rarest = -1;
    List<ProgressTrophyCaseResponse.NextTier> closest = new ArrayList<>();
    List<ProgressTrophyCaseResponse.Locked> locked = new ArrayList<>();
    int toUnlock = 0;
    for (BadgeService.FamilyState state : states) {
      BadgeCatalog.Family family = state.family();
      if (state.tier() > 0) {
        ProgressTrophyCaseResponse.Medal medal =
            new ProgressTrophyCaseResponse.Medal(
                family.key(),
                family.name(),
                state.tier(),
                family.maxTier(),
                family.tier(state.tier()).name(),
                state.earnedAt(),
                state.count(),
                family.unit(state.count()));
        earned.add(medal);
        double rarity = BadgeService.rarity(family, state.tier());
        if (rarity > rarest
            || (rarity == rarest && medal.earnedAt().isBefore(centrepiece.earnedAt()))) {
          rarest = rarity;
          centrepiece = medal;
        }
      }
      if (!family.earnsNow()) {
        continue;
      }
      if (state.tier() == 0) {
        toUnlock++; // whether it shows under closest to next or still to earn
      }
      BadgeCatalog.Tier next = family.next(state.tier());
      if (next != null && (state.tier() > 0 || state.count() > 0)) {
        closest.add(
            new ProgressTrophyCaseResponse.NextTier(
                family.key(),
                family.name(),
                state.tier(),
                family.maxTier(),
                next.name(),
                state.tier() > 0 ? family.tier(state.tier()).name() : null,
                state.count(),
                next.threshold()));
      } else if (state.tier() == 0) {
        locked.add(
            new ProgressTrophyCaseResponse.Locked(
                family.key(),
                family.name(),
                family.tier(1).name(),
                family.earnRule(),
                family.tier(1).threshold()));
      }
    }
    earned.sort(Comparator.comparing(ProgressTrophyCaseResponse.Medal::earnedAt));
    // Closest first; the sort is stable, so ties keep catalog order.
    closest.sort(
        Comparator.comparingDouble(
            (ProgressTrophyCaseResponse.NextTier next) ->
                -(double) Math.min(next.current(), next.target()) / next.target()));
    return new ProgressTrophyCaseResponse(
        earned.size(), toUnlock, centrepiece, earned, closest, locked);
  }

  @Transactional(readOnly = true)
  public ProgressTitlesResponse titles(UUID householdId, Authentication authentication) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    progressService.requireEnabled(householdId);
    return titleService.titles(householdId, userId);
  }

  /** Wears an unlocked title here (400 otherwise); a null or blank key wears the suggested one. */
  @Transactional
  public ProgressTitlesResponse chooseTitle(
      UUID householdId, Authentication authentication, String key) {
    UUID userId = progressService.requireActiveMember(householdId, authentication);
    progressService.requireEnabled(householdId);
    titleService.choose(householdId, userId, key);
    return titleService.titles(householdId, userId);
  }

  /**
   * A housemate's public card. 403 when the viewer isn't an active member here, 404 when the
   * housemate isn't. No points history.
   */
  @Transactional(readOnly = true)
  public ProgressHousemateResponse housemate(
      UUID householdId, UUID memberId, Authentication authentication) {
    progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    List<String> names =
        jdbc.queryForList(
            """
                SELECT u.display_name FROM household_memberships m JOIN users u ON u.id=m.user_id
                WHERE m.household_id=? AND m.user_id=? AND m.status='ACTIVE'
                """,
            String.class,
            householdId,
            memberId);
    if (names.isEmpty()) {
      throw new ResourceNotFoundException("That person isn't in this household.");
    }

    Long total =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(points), 0) FROM progress_events WHERE user_id=?",
            Long.class,
            memberId);
    int level = ProgressLevels.levelFor(total == null ? 0 : total);

    List<Integer> streaks =
        jdbc.queryForList(
            "SELECT current_streak FROM member_progress WHERE household_id=? AND user_id=?",
            Integer.class,
            householdId,
            memberId);
    int streak = streaks.isEmpty() ? 0 : streaks.getFirst();
    OrbLadder.Step orb = OrbLadder.current(streak);

    Instant now = clock.instant();
    LocalDate weekStart = ProgressScoringService.currentWeekStart(now, zone);
    WeekSnapshotReader.MemberWeek week =
        weekSnapshots.read(householdId, zone, weekStart, now).members().stream()
            .filter(member -> member.userId().equals(memberId))
            .findFirst()
            .orElse(null);
    long weekPoints =
        jdbc.queryForObject(
            """
                SELECT COALESCE(SUM(points), 0) FROM progress_events
                WHERE household_id=? AND user_id=? AND week_start=?
                  AND event_type <> 'QUEST_COMPLETED'
                """,
            Long.class,
            householdId,
            memberId,
            weekStart);
    OffsetDateTime monthStart =
        now.atZone(zone).toLocalDate().withDayOfMonth(1).atStartOfDay(zone).toOffsetDateTime();
    ProgressHousemateResponse.Stats stats =
        jdbc.queryForObject(
            """
                SELECT COUNT(*) AS total,
                       COUNT(*) FILTER (WHERE (details->>'onTime')::boolean) AS on_time
                FROM progress_events
                WHERE household_id=? AND user_id=? AND event_type='CHORE_COMPLETED'
                  AND occurred_at >= ?
                """,
            (rs, row) ->
                new ProgressHousemateResponse.Stats(
                    streak,
                    orb == null ? null : orb.orb(),
                    week == null ? 0 : week.done(),
                    week == null ? 0 : week.counted(),
                    weekPoints,
                    WeekRules.rate(rs.getLong("on_time"), rs.getLong("total"))),
            householdId,
            memberId,
            monthStart);

    List<BadgeService.FamilyState> earned =
        badgeService.states(memberId).stream()
            .filter(state -> state.tier() > 0)
            .sorted(
                Comparator.comparingDouble(
                    (BadgeService.FamilyState state) ->
                        -BadgeService.rarity(state.family(), state.tier())))
            .toList();
    List<ProgressHousemateResponse.MedalChip> medals =
        earned.stream()
            .map(
                state ->
                    new ProgressHousemateResponse.MedalChip(
                        state.family().key(),
                        state.tier(),
                        state.family().tier(state.tier()).name()))
            .toList();
    // Their monthly wall wins here, one chip per award with its count. Never the Wall of Shame.
    List<ProgressHousemateResponse.AwardChip> awards =
        jdbc
            .query(
                """
                SELECT award_key, COUNT(*) AS wins FROM monthly_awards
                WHERE household_id=? AND user_id=? AND award_key IN (?, ?, ?)
                GROUP BY award_key
                """,
                (rs, row) -> {
                  BadgeCatalog.Family family = BadgeCatalog.family(rs.getString("award_key"));
                  return new ProgressHousemateResponse.AwardChip(
                      family.key(), family.tier(1).name(), rs.getInt("wins"));
                },
                householdId,
                memberId,
                MonthRules.MVP,
                MonthRules.MOST_RELIABLE,
                MonthRules.BEST_TEAMMATE)
            .stream()
            .sorted(
                Comparator.comparingInt(
                    (ProgressHousemateResponse.AwardChip chip) ->
                        MonthRules.FAME.indexOf(chip.key())))
            .toList();

    TitleService.Worn title = titleService.worn(householdId, memberId);
    return new ProgressHousemateResponse(
        memberId,
        names.getFirst(),
        level,
        ProgressLevels.rankFor(level).displayName(),
        ProgressLevels.ringTier(level),
        new ProgressTitlesResponse.WornTitle(title.key(), title.name(), title.kind()),
        stats,
        medals,
        awards);
  }
}
