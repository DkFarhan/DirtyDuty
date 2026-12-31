package com.dirtyduty.app.service;

import com.dirtyduty.app.activity.ActivityDetails;
import com.dirtyduty.app.activity.ActivityDetails.Field;
import com.dirtyduty.app.activity.ActivityEntity;
import com.dirtyduty.app.activity.ActivityRecorder;
import com.dirtyduty.app.activity.ActivityType;
import com.dirtyduty.app.analytics.ProductEvents;
import com.dirtyduty.app.dto.household.CreateHouseholdRequest;
import com.dirtyduty.app.dto.household.DeleteHouseholdRequest;
import com.dirtyduty.app.dto.household.HouseholdRemovalResponse;
import com.dirtyduty.app.dto.household.HouseholdResponse;
import com.dirtyduty.app.dto.household.RemoveMemberResponse;
import com.dirtyduty.app.entity.Household;
import com.dirtyduty.app.entity.HouseholdMembership;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.HouseholdRole;
import com.dirtyduty.app.entity.enums.MembershipStatus;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.mapper.HouseholdMapper;
import com.dirtyduty.app.repository.ChoreCategoryRepository;
import com.dirtyduty.app.repository.HouseholdMembershipRepository;
import com.dirtyduty.app.repository.HouseholdRepository;
import com.dirtyduty.app.repository.UserRepository;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

@Service
public class HouseholdService {

  private final HouseholdRepository householdRepository;
  private final HouseholdMembershipRepository householdMembershipRepository;
  private final ChoreCategoryRepository choreCategoryRepository;
  private final MembershipExitCleanupService membershipExitCleanupService;
  private final UserRepository userRepository;
  private final JdbcTemplate jdbc;
  private final PasswordRecheckService passwordRecheck;
  private final HouseholdOwnershipLimit ownershipLimit;
  private final TransactionTemplate transactions;
  private final TransactionTemplate readOnly;
  private final MembershipNotices notices;
  private final ProductEvents productEvents;
  private final ActivityRecorder activity;

  public HouseholdService(
      HouseholdRepository householdRepository,
      HouseholdMembershipRepository householdMembershipRepository,
      ChoreCategoryRepository choreCategoryRepository,
      UserRepository userRepository,
      MembershipExitCleanupService membershipExitCleanupService,
      JdbcTemplate jdbc,
      PasswordRecheckService passwordRecheck,
      HouseholdOwnershipLimit ownershipLimit,
      PlatformTransactionManager transactionManager,
      MembershipNotices notices,
      ProductEvents productEvents,
      ActivityRecorder activity) {
    this.householdRepository = householdRepository;
    this.householdMembershipRepository = householdMembershipRepository;
    this.choreCategoryRepository = choreCategoryRepository;
    this.membershipExitCleanupService = membershipExitCleanupService;
    this.userRepository = userRepository;
    this.jdbc = jdbc;
    this.passwordRecheck = passwordRecheck;
    this.ownershipLimit = ownershipLimit;
    this.transactions = new TransactionTemplate(transactionManager);
    this.readOnly = new TransactionTemplate(transactionManager);
    this.readOnly.setReadOnly(true);
    this.notices = notices;
    this.productEvents = productEvents;
    this.activity = activity;
  }

  @Transactional(readOnly = true)
  public List<HouseholdResponse> listCurrentUserHouseholds(Authentication authentication) {
    User user = resolveUser(authentication);
    return householdMembershipRepository.findHouseholdsByUserAndStatus(
        user.getId(), MembershipStatus.ACTIVE);
  }

  /**
   * The household the user was removed from, when that is why they have none now (F67): they are in
   * no household and their last exit, kept on their user row, was an owner or admin removing them
   * (not leaving, and not a household being deleted). The name is the copy taken then, so it
   * survives that household's deletion, and a later household that was deleted can't bring an older
   * removal back. Empty otherwise. Read-only; no lock.
   */
  @Transactional(readOnly = true)
  public java.util.Optional<HouseholdRemovalResponse> lastRemoval(Authentication authentication) {
    User user = resolveUser(authentication);
    return jdbc
        .query(
            """
                SELECT u.last_exit_household_name FROM users u
                WHERE u.id=? AND u.last_exit_kind='REMOVED'
                  AND NOT EXISTS (SELECT 1 FROM household_memberships m
                                  WHERE m.user_id=u.id AND m.status='ACTIVE')
                """,
            (rs, row) -> new HouseholdRemovalResponse(rs.getString("last_exit_household_name")),
            user.getId())
        .stream()
        .findFirst();
  }

  @Transactional
  public HouseholdResponse createHousehold(
      CreateHouseholdRequest request, Authentication authentication) {
    return createHousehold(request, authentication, null);
  }

  /**
   * As above. {@code again}: the same request was first sent that many seconds ago and its answer
   * never arrived. If it was saved after all, that household is the answer, not a second one.
   */
  @Transactional
  public HouseholdResponse createHousehold(
      CreateHouseholdRequest request, Authentication authentication, Integer again) {
    OffsetDateTime firstSentAt = SentAgain.firstSentAt(again, OffsetDateTime.now());
    User user = resolveUser(authentication);
    if (!membershipExitCleanupService.lockActiveUser(user.getId())) {
      throw new HouseholdAccessDeniedException("Authenticated user is unavailable.");
    }
    String name = request.name().strip();
    String timezone = request.timezone().strip();
    if (name.length() < 2 || name.length() > 120) {
      throw new InvalidHouseholdException("Household name must be between 2 and 120 characters.");
    }
    if (timezone.length() > 100 || !ZoneId.getAvailableZoneIds().contains(timezone)) {
      throw new InvalidHouseholdException("A valid IANA timezone is required.");
    }

    if (firstSentAt != null) {
      List<UUID> saved =
          jdbc.queryForList(
              """
                  SELECT h.id FROM households h
                  JOIN household_memberships m ON m.household_id=h.id AND m.user_id=?
                  WHERE h.created_by_user_id=m.user_id AND h.name=?
                    AND m.role='OWNER' AND m.status='ACTIVE'
                    AND h.created_at>?
                  ORDER BY h.created_at DESC LIMIT 1
                  """,
              UUID.class,
              user.getId(),
              name,
              firstSentAt);
      if (!saved.isEmpty()) {
        return HouseholdMapper.toResponse(
            householdRepository.findById(saved.getFirst()).orElseThrow(), HouseholdRole.OWNER);
      }
    }

    Household household = new Household();
    household.setName(name);
    household.setTimezone(timezone);
    String description =
        request.description() == null || request.description().isBlank()
            ? null
            : request.description().strip();
    if (description != null && description.length() > 2000) {
      throw new InvalidHouseholdException("Household description must be at most 2000 characters.");
    }
    household.setDescription(description);
    household.setCreatedByUser(user);
    ownershipLimit.requireRoomToCreate(user.getId());
    householdRepository.save(household);

    ChoreCategoryDefaults.ensureFor(household, choreCategoryRepository);

    HouseholdMembership ownerMembership = new HouseholdMembership();
    ownerMembership.setHousehold(household);
    ownerMembership.setUser(user);
    ownerMembership.setRole(HouseholdRole.OWNER);
    ownerMembership.setStatus(MembershipStatus.ACTIVE);
    ownerMembership.setJoinedAt(OffsetDateTime.now(ZoneOffset.UTC));
    householdMembershipRepository.save(ownerMembership);
    // In a household again: an earlier exit no longer explains anything.
    membershipExitCleanupService.clearExit(user.getId());
    productEvents.joinedHousehold(user.getId(), household.getId(), true);
    // The household and membership rows must exist before an event can refer to them.
    householdMembershipRepository.flush();
    activity.record(
        household.getId(),
        user.getId(),
        ActivityType.HOUSEHOLD_CREATED,
        ActivityEntity.HOUSEHOLD,
        household.getId(),
        ActivityDetails.titled(name));

    return HouseholdMapper.toResponse(household, HouseholdRole.OWNER);
  }

  /**
   * The password is checked first, before the household is locked; the deletion then checks
   * everything again under the lock, and that the password is still the one checked.
   */
  public void deleteHousehold(
      UUID householdId,
      DeleteHouseholdRequest request,
      Authentication authentication,
      boolean recentlyReauthenticated,
      String sourceIp) {
    if (request == null) {
      throw new InvalidHouseholdException("Household name and password are required.");
    }
    String checkedHash =
        readOnly
            .execute(status -> requireDeletable(householdId, request, authentication).owner())
            .getPasswordHash();
    if (checkedHash == null) {
      if (!recentlyReauthenticated) {
        throw new HouseholdAccessDeniedException("Recent Google reauthentication is required.");
      }
    } else if (!passwordRecheck.matches(
        authentication.getName(), sourceIp, request.password(), checkedHash)) {
      throw new HouseholdAccessDeniedException("Current password is incorrect.");
    }
    transactions.executeWithoutResult(
        status -> {
          membershipExitCleanupService.lockHousehold(householdId);
          Deletable deletable = requireDeletable(householdId, request, authentication);
          if (!Objects.equals(checkedHash, deletable.owner().getPasswordHash())) {
            throw new HouseholdAccessDeniedException("Current password is incorrect.");
          }
          deleteLockedHousehold(householdId, deletable.household());
        });
  }

  public void deleteHousehold(
      UUID householdId, DeleteHouseholdRequest request, Authentication authentication) {
    deleteHousehold(
        householdId, request, authentication, false, "direct-service:" + authentication.getName());
  }

  private record Deletable(User owner, Household household) {}

  /** The caller owns this household and typed its name. */
  private Deletable requireDeletable(
      UUID householdId, DeleteHouseholdRequest request, Authentication authentication) {
    User user = resolveUser(authentication);
    HouseholdMembership membership =
        householdMembershipRepository
            .findByHousehold_IdAndUser_Id(householdId, user.getId())
            .filter(existing -> existing.getStatus() == MembershipStatus.ACTIVE)
            .orElseThrow(
                () ->
                    new HouseholdAccessDeniedException(
                        "You are not an active member of this household."));
    if (membership.getRole() != HouseholdRole.OWNER) {
      throw new HouseholdAccessDeniedException(
          "Only the household owner can permanently delete it.");
    }

    Household household =
        householdRepository
            .findById(householdId)
            .orElseThrow(() -> new ResourceNotFoundException("Household was not found."));
    if (!Objects.equals(household.getName(), request.householdName())) {
      throw new InvalidHouseholdException("Household name does not match.");
    }
    return new Deletable(user, household);
  }

  private void deleteLockedHousehold(UUID householdId, Household household) {
    // Every member leaves with the household: their last exit is LEFT (nobody removed them),
    // with the name copied before the household goes. Users are locked in ID order after the
    // household and before its schedules, as account deletion and the scheduler do.
    List<UUID> members =
        jdbc.queryForList(
            "SELECT user_id FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
            UUID.class,
            householdId);
    OffsetDateTime deletedAt = OffsetDateTime.now(ZoneOffset.UTC);
    for (UUID member : membershipExitCleanupService.lockExistingUsers(members)) {
      membershipExitCleanupService.recordExit(
          member, householdId, MembershipStatus.LEFT, deletedAt);
    }
    membershipExitCleanupService.lockHouseholdSchedules(householdId);
    membershipExitCleanupService.deleteHouseholdNotifications(householdId);
    jdbc.update("DELETE FROM notification_events WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM activity_events WHERE household_id = ?", householdId);
    // Recipients and reads go with their posts.
    jdbc.update("DELETE FROM board_posts WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM board_post_series WHERE household_id = ?", householdId);
    // Items go with their lists.
    jdbc.update("DELETE FROM board_lists WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM board_list_item_names WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE household_id = ?", householdId);
    // Progress: the ledger and weekly results reference memberships; weeks and running state
    // hang off the household.
    jdbc.update("DELETE FROM progress_events WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM weekly_results WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM member_progress WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM household_weeks WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM household_progress WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM chore_completions WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM chore_assignments WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM chore_schedules WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM chores WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM chore_categories WHERE household_id = ?", householdId);
    jdbc.update("DELETE FROM household_memberships WHERE household_id = ?", householdId);
    householdRepository.delete(household);
  }

  @Transactional
  public void updateMemberRole(
      UUID householdId, UUID targetUserId, HouseholdRole newRole, Authentication authentication) {
    membershipExitCleanupService.lockHousehold(householdId);
    User actorUser = resolveUser(authentication);
    HouseholdMembership actorMembership = requireActiveMembership(householdId, actorUser.getId());
    if (actorMembership.getRole() != HouseholdRole.OWNER
        && actorMembership.getRole() != HouseholdRole.ADMIN) {
      throw new HouseholdAccessDeniedException(
          "Only owners and admins can manage household roles.");
    }
    if (newRole == null) {
      throw new InvalidHouseholdException("A valid role is required.");
    }
    if (newRole == HouseholdRole.OWNER) {
      throw new InvalidHouseholdException(
          "Ownership must be transferred through the ownership transfer flow.");
    }

    HouseholdMembership targetMembership =
        householdMembershipRepository
            .findByHousehold_IdAndUser_Id(householdId, targetUserId)
            .filter(membership -> membership.getStatus() == MembershipStatus.ACTIVE)
            .orElseThrow(
                () ->
                    new ResourceNotFoundException(
                        "Target member was not found in this household."));

    if (targetMembership.getUser().getId().equals(actorUser.getId())) {
      throw new HouseholdAccessDeniedException("A member cannot change their own role here.");
    }
    if (actorMembership.getRole() == HouseholdRole.ADMIN
        && targetMembership.getRole() == HouseholdRole.OWNER) {
      throw new HouseholdAccessDeniedException("Admins cannot change the household owner.");
    }
    if (actorMembership.getRole() == HouseholdRole.ADMIN
        && targetMembership.getRole() == HouseholdRole.ADMIN) {
      throw new HouseholdAccessDeniedException("Admins cannot change another admin's role.");
    }

    HouseholdRole previousRole = targetMembership.getRole();
    if (previousRole == newRole) {
      return;
    }
    targetMembership.setRole(newRole);
    householdMembershipRepository.save(targetMembership);
    activity.record(
        householdId,
        actorUser.getId(),
        newRole == HouseholdRole.ADMIN ? ActivityType.MEMBER_PROMOTED : ActivityType.MEMBER_DEMOTED,
        ActivityEntity.HOUSEHOLD_MEMBERSHIP,
        targetUserId,
        ActivityDetails.about(targetUserId).change(Field.ROLE, previousRole, newRole));
  }

  @Transactional
  public RemoveMemberResponse removeMember(
      UUID householdId, UUID targetUserId, Authentication authentication) {
    membershipExitCleanupService.lockHousehold(householdId);
    User actorUser = resolveUser(authentication);
    HouseholdMembership actorMembership = requireActiveMembership(householdId, actorUser.getId());
    if (actorMembership.getRole() != HouseholdRole.OWNER
        && actorMembership.getRole() != HouseholdRole.ADMIN) {
      throw new HouseholdAccessDeniedException(
          "Only owners and admins can remove household members.");
    }

    HouseholdMembership targetMembership =
        householdMembershipRepository
            .findByHousehold_IdAndUser_Id(householdId, targetUserId)
            .filter(membership -> membership.getStatus() == MembershipStatus.ACTIVE)
            .orElseThrow(
                () ->
                    new ResourceNotFoundException(
                        "Target member was not found in this household."));

    if (targetMembership.getUser().getId().equals(actorUser.getId())) {
      throw new HouseholdAccessDeniedException(
          "Use the leave flow to remove yourself from a household.");
    }
    if (targetMembership.getRole() == HouseholdRole.OWNER) {
      throw new HouseholdAccessDeniedException(
          "Transfer ownership before removing the household owner.");
    }
    if (actorMembership.getRole() == HouseholdRole.ADMIN
        && targetMembership.getRole() == HouseholdRole.ADMIN) {
      throw new HouseholdAccessDeniedException("Admins cannot remove other admins.");
    }

    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    // The user row before the membership (households, users, memberships, then schedules).
    membershipExitCleanupService.recordExit(
        targetUserId, householdId, MembershipStatus.REMOVED, now);
    targetMembership.setStatus(MembershipStatus.REMOVED);
    targetMembership.setLeftAt(now);
    targetMembership.setRole(HouseholdRole.MEMBER);
    // The household link current now stays closed to them; a reset opens the new one.
    targetMembership.setRemovedAtLinkVersion(
        jdbc.queryForObject(
            "SELECT invite_link_version FROM households WHERE id=?", Integer.class, householdId));
    householdMembershipRepository.save(targetMembership);
    // Before the clean-up, whose automatic changes it caused.
    activity.record(
        householdId,
        actorUser.getId(),
        ActivityType.MEMBER_REMOVED,
        ActivityEntity.HOUSEHOLD_MEMBERSHIP,
        targetUserId,
        ActivityDetails.about(targetUserId));
    int pausedScheduleCount =
        membershipExitCleanupService.cleanupMembershipExit(
            householdId, targetUserId, actorUser.getId());

    return new RemoveMemberResponse(
        pausedScheduleCount > 0
            ? "Member removed. "
                + pausedScheduleCount
                + " chore schedule"
                + (pausedScheduleCount == 1 ? " was" : "s were")
                + " paused because they no longer had enough eligible members."
            : "Member removed from the household.",
        pausedScheduleCount);
  }

  @Transactional
  public void transferOwnership(
      UUID householdId, UUID targetUserId, Authentication authentication) {
    membershipExitCleanupService.lockHousehold(householdId);
    User actorUser = resolveUser(authentication);
    HouseholdMembership actorMembership = requireActiveMembership(householdId, actorUser.getId());
    if (actorMembership.getRole() != HouseholdRole.OWNER) {
      throw new HouseholdAccessDeniedException("Only the household owner can transfer ownership.");
    }
    if (targetUserId.equals(actorUser.getId())) {
      throw new InvalidHouseholdException(
          "The household owner cannot transfer ownership to themselves.");
    }

    // The new owner's user row after the household and before memberships, as everywhere.
    if (householdMembershipRepository.existsByHousehold_IdAndUser_IdAndStatus(
        householdId, targetUserId, MembershipStatus.ACTIVE)) {
      membershipExitCleanupService.lockExistingUsers(List.of(targetUserId));
      ownershipLimit.requireRoomToReceive(targetUserId);
      membershipExitCleanupService.requireAbleToOwn(targetUserId);
    }

    List<HouseholdMembership> activeMembers =
        householdMembershipRepository.findByHousehold_IdAndStatusForUpdate(
            householdId, MembershipStatus.ACTIVE);
    HouseholdMembership targetMembership =
        activeMembers.stream()
            .filter(membership -> membership.getUser().getId().equals(targetUserId))
            .findFirst()
            .orElseThrow(
                () ->
                    new ResourceNotFoundException(
                        "Target member was not found in this household."));

    if (targetMembership.getRole() == HouseholdRole.OWNER) {
      throw new InvalidHouseholdException("The target member is already the household owner.");
    }

    for (HouseholdMembership membership : activeMembers) {
      if (membership.getUser().getId().equals(targetUserId)) {
        membership.setRole(HouseholdRole.OWNER);
      } else if (membership.getUser().getId().equals(actorUser.getId())) {
        membership.setRole(HouseholdRole.ADMIN);
      } else if (membership.getRole() == HouseholdRole.OWNER) {
        membership.setRole(HouseholdRole.ADMIN);
      }
    }

    householdMembershipRepository.saveAll(activeMembers);
    notices.ownerChanged(
        householdId, targetUserId, targetMembership.getUser().getDisplayName(), actorUser.getId());
    activity.record(
        householdId,
        actorUser.getId(),
        ActivityType.OWNERSHIP_TRANSFERRED,
        ActivityEntity.HOUSEHOLD_MEMBERSHIP,
        targetUserId,
        ActivityDetails.about(targetUserId).change(Field.OWNER, actorUser.getId(), targetUserId));
  }

  private HouseholdMembership requireActiveMembership(UUID householdId, UUID userId) {
    return householdMembershipRepository
        .findByHousehold_IdAndUser_Id(householdId, userId)
        .filter(membership -> membership.getStatus() == MembershipStatus.ACTIVE)
        .orElseThrow(
            () ->
                new HouseholdAccessDeniedException(
                    "You are not an active member of this household."));
  }

  private User resolveUser(Authentication authentication) {
    if (authentication == null || authentication.getName() == null) {
      throw new HouseholdAccessDeniedException("Authentication is required.");
    }
    return userRepository
        .findByEmailIgnoreCase(authentication.getName())
        .orElseThrow(
            () -> new HouseholdAccessDeniedException("Authenticated user is unavailable."));
  }
}
