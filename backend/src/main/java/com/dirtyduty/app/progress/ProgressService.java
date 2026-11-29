package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.entity.enums.MembershipStatus;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.repository.HouseholdMembershipRepository;
import com.dirtyduty.app.repository.UserRepository;
import java.time.LocalDate;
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

  public ProgressService(
      JdbcTemplate jdbc,
      UserRepository userRepository,
      HouseholdMembershipRepository membershipRepository,
      ProgressScoringService scoringService) {
    this.jdbc = jdbc;
    this.userRepository = userRepository;
    this.membershipRepository = membershipRepository;
    this.scoringService = scoringService;
  }

  @Transactional(readOnly = true)
  public ProgressMeResponse me(UUID householdId, Authentication authentication) {
    UUID userId = requireActiveMember(householdId, authentication);
    List<Map<String, Object>> households =
        jdbc.queryForList(
            "SELECT progress_enabled, timezone FROM households WHERE id=?", householdId);
    if (households.isEmpty()
        || !Boolean.TRUE.equals(households.getFirst().get("progress_enabled"))) {
      throw new ResourceNotFoundException(NOT_ENABLED);
    }
    String timezone = (String) households.getFirst().get("timezone");

    long total =
        jdbc.queryForObject(
            "SELECT COALESCE(SUM(points), 0) FROM progress_events WHERE user_id=?",
            Long.class,
            userId);
    int level = ProgressLevels.levelFor(total);
    ProgressLevels.Rank next = ProgressLevels.nextRank(level);

    LocalDate weekStart = scoringService.currentWeekStart(ProgressScoringService.zone(timezone));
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
                """,
            (rs, row) ->
                new ProgressMeResponse.ThisWeek(
                    weekStart, rs.getLong("points"), rs.getLong("on_time"), rs.getLong("late")),
            householdId,
            userId,
            weekStart);

    return new ProgressMeResponse(
        total,
        level,
        ProgressLevels.rankFor(level).displayName(),
        total - ProgressLevels.pointsToReach(level),
        level < ProgressLevels.MAX_LEVEL ? ProgressLevels.costOfLevel(level) : null,
        next == null
            ? null
            : new ProgressMeResponse.NextRank(next.displayName(), next.firstLevel()),
        thisWeek);
  }

  /** The same active-member check the chore endpoints use (403 for anyone else). */
  private UUID requireActiveMember(UUID householdId, Authentication authentication) {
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
