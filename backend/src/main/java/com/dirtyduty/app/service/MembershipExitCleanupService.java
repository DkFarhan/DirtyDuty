package com.dirtyduty.app.service;

import com.dirtyduty.app.activity.ActivityDetails;
import com.dirtyduty.app.activity.ActivityEntity;
import com.dirtyduty.app.activity.ActivityRecorder;
import com.dirtyduty.app.activity.ActivityType;
import com.dirtyduty.app.entity.ChoreSchedule;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.MembershipStatus;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.notification.NotificationNames;
import com.dirtyduty.app.notification.PersonNames;
import com.dirtyduty.app.repository.ChoreScheduleRepository;
import jakarta.persistence.EntityManager;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Shared lock order: household first; lifecycle-specific user/membership, schedule, and assignment
 * locks next; notification/delivery rows after those; push subscriptions last. Scheduler work takes
 * household and recipient-user locks before notifications and never acquires assignment locks after
 * notification rows.
 */
@Service
public class MembershipExitCleanupService {
  private static final String HOUSEHOLD_NOTIFICATION_IDS =
      """
      SELECT n.id
      FROM notifications n
      LEFT JOIN notification_events e ON e.id = n.event_id
      WHERE %s
        AND (
          e.household_id = ?
          OR (
            (e.id IS NULL OR e.household_id IS NULL)
            AND (
              (n.reference_type = 'HOUSEHOLD' AND n.reference_id = ?)
              OR (e.reference_type = 'HOUSEHOLD' AND e.reference_id = ?)
              OR (
                n.reference_type = 'CHORE_ASSIGNMENT'
                AND EXISTS (
                  SELECT 1 FROM chore_assignments a
                  WHERE a.id = n.reference_id AND a.household_id = ?
                )
              )
              OR (
                e.reference_type = 'CHORE_ASSIGNMENT'
                AND EXISTS (
                  SELECT 1 FROM chore_assignments a
                  WHERE a.id = e.reference_id AND a.household_id = ?
                )
              )
              OR (
                n.reference_type = 'CHORE_SCHEDULE'
                AND EXISTS (
                  SELECT 1 FROM chore_schedules s
                  WHERE s.id = n.reference_id AND s.household_id = ?
                )
              )
              OR (
                e.reference_type = 'CHORE_SCHEDULE'
                AND EXISTS (
                  SELECT 1 FROM chore_schedules s
                  WHERE s.id = e.reference_id AND s.household_id = ?
                )
              )
            )
          )
        )
      """;

  private final JdbcTemplate jdbc;
  private final ChoreScheduleRepository scheduleRepository;
  private final EntityManager entityManager;
  private final ChoreRequestService choreRequests;
  private final ObjectProvider<OccurrenceService> occurrences;
  private final MembershipNotices notices;
  private final ActivityRecorder activity;
  private final AutomaticTurnChanges turnChanges;

  public MembershipExitCleanupService(
      JdbcTemplate jdbc,
      ChoreScheduleRepository scheduleRepository,
      EntityManager entityManager,
      ChoreRequestService choreRequests,
      ObjectProvider<OccurrenceService> occurrences,
      MembershipNotices notices,
      ActivityRecorder activity,
      AutomaticTurnChanges turnChanges) {
    this.jdbc = jdbc;
    this.scheduleRepository = scheduleRepository;
    this.entityManager = entityManager;
    this.choreRequests = choreRequests;
    this.occurrences = occurrences;
    this.notices = notices;
    this.activity = activity;
    this.turnChanges = turnChanges;
  }

  /**
   * What leaving did to the leaver's chores: re-planned ({@code carryOn}), or left with nobody
   * ({@code nobodyLeft}); {@code needSomeone} is the part of those that only now needs someone
   * (owners and admins are told about these).
   */
  private record ScheduleOutcome(
      List<ChoreSchedule> carryOn,
      List<ChoreSchedule> nobodyLeft,
      List<ChoreSchedule> needSomeone) {}

  /** As below, for someone leaving on their own (leaving, or deleting their account). */
  @Transactional(propagation = Propagation.MANDATORY)
  public int cleanupMembershipExit(UUID householdId, UUID userId) {
    return cleanupMembershipExit(householdId, userId, userId);
  }

  /**
   * Everything that follows a member leaving, being removed or deleting their account (the same in
   * each case). PENDING turns are reconciled; SUBMITTED and completed ones keep their audit and
   * approval state. An overdue turn stays with whoever shared it; a repeating chore's is closed,
   * not done, and a one-time chore goes to someone else with a new deadline.
   *
   * <p>Their chores carry on with the people still in them, at once: a rotation is re-planned to
   * the others with no gaps, a group chore carries on without them. A chore that only they did
   * "needs someone": it is paused with its upcoming turns cancelled, and owners and admins are told
   * once. Then the household hears they left, and anyone whose next turn moved is told. {@code
   * actorId} (who did it) is never told about it. Returns how many chores now need someone.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public int cleanupMembershipExit(UUID householdId, UUID userId, UUID actorId) {
    return cleanupMembershipExit(householdId, userId, actorId, false);
  }

  /**
   * As above. {@code accountDeleted}: they are deleting their account, so the notices never carry
   * their name, only "Former member".
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public int cleanupMembershipExit(
      UUID householdId, UUID userId, UUID actorId, boolean accountDeleted) {
    lockHousehold(householdId);
    entityManager.flush();
    // The household's own date on the scheduling clock, so the turns cancelled here are exactly
    // the ones the re-plan fills (not the database server's date).
    LocalDate today = notices.today(householdId);
    Map<UUID, Map<UUID, MembershipNotices.Turn>> turnsBefore = notices.nextTurns(householdId);
    Map<UUID, AutomaticTurnChanges.Turn> upcomingBefore = turnChanges.upcoming(householdId);
    String realName =
        jdbc.queryForObject("SELECT display_name FROM users WHERE id=?", String.class, userId);
    String memberName = accountDeleted ? MemberNames.FORMER_MEMBER : realName;

    List<UUID> scheduleIds =
        jdbc.query(
            """
            SELECT id FROM chore_schedules
            WHERE household_id=?
              AND (
                fixed_assignee_user_id=?
                OR (
                  assignment_strategy IN ('FIXED', 'ROUND_ROBIN', 'RANDOM', 'BALANCED')
                  AND jsonb_exists(strategy_config->'participantUserIds', ?)
                )
                  OR id IN (
                    SELECT a.schedule_id
                    FROM chore_assignments a
                    WHERE a.household_id=? AND a.schedule_id IS NOT NULL
                      AND a.status='PENDING'
                      AND (
                        a.assigned_to_user_id=?
                        OR EXISTS (
                          SELECT 1 FROM chore_assignment_assignees aa
                          WHERE aa.assignment_id=a.id AND aa.household_id=a.household_id
                            AND aa.user_id=?
                        )
                      )
                  )
                )
            ORDER BY id
            FOR UPDATE
            """,
            (rs, row) -> rs.getObject("id", UUID.class),
            householdId,
            userId,
            userId.toString(),
            householdId,
            userId,
            userId);

    ScheduleOutcome outcome = reconcileSchedules(scheduleIds, userId);
    entityManager.flush();
    Overdue overdue = reconcileAssignments(householdId, userId, today);
    cancelTurnsWithNobodyLeft(householdId, outcome.nobodyLeft(), today);
    // Their hand-off and swap requests close, and any whose chores just changed (E11).
    choreRequests.closeForMember(householdId, userId);
    cleanupAway(householdId, userId);
    cleanupBoard(householdId, userId);
    cancelMemberNotifications(householdId, userId);
    entityManager.flush();

    // The chores they were in carry on with the others now, not on the next generation pass.
    OccurrenceService occurrenceService = occurrences.getObject();
    List<ActivityToRecord> handedOn = handOnOverdue(userId, overdue.oneTime(), scheduleIds);
    Set<UUID> handedOnSchedules = new java.util.HashSet<>();
    overdue.oneTime().forEach(turn -> handedOnSchedules.add(turn.scheduleId()));
    for (ChoreSchedule schedule : outcome.carryOn()) {
      if (!handedOnSchedules.contains(schedule.getId())) {
        occurrenceService.replanAfterExit(schedule);
      }
    }
    entityManager.flush();
    recordOverdue(householdId, overdue.closed(), handedOn);
    turnChanges.record(householdId, upcomingBefore, ActivityDetails.Reason.MEMBER_LEFT);
    for (ChoreSchedule schedule : outcome.needSomeone()) {
      activity.record(
          householdId,
          null,
          ActivityType.CHORE_PAUSED,
          ActivityEntity.CHORE,
          schedule.getChore().getId(),
          ActivityDetails.titled(schedule.getChore().getTitle())
              .because(ActivityDetails.Reason.MEMBER_LEFT));
    }

    // Notifications last (lock order): the household update, chores with nobody left, then
    // whoever's next turn moved. Older notifications stop naming them.
    renameInPastNotifications(
        householdId, userId, realName, MemberNames.FORMER_MEMBER, MemberNames.FORMER_MEMBER);
    notices.memberLeft(householdId, userId, memberName, actorId);
    notices.needsSomeone(householdId, outcome.needSomeone(), userId, memberName, actorId);
    notices.turnsMoved(
        householdId,
        turnsBefore,
        notices.nextTurns(householdId),
        new java.util.HashSet<>(java.util.Arrays.asList(actorId, userId)));
    entityManager.flush();
    return outcome.needSomeone().size();
  }

  /**
   * Notifications other people already have stop naming someone who left, by full or first name
   * ("Ben completed ..." reads "Former member completed ..."), the one label used for ex-members
   * everywhere. Only that person's own notices are read, so a housemate with the same name keeps
   * theirs: the ones they acted in, the ones about them ("Ben is now the owner", stored with Ben as
   * the subject), and the thanks they sent. The thanks list gets {@code full}, the rest {@code
   * brief}.
   */
  private void renameInPastNotifications(
      UUID householdId, UUID userId, String name, String brief, String full) {
    if (name == null || name.isBlank()) {
      return;
    }
    rename(
        """
        SELECT n.id, n.type, n.title, n.message FROM notifications n
        JOIN notification_events e ON e.id=n.event_id
        WHERE e.household_id=? AND (e.actor_user_id=? OR e.subject_user_id=?)
          AND n.recipient_user_id<>?
        ORDER BY n.id FOR UPDATE OF n
        """,
        name,
        brief,
        full,
        householdId,
        userId,
        userId,
        userId);
    // A day's thanks have many senders and so no actor: theirs are the pushes worded after a
    // thanks of theirs (the first one of a day makes the row, a moment later). "Sam, Maya and 2
    // more"
    // names the first two only (from four senders on, which the title counts), so it is left alone
    // for anyone who thanked after them.
    rename(
        """
        SELECT n.id, n.type, n.title, n.message FROM notifications n
        JOIN notification_events e ON e.id=n.event_id
        WHERE e.household_id=? AND n.type='THANKS_RECEIVED' AND n.recipient_user_id<>?
          AND EXISTS (
              SELECT 1 FROM thanks t
              WHERE t.household_id=e.household_id AND t.sender_user_id=?
                AND t.recipient_user_id=n.recipient_user_id
                AND t.created_at >= n.created_at - INTERVAL '1 minute'
                AND t.created_at <= COALESCE(n.sent_at, n.scheduled_at, n.created_at)
                AND (n.title !~ '^([4-9]|[0-9]{2,}) people thanked you'
                     OR 2 > (
                         SELECT COUNT(DISTINCT o.sender_user_id) FROM thanks o
                         WHERE o.household_id=t.household_id
                           AND o.recipient_user_id=t.recipient_user_id
                           AND o.sender_user_id<>t.sender_user_id
                           AND o.created_at >= n.created_at - INTERVAL '1 minute'
                           AND (o.created_at, o.id) < (t.created_at, t.id))))
        ORDER BY n.id FOR UPDATE OF n
        """,
        name,
        brief,
        full,
        householdId,
        userId,
        userId);
  }

  private void rename(String select, String name, String brief, String full, Object... args) {
    record Words(UUID id, String type, String title, String message) {}
    List<Words> found =
        jdbc.query(
            select,
            (rs, row) ->
                new Words(
                    rs.getObject("id", UUID.class),
                    rs.getString("type"),
                    rs.getString("title"),
                    rs.getString("message")),
            args);
    for (Words words : found) {
      String title = NotificationNames.replaceInTitle(words.type(), words.title(), name, brief);
      String message =
          NotificationNames.replaceInMessage(
              words.type(),
              words.message(),
              name,
              "THANKS_RECEIVED".equals(words.type()) ? full : brief);
      if (!title.equals(words.title()) || !message.equals(words.message())) {
        jdbc.update(
            "UPDATE notifications SET title=LEFT(?, 200), message=? WHERE id=?",
            title,
            message,
            words.id());
      }
    }
  }

  /**
   * The same for someone deleting their account, in every household they were ever in: the notices
   * of an earlier exit ("Ben is no longer in Maple Street") named them on purpose until now. The
   * caller holds the user row.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void forgetNameInNotifications(UUID userId, String name) {
    renameEverywhere(userId, name, MemberNames.FORMER_MEMBER, MemberNames.FORMER_MEMBER);
  }

  /**
   * Someone changed their name: notifications others already have follow it, so leaving or deleting
   * the account later still finds every one of them. The caller holds {@link #householdsEverIn} and
   * then the user row.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void changeNameInNotifications(UUID userId, String oldName, String newName) {
    if (!newName.equals(oldName)) {
      renameEverywhere(userId, oldName, PersonNames.firstName(newName), newName);
    }
  }

  /** The households someone is or was in, for {@link #lockExistingHouseholds}. */
  public List<UUID> householdsEverIn(String email) {
    return jdbc.queryForList(
        """
        SELECT m.household_id FROM household_memberships m JOIN users u ON u.id=m.user_id
        WHERE LOWER(u.email)=LOWER(?)
        """,
        UUID.class,
        email);
  }

  private void renameEverywhere(UUID userId, String name, String brief, String full) {
    for (UUID householdId :
        jdbc.queryForList(
            "SELECT household_id FROM household_memberships WHERE user_id=? ORDER BY household_id",
            UUID.class,
            userId)) {
      renameInPastNotifications(householdId, userId, name, brief, full);
    }
  }

  /**
   * A member who leaves (or deletes their account) takes their away periods with them, with the
   * Board heads-ups they posted; occurrences stop saying they covered for them.
   */
  private void cleanupAway(UUID householdId, UUID userId) {
    jdbc.update(
        """
            DELETE FROM board_posts WHERE id IN (
                SELECT board_post_id FROM member_away_periods
                WHERE household_id=? AND user_id=? AND board_post_id IS NOT NULL)
            """,
        householdId,
        userId);
    jdbc.update(
        "DELETE FROM member_away_periods WHERE household_id=? AND user_id=?", householdId, userId);
    jdbc.update(
        "UPDATE chore_assignments SET away_from_user_id=NULL"
            + " WHERE household_id=? AND away_from_user_id=?",
        householdId,
        userId);
    jdbc.update(
        "UPDATE chore_assignments SET "
            + AwayPlan.NO_SLOT
            + " WHERE household_id=? AND metadata->'awayPlan'->>'slot'=?",
        householdId,
        userId.toString());
    occurrences.getObject().forgetAwayDays(householdId, userId);
  }

  /**
   * Records {@code userId}'s last exit from a household (F67): {@code LEFT} or {@code REMOVED},
   * when, and a copy of the household's name, which outlives the household. Call it in the exit's
   * transaction, before the household is deleted. The caller holds the household lock; this takes
   * the user row after it (households, then users, then memberships and schedules).
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void recordExit(
      UUID userId, UUID householdId, MembershipStatus kind, OffsetDateTime exitedAt) {
    if (kind != MembershipStatus.LEFT && kind != MembershipStatus.REMOVED) {
      throw new IllegalArgumentException("An exit is LEFT or REMOVED, not " + kind + ".");
    }
    jdbc.update(
        """
            UPDATE users SET last_exit_kind=?, last_exit_at=?,
                last_exit_household_name=(SELECT name FROM households WHERE id=?)
            WHERE id=?
            """,
        kind.name(),
        exitedAt,
        householdId,
        userId);
  }

  /**
   * Forgets {@code userId}'s last exit: they are in a household again (joined or created one), or
   * their account is being deleted. The caller already holds the user row.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void clearExit(UUID userId) {
    jdbc.update(
        """
            UPDATE users SET last_exit_kind=NULL, last_exit_at=NULL, last_exit_household_name=NULL
            WHERE id=? AND last_exit_kind IS NOT NULL
            """,
        userId);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void deleteHouseholdNotifications(UUID householdId) {
    String scopedIds = String.format(HOUSEHOLD_NOTIFICATION_IDS, "TRUE");
    Object[] args = householdScopeArgs(householdId);
    jdbc.update(
        "DELETE FROM notification_deliveries WHERE notification_id IN (" + scopedIds + ")", args);
    jdbc.update("DELETE FROM notifications WHERE id IN (" + scopedIds + ")", args);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void lockHousehold(UUID householdId) {
    // Account deletion locks households by ID, then its user and memberships, before schedule
    // cleanup. Invite-link acceptance locks household, user, then membership. Household deletion
    // takes the household, then its active members' users in ID order (to record their exit),
    // then schedule rows.
    // New-household creation locks its user before inserting new rows; FK KEY SHARE locks do not
    // reverse these orders.
    if (!tryLockHousehold(householdId)) {
      throw new HouseholdAccessDeniedException("You are not an active member of this household.");
    }
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public List<UUID> lockExistingHouseholds(Collection<UUID> householdIds) {
    List<UUID> locked = new ArrayList<>();
    for (UUID householdId :
        householdIds.stream().distinct().sorted(Comparator.comparing(UUID::toString)).toList()) {
      if (tryLockHousehold(householdId)) {
        locked.add(householdId);
      }
    }
    return List.copyOf(locked);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public List<UUID> lockExistingUsers(Collection<UUID> userIds) {
    // Scheduler work and account deletion both lock users after households and before
    // notifications.
    List<UUID> locked = new ArrayList<>();
    for (UUID userId :
        userIds.stream().distinct().sorted(Comparator.comparing(UUID::toString)).toList()) {
      if (!jdbc.query(
              "SELECT id FROM users WHERE id=? FOR NO KEY UPDATE",
              (rs, row) -> rs.getObject("id", UUID.class),
              userId)
          .isEmpty()) {
        locked.add(userId);
      }
    }
    return List.copyOf(locked);
  }

  /**
   * An account locked by the age check can't open the household, so it can't be given one. The
   * caller holds the user row, which a refusal needs too.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public void requireAbleToOwn(UUID userId) {
    if (Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM users WHERE id=? AND age_refused_at IS NOT NULL)",
            Boolean.class,
            userId))) {
      throw new InvalidHouseholdException(
          "This member can't take over the household. Choose someone else.");
    }
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public boolean tryLockHousehold(UUID householdId) {
    return !jdbc.query(
            "SELECT id FROM households WHERE id=? FOR UPDATE",
            (rs, row) -> rs.getObject("id", UUID.class),
            householdId)
        .isEmpty();
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public boolean lockActiveUser(UUID userId) {
    List<String> statuses =
        jdbc.query(
            "SELECT account_status FROM users WHERE id=? FOR NO KEY UPDATE",
            (rs, row) -> rs.getString("account_status"),
            userId);
    return statuses.contains(AccountStatus.ACTIVE.name());
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void lockHouseholdSchedules(UUID householdId) {
    lockHousehold(householdId);
    jdbc.query(
        "SELECT id FROM chore_schedules WHERE household_id=? ORDER BY id FOR UPDATE",
        (rs, row) -> rs.getObject("id", UUID.class),
        householdId);
  }

  @Transactional(readOnly = true)
  public boolean isRecipientActiveForNotification(UUID notificationId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            WITH candidate AS (
              SELECT n.recipient_user_id,
                COALESCE(
                  n.reference_type IN ('HOUSEHOLD', 'CHORE_ASSIGNMENT', 'CHORE_SCHEDULE')
                    OR e.reference_type IN ('HOUSEHOLD', 'CHORE_ASSIGNMENT', 'CHORE_SCHEDULE'),
                  FALSE
                )
                  AS has_household_reference,
                CASE
                  WHEN e.household_id IS NOT NULL THEN e.household_id
                  WHEN n.reference_type = 'HOUSEHOLD' THEN n.reference_id
                  WHEN e.reference_type = 'HOUSEHOLD' THEN e.reference_id
                  WHEN n.reference_type = 'CHORE_ASSIGNMENT'
                    THEN (
                      SELECT a.household_id FROM chore_assignments a
                      WHERE a.id = n.reference_id
                    )
                  WHEN e.reference_type = 'CHORE_ASSIGNMENT'
                    THEN (
                      SELECT a.household_id FROM chore_assignments a
                      WHERE a.id = e.reference_id
                    )
                  WHEN n.reference_type = 'CHORE_SCHEDULE'
                    THEN (
                      SELECT s.household_id FROM chore_schedules s
                      WHERE s.id = n.reference_id
                    )
                  WHEN e.reference_type = 'CHORE_SCHEDULE'
                    THEN (
                      SELECT s.household_id FROM chore_schedules s
                      WHERE s.id = e.reference_id
                    )
                  ELSE NULL
                END AS household_id
              FROM notifications n
              LEFT JOIN notification_events e ON e.id=n.event_id
              WHERE n.id=?
            )
            SELECT CASE WHEN household_id IS NULL THEN NOT has_household_reference ELSE EXISTS (
              SELECT 1 FROM household_memberships m
              WHERE m.household_id=candidate.household_id
                AND m.user_id=candidate.recipient_user_id AND m.status='ACTIVE'
            ) END
            FROM candidate
            """,
            Boolean.class,
            notificationId));
  }

  /**
   * Takes the leaver out of each chore's people. A chore with someone left carries on with them
   * (fewer people per turn if fewer are left than it needed). A chore with nobody left (only the
   * leaver did it) needs someone: it is paused, and stays paused until an owner or admin chooses
   * who does it. A chore without a list of people (no rotation) is left as it was.
   */
  private ScheduleOutcome reconcileSchedules(List<UUID> scheduleIds, UUID departingUserId) {
    List<ChoreSchedule> carryOn = new ArrayList<>();
    List<ChoreSchedule> nobodyLeft = new ArrayList<>();
    List<ChoreSchedule> needSomeone = new ArrayList<>();
    List<ChoreSchedule> schedules = scheduleRepository.findAllById(scheduleIds);
    for (ChoreSchedule schedule : schedules) {
      entityManager.refresh(schedule);
    }
    for (ChoreSchedule schedule : schedules) {
      Map<String, Object> config =
          schedule.getStrategyConfig() == null
              ? new LinkedHashMap<>()
              : new LinkedHashMap<>(schedule.getStrategyConfig());
      UUID fixedAssigneeId =
          schedule.getFixedAssignee() == null ? null : schedule.getFixedAssignee().getId();
      List<Object> configuredParticipants = participantValues(config.get("participantUserIds"));

      if (configuredParticipants.isEmpty() && fixedAssigneeId != null) {
        configuredParticipants.add(fixedAssigneeId.toString());
      }
      configuredParticipants.removeIf(
          participant -> departingUserId.toString().equals(String.valueOf(participant)));
      Set<UUID> remainingIds = parseParticipantIds(configuredParticipants, schedule.getId());
      boolean fixedStrategy = "FIXED".equals(schedule.getAssignmentStrategy().name());
      if (fixedStrategy && fixedAssigneeId != null && !departingUserId.equals(fixedAssigneeId)) {
        remainingIds.add(fixedAssigneeId);
        if (!configuredParticipants.contains(fixedAssigneeId.toString())) {
          configuredParticipants.add(fixedAssigneeId.toString());
        }
      }
      List<UUID> remaining =
          remainingIds.stream().sorted(Comparator.comparing(UUID::toString)).toList();
      config.put("participantUserIds", configuredParticipants);
      if (config.get("turnOffsets") instanceof Map<?, ?> offsets) {
        Map<Object, Object> remainingOffsets = new LinkedHashMap<>(offsets);
        remainingOffsets.remove(departingUserId.toString());
        config.put("turnOffsets", remainingOffsets);
      }
      boolean hasPeople = schedule.getAssignmentStrategy() != AssignmentStrategy.MANUAL;
      if (hasPeople && !remaining.isEmpty() && remaining.size() < peopleNeeded(config)) {
        // Fewer people left than a turn needed: each turn goes to everyone who is left (a group
        // chore carries on without them), and an edit still validates.
        config.put("peopleNeeded", remaining.size());
      }
      schedule.setStrategyConfig(config);

      if (fixedStrategy) {
        UUID nextFixedAssignee =
            fixedAssigneeId != null && remaining.contains(fixedAssigneeId)
                ? fixedAssigneeId
                : remaining.stream().findFirst().orElse(null);
        schedule.setFixedAssignee(
            nextFixedAssignee == null
                ? null
                : entityManager.getReference(User.class, nextFixedAssignee));
      } else if (departingUserId.equals(fixedAssigneeId)) {
        schedule.setFixedAssignee(null);
      }

      if (hasPeople && remaining.isEmpty()) {
        // Nobody left to do it: paused and flagged (stored, not inferred), so Manage chores asks
        // for someone. Its upcoming turns stay cancelled until then.
        boolean newlyNeeded = schedule.isActive() && !schedule.isNeedsSomeone();
        schedule.setActive(false);
        schedule.setNeedsSomeone(true);
        nobodyLeft.add(schedule);
        if (newlyNeeded) {
          needSomeone.add(schedule);
        }
      } else {
        carryOn.add(schedule);
      }
      // The chore's people changed: an edit form opened before this is stale.
      schedule.getChore().setVersion(schedule.getChore().getVersion() + 1);
      scheduleRepository.save(schedule);
    }
    return new ScheduleOutcome(carryOn, nobodyLeft, needSomeone);
  }

  /**
   * A chore with nobody left keeps no turn anyone could still complete: every current and future
   * PENDING turn of it is cancelled, including one handed to someone else by hand (which {@link
   * #reconcileAssignments} leaves alone, as the leaver isn't on it). Same cutoff and same exit
   * flag, so choosing someone brings them back. Overdue, submitted and completed turns keep their
   * state. Their planned reminders are cancelled too, as for a paused chore.
   */
  private void cancelTurnsWithNobodyLeft(
      UUID householdId, List<ChoreSchedule> schedules, LocalDate today) {
    if (schedules.isEmpty()) {
      return;
    }
    // One locking read and a few set-based statements for every turn, not a round of them per
    // turn: this runs under the household lock.
    List<UUID> turnIds =
        jdbc.queryForList(
            """
            SELECT a.id FROM chore_assignments a
            WHERE a.household_id=? AND a.schedule_id IN (SELECT unnest(CAST(? AS uuid[])))
              AND a.status='PENDING'
              AND (a.scheduled_for >= ? OR a.kind_snapshot <> 'CALENDAR')
            ORDER BY a.id
            FOR UPDATE
            """,
            UUID.class,
            householdId,
            uuidArray(schedules.stream().map(ChoreSchedule::getId).toList()),
            today);
    if (turnIds.isEmpty()) {
      return;
    }
    String turns = uuidArray(turnIds);
    jdbc.update(
        """
        DELETE FROM chore_assignment_assignees
        WHERE assignment_id IN (SELECT unnest(CAST(? AS uuid[])))
        """,
        turns);
    jdbc.update(
        """
        UPDATE chore_assignments
        SET status='CANCELLED', assigned_to_user_id=NULL, updated_at=NOW(),
            cancelled_by_membership_exit=TRUE
        WHERE id IN (SELECT unnest(CAST(? AS uuid[]))) AND status='PENDING'
        """,
        turns);
    cancelTimedReminders(turns);
  }

  /**
   * The due-soon, due-now and overdue reminders of cancelled turns: those still planned are
   * cancelled, and so is any delivery still waiting or due a retry, including a push retry for a
   * reminder already shown in the app (as OccurrenceService cancels them for one turn).
   */
  private void cancelTimedReminders(String turnIds) {
    String reminders =
        """
        SELECT n.id FROM notifications n
        WHERE n.reference_type='CHORE_ASSIGNMENT'
          AND n.reference_id IN (SELECT unnest(CAST(? AS uuid[])))
          AND n.type IN ('CHORE_DUE_SOON','CHORE_DUE_NOW','CHORE_OVERDUE')
        """;
    jdbc.update(
        "UPDATE notification_deliveries SET status='CANCELLED'"
            + " WHERE status IN ('PENDING','FAILED') AND notification_id IN ("
            + reminders
            + ")",
        turnIds);
    jdbc.update(
        "UPDATE notification_push_delivery_targets SET status='CANCELLED', next_attempt_at=NULL,"
            + " updated_at=NOW() WHERE status IN ('PENDING','FAILED') AND notification_id IN ("
            + reminders
            + ")",
        turnIds);
    jdbc.update(
        "UPDATE notifications SET status='CANCELLED' WHERE status='PENDING' AND id IN ("
            + reminders
            + ")",
        turnIds);
  }

  private static String uuidArray(java.util.Collection<UUID> ids) {
    return ids.stream()
        .map(UUID::toString)
        .distinct()
        .collect(java.util.stream.Collectors.joining(",", "{", "}"));
  }

  private Overdue reconcileAssignments(UUID householdId, UUID departingUserId, LocalDate today) {
    record Row(OverdueTurn turn, boolean overdue, boolean oneTime) {}
    OffsetDateTime now = occurrences.getObject().now();
    List<Row> rows =
        jdbc.query(
            """
            SELECT a.id, a.schedule_id, a.chore_id, a.title_snapshot, a.scheduled_for, a.due_at,
                   a.date_overridden, s.due_time, s.timezone,
                   s.recurrence_rule='FREQ=ONCE' one_time,
                   a.schedule_id IS NOT NULL
                     AND COALESCE(a.due_at<=?, a.kind_snapshot<>'AS_NEEDED' AND a.scheduled_for<?)
                     overdue
            FROM chore_assignments a
            LEFT JOIN chore_schedules s ON s.id=a.schedule_id
            WHERE a.household_id=?
              -- An "After it's done" or "When needed" open copy is the live occurrence even when
              -- overdue; the next generation pass repairs it if it ends up cancelled here.
              AND (a.scheduled_for >= ? OR a.schedule_id IS NOT NULL)
              AND a.status='PENDING'
              AND (
                a.assigned_to_user_id=?
                OR EXISTS (
                  SELECT 1 FROM chore_assignment_assignees aa
                  WHERE aa.assignment_id=a.id AND aa.household_id=a.household_id
                    AND aa.user_id=?
                )
              )
            ORDER BY a.id
            FOR UPDATE OF a
            """,
            (rs, row) ->
                new Row(
                    new OverdueTurn(
                        rs.getObject("id", UUID.class),
                        rs.getObject("schedule_id", UUID.class),
                        rs.getObject("chore_id", UUID.class),
                        rs.getString("title_snapshot"),
                        rs.getObject("scheduled_for", LocalDate.class),
                        rs.getObject("due_at", OffsetDateTime.class),
                        dueTime(rs)),
                    rs.getBoolean("overdue"),
                    rs.getBoolean("one_time")),
            now,
            today,
            householdId,
            today,
            departingUserId,
            departingUserId);
    List<OverdueTurn> oneTime = new ArrayList<>();
    List<OverdueTurn> closed = new ArrayList<>();

    Set<UUID> closing =
        closeOverdue(
            departingUserId,
            rows.stream()
                .filter(row -> row.overdue() && !row.oneTime())
                .map(row -> row.turn().id())
                .toList());

    for (Row pending : rows) {
      UUID assignmentId = pending.turn().id();
      if (closing.contains(assignmentId)) {
        closed.add(pending.turn());
        continue;
      }
      UUID primaryUserId =
          jdbc.queryForObject(
              "SELECT assigned_to_user_id FROM chore_assignments WHERE id=?",
              UUID.class,
              assignmentId);

      List<UUID> activeAssignees =
          jdbc.query(
              """
              SELECT aa.user_id
              FROM chore_assignment_assignees aa
              JOIN household_memberships m
                ON m.household_id=aa.household_id AND m.user_id=aa.user_id
              WHERE aa.assignment_id=? AND aa.household_id=? AND m.status='ACTIVE'
                AND aa.user_id<>?
              ORDER BY aa.user_id
              FOR UPDATE OF aa
              """,
              (rs, row) -> rs.getObject("user_id", UUID.class),
              assignmentId,
              householdId,
              departingUserId);
      Set<UUID> remaining = new LinkedHashSet<>(activeAssignees);
      if (primaryUserId != null
          && !primaryUserId.equals(departingUserId)
          && isActiveMember(householdId, primaryUserId)) {
        remaining.add(primaryUserId);
      }

      if (remaining.isEmpty() && pending.overdue()) {
        cancelTimedReminders(uuidArray(List.of(assignmentId)));
        oneTime.add(pending.turn());
      }
      jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", assignmentId);
      if (remaining.isEmpty()) {
        jdbc.update(
            """
            UPDATE chore_assignments
            SET status='CANCELLED', assigned_to_user_id=NULL, updated_at=NOW(),
                cancelled_by_membership_exit=TRUE
            WHERE id=? AND status='PENDING'
            """,
            assignmentId);
        continue;
      }

      List<UUID> sortedRemaining =
          remaining.stream().sorted(Comparator.comparing(UUID::toString)).toList();
      UUID nextPrimary =
          primaryUserId != null && remaining.contains(primaryUserId)
              ? primaryUserId
              : sortedRemaining.getFirst();
      jdbc.update(
          "UPDATE chore_assignments SET assigned_to_user_id=?, updated_at=NOW() "
              + "WHERE id=? AND status='PENDING'",
          nextPrimary,
          assignmentId);
      for (UUID assigneeId : sortedRemaining) {
        jdbc.update(
            """
            INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)
            VALUES (?, ?, ?)
            """,
            householdId,
            assignmentId,
            assigneeId);
      }
    }
    return new Overdue(oneTime, closed);
  }

  /**
   * Of these overdue turns of repeating chores, closes those nobody else shares, all at once (there
   * may be months of them): not done, and each keeps its person, as the turn it was.
   */
  private Set<UUID> closeOverdue(UUID departingUserId, List<UUID> overdue) {
    if (overdue.isEmpty()) {
      return Set.of();
    }
    List<UUID> closed =
        jdbc.queryForList(
            """
            UPDATE chore_assignments a
            SET status='CANCELLED', cancelled_by_membership_exit=TRUE,
                metadata=a.metadata || '{"closedAtExit": true}'::jsonb, updated_at=NOW()
            WHERE a.id = ANY(CAST(? AS uuid[])) AND a.status='PENDING'
              AND NOT EXISTS (
                SELECT 1 FROM household_memberships m
                WHERE m.household_id=a.household_id AND m.status='ACTIVE' AND m.user_id<>?
                  AND (m.user_id=a.assigned_to_user_id OR EXISTS (
                    SELECT 1 FROM chore_assignment_assignees aa
                    WHERE aa.assignment_id=a.id AND aa.household_id=a.household_id
                      AND aa.user_id=m.user_id)))
            RETURNING a.id
            """,
            UUID.class,
            uuidArray(overdue),
            departingUserId);
    if (!closed.isEmpty()) {
      cancelTimedReminders(uuidArray(closed));
    }
    return Set.copyOf(closed);
  }

  /** An overdue turn only the leaver had, with the time of day it was due. */
  private record OverdueTurn(
      UUID id,
      UUID scheduleId,
      UUID choreId,
      String title,
      LocalDate day,
      OffsetDateTime dueAt,
      LocalTime dueTime) {}

  /** The leaver's overdue turns: one-time chores to hand on, and repeating ones just closed. */
  private record Overdue(List<OverdueTurn> oneTime, List<OverdueTurn> closed) {}

  private record ActivityToRecord(UUID choreId, ActivityDetails details) {}

  /** The chore's due time, or the turn's own when it was moved by hand. */
  private static LocalTime dueTime(java.sql.ResultSet rs) throws java.sql.SQLException {
    OffsetDateTime dueAt = rs.getObject("due_at", OffsetDateTime.class);
    if (rs.getBoolean("date_overridden") && dueAt != null && rs.getString("timezone") != null) {
      return dueAt.atZoneSameInstant(java.time.ZoneId.of(rs.getString("timezone"))).toLocalTime();
    }
    return rs.getObject("due_time", LocalTime.class);
  }

  /** Overdue one-time chores go to someone else, so they aren't lost. Returns what to record. */
  private List<ActivityToRecord> handOnOverdue(
      UUID departingUserId, List<OverdueTurn> turns, List<UUID> scheduleIds) {
    List<ActivityToRecord> activities = new ArrayList<>();
    for (OverdueTurn turn : turns) {
      if (!scheduleIds.contains(turn.scheduleId())) {
        continue;
      }
      ChoreSchedule schedule = scheduleRepository.findById(turn.scheduleId()).orElseThrow();
      List<UUID> people =
          occurrences.getObject().handOnOverdueOneTime(schedule, turn.id(), turn.dueTime());
      if (!people.isEmpty()) {
        activities.add(
            new ActivityToRecord(
                turn.choreId(),
                ActivityDetails.titled(turn.title())
                    .turn(
                        turn.id(),
                        schedule.getStartsOn(),
                        jdbc.queryForObject(
                            "SELECT due_at FROM chore_assignments WHERE id=?",
                            OffsetDateTime.class,
                            turn.id()))
                    .changePeople(ActivityDetails.Field.PEOPLE, List.of(departingUserId), people)
                    .because(ActivityDetails.Reason.MEMBER_LEFT)));
      }
    }
    return activities;
  }

  /** Activity: one entry per one-time chore handed on, and one per chore whose turns closed. */
  private void recordOverdue(
      UUID householdId, List<OverdueTurn> closed, List<ActivityToRecord> handedOn) {
    for (ActivityToRecord entry : handedOn) {
      activity.record(
          householdId,
          null,
          ActivityType.TURN_REASSIGNED,
          ActivityEntity.CHORE,
          entry.choreId(),
          entry.details());
    }
    Map<UUID, List<OverdueTurn>> byChore = new LinkedHashMap<>();
    closed.stream()
        .sorted(Comparator.comparing(OverdueTurn::day))
        .forEach(
            turn -> byChore.computeIfAbsent(turn.choreId(), id -> new ArrayList<>()).add(turn));
    byChore.forEach(
        (choreId, turns) -> {
          OverdueTurn first = turns.getFirst();
          activity.record(
              householdId,
              null,
              ActivityType.TURN_SKIPPED,
              ActivityEntity.CHORE,
              choreId,
              ActivityDetails.titled(first.title())
                  .turn(first.id(), first.day(), first.dueAt())
                  .turns(turns.size(), turns.getLast().day())
                  .because(ActivityDetails.Reason.CLOSED_AT_EXIT));
        });
  }

  private boolean isActiveMember(UUID householdId, UUID userId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
            SELECT EXISTS (
              SELECT 1 FROM household_memberships
              WHERE household_id=? AND user_id=? AND status='ACTIVE'
            )
            """,
            Boolean.class,
            householdId,
            userId));
  }

  /**
   * Board posts stay (their author shows as "Former member"); the person's recipient and read rows
   * go, and a problem they were handling has no handler again. List items they added stay; their
   * "I'll get it" claims are released.
   */
  private void cleanupBoard(UUID householdId, UUID userId) {
    jdbc.update(
        """
        DELETE FROM board_post_recipients r USING board_posts p
        WHERE r.post_id=p.id AND p.household_id=? AND r.user_id=?
        """,
        householdId,
        userId);
    // Repeating events they were picked for stop reminding them; series they wrote go on.
    jdbc.update(
        """
        DELETE FROM board_post_series_recipients r USING board_post_series s
        WHERE r.series_id=s.id AND s.household_id=? AND r.user_id=?
        """,
        householdId,
        userId);
    jdbc.update(
        """
        DELETE FROM board_post_reads r USING board_posts p
        WHERE r.post_id=p.id AND p.household_id=? AND r.user_id=?
        """,
        householdId,
        userId);
    Map<UUID, ActivityDetails> releasedPosts = new LinkedHashMap<>();
    jdbc.query(
        """
        UPDATE board_posts SET handler_user_id=NULL, updated_at=NOW()
        WHERE household_id=? AND handler_user_id=? RETURNING id, type, title, fixed_at
        """,
        rs -> {
          if (rs.getObject("fixed_at") == null) {
            releasedPosts.put(
                rs.getObject("id", UUID.class),
                ActivityDetails.titled(rs.getString("title")).postType(rs.getString("type")));
          }
        },
        householdId,
        userId);
    Map<UUID, ActivityDetails> releasedItems = new LinkedHashMap<>();
    jdbc.query(
        """
        UPDATE board_list_items i SET claimed_by_user_id=NULL, claimed_at=NULL, updated_at=NOW()
        FROM board_lists l
        WHERE l.id=i.list_id AND i.household_id=? AND i.claimed_by_user_id=?
        RETURNING i.id, i.name, i.bought_at, l.id list_id, l.name list_name
        """,
        rs -> {
          if (rs.getObject("bought_at") == null) {
            releasedItems.put(
                rs.getObject("id", UUID.class),
                ActivityDetails.titled(rs.getString("name"))
                    .list(rs.getObject("list_id", UUID.class), rs.getString("list_name")));
          }
        },
        householdId,
        userId);
    releasedPosts.forEach(
        (id, details) ->
            activity.record(
                householdId,
                null,
                ActivityType.POST_RELEASED,
                ActivityEntity.BOARD_POST,
                id,
                details
                    .change(ActivityDetails.Field.HANDLER, userId, null)
                    .because(ActivityDetails.Reason.MEMBER_LEFT)));
    releasedItems.forEach(
        (id, details) ->
            activity.record(
                householdId,
                null,
                ActivityType.ITEM_RELEASED,
                ActivityEntity.BOARD_LIST_ITEM,
                id,
                details
                    .change(ActivityDetails.Field.CLAIMED_BY, userId, null)
                    .because(ActivityDetails.Reason.MEMBER_LEFT)));
  }

  private void cancelMemberNotifications(UUID householdId, UUID userId) {
    String scopedIds = String.format(HOUSEHOLD_NOTIFICATION_IDS, "n.recipient_user_id = ?");
    Object[] args = householdScopeArgs(userId, householdId);
    jdbc.update(
        """
        UPDATE notifications SET status='CANCELLED'
        WHERE status='PENDING' AND id IN (
        """
            + scopedIds
            + ")",
        args);
    jdbc.update(
        """
        UPDATE notification_deliveries SET status='CANCELLED'
        WHERE status IN ('PENDING', 'FAILED') AND notification_id IN (
        """
            + scopedIds
            + ")",
        args);
    jdbc.update(
        """
        UPDATE notification_push_delivery_targets SET status='CANCELLED',
            next_attempt_at=NULL, updated_at=NOW()
        WHERE status IN ('PENDING', 'FAILED') AND notification_id IN (
        """
            + scopedIds
            + ")",
        args);
  }

  private Object[] householdScopeArgs(UUID householdId) {
    return new Object[] {
      householdId, householdId, householdId, householdId, householdId, householdId, householdId
    };
  }

  private Object[] householdScopeArgs(UUID userId, UUID householdId) {
    return new Object[] {
      userId,
      householdId,
      householdId,
      householdId,
      householdId,
      householdId,
      householdId,
      householdId
    };
  }

  private Set<UUID> parseParticipantIds(Object value, UUID scheduleId) {
    Set<UUID> result = new LinkedHashSet<>();
    if (value instanceof Collection<?> values) {
      for (Object participant : values) {
        try {
          result.add(UUID.fromString(String.valueOf(participant)));
        } catch (IllegalArgumentException exception) {
          throw new IllegalStateException(
              "Schedule " + scheduleId + " has an invalid participant user ID", exception);
        }
      }
    }
    return result;
  }

  private List<Object> participantValues(Object value) {
    if (value instanceof Collection<?> values) return new ArrayList<>(values);
    return new ArrayList<>();
  }

  private int peopleNeeded(Map<String, Object> config) {
    Object value = config.get("peopleNeeded");
    if (value == null) return 1;
    if (value instanceof Number number && number.intValue() > 0) return number.intValue();
    if (value instanceof String text) {
      try {
        int peopleNeeded = Integer.parseInt(text);
        if (peopleNeeded > 0) return peopleNeeded;
      } catch (NumberFormatException exception) {
        throw new IllegalStateException("Schedule has an invalid peopleNeeded value", exception);
      }
    }
    throw new IllegalStateException("Schedule has an invalid peopleNeeded value");
  }
}
