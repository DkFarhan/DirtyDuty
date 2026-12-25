package com.dirtyduty.app.service;

import com.dirtyduty.app.activity.ActivityDetails;
import com.dirtyduty.app.activity.ActivityDetails.Field;
import com.dirtyduty.app.activity.ActivityEntity;
import com.dirtyduty.app.activity.ActivityRecorder;
import com.dirtyduty.app.activity.ActivityType;
import com.dirtyduty.app.dto.household.HouseholdRemindersRequest;
import com.dirtyduty.app.dto.household.HouseholdSettingsRequest;
import com.dirtyduty.app.dto.household.HouseholdSettingsResponse;
import com.dirtyduty.app.dto.household.LeaveHouseholdRequest;
import com.dirtyduty.app.dto.household.WallOfShameRequest;
import com.dirtyduty.app.entity.HouseholdMembership;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.HouseholdRole;
import com.dirtyduty.app.entity.enums.MembershipStatus;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.repository.HouseholdMembershipRepository;
import com.dirtyduty.app.repository.UserRepository;
import java.time.DateTimeException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class HouseholdSettingsService {
  private final JdbcTemplate jdbc;
  private final HouseholdMembershipRepository membershipRepository;
  private final UserRepository userRepository;
  private final MembershipExitCleanupService membershipExitCleanupService;
  private final MembershipNotices notices;
  private final HouseholdOwnershipLimit ownershipLimit;
  private final ActivityRecorder activity;

  public HouseholdSettingsService(
      JdbcTemplate jdbc,
      HouseholdMembershipRepository membershipRepository,
      UserRepository userRepository,
      MembershipExitCleanupService membershipExitCleanupService,
      MembershipNotices notices,
      HouseholdOwnershipLimit ownershipLimit,
      ActivityRecorder activity) {
    this.jdbc = jdbc;
    this.membershipRepository = membershipRepository;
    this.userRepository = userRepository;
    this.membershipExitCleanupService = membershipExitCleanupService;
    this.notices = notices;
    this.ownershipLimit = ownershipLimit;
    this.activity = activity;
  }

  @Transactional(readOnly = true)
  public HouseholdSettingsResponse get(UUID householdId, Authentication authentication) {
    HouseholdMembership membership = activeMembership(householdId, authentication);
    return jdbc.queryForObject(
        """
                SELECT id, name, description, timezone, notification_style,
                       default_reminder_mode, created_at, progress_enabled, wall_of_shame_enabled
                FROM households WHERE id=?
                """,
        (rs, row) ->
            new HouseholdSettingsResponse(
                rs.getObject("id", UUID.class),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("timezone"),
                rs.getString("notification_style"),
                rs.getString("default_reminder_mode"),
                membership.getRole(),
                rs.getObject("created_at", OffsetDateTime.class),
                rs.getBoolean("progress_enabled"),
                rs.getBoolean("wall_of_shame_enabled")),
        householdId);
  }

  @Transactional
  public HouseholdSettingsResponse update(
      UUID householdId, HouseholdSettingsRequest request, Authentication authentication) {
    HouseholdMembership membership = activeMembership(householdId, authentication);
    if (membership.getRole() != HouseholdRole.OWNER) {
      throw new HouseholdAccessDeniedException(
          "Only the household owner can update household settings.");
    }
    String name = request.name().strip();
    String timezone = request.timezone().strip();
    String description =
        request.description() == null || request.description().isBlank()
            ? null
            : request.description().strip();
    if (name.length() < 2 || name.length() > 120) {
      throw new InvalidHouseholdException("Household name must be between 2 and 120 characters.");
    }
    if (description != null && description.length() > 2000) {
      throw new InvalidHouseholdException("Household description must be at most 2000 characters.");
    }
    try {
      ZoneId.of(timezone);
    } catch (DateTimeException exception) {
      throw new InvalidHouseholdException("A valid IANA timezone is required.");
    }
    // Existing chore schedules keep the timezone they were created with, so changing the
    // household timezone afterwards would desynchronize them. The settings form echoes the
    // stored value; accept only that value and never write the column here.
    String storedTimezone =
        jdbc.queryForObject(
            "SELECT timezone FROM households WHERE id=?", String.class, householdId);
    if (!timezone.equals(storedTimezone)) {
      throw new InvalidHouseholdException("Household timezone cannot be changed after creation.");
    }
    // Each update below reads the old value in its own statement, with the lock the update takes
    // anyway, so what is recorded as old is really what was replaced.
    ActivityDetails details =
        updated(
            """
                UPDATE households h SET name=?, description=?, updated_at=?
                FROM (SELECT id, name, description FROM households WHERE id=? FOR NO KEY UPDATE) old
                WHERE h.id=old.id
                RETURNING old.name, old.description
                """,
            (rs, row) ->
                ActivityDetails.none()
                    .change(Field.NAME, rs.getString(1), name)
                    .change(Field.DESCRIPTION, rs.getString(2), description),
            name,
            description,
            OffsetDateTime.now(ZoneOffset.UTC),
            householdId);
    recordSettings(householdId, membership, details);
    return get(householdId, authentication);
  }

  /**
   * Sets the reminder level new chores get (E13). Owners and admins only. Only chores made from now
   * on are affected: each existing chore keeps its own level.
   */
  @Transactional
  public HouseholdSettingsResponse updateReminders(
      UUID householdId, HouseholdRemindersRequest request, Authentication authentication) {
    HouseholdMembership membership = activeMembership(householdId, authentication);
    if (membership.getRole() != HouseholdRole.OWNER
        && membership.getRole() != HouseholdRole.ADMIN) {
      throw new HouseholdAccessDeniedException(
          "Only the household owner or an admin can change reminders for new chores.");
    }
    String mode = ReminderModes.parse(request == null ? null : request.defaultReminderMode());
    if (mode == null) {
      throw new InvalidHouseholdException(ReminderModes.INVALID);
    }
    ActivityDetails details =
        updated(
            """
                UPDATE households h SET default_reminder_mode=?, updated_at=?
                FROM (SELECT id, default_reminder_mode FROM households WHERE id=?
                      FOR NO KEY UPDATE) old
                WHERE h.id=old.id
                RETURNING old.default_reminder_mode
                """,
            (rs, row) -> ActivityDetails.none().change(Field.REMINDERS, rs.getString(1), mode),
            mode,
            OffsetDateTime.now(ZoneOffset.UTC),
            householdId);
    recordSettings(householdId, membership, details);
    return get(householdId, authentication);
  }

  /**
   * Switches the Wall of Shame on or off. 403 for anyone who isn't an active member, 404 while
   * Progress is off here, 403 for members who aren't the owner or an admin. A month closing at the
   * same time locks the household row first, so it sees either the old or the new value.
   */
  @Transactional
  public HouseholdSettingsResponse updateWallOfShame(
      UUID householdId, WallOfShameRequest request, Authentication authentication) {
    HouseholdMembership membership = activeMembership(householdId, authentication);
    Boolean progressEnabled =
        jdbc.queryForObject(
            "SELECT progress_enabled FROM households WHERE id=?", Boolean.class, householdId);
    if (!Boolean.TRUE.equals(progressEnabled)) {
      throw new ResourceNotFoundException("Progress is not enabled for this household.");
    }
    if (membership.getRole() != HouseholdRole.OWNER
        && membership.getRole() != HouseholdRole.ADMIN) {
      throw new HouseholdAccessDeniedException(
          "Only the household owner or an admin can change the Wall of Shame.");
    }
    if (request == null || request.enabled() == null) {
      throw new InvalidHouseholdException("Say whether the Wall of Shame is on or off.");
    }
    ActivityDetails details =
        updated(
            """
                UPDATE households h
                SET wall_of_shame_enabled=?, updated_at=?,
                    wall_of_shame_changed_at=CASE WHEN h.wall_of_shame_enabled IS DISTINCT FROM ?
                                                  THEN NOW() ELSE h.wall_of_shame_changed_at END
                FROM (SELECT id, wall_of_shame_enabled FROM households WHERE id=?
                      FOR NO KEY UPDATE) old
                WHERE h.id=old.id
                RETURNING old.wall_of_shame_enabled
                """,
            (rs, row) ->
                ActivityDetails.none()
                    .change(Field.WALL_OF_SHAME, rs.getBoolean(1), request.enabled()),
            request.enabled(),
            OffsetDateTime.now(ZoneOffset.UTC),
            request.enabled(),
            householdId);
    recordSettings(householdId, membership, details);
    return get(householdId, authentication);
  }

  @Transactional
  public void leave(
      UUID householdId, LeaveHouseholdRequest request, Authentication authentication) {
    membershipExitCleanupService.lockHousehold(householdId);
    HouseholdMembership membership = activeMembership(householdId, authentication);
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);

    if (membership.getRole() == HouseholdRole.OWNER) {
      if (request == null || request.newOwnerUserId() == null) {
        throw new HouseholdAccessDeniedException(
            "Transfer ownership to another active member before leaving the household.");
      }
      UUID newOwnerUserId = request.newOwnerUserId();
      if (newOwnerUserId.equals(membership.getUser().getId())) {
        throw new InvalidHouseholdException(
            "The current owner cannot transfer ownership to themselves.");
      }

      HouseholdMembership targetMembership =
          membershipRepository
              .findByHousehold_IdAndUser_Id(householdId, newOwnerUserId)
              .filter(candidate -> candidate.getStatus() == MembershipStatus.ACTIVE)
              .orElseThrow(
                  () ->
                      new ResourceNotFoundException(
                          "New owner must be an active household member."));

      if (targetMembership.getRole() == HouseholdRole.OWNER) {
        throw new InvalidHouseholdException("The target member is already the household owner.");
      }

      // Both user rows in ID order, before recording the exit on one of them.
      membershipExitCleanupService.lockExistingUsers(
          java.util.List.of(membership.getUser().getId(), newOwnerUserId));
      ownershipLimit.requireRoomToReceive(newOwnerUserId);
      membershipExitCleanupService.requireAbleToOwn(newOwnerUserId);

      membershipExitCleanupService.recordExit(
          membership.getUser().getId(), householdId, MembershipStatus.LEFT, now);
      membership.setRole(HouseholdRole.MEMBER);
      membership.setStatus(MembershipStatus.LEFT);
      membership.setLeftAt(now);
      targetMembership.setRole(HouseholdRole.OWNER);
      membershipRepository.saveAll(java.util.List.of(membership, targetMembership));
      activity.record(
          householdId,
          membership.getUser().getId(),
          ActivityType.OWNERSHIP_TRANSFERRED,
          ActivityEntity.HOUSEHOLD_MEMBERSHIP,
          newOwnerUserId,
          ActivityDetails.about(newOwnerUserId)
              .change(Field.OWNER, membership.getUser().getId(), newOwnerUserId));
      recordLeft(householdId, membership.getUser().getId());
      membershipExitCleanupService.cleanupMembershipExit(householdId, membership.getUser().getId());
      notices.ownerChanged(
          householdId,
          targetMembership.getUser().getId(),
          targetMembership.getUser().getDisplayName(),
          membership.getUser().getId());
      return;
    }

    membershipExitCleanupService.recordExit(
        membership.getUser().getId(), householdId, MembershipStatus.LEFT, now);
    membership.setStatus(MembershipStatus.LEFT);
    membership.setLeftAt(now);
    membership.setRole(HouseholdRole.MEMBER);
    membershipRepository.save(membership);
    recordLeft(householdId, membership.getUser().getId());
    membershipExitCleanupService.cleanupMembershipExit(householdId, membership.getUser().getId());
  }

  @Transactional
  public void leaveForAccountDeletion(HouseholdMembership membership) {
    if (membership.getStatus() != MembershipStatus.ACTIVE
        || membership.getRole() == HouseholdRole.OWNER) {
      throw new IllegalStateException(
          "Only active non-owner memberships can be left during account deletion.");
    }
    UUID householdId = membership.getHousehold().getId();
    UUID userId = membership.getUser().getId();
    // Account deletion has already acquired all affected household locks in ID order.
    membershipExitCleanupService.lockHousehold(householdId);
    membership.setStatus(MembershipStatus.LEFT);
    membership.setLeftAt(OffsetDateTime.now(ZoneOffset.UTC));
    membership.setRole(HouseholdRole.MEMBER);
    membershipRepository.save(membership);
    recordLeft(householdId, userId);
    membershipExitCleanupService.cleanupMembershipExit(householdId, userId, userId, true);
  }

  /** Before the clean-up, whose automatic changes it caused. */
  private void recordLeft(UUID householdId, UUID userId) {
    activity.record(
        householdId,
        userId,
        ActivityType.MEMBER_LEFT,
        ActivityEntity.HOUSEHOLD_MEMBERSHIP,
        userId,
        ActivityDetails.about(userId));
  }

  /** One household's update, returning what changed. No row: it was deleted meanwhile. */
  private ActivityDetails updated(
      String sql, RowMapper<ActivityDetails> changes, Object... arguments) {
    return jdbc.query(sql, changes, arguments).stream()
        .findFirst()
        .orElseThrow(
            () ->
                new HouseholdAccessDeniedException(
                    "You are not an active member of this household."));
  }

  private void recordSettings(
      UUID householdId, HouseholdMembership membership, ActivityDetails details) {
    if (details.changed()) {
      activity.record(
          householdId,
          membership.getUser().getId(),
          ActivityType.HOUSEHOLD_SETTINGS_CHANGED,
          ActivityEntity.HOUSEHOLD,
          householdId,
          details);
    }
  }

  private HouseholdMembership activeMembership(UUID householdId, Authentication authentication) {
    User user = currentUser(authentication);
    return membershipRepository
        .findByHousehold_IdAndUser_Id(householdId, user.getId())
        .filter(membership -> membership.getStatus() == MembershipStatus.ACTIVE)
        .orElseThrow(
            () ->
                new HouseholdAccessDeniedException(
                    "You are not an active member of this household."));
  }

  private User currentUser(Authentication authentication) {
    if (authentication == null || authentication.getName() == null) {
      throw new HouseholdAccessDeniedException("Authentication is required.");
    }
    return userRepository
        .findByEmailIgnoreCase(authentication.getName())
        .orElseThrow(() -> new ResourceNotFoundException("Authenticated user was not found."));
  }
}
