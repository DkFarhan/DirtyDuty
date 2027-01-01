package com.dirtyduty.app.service;

import com.dirtyduty.app.activity.ActivityDetails;
import com.dirtyduty.app.activity.ActivityDetails.Field;
import com.dirtyduty.app.activity.ActivityEntity;
import com.dirtyduty.app.activity.ActivityRecorder;
import com.dirtyduty.app.activity.ActivityType;
import com.dirtyduty.app.dto.chore.AssigneeResponse;
import com.dirtyduty.app.dto.chore.AssignmentResponse;
import com.dirtyduty.app.dto.chore.ChoreStatusResponse;
import com.dirtyduty.app.dto.chore.DashboardResponse;
import com.dirtyduty.app.dto.chore.HouseholdMemberStatsResponse;
import com.dirtyduty.app.dto.progress.ThanksSummary;
import com.dirtyduty.app.entity.Chore;
import com.dirtyduty.app.entity.ChoreSchedule;
import com.dirtyduty.app.entity.Household;
import com.dirtyduty.app.entity.HouseholdMembership;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.ChorePriority;
import com.dirtyduty.app.entity.enums.HouseholdRole;
import com.dirtyduty.app.entity.enums.IntervalUnit;
import com.dirtyduty.app.entity.enums.MembershipStatus;
import com.dirtyduty.app.entity.enums.ScheduleKind;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.notification.DefaultNotificationGenerator;
import com.dirtyduty.app.notification.NotificationEvent;
import com.dirtyduty.app.notification.NotificationEventService;
import com.dirtyduty.app.progress.ChoreCompletedEvent;
import com.dirtyduty.app.progress.CompletionUndo;
import com.dirtyduty.app.progress.CreditRules;
import com.dirtyduty.app.progress.OccurrenceCredits;
import com.dirtyduty.app.progress.ProgressWeeks;
import com.dirtyduty.app.progress.ThanksService;
import com.dirtyduty.app.progress.WeekSnapshotReader;
import com.dirtyduty.app.repository.ChoreScheduleRepository;
import com.dirtyduty.app.repository.HouseholdMembershipRepository;
import com.dirtyduty.app.repository.UserRepository;
import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import java.security.SecureRandom;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class OccurrenceService {
  private static final Logger log = LoggerFactory.getLogger(OccurrenceService.class);
  private static final SecureRandom RANDOM = new SecureRandom();
  static final int MOVE_WINDOW_DAYS = 7;
  static final String OCCUPIED_DAY_MESSAGE = "This chore is already scheduled on that day.";
  static final String PAST_DUE_DATE_MESSAGE =
      "This chore's due date has passed. Choose a new due date.";
  private final JdbcTemplate jdbc;
  private final EntityManager entityManager;
  private final ChoreScheduleRepository scheduleRepository;
  private final HouseholdMembershipRepository membershipRepository;
  private final UserRepository userRepository;
  private final NotificationEventService notificationEventService;
  private final AwayPeriods awayPeriods;
  private final EffortLedger effortLedger;
  private final ChoreRequestService choreRequests;
  private final ChoreStepService choreSteps;
  private final ApplicationEventPublisher events;
  private final ThanksService thanks;
  private final CompletionUndo completionUndo;
  private final WeekSnapshotReader weekSnapshots;
  private final ActivityRecorder activity;
  private final PlannedTurns plannedTurns;

  /** Set while {@link #replanAfterExit} runs: only then do exit-cancelled turns come back. */
  private final ThreadLocal<Boolean> replanningExit = ThreadLocal.withInitial(() -> false);

  private final int horizonDays;

  /** What the current generation run (or single schedule sync) has read. Null outside a run. */
  private final ThreadLocal<PlanningRun> planningRun = new ThreadLocal<>();

  /**
   * Read once per household and run, under the household lock that also guards every change to
   * them: members, away periods and the Balanced workloads (updated as Balanced assigns). {@code
   * held} is the history of the one schedule being compared; it is only kept between two writes to
   * it.
   */
  private static final class PlanningRun {
    private final Map<UUID, EffortLedger.Workloads> workloads = new java.util.HashMap<>();
    private final Map<UUID, EffortLedger.Workloads> workloadsWithNobodyAway =
        new java.util.HashMap<>();
    private final Map<UUID, List<AwayPeriods.Period>> awayPeriods = new java.util.HashMap<>();
    private final Map<UUID, List<UUID>> members = new java.util.HashMap<>();
    private UUID holding;
    private PlannedTurns.History held;

    /** Who is creating the chore in this run: they aren't told about their own new chore. */
    private UUID createdBy;

    /** Whose away dates are being changed. */
    private AwayChange awayChange;

    /** Set while {@link #replanForAway} runs, also when no dates changed. */
    private boolean awayReplan;

    /** Someone edited or joined the chore being planned: its turns are planned anew. */
    private boolean plannedAnew;
  }

  /**
   * A change to someone's away dates, planned with these {@code periods} of the household. {@code
   * back}: some of their days are no longer away days. Otherwise days were added, and each turn
   * that changes remembers who had it before ({@link AwayPlan}). {@code earlier}: their dates until
   * now, null when they had none.
   */
  record AwayChange(
      UUID userId, boolean back, List<AwayPeriods.Period> periods, AwayModeService.Dates earlier) {}

  /** Back early: today and the next two days stay as they are, the rest goes back. */
  static final int DAYS_KEPT_ON_RETURN = 3;

  /** The completion instant comes from this clock; tests pin it. */
  private java.time.Clock clock = java.time.Clock.systemUTC();

  public OccurrenceService(
      JdbcTemplate jdbc,
      EntityManager entityManager,
      ChoreScheduleRepository scheduleRepository,
      HouseholdMembershipRepository membershipRepository,
      UserRepository userRepository,
      NotificationEventService notificationEventService,
      AwayPeriods awayPeriods,
      EffortLedger effortLedger,
      ChoreRequestService choreRequests,
      ChoreStepService choreSteps,
      ApplicationEventPublisher events,
      ThanksService thanks,
      CompletionUndo completionUndo,
      WeekSnapshotReader weekSnapshots,
      @Value("${app.chores.occurrence-horizon-days:30}") int horizonDays,
      ActivityRecorder activity,
      PlannedTurns plannedTurns) {
    this.activity = activity;
    this.plannedTurns = plannedTurns;
    if (horizonDays < 1 || horizonDays > 90) {
      throw new IllegalArgumentException("Occurrence horizon must be between 1 and 90 days.");
    }
    this.jdbc = jdbc;
    this.entityManager = entityManager;
    this.scheduleRepository = scheduleRepository;
    this.membershipRepository = membershipRepository;
    this.userRepository = userRepository;
    this.notificationEventService = notificationEventService;
    this.awayPeriods = awayPeriods;
    this.effortLedger = effortLedger;
    this.choreRequests = choreRequests;
    this.choreSteps = choreSteps;
    this.events = events;
    this.thanks = thanks;
    this.completionUndo = completionUndo;
    this.weekSnapshots = weekSnapshots;
    this.horizonDays = horizonDays;
  }

  @Transactional
  public void synchronizeSchedule(ChoreSchedule schedule) {
    synchronizeSchedule(schedule, false, false);
  }

  @Transactional
  public void synchronizeSchedule(ChoreSchedule schedule, boolean updatePendingAssignees) {
    synchronizeSchedule(schedule, updatePendingAssignees, true);
  }

  @Transactional
  public void synchronizeSchedule(
      ChoreSchedule schedule, boolean updatePendingAssignees, boolean userInitiatedEdit) {
    synchronizeSchedule(schedule, updatePendingAssignees, userInitiatedEdit, null);
  }

  /**
   * As above; {@code repickFrom}, when set, limits {@code updatePendingAssignees} to occurrences
   * planned on or after that day (Week by week: whoever has it keeps the current period).
   */
  @Transactional
  public void synchronizeSchedule(
      ChoreSchedule schedule,
      boolean updatePendingAssignees,
      boolean userInitiatedEdit,
      LocalDate repickFrom) {
    synchronizeSchedule(schedule, updatePendingAssignees, userInitiatedEdit, repickFrom, null);
  }

  /**
   * As above; {@code createdBy}, when set, is who is creating the chore right now: everyone else
   * hears it was assigned to them as usual, they don't.
   */
  @Transactional
  public void synchronizeSchedule(
      ChoreSchedule schedule,
      boolean updatePendingAssignees,
      boolean userInitiatedEdit,
      LocalDate repickFrom,
      UUID createdBy) {
    boolean ownsRun = beginRun();
    UUID outerCreatedBy = planningRun.get().createdBy;
    planningRun.get().createdBy = createdBy;
    try {
      synchronizeInRun(schedule, updatePendingAssignees, userInitiatedEdit, repickFrom);
      if (ownsRun) {
        // An edit, pause, archive or re-plan may have changed a chore someone asked about (E11).
        choreRequests.closeChanged(schedule.getHousehold().getId(), null);
      }
    } finally {
      planningRun.get().createdBy = outerCreatedBy;
      endRun(ownsRun);
    }
  }

  /** Starts a planning run unless one is already open; returns whether this call opened it. */
  private boolean beginRun() {
    if (planningRun.get() != null) {
      return false;
    }
    planningRun.set(new PlanningRun());
    return true;
  }

  private void endRun(boolean ownsRun) {
    if (ownsRun) {
      planningRun.remove();
    }
  }

  /** Whether {@code userId} is creating the chore this run is about. */
  private boolean isCreating(UUID userId) {
    PlanningRun run = planningRun.get();
    return run != null && userId.equals(run.createdBy);
  }

  /** Until {@link #releaseHistory}, picks for this schedule share one read of its history. */
  private void holdHistory(ChoreSchedule schedule) {
    PlanningRun run = planningRun.get();
    if (run != null && !schedule.getId().equals(run.holding)) {
      run.holding = schedule.getId();
      run.held = null;
    }
  }

  /** Before the schedule's turns are written: the next pick reads them again. */
  private void releaseHistory() {
    PlanningRun run = planningRun.get();
    if (run != null) {
      run.holding = null;
      run.held = null;
    }
  }

  private PlannedTurns.History history(ChoreSchedule schedule) {
    PlanningRun run = planningRun.get();
    if (run == null || schedule.getId() == null || !schedule.getId().equals(run.holding)) {
      return plannedTurns.history(schedule.getId());
    }
    if (run.held == null) {
      run.held = plannedTurns.history(schedule.getId());
    }
    return run.held;
  }

  /** The household's away periods, earliest first. */
  private List<AwayPeriods.Period> awayPeriodsOf(UUID householdId) {
    PlanningRun run = planningRun.get();
    return run == null
        ? awayPeriods.household(householdId)
        : run.awayPeriods.computeIfAbsent(householdId, awayPeriods::household);
  }

  /** Who is away on {@code day}. */
  private Set<UUID> awayOn(UUID householdId, LocalDate day) {
    return planningRun.get() == null
        ? awayPeriods.awayOn(householdId, day)
        : AwayPeriods.awayOn(awayPeriodsOf(householdId), day);
  }

  /** The household's active members in the order they joined. */
  private List<UUID> activeMembers(UUID householdId) {
    PlanningRun run = planningRun.get();
    return run == null
        ? readActiveMembers(householdId)
        : run.members.computeIfAbsent(householdId, this::readActiveMembers);
  }

  private List<UUID> readActiveMembers(UUID householdId) {
    return jdbc.queryForList(
        """
            SELECT user_id FROM household_memberships
            WHERE household_id=? AND status='ACTIVE'
            ORDER BY joined_at NULLS FIRST, created_at, user_id
            """,
        UUID.class,
        householdId);
  }

  private void synchronizeInRun(
      ChoreSchedule schedule,
      boolean updatePendingAssignees,
      boolean userInitiatedEdit,
      LocalDate repickFrom) {
    lockHousehold(schedule.getHousehold().getId());
    jdbc.queryForObject(
        "SELECT id FROM chore_schedules WHERE id=? FOR UPDATE", UUID.class, schedule.getId());
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    LocalDate today = LocalDate.now(clock.withZone(zone));
    boolean everyone = RotationConfig.everyone(schedule.getStrategyConfig());
    boolean joined =
        everyone
            && !participantIds(schedule)
                .containsAll(activeMembers(schedule.getHousehold().getId()));
    boolean plannedAnew = joined || (userInitiatedEdit && updatePendingAssignees);
    planningRun.get().plannedAnew = plannedAnew;
    if (plannedAnew) {
      // Everyone's turns are planned anew: who had them before away days no longer counts.
      forgetPeopleBeforeAway(schedule.getId());
    }
    if (everyone && syncEveryone(schedule, today)) {
      // Someone joined or left: the plan is re-picked with them in or out (Week by week from the
      // next period, so whoever has it keeps this one).
      updatePendingAssignees = true;
      LocalDate boundary = weekByWeekBoundary(schedule, today);
      repickFrom =
          repickFrom == null ? boundary : boundary == null ? repickFrom : min(repickFrom, boundary);
    }
    if (schedule.getKind() != ScheduleKind.CALENDAR) {
      synchronizeOpenCopySchedule(schedule, updatePendingAssignees, userInitiatedEdit);
      return;
    }
    Household household = schedule.getHousehold();
    // An open copy left from an "After it's done" or "When needed" kind ends with the kind change.
    cancelOtherKindOpenOccurrences(schedule, today);
    boolean enabled = scheduleEnabled(schedule);
    List<LocalDate> dates = enabled ? datesToPlan(schedule, today) : List.of();

    if (enabled && "FREQ=ONCE".equals(schedule.getRecurrenceRule())) {
      // A one-time chore has a single occurrence, so it is not capped by the rolling horizon:
      // it is created (and announced) in the request that creates or activates the schedule,
      // never later by background generation when its date enters the horizon.
      boolean onceDateEligible = onceDateEligible(schedule, today);
      if (userInitiatedEdit) {
        // An edit sees a chore paused for away mode as pending; it is re-checked just below.
        unpauseOneTimeForEdit(schedule, household);
      }
      synchronizeOneTimeSchedule(
          schedule, household, onceDateEligible, updatePendingAssignees, userInitiatedEdit);
      applyAwayToOneTime(schedule, household, today, userInitiatedEdit);
      return;
    }
    if ("FREQ=ONCE".equals(schedule.getRecurrenceRule())) {
      // Paused, inactive or archived one-time chore: same cancellation the recurring branch
      // applies (pending occurrences from today on), plus their pending reminders right away.
      pauseOneTimeSchedule(schedule, household, today);
      return;
    }

    // Occurrences are reconciled by their planned date, so a moved occurrence is neither
    // cancelled as off-rule nor recreated on its original day. An occurrence whose planned date
    // has passed is already produced: edits leave it alone even if it was moved to a later day.
    List<FutureOccurrence> existingFuture =
        jdbc.query(
            "SELECT id, planned_for FROM chore_assignments "
                + "WHERE schedule_id = ? AND household_id = ? AND planned_for >= ? "
                + "AND (status IN ('PENDING','SUBMITTED') OR (status='SKIPPED' AND away_paused))",
            (rs, row) ->
                new FutureOccurrence(
                    rs.getObject("id", UUID.class), rs.getObject("planned_for", LocalDate.class)),
            schedule.getId(),
            household.getId(),
            today);
    for (FutureOccurrence occurrence : existingFuture) {
      if (!dates.contains(occurrence.plannedFor())) {
        int cancelled =
            jdbc.update(
                "UPDATE chore_assignments SET status='CANCELLED', away_paused=FALSE, "
                    + "updated_at=NOW() "
                    + "WHERE id=? AND (status='PENDING' OR (status='SKIPPED' AND away_paused))",
                occurrence.id());
        if (cancelled == 1) {
          // The date no longer belongs to the schedule (rule, end or pause change): its pending
          // reminders go now rather than on the notification scheduler's next pass.
          cancelPendingOccurrenceReminders(occurrence.id());
        }
      }
    }

    // Moved turns from a day now past come back first, so the picks below count them (a rotation
    // would otherwise give the next turn to whoever gets the moved one).
    boolean reviveExitCancelled =
        userInitiatedEdit
            || everyone
            || (replanningExit.get()
                && schedule.getAssignmentStrategy() != AssignmentStrategy.MANUAL);
    if (enabled && reviveExitCancelled) {
      reviveMovedExitCancelled(schedule, household, today);
    }
    if (enabled) {
      resumeMovedAwayPaused(schedule, household, today, reviveExitCancelled);
    }
    // The planned turns with their people, read once: a turn that is already as it should be is
    // left alone, and only the others go through the steps below. Each date only ever touches its
    // own turn, so what was read stays true for the later ones.
    Map<LocalDate, PlannedTurns.Turn> planned =
        dates.isEmpty() ? Map.of() : plannedTurns.calendar(schedule.getId(), today);
    boolean exitCancelledReturn = reviveExitCancelled;
    for (LocalDate date : dates) {
      OffsetDateTime dueAt =
          schedule.getDueTime() == null ? null : dueAt(date, schedule.getDueTime(), zone);
      PlannedTurns.Turn turn = planned.get(date);
      UUID occurrenceId = turn == null ? null : turn.id();
      Chore chore = schedule.getChore();
      if (occurrenceId == null) {
        Selection selection = selectionOnce(schedule, date, null);
        List<UUID> assignees = selection.assignees();
        occurrenceId = UUID.randomUUID();
        int inserted =
            jdbc.update(
                """
                        INSERT INTO chore_assignments
                            (id, household_id, chore_id, schedule_id, assigned_to_user_id,
                             scheduled_for, planned_for, due_at, status, title_snapshot,
                             priority_snapshot, difficulty_snapshot, estimated_minutes_snapshot,
                             away_paused, away_from_user_id)
                        VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        ON CONFLICT (schedule_id, planned_for)
                    WHERE schedule_id IS NOT NULL AND kind_snapshot='CALENDAR' DO NOTHING
                        """,
                occurrenceId,
                household.getId(),
                chore.getId(),
                schedule.getId(),
                assignees.isEmpty() ? null : assignees.getFirst(),
                date,
                date,
                dueAt,
                selection.paused() ? "SKIPPED" : "PENDING",
                chore.getTitle(),
                chore.getDefaultPriority().name(),
                chore.getDifficulty(),
                chore.getEstimatedMinutes(),
                selection.paused(),
                selection.awayFrom());
        if (inserted == 1) {
          savePlan(occurrenceId, AwayPlan.NONE, newTurnPlan(schedule, today, date, occurrenceId));
        }
        if (inserted == 0) {
          continue;
        }
        if (selection.paused()) {
          if (workloadWithNobodyAway(schedule) != null) {
            noteWithNobodyAway(schedule, plannedTurns.one(occurrenceId), date);
          }
          continue;
        }
        noteAssigned(schedule, occurrenceId, date, assignees);
        for (UUID userId : assignees) {
          jdbc.update(
              """
                            INSERT INTO chore_assignment_assignees
                                (household_id, assignment_id, user_id)
                            VALUES (?, ?, ?) ON CONFLICT (assignment_id, user_id) DO NOTHING
                            """,
              household.getId(),
              occurrenceId,
              userId);
        }
        labelCover(schedule, occurrenceId, date);
        if ("FREQ=ONCE".equals(schedule.getRecurrenceRule())) {
          notificationEventService.publish(
              new NotificationEvent(
                  "CHORE_ASSIGNED",
                  null,
                  household.getId(),
                  "CHORE_ASSIGNMENT",
                  occurrenceId,
                  "CHORE_REMINDER",
                  java.util.Map.of("chore_name", chore.getTitle()),
                  assignees));
        }
      } else {
        // When somebody's own chore is given to another person, a turn moved by hand goes by the
        // day
        // it is on now: whether they are away on its old one doesn't matter.
        LocalDate pickDay =
            userInitiatedEdit
                    && turn.pending()
                    && turn.dateOverridden()
                    && schedule.getAssignmentStrategy() == AssignmentStrategy.FIXED
                    && peopleNeeded(schedule) == 1
                ? turn.scheduledFor()
                : date;
        // Picked only when needed: Balanced reads workloads, and the occurrence's own effort is
        // left out when it is re-picked.
        UUID existingId = occurrenceId;
        Selection[] picked = new Selection[1];
        java.util.function.Supplier<Selection> pick =
            () -> {
              if (picked[0] == null) {
                picked[0] = selectionOnce(schedule, pickDay, existingId);
              }
              return picked[0];
            };
        BackEarly back = userInitiatedEdit ? null : backEarly(schedule, turn, date, today);
        if (back != null) {
          picked[0] = back.selection();
          savePlan(occurrenceId, turn.awayPlan(), back.plan());
        }
        boolean coverStays =
            back != null ? back.stays() : !userInitiatedEdit && coverStays(schedule, turn, date);
        boolean repick =
            back != null
                ? !back.stays()
                : updatePendingAssignees
                    && !coverStays
                    && !(turn.awayPlan().putBack() && onlyLevelling())
                    && (repickFrom == null || !date.isBefore(repickFrom));
        if (settled(schedule, turn, dueAt, repick, exitCancelledReturn, coverStays, pick)) {
          continue;
        }
        String occurrenceStatus = status(occurrenceId);
        boolean resumedNow = false;
        if ("SKIPPED".equals(occurrenceStatus)) {
          // Paused because everyone was away: it comes back once someone can do it.
          if (isAwayPaused(occurrenceId) && !pick.get().paused()) {
            resumeAwayPaused(schedule, occurrenceId, date, pick.get());
            noteAssigned(schedule, occurrenceId, date, pick.get().assignees());
            PlannedTurns.Turn resumed = plannedTurns.one(occurrenceId);
            if (resumed.dateOverridden()
                || settled(schedule, resumed, dueAt, false, exitCancelledReturn, true, pick)) {
              continue;
            }
            // The chore was edited while the turn was paused: it takes that over now.
            occurrenceStatus = "PENDING";
            resumedNow = true;
          } else {
            if (back == null) {
              rememberBefore(schedule, turn, date, null);
            }
            continue;
          }
        }
        if (!"PENDING".equals(occurrenceStatus)
            && !"SUBMITTED".equals(occurrenceStatus)
            && !"CANCELLED".equals(occurrenceStatus)) {
          continue;
        }
        if ("SUBMITTED".equals(occurrenceStatus) || turn.closedAtExit()) {
          continue;
        }
        OverrideState state =
            jdbc.queryForObject(
                """
                    SELECT cancelled_by_membership_exit, due_at, date_overridden,
                           assignees_overridden, scheduled_for
                    FROM chore_assignments WHERE id=?
                    """,
                (rs, row) ->
                    new OverrideState(
                        rs.getBoolean("cancelled_by_membership_exit"),
                        rs.getObject("due_at", OffsetDateTime.class),
                        rs.getBoolean("date_overridden"),
                        rs.getBoolean("assignees_overridden"),
                        rs.getObject("scheduled_for", LocalDate.class)),
                occurrenceId);
        if (replanningExit.get()
            && "PENDING".equals(occurrenceStatus)
            && state.scheduledFor().isBefore(today)) {
          // The exit re-plan uses the exit's own cutoff: a turn moved to a day already past is
          // overdue work, kept with its people and history (as the exit cleanup keeps it).
          continue;
        }
        boolean exitCancelled = state.exitCancelled();
        // A turn cancelled because its people left comes back with whoever is in the chore now,
        // but only in the re-plan at the exit itself (a chore with nobody left is paused, "needs
        // someone", and isn't re-planned). Background generation never reopens one: older exits
        // stay as they were. "Everyone" carries on without them; a chore nobody is picked for
        // (no rotation or list) waits for an edit, as it can't pick anyone.
        boolean reviveOnExit =
            replanningExit.get() && schedule.getAssignmentStrategy() != AssignmentStrategy.MANUAL;
        if (exitCancelled && !userInitiatedEdit && !everyone && !reviveOnExit) {
          continue;
        }
        // A cancelled row coming back is a fresh occurrence: earlier per-date overrides go.
        boolean reviving = "CANCELLED".equals(occurrenceStatus);
        boolean keepDate = state.dateOverridden() && !reviving;
        boolean keepAssignees = state.assigneesOverridden() && !reviving;
        OffsetDateTime previousDueAt = state.dueAt();
        boolean deadlineChanged =
            !keepDate
                && (previousDueAt == null
                    ? dueAt != null
                    : dueAt == null || !previousDueAt.isEqual(dueAt));
        // Changing the deadline doesn't make a late turn on time again, as in move. (One that was
        // paused at the time missed nothing.)
        OffsetDateTime missed =
            deadlineChanged && !reviving && !resumedNow
                ? missedDeadline(previousDueAt, date, ZoneId.of(schedule.getTimezone()))
                : null;
        if (deadlineChanged) {
          // Same rule as one-time chores: reminders for the old deadline must not fire. The
          // notification scheduler plans replacements for the new deadline.
          cancelPendingOccurrenceReminders(occurrenceId);
        }
        jdbc.update(
            """
                        UPDATE chore_assignments
                        SET status='PENDING',
                            scheduled_for=CASE WHEN ? THEN scheduled_for ELSE planned_for END,
                            due_at=CASE WHEN ? THEN due_at ELSE ? END,
                            date_overridden=?, assignees_overridden=?,
                            title_snapshot=?, priority_snapshot=?,
                            difficulty_snapshot=?, estimated_minutes_snapshot=?, updated_at=NOW(),
                            cancelled_by_membership_exit=FALSE,
                            metadata=CASE WHEN status='CANCELLED' THEN metadata - 'lateDueAt'
                                          ELSE metadata || """
                + STAYS_LATE
                + """
                                          END
                        WHERE id=? AND status IN ('PENDING','CANCELLED')
                        """,
            keepDate,
            keepDate,
            dueAt,
            keepDate,
            keepAssignees,
            chore.getTitle(),
            chore.getDefaultPriority().name(),
            chore.getDifficulty(),
            chore.getEstimatedMinutes(),
            missed,
            missed,
            occurrenceId);
        if (reviving) {
          // Its people left the home: who had it before someone's away days still counts.
          AwayPlan kept =
              userInitiatedEdit
                  ? AwayPlan.NONE
                  : turn.awayPlan().withPutBack(false).withoutCredit();
          savePlan(
              occurrenceId,
              turn.awayPlan(),
              newTurnPlan(schedule, today, kept, date, occurrenceId));
        }
        // Away mode re-picks an occurrence whose people include someone away that day, or that
        // was covered for someone; a manual override (date or people) is never changed.
        boolean awayRelevant =
            !keepAssignees && !keepDate && !coverStays && awayRelevant(schedule, turn, date);
        if (!keepAssignees
            && (repick
                || exitCancelled
                || awayRelevant
                || (reviving && state.assigneesOverridden()))) {
          Selection selection = pick.get();
          List<UUID> assignees = selection.assignees();
          List<UUID> before = currentAssignees(occurrenceId);
          if (selection.paused() && keepDate && !before.isEmpty()) {
            // Moved by hand, and nobody is free: whoever has it keeps it.
            continue;
          }
          if (back == null && !reviving) {
            rememberBefore(schedule, turn, date, selection);
          }
          jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", occurrenceId);
          jdbc.update(
              "UPDATE chore_assignments SET assigned_to_user_id=?, away_from_user_id=?, "
                  + AwayPlan.NO_SLOT
                  + " WHERE id=?",
              assignees.isEmpty() ? null : assignees.getFirst(),
              selection.awayFrom(),
              occurrenceId);
          cancelPendingRemindersFor(
              occurrenceId, before.stream().filter(userId -> !assignees.contains(userId)).toList());
          if (selection.paused() && !keepDate) {
            pauseForAway(occurrenceId);
            noteAssigned(schedule, occurrenceId, date, List.of());
            continue;
          }
          noteAssigned(schedule, occurrenceId, pickDay, assignees);
          for (UUID userId : assignees) {
            jdbc.update(
                """
                                INSERT INTO chore_assignment_assignees
                                    (household_id, assignment_id, user_id)
                                VALUES (?, ?, ?) ON CONFLICT (assignment_id, user_id) DO NOTHING
                                """,
                household.getId(),
                occurrenceId,
                userId);
          }
          labelCover(schedule, occurrenceId, pickDay);
        }
        ensureLegacyAssigneeRelation(occurrenceId, household.getId());
      }
    }
    if (!"FREQ=ONCE".equals(schedule.getRecurrenceRule())) {
      publishNewRecurringAssigneeAnnouncements(schedule, today);
    }
  }

  /** The days a repeating calendar chore should have a turn on, from today to the horizon. */
  private List<LocalDate> datesToPlan(ChoreSchedule schedule, LocalDate today) {
    LocalDate limit = today.plusDays(horizonDays);
    if (schedule.getEndsOn() != null && schedule.getEndsOn().plusDays(1).isBefore(limit)) {
      limit = schedule.getEndsOn().plusDays(1);
    }
    // Dates are evaluated in the schedule's local calendar; COUNT is counted from starts_on,
    // or from count_rebased_on after a rule edit (see scheduleDates).
    LocalDate from = schedule.getStartsOn().isAfter(today) ? schedule.getStartsOn() : today;
    return List.copyOf(scheduleDates(schedule, from, limit));
  }

  /** Whether a one-time chore's date can still get its turn. */
  private static boolean onceDateEligible(ChoreSchedule schedule, LocalDate today) {
    return !schedule.getStartsOn().isBefore(today)
        && (schedule.getEndsOn() == null || !schedule.getStartsOn().isAfter(schedule.getEndsOn()));
  }

  // ---- Is there anything to do?
  // --------------------------------------------------------------------------------------
  // These only compare. Whatever isn't plainly as it should be answers "no", and the usual path
  // then works out what to change.

  /**
   * Whether a calendar turn that already exists is as this pass would leave it. {@code pick} is
   * only asked where the usual path would ask it too (Balanced reads workloads on its first pick).
   */
  private boolean settled(
      ChoreSchedule schedule,
      PlannedTurns.Turn turn,
      OffsetDateTime dueAt,
      boolean repick,
      boolean exitCancelledReturn,
      boolean coverStays,
      java.util.function.Supplier<Selection> pick) {
    return switch (turn.status()) {
      case "SKIPPED" -> !turn.awayPaused() || pick.get().paused();
      case "CANCELLED" -> turn.closedAtExit() || (turn.exitCancelled() && !exitCancelledReturn);
      case "PENDING" ->
          !repick
              && !turn.exitCancelled()
              && turn.describes(schedule.getChore())
              && (turn.dateOverridden() || turn.isOn(turn.plannedFor(), dueAt))
              && turn.listsItsAssignee()
              && (turn.dateOverridden()
                  || turn.assigneesOverridden()
                  || coverStays
                  || !awayRelevant(schedule, turn, turn.plannedFor())
                  || isAsPicked(turn, pick.get()));
      default -> true;
    };
  }

  private static boolean isAsPicked(PlannedTurns.Turn turn, Selection selection) {
    return !selection.paused() && turn.isWith(selection.assignees(), selection.awayFrom());
  }

  /**
   * Whether away mode should look at this pending turn again: one of its people is away on {@code
   * day}, it was covered for someone (who may be back now), or it is short of people.
   */
  private boolean awayRelevant(ChoreSchedule schedule, PlannedTurns.Turn turn, LocalDate day) {
    return turn.awayFrom() != null
        || !Collections.disjoint(turn.people(), awayOn(schedule.getHousehold().getId(), day))
        || shortOfPeople(schedule, turn, day);
  }

  /**
   * Whether a Random or fixed turn for several, not late yet, has fewer people than could do it:
   * someone was away and is back early. (The draw leaves people who are away out, and a fixed group
   * notes only one of them, who may have left the home since: nothing on the turn says whose place
   * is empty.)
   */
  private boolean shortOfPeople(ChoreSchedule schedule, PlannedTurns.Turn turn, LocalDate day) {
    if ((schedule.getAssignmentStrategy() != AssignmentStrategy.RANDOM
            && schedule.getAssignmentStrategy() != AssignmentStrategy.FIXED)
        || !turn.pending()
        || turn.people().isEmpty()
        || turn.people().size() >= peopleNeeded(schedule)
        || (turn.judgedDueAt() != null && !turn.judgedDueAt().isAfter(OffsetDateTime.now(clock)))) {
      return false;
    }
    Set<UUID> away = awayOn(schedule.getHousehold().getId(), day);
    List<UUID> members = activeMembers(schedule.getHousehold().getId());
    long free =
        participantIds(schedule).stream()
            .filter(person -> members.contains(person) && !away.contains(person))
            .count();
    return turn.people().size() < Math.min(peopleNeeded(schedule), free);
  }

  /**
   * Whether whoever covers this turn for someone away keeps it: they do as long as they can do it,
   * also when the counts it was picked by have changed since. What changes when the other is back
   * early is decided by {@link #backEarly}. Not a turn that is short of a person since one left,
   * and not in a fixed group: there nobody took it over, the others only went on without the one
   * away.
   */
  private boolean coverStays(ChoreSchedule schedule, PlannedTurns.Turn turn, LocalDate day) {
    UUID awayFrom = turn.awayFrom() != null ? turn.awayFrom() : turn.label();
    if (!turn.pending()
        || awayFrom == null
        || turn.people().isEmpty()
        || schedule.getAssignmentStrategy() == AssignmentStrategy.FIXED) {
      return false;
    }
    UUID householdId = schedule.getHousehold().getId();
    Set<UUID> away = awayOn(householdId, day);
    List<UUID> members = activeMembers(householdId);
    if (!members.containsAll(turn.people())
        || !members.contains(awayFrom)
        || !Collections.disjoint(turn.people(), away)) {
      return false;
    }
    long free =
        participantIds(schedule).stream()
            .filter(person -> members.contains(person) && !away.contains(person))
            .count();
    // Fewer: one of them left the home, the turn is short of a person.
    return turn.people().size() >= Math.min(peopleNeeded(schedule), free);
  }

  // ---- Back early
  // --------------------------------------------------------------------------------------

  /**
   * What a turn does when someone's away days are cut short: it {@code stays}, or goes to {@code
   * selection}. {@code plan} is what it remembers from then on.
   */
  private record BackEarly(boolean stays, Selection selection, AwayPlan plan) {}

  /**
   * What this turn does now that the person whose dates changed isn't away on {@code day} any more;
   * null when their away days never touched it, or it was changed by hand. Today and the next two
   * days stay with whoever has them. From then on the turn goes back to the people it had before
   * the dates were set, and is planned in the usual way when there were none or they can't do it.
   */
  private BackEarly backEarly(
      ChoreSchedule schedule, PlannedTurns.Turn turn, LocalDate day, LocalDate today) {
    PlanningRun run = planningRun.get();
    AwayChange change = run == null ? null : run.awayChange;
    if (change == null
        || !change.back()
        || !(turn.pending() || turn.pausedForAway())
        || turn.dateOverridden()
        || turn.assigneesOverridden()) {
      return null;
    }
    UUID person = change.userId();
    UUID householdId = schedule.getHousehold().getId();
    Set<UUID> away = awayOn(householdId, day);
    AwayPlan.Before before = turn.awayPlan().before(person);
    boolean covered = turn.covers(person);
    if (away.contains(person) || (before == null && !covered)) {
      return null;
    }
    AwayPlan plan = turn.awayPlan().undo(person);
    List<UUID> free = freeParticipants(schedule, away);
    boolean held = turn.pending() && !turn.people().isEmpty() && free.containsAll(turn.people());
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.FIXED) {
      // Nobody took it over: they are one of the group again, also when it has been started.
      return new BackEarly(false, selectionOnce(schedule, day, turn.id()), plan);
    }
    if (held && hasTickedSteps(turn.id())) {
      return new BackEarly(true, null, plan);
    }
    int wanted = Math.min(peopleNeeded(schedule), free.size());
    List<UUID> had = before == null || before.people() == null ? List.of() : before.people();
    if (held && day.isBefore(today.plusDays(DAYS_KEPT_ON_RETURN))) {
      if (turn.people().size() < wanted) {
        return new BackEarly(
            false, filledUp(schedule, turn, day, turn.peopleInOrder(), had, away, wanted), plan);
      }
      List<UUID> usual = turn.awayPlan().usual();
      boolean theirs =
          !had.isEmpty() ? had.contains(person) : usual != null ? usual.contains(person) : covered;
      return new BackEarly(true, null, theirs ? plan.addCredit(person) : plan);
    }
    List<UUID> again = had.stream().filter(free::contains).toList();
    if (again.isEmpty()) {
      return new BackEarly(false, selectionOnce(schedule, day, turn.id()), plan);
    }
    if (again.size() < wanted) {
      return new BackEarly(
          false, filledUp(schedule, turn, day, again, had, away, wanted), plan.withPutBack(true));
    }
    UUID awayFrom = away.contains(before.awayFrom()) ? before.awayFrom() : null;
    return new BackEarly(false, new Selection(again, awayFrom, false), plan.withPutBack(true));
  }

  /** {@code people}, with the free places given to those who had it before, then as usual. */
  private Selection filledUp(
      ChoreSchedule schedule,
      PlannedTurns.Turn turn,
      LocalDate day,
      List<UUID> people,
      List<UUID> had,
      Set<UUID> away,
      int wanted) {
    java.util.LinkedHashSet<UUID> all = new java.util.LinkedHashSet<>(people);
    had.stream()
        .filter(freeParticipants(schedule, away)::contains)
        .filter(person -> all.size() < wanted)
        .forEach(all::add);
    if (all.size() < wanted) {
      Set<UUID> others = new HashSet<>(away);
      others.addAll(all);
      for (UUID person : selectedAssignees(schedule, day, others, turn.id())) {
        if (all.size() < wanted) {
          all.add(person);
        }
      }
    }
    UUID awayFrom = had.stream().filter(away::contains).findFirst().orElse(null);
    return new Selection(List.copyOf(all), awayFrom, false);
  }

  /** The chore's people who still live here and aren't in {@code away}, in rotation order. */
  private List<UUID> freeParticipants(ChoreSchedule schedule, Set<UUID> away) {
    List<UUID> members = activeMembers(schedule.getHousehold().getId());
    return participantIds(schedule).stream()
        .filter(person -> members.contains(person) && !away.contains(person))
        .toList();
  }

  private boolean hasTickedSteps(UUID occurrenceId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM chore_step_ticks WHERE occurrence_id=?)",
            Boolean.class,
            occurrenceId));
  }

  /** The hourly pass brings someone back level: no dates changed. */
  private boolean onlyLevelling() {
    PlanningRun run = planningRun.get();
    return run != null && run.awayReplan && run.awayChange == null;
  }

  /**
   * Before this turn changes to {@code next} (null: it is paused already) while someone is away, or
   * about to be: who has it now, for when they are back early.
   */
  private void rememberBefore(
      ChoreSchedule schedule, PlannedTurns.Turn turn, LocalDate day, Selection next) {
    if (next != null && !next.paused() && turn.isWith(next.assignees(), next.awayFrom())) {
      return;
    }
    PlanningRun run = planningRun.get();
    List<UUID> had =
        turn.people().isEmpty() || (run != null && run.plannedAnew) ? null : turn.peopleInOrder();
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    Set<UUID> away = awayOn(schedule.getHousehold().getId(), day);
    AwayPlan plan = turn.awayPlan().withPutBack(false).withoutCredit();
    for (UUID person : awayNowOrLater(schedule, today)) {
      if (next != null || away.contains(person)) {
        plan = plan.remember(person, had, turn.awayFrom());
      }
    }
    if (plan.usual() == null && had != null && !plan.before().isEmpty()) {
      // Covered before this was remembered: it was the turn of whoever they stood in for.
      List<UUID> usual = new ArrayList<>(had);
      if (turn.awayFrom() != null && !usual.contains(turn.awayFrom())) {
        usual.set(0, turn.awayFrom());
      }
      plan = plan.withUsual(usual);
    }
    plan = withUsual(schedule, plan, day, turn.id());
    savePlan(turn.id(), turn.awayPlan(), plan);
  }

  /** What a turn planned today remembers: it had nobody before the away days already set. */
  private AwayPlan newTurnPlan(
      ChoreSchedule schedule, LocalDate today, LocalDate day, UUID occurrenceId) {
    return newTurnPlan(schedule, today, AwayPlan.NONE, day, occurrenceId);
  }

  /** The same for a turn planned again, which remembers {@code kept} already. */
  private AwayPlan newTurnPlan(
      ChoreSchedule schedule, LocalDate today, AwayPlan kept, LocalDate day, UUID occurrenceId) {
    AwayPlan plan = kept;
    for (UUID person : awayNowOrLater(schedule, today)) {
      plan = plan.remember(person, null, null);
    }
    return withUsual(schedule, plan, day, occurrenceId);
  }

  /** {@code plan} with who would do the turn if nobody were away, when it doesn't know yet. */
  private AwayPlan withUsual(ChoreSchedule schedule, AwayPlan plan, LocalDate day, UUID turnId) {
    if (plan.before().isEmpty()
        || (plan.usual() != null
            && freeParticipants(schedule, Set.of()).containsAll(plan.usual()))) {
      return plan;
    }
    return plan.withUsual(pickWithNobodyAway(schedule, day, turnId));
  }

  /**
   * Who would do the turn on {@code day} if nobody were away, now or in the turns before it. Null
   * for Random: a draw that wasn't made has no result.
   */
  private List<UUID> pickWithNobodyAway(ChoreSchedule schedule, LocalDate day, UUID exclude) {
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.BALANCED) {
      int count = schedule.getKind() == ScheduleKind.CALENDAR ? peopleNeeded(schedule) : 1;
      EffortLedger.Workloads workloads = workloadsWithNobodyAway(schedule);
      return workloads.pick(
          freeParticipants(schedule, Set.of()),
          day,
          count,
          workloads.lastDone(schedule.getId(), this::lastCompletions),
          exclude);
    }
    if (schedule.getAssignmentStrategy() != AssignmentStrategy.ROUND_ROBIN) {
      return null;
    }
    Map<UUID, Integer> offsets = turnOffsets(schedule.getStrategyConfig());
    if (schedule.getKind() != ScheduleKind.CALENDAR) {
      List<UUID> participants = activeParticipants(schedule);
      return participants.isEmpty()
          ? null
          : List.of(
              pickTurn(
                  participants,
                  completionCountsWithNobodyAway(schedule.getId()),
                  offsets,
                  lastCompletions(schedule.getId())));
    }
    List<UUID> pool = participantIds(schedule);
    PlannedTurns.History history = history(schedule).withNobodyAway();
    if (isWeekByWeek(schedule)) {
      LocalDate start =
          RotationConfig.periodStart(
              RotationConfig.startsOn(schedule.getStrategyConfig()),
              RotationConfig.weeks(schedule.getStrategyConfig()),
              day);
      return pool.isEmpty()
          ? null
          : List.of(
              weekOwner(
                  schedule,
                  day,
                  pool,
                  history,
                  plus(turnCounts(schedule, history, start), offsets)));
    }
    if (pool.isEmpty()) {
      return null;
    }
    Map<UUID, Integer> standing = plus(turnCounts(schedule, history, day), offsets);
    return rotate(
        pool,
        Math.min(peopleNeeded(schedule), pool.size()),
        occurrenceIndex(schedule, day),
        pool.stream().map(userId -> standing.getOrDefault(userId, 0)).toList(),
        history.pairsBefore(day));
  }

  private EffortLedger.Workloads workloadsWithNobodyAway(ChoreSchedule schedule) {
    UUID householdId = schedule.getHousehold().getId();
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    OffsetDateTime now = OffsetDateTime.now(clock);
    PlanningRun run = planningRun.get();
    EffortLedger.Workloads cached =
        run == null ? null : run.workloadsWithNobodyAway.get(householdId);
    if (cached == null) {
      cached =
          effortLedger.workloads(householdId, zone, LocalDate.now(clock.withZone(zone)), now, true);
      if (run != null) {
        run.workloadsWithNobodyAway.put(householdId, cached);
      }
    }
    return cached;
  }

  /** {@link #completionCounts}, each turn away days touched counted for whoever would have it. */
  private Map<UUID, Integer> completionCountsWithNobodyAway(UUID scheduleId) {
    Map<UUID, Integer> counts = completionCounts(scheduleId);
    jdbc.query(
        """
            SELECT a.metadata->>'awayPlan' away_plan,
                   ARRAY(SELECT cr.user_id FROM completion_credits cr
                         WHERE cr.completion_id=last.id) people
            FROM chore_assignments a
            JOIN LATERAL (SELECT id FROM chore_completions c
                          WHERE c.assignment_id=a.id
                          ORDER BY c.completed_at DESC, c.attempt_number DESC LIMIT 1) last ON TRUE
            WHERE a.schedule_id=? AND a.status='COMPLETED'
              AND a.metadata->'awayPlan'->'usual' IS NOT NULL
            """,
        rs -> {
          for (Object person : (Object[]) rs.getArray("people").getArray()) {
            counts.merge((UUID) person, -1, Integer::sum);
          }
          for (UUID person : AwayPlan.parse(rs.getString("away_plan")).usual()) {
            counts.merge(person, 1, Integer::sum);
          }
        },
        scheduleId);
    return counts;
  }

  /**
   * After a turn's people were written with whom the planner has them stand in for: shows it as
   * covered only when it would have been that person's turn anyway (see {@link AwayPlan#slot}).
   */
  private void labelCover(ChoreSchedule schedule, UUID occurrenceId, LocalDate day) {
    UUID householdId = schedule.getHousehold().getId();
    if (awayPeriodsOf(householdId).isEmpty()) {
      return;
    }
    PlannedTurns.Turn turn = plannedTurns.one(occurrenceId);
    AwayPlan plan = turn.awayPlan();
    noteWithNobodyAway(schedule, turn, day);
    UUID slot = turn.awayFrom();
    UUID label =
        plan.before().isEmpty() ? slot : plan.coveredFor(turn.people(), awayOn(householdId, day));
    if (java.util.Objects.equals(slot, label)) {
      return;
    }
    jdbc.update("UPDATE chore_assignments SET away_from_user_id=? WHERE id=?", label, occurrenceId);
    savePlan(occurrenceId, plan, plan.withSlot(new AwayPlan.Slot(slot)));
  }

  /** For the later Balanced picks of this run: whose work the turn is with nobody away. */
  private void noteWithNobodyAway(ChoreSchedule schedule, PlannedTurns.Turn turn, LocalDate day) {
    EffortLedger.Workloads usual = workloadWithNobodyAway(schedule);
    if (usual == null) {
      return;
    }
    List<UUID> people =
        schedule.getAssignmentStrategy() == AssignmentStrategy.FIXED && !turn.assigneesOverridden()
            ? EffortLedger.fixedWithNobodyAway(
                turn.people(),
                selectedAssignees(schedule, day, Set.of(), turn.id()),
                turn.dateOverridden(),
                AwayPeriods.awayOn(
                        EffortLedger.notOver(
                            awayPeriodsOf(schedule.getHousehold().getId()), usual.today()),
                        turn.plannedFor())
                    ::contains)
            : turn.awayPlan().peopleWithNobodyAway(turn.people());
    usual.assigned(turn.id(), day, schedule.getChore().getDifficulty(), people);
  }

  /** Null until a Balanced pick of this run needed it. */
  private EffortLedger.Workloads workloadWithNobodyAway(ChoreSchedule schedule) {
    PlanningRun run = planningRun.get();
    return run == null ? null : run.workloadsWithNobodyAway.get(schedule.getHousehold().getId());
  }

  /**
   * The chore's people whose away days aren't over; none for a fixed chore, whose people are always
   * the same. Those whose dates are being changed come last: they found the turns as they are.
   */
  private List<UUID> awayNowOrLater(ChoreSchedule schedule, LocalDate today) {
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.FIXED) {
      return List.of();
    }
    PlanningRun run = planningRun.get();
    UUID changing = run == null || run.awayChange == null ? null : run.awayChange.userId();
    List<UUID> participants = participantIds(schedule);
    return awayPeriodsOf(schedule.getHousehold().getId()).stream()
        .filter(period -> !period.levelled() && !period.endsOn().isBefore(today))
        .map(AwayPeriods.Period::userId)
        .filter(participants::contains)
        .distinct()
        .sorted(java.util.Comparator.comparing(person -> person.equals(changing)))
        .toList();
  }

  private void savePlan(UUID occurrenceId, AwayPlan stored, AwayPlan plan) {
    if (plan.equals(stored)) {
      return;
    }
    String json = plan.json();
    if (json == null) {
      jdbc.update(
          "UPDATE chore_assignments SET metadata=metadata - '" + AwayPlan.KEY + "' WHERE id=?",
          occurrenceId);
    } else {
      jdbc.update(
          "UPDATE chore_assignments SET metadata=metadata || jsonb_build_object('"
              + AwayPlan.KEY
              + "', ?::jsonb) WHERE id=?",
          json,
          occurrenceId);
    }
  }

  /**
   * The chore's open turns forget their people from before away days (not whose days those are).
   */
  private void forgetPeopleBeforeAway(UUID scheduleId) {
    if (scheduleId == null) {
      return;
    }
    jdbc.update(
        """
            UPDATE chore_assignments
            SET metadata=jsonb_set(metadata #- '{awayPlan,usual}', '{awayPlan,before}', (
                SELECT jsonb_agg(jsonb_build_object('away', entry->'away') ORDER BY place)
                FROM jsonb_array_elements(metadata->'awayPlan'->'before')
                     WITH ORDINALITY AS entries(entry, place)))
            WHERE schedule_id=? AND status IN ('PENDING','SKIPPED')
              AND jsonb_array_length(metadata->'awayPlan'->'before')>0
            """,
        scheduleId);
  }

  /**
   * Turns planned while someone was away, but for days they were to be back, are a plan with them
   * in it. When their away days get longer that is how those turns were before.
   */
  private void rememberPlannedForTheirReturn(UUID householdId, AwayChange change) {
    AwayModeService.Dates earlier = change.earlier();
    LocalDate from = earlier == null ? null : earlier.startsOn();
    jdbc.queryForList(
            """
                SELECT id FROM chore_assignments
                WHERE household_id=? AND status='PENDING'
                  AND EXISTS(SELECT 1 FROM jsonb_array_elements(metadata->'awayPlan'->'before') e
                             WHERE e->>'away'=? AND NOT jsonb_exists(e, 'people'))
                  AND (?::date IS NULL OR planned_for<?::date OR planned_for>?::date)
                """,
            UUID.class,
            householdId,
            change.userId().toString(),
            from,
            from,
            earlier == null ? null : earlier.endsOn())
        .forEach(
            id -> {
              PlannedTurns.Turn turn = plannedTurns.one(id);
              if (!turn.people().isEmpty()) {
                AwayPlan plan = turn.awayPlan();
                savePlan(
                    id,
                    plan,
                    plan.rememberFirst(change.userId(), turn.peopleInOrder(), turn.awayFrom()));
              }
            });
  }

  /** After {@code userId}'s away days are over: no turn needs to remember anything of them. */
  void forgetAwayDays(UUID householdId, UUID userId) {
    jdbc.query(
            """
                SELECT id, metadata->>'awayPlan' away_plan FROM chore_assignments
                WHERE household_id=? AND metadata->'awayPlan'->'before'
                      @> jsonb_build_array(jsonb_build_object('away', ?::text))
                """,
            (rs, row) ->
                Map.entry(
                    rs.getObject("id", UUID.class), AwayPlan.parse(rs.getString("away_plan"))),
            householdId,
            userId.toString())
        .forEach(
            entry -> savePlan(entry.getKey(), entry.getValue(), entry.getValue().drop(userId)));
  }

  /**
   * Whether a visit would leave this whole schedule as it is: every turn {@code turns} holds
   * ({@link PlannedTurns#household}) is settled, none is missing, and everyone in it was told.
   */
  private boolean settled(
      ChoreSchedule schedule, List<PlannedTurns.Turn> turns, Set<UUID> announced) {
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    boolean everyone = RotationConfig.everyone(schedule.getStrategyConfig());
    if (everyone
        && !Set.copyOf(participantIds(schedule))
            .equals(Set.copyOf(activeMembers(schedule.getHousehold().getId())))) {
      return false;
    }
    String kind = schedule.getKind().name();
    if (turns.stream()
        .anyMatch(
            turn ->
                turn.pending()
                    && !turn.kind().equals(kind)
                    && (!turn.calendar() || !turn.plannedFor().isBefore(today)))) {
      return false;
    }
    List<PlannedTurns.Turn> own = turns.stream().filter(turn -> turn.kind().equals(kind)).toList();
    boolean told =
        !scheduleEnabled(schedule)
            || (schedule.getEndsOn() != null && schedule.getEndsOn().isBefore(today))
            || announced.containsAll(activeParticipants(schedule));
    if (schedule.getKind() != ScheduleKind.CALENDAR) {
      return openCopySettled(schedule, own, told, today);
    }
    if ("FREQ=ONCE".equals(schedule.getRecurrenceRule())) {
      return scheduleEnabled(schedule)
          ? oneTimeSettled(schedule, own, today)
          : own.stream().noneMatch(PlannedTurns.Turn::pending);
    }
    return told && repeatingSettled(schedule, own, everyone, today);
  }

  private boolean repeatingSettled(
      ChoreSchedule schedule, List<PlannedTurns.Turn> turns, boolean everyone, LocalDate today) {
    boolean enabled = scheduleEnabled(schedule);
    List<LocalDate> dates = enabled ? datesToPlan(schedule, today) : List.of();
    Map<LocalDate, PlannedTurns.Turn> planned = new java.util.HashMap<>();
    for (PlannedTurns.Turn turn : turns) {
      if (!turn.plannedFor().isBefore(today)) {
        planned.put(turn.plannedFor(), turn);
        if ((turn.pending() || turn.pausedForAway()) && !dates.contains(turn.plannedFor())) {
          return false;
        }
      } else if (enabled
          && !turn.scheduledFor().isBefore(today)
          && (turn.pausedForAway()
              || (everyone
                  && "CANCELLED".equals(turn.status())
                  && turn.exitCancelled()
                  && !turn.closedAtExit()))) {
        // Moved here from a day now past, and may come back.
        return false;
      }
    }
    if (!planned.keySet().containsAll(dates)) {
      return false;
    }
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    holdHistory(schedule);
    try {
      for (LocalDate date : dates) {
        PlannedTurns.Turn turn = planned.get(date);
        OffsetDateTime dueAt =
            schedule.getDueTime() == null ? null : dueAt(date, schedule.getDueTime(), zone);
        if (!settled(
            schedule,
            turn,
            dueAt,
            false,
            everyone,
            coverStays(schedule, turn, date),
            () -> selection(schedule, date, turn.id()))) {
          return false;
        }
      }
      return true;
    } finally {
      releaseHistory();
    }
  }

  private boolean oneTimeSettled(
      ChoreSchedule schedule, List<PlannedTurns.Turn> turns, LocalDate today) {
    LocalDate day = schedule.getStartsOn();
    boolean finished =
        turns.stream()
            .anyMatch(
                turn ->
                    "SUBMITTED".equals(turn.status())
                        || "COMPLETED".equals(turn.status())
                        || "SKIPPED".equals(turn.status())
                        || ("CANCELLED".equals(turn.status()) && turn.scheduledFor().equals(day)));
    if (!finished) {
      List<PlannedTurns.Turn> pending = turns.stream().filter(PlannedTurns.Turn::pending).toList();
      if (pending.isEmpty() ? onceDateEligible(schedule, today) : pending.size() > 1) {
        return false;
      }
      OffsetDateTime dueAt =
          schedule.getDueTime() == null
              ? null
              : dueAt(day, schedule.getDueTime(), ZoneId.of(schedule.getTimezone()));
      for (PlannedTurns.Turn turn : pending) {
        if (!turn.plannedFor().equals(day)
            || !turn.isOn(day, dueAt)
            || !turn.describes(schedule.getChore())
            || !turn.listsItsAssignee()) {
          return false;
        }
      }
    }
    for (PlannedTurns.Turn turn : turns) {
      if (turn.scheduledFor().isBefore(today)
          || turn.dateOverridden()
          || turn.assigneesOverridden()
          || !(turn.pending() || turn.pausedForAway())) {
        continue;
      }
      if (schedule.getAssignmentStrategy() == AssignmentStrategy.BALANCED
          && !activeParticipants(schedule).isEmpty()) {
        // The usual path picks here even when nobody is away, and later Balanced chores count from
        // the workloads as they were at the first pick.
        workloads(schedule);
      }
      if (turn.pending()
          && (!awayRelevant(schedule, turn, turn.scheduledFor())
              || coverStays(schedule, turn, turn.scheduledFor()))) {
        continue;
      }
      Selection selection = selection(schedule, turn.scheduledFor());
      boolean asPicked =
          turn.pending()
              ? !selection.paused()
                  && Set.copyOf(turn.people()).equals(Set.copyOf(selection.assignees()))
                  && java.util.Objects.equals(turn.awayFrom(), selection.awayFrom())
              : selection.paused();
      if (!asPicked) {
        return false;
      }
    }
    return true;
  }

  private boolean openCopySettled(
      ChoreSchedule schedule, List<PlannedTurns.Turn> turns, boolean told, LocalDate today) {
    List<PlannedTurns.Turn> open =
        turns.stream().filter(turn -> turn.pending() || "SUBMITTED".equals(turn.status())).toList();
    if (!scheduleEnabled(schedule)) {
      return open.stream().noneMatch(PlannedTurns.Turn::pending);
    }
    if (open.size() != 1) {
      return false;
    }
    PlannedTurns.Turn turn = open.getFirst();
    if (!turn.pending()) {
      return true;
    }
    UUID householdId = schedule.getHousehold().getId();
    if (!told
        || turn.people().isEmpty()
        || !activeMembers(householdId).containsAll(turn.people())) {
      return false;
    }
    if (turn.dateOverridden() || turn.assigneesOverridden()) {
      return true;
    }
    // Waiting for someone's return, held by someone away, or covered for someone now back.
    Set<UUID> away = awayOn(householdId, turnDay(schedule, turn.plannedFor(), today));
    return !turn.waitsForReturn()
        && Collections.disjoint(turn.people(), away)
        && (turn.awayFrom() == null || away.contains(turn.awayFrom()));
  }

  /**
   * Turns moved from a day now past to today or later and paused for away mode (everyone who would
   * do it was away on the day they moved to). The loop above goes by planned date, so it never sees
   * them: each is checked again on the day it is on and comes back with its people once someone can
   * do it; otherwise it stays paused.
   */
  private void resumeMovedAwayPaused(
      ChoreSchedule schedule, Household household, LocalDate today, boolean exitCancelledReturn) {
    List<Map<String, Object>> paused =
        jdbc.queryForList(
            """
                SELECT id, planned_for, scheduled_for FROM chore_assignments
                WHERE schedule_id=? AND household_id=? AND kind_snapshot='CALENDAR'
                  AND status='SKIPPED' AND away_paused
                  AND planned_for<? AND scheduled_for>=?
                ORDER BY scheduled_for, id
                FOR UPDATE
                """,
            schedule.getId(),
            household.getId(),
            today,
            today);
    for (Map<String, Object> row : paused) {
      UUID occurrenceId = (UUID) row.get("id");
      LocalDate day = toLocalDate(row.get("scheduled_for"));
      if (movedDayTaken(
          schedule, occurrenceId, toLocalDate(row.get("planned_for")), day, exitCancelledReturn)) {
        continue;
      }
      Selection selection = selection(schedule, day, occurrenceId);
      List<UUID> assignees = activeMembersOnly(household.getId(), selection.assignees());
      if (selection.paused() || assignees.isEmpty()) {
        continue;
      }
      resumeAwayPaused(
          schedule, occurrenceId, day, new Selection(assignees, selection.awayFrom(), false));
      noteAssigned(schedule, occurrenceId, day, assignees);
    }
  }

  /**
   * Exit-cancelled turns that had been moved from a day now past to today or later. The loop above
   * goes by planned date (today on), so it never sees them; they come back on the day they were
   * moved to (same deadline), with whoever the chore picks for that day, under the same rule that
   * brings back the others.
   */
  private void reviveMovedExitCancelled(
      ChoreSchedule schedule, Household household, LocalDate today) {
    List<Map<String, Object>> moved =
        jdbc.queryForList(
            """
                SELECT id, planned_for, scheduled_for FROM chore_assignments
                WHERE schedule_id=? AND household_id=? AND kind_snapshot='CALENDAR'
                  AND status='CANCELLED' AND cancelled_by_membership_exit
                  AND metadata->>'closedAtExit' IS NULL
                  AND planned_for<? AND scheduled_for>=?
                ORDER BY scheduled_for, id
                FOR UPDATE
                """,
            schedule.getId(),
            household.getId(),
            today,
            today);
    Chore chore = schedule.getChore();
    for (Map<String, Object> row : moved) {
      UUID occurrenceId = (UUID) row.get("id");
      LocalDate day = toLocalDate(row.get("scheduled_for"));
      if (movedDayTaken(schedule, occurrenceId, toLocalDate(row.get("planned_for")), day, true)) {
        continue;
      }
      Selection selection = selection(schedule, day, occurrenceId);
      List<UUID> assignees = activeMembersOnly(household.getId(), selection.assignees());
      if (assignees.isEmpty() && !selection.paused()) {
        continue;
      }
      int revived =
          jdbc.update(
              """
                  UPDATE chore_assignments
                  SET status='PENDING', cancelled_by_membership_exit=FALSE,
                      assignees_overridden=FALSE, title_snapshot=?, priority_snapshot=?,
                      difficulty_snapshot=?, estimated_minutes_snapshot=?,
                      metadata=metadata - 'lateDueAt', updated_at=NOW()
                  WHERE id=? AND status='CANCELLED' AND cancelled_by_membership_exit
                  """,
              chore.getTitle(),
              chore.getDefaultPriority().name(),
              chore.getDifficulty(),
              chore.getEstimatedMinutes(),
              occurrenceId);
      if (revived == 0) {
        continue;
      }
      jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", occurrenceId);
      jdbc.update(
          "UPDATE chore_assignments SET assigned_to_user_id=?, away_from_user_id=?, "
              + AwayPlan.NO_SLOT
              + " WHERE id=?",
          assignees.isEmpty() ? null : assignees.getFirst(),
          selection.awayFrom(),
          occurrenceId);
      if (selection.paused()) {
        pauseForAway(occurrenceId);
        noteAssigned(schedule, occurrenceId, day, List.of());
        continue;
      }
      insertAssignees(occurrenceId, household.getId(), assignees);
      noteAssigned(schedule, occurrenceId, day, assignees);
      labelCover(schedule, occurrenceId, day);
    }
  }

  /**
   * Whether a moved turn coming back onto {@code day} would share it with another turn of the
   * chore: the occupied-day rule a move uses, plus the day's own turn when this same pass can bring
   * it back (paused for away mode, cancelled for a rule or pause change, or cancelled at an exit
   * when this pass revives those). The moved turn then stays as it is.
   */
  private boolean movedDayTaken(
      ChoreSchedule schedule,
      UUID occurrenceId,
      LocalDate plannedFor,
      LocalDate day,
      boolean exitCancelledReturn) {
    if (dayTaken(schedule, occurrenceId, plannedFor, false, day)) {
      return true;
    }
    if (!producesOn(schedule, day)) {
      return false;
    }
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS(SELECT 1 FROM chore_assignments
                              WHERE schedule_id=? AND id<>? AND planned_for=?
                                AND kind_snapshot='CALENDAR'
                                AND ((status='SKIPPED' AND away_paused AND scheduled_for=?)
                                     OR (status='CANCELLED'
                                         AND (NOT cancelled_by_membership_exit OR ?))))
                """,
            Boolean.class,
            schedule.getId(),
            occurrenceId,
            day,
            day,
            exitCancelledReturn));
  }

  @Transactional
  public void validateScheduleFrequencyChange(
      ChoreSchedule schedule, String previousRule, String updatedRule) {
    validateScheduleFrequencyChange(schedule, ScheduleKind.CALENDAR, previousRule, updatedRule);
  }

  /** Rejects turning a chore with history into a one-time chore, whatever kind it was. */
  @Transactional
  public void validateScheduleFrequencyChange(
      ChoreSchedule schedule, ScheduleKind previousKind, String previousRule, String updatedRule) {
    boolean wasRepeating =
        previousKind != ScheduleKind.CALENDAR
            || (previousRule != null && !"FREQ=ONCE".equals(previousRule));
    if ("FREQ=ONCE".equals(updatedRule) && schedule.getId() != null && wasRepeating) {
      boolean hasAssignmentHistory =
          jdbc.queryForObject(
              "SELECT EXISTS(SELECT 1 FROM chore_assignments WHERE schedule_id=?)",
              Boolean.class,
              schedule.getId());
      boolean hasRecurringAnnouncement =
          jdbc.queryForObject(
              "SELECT EXISTS(SELECT 1 FROM recurring_chore_assignment_announcements WHERE schedule_id=?)",
              Boolean.class,
              schedule.getId());
      if (hasAssignmentHistory || hasRecurringAnnouncement) {
        throw new InvalidHouseholdException(
            "A recurring chore with existing assignment history cannot be converted to one-time. Create a separate one-time chore to preserve its history.");
      }
    }
  }

  private void synchronizeOneTimeSchedule(
      ChoreSchedule schedule,
      Household household,
      boolean createOccurrence,
      boolean updatePendingAssignees,
      boolean userInitiatedEdit) {
    List<OneTimeOccurrence> existing =
        jdbc.query(
            """
                SELECT id, scheduled_for, due_at, status
                FROM chore_assignments
                WHERE schedule_id=? AND household_id=? AND kind_snapshot='CALENDAR'
                ORDER BY scheduled_for, created_at, id
                """,
            (rs, row) ->
                new OneTimeOccurrence(
                    rs.getObject("id", UUID.class),
                    rs.getObject("scheduled_for", LocalDate.class),
                    rs.getObject("due_at", OffsetDateTime.class),
                    rs.getString("status")),
            schedule.getId(),
            household.getId());

    List<OneTimeOccurrence> submitted =
        existing.stream().filter(occurrence -> "SUBMITTED".equals(occurrence.status())).toList();
    if (submitted.size() > 1) {
      if (userInitiatedEdit) {
        throw new InvalidHouseholdException(
            "This schedule has multiple submitted assignments. Resolve them before changing its due date.");
      }
      return;
    }
    if (!submitted.isEmpty()) {
      if (userInitiatedEdit
          && existing.stream().anyMatch(occurrence -> "PENDING".equals(occurrence.status()))) {
        throw new InvalidHouseholdException(
            "This schedule has submitted and pending assignments that require review before changing its due date.");
      }
      return;
    }

    // Reactivation: the schedule has no live or finished occurrence, and its own occurrence on its
    // due date was cancelled (by a pause, or by a member exit). That row is the chore's single
    // occurrence, not unrelated history, so a user-initiated activation or edit resumes it in
    // place. The #35 guard below still protects a cancelled row on the target date whenever a
    // live occurrence exists elsewhere. Background generation never revives anything.
    OneTimeOccurrence cancelledOnDueDate =
        existing.stream()
            .filter(
                occurrence ->
                    occurrence.scheduledFor().equals(schedule.getStartsOn())
                        && "CANCELLED".equals(occurrence.status()))
            .findFirst()
            .orElse(null);
    boolean liveOrFinished =
        existing.stream()
            .anyMatch(
                occurrence ->
                    "PENDING".equals(occurrence.status())
                        || "COMPLETED".equals(occurrence.status())
                        || "SKIPPED".equals(occurrence.status()));
    if (cancelledOnDueDate != null && !liveOrFinished && userInitiatedEdit) {
      if (!createOccurrence) {
        throw new InvalidHouseholdException(PAST_DUE_DATE_MESSAGE);
      }
      reviveOneTimeOccurrence(schedule, household, cancelledOnDueDate.id(), updatePendingAssignees);
      return;
    }

    if (existing.stream()
            .anyMatch(
                occurrence ->
                    "COMPLETED".equals(occurrence.status())
                        || "SKIPPED".equals(occurrence.status()))
        || existing.stream()
            .anyMatch(
                occurrence ->
                    occurrence.scheduledFor().equals(schedule.getStartsOn())
                        && "CANCELLED".equals(occurrence.status()))) {
      if (existing.stream()
          .anyMatch(
              occurrence ->
                  occurrence.scheduledFor().equals(schedule.getStartsOn())
                      && "CANCELLED".equals(occurrence.status()))) {
        if (userInitiatedEdit) {
          throw new InvalidHouseholdException(
              "The selected due date has a cancelled assignment. Choose another due date.");
        }
        return;
      }
      if (userInitiatedEdit
          && existing.stream().anyMatch(occurrence -> "PENDING".equals(occurrence.status()))) {
        throw new InvalidHouseholdException(
            "This schedule has completed work and pending assignments that require review before changing its due date.");
      }
      return;
    }

    OneTimeOccurrence target =
        existing.stream()
            .filter(occurrence -> occurrence.scheduledFor().equals(schedule.getStartsOn()))
            .findFirst()
            .orElse(null);
    if (target != null && !"PENDING".equals(target.status())) {
      if (userInitiatedEdit) {
        throw new InvalidHouseholdException(
            "The selected due date has a non-pending assignment. Choose another due date.");
      }
      return;
    }

    List<OneTimeOccurrence> pending =
        existing.stream().filter(occurrence -> "PENDING".equals(occurrence.status())).toList();
    if (pending.isEmpty()) {
      if (createOccurrence && target == null) {
        createOneTimeOccurrence(schedule, household, schedule.getStartsOn());
      }
      return;
    }

    OneTimeOccurrence occurrence = target != null ? target : pending.getFirst();
    cancelDuplicatePendingOccurrences(existing, occurrence.id());

    LocalDate scheduledFor = schedule.getStartsOn();
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    OffsetDateTime dueAt =
        schedule.getDueTime() == null ? null : dueAt(scheduledFor, schedule.getDueTime(), zone);
    boolean deadlineChanged =
        !occurrence.scheduledFor().equals(scheduledFor)
            || (occurrence.dueAt() == null
                ? dueAt != null
                : dueAt == null || !occurrence.dueAt().isEqual(dueAt));
    if (deadlineChanged) {
      cancelPendingOccurrenceReminders(occurrence.id());
    }
    OffsetDateTime missed = missedDeadline(occurrence.dueAt(), occurrence.scheduledFor(), zone);
    Chore chore = schedule.getChore();
    // A one-time chore's single occurrence follows its schedule's due date, which a move also
    // updates; planned_for always equals scheduled_for here. An edit that changes the deadline
    // replaces an earlier move, so the "moved" marker goes with it.
    jdbc.update(
        """
            UPDATE chore_assignments
            SET scheduled_for=?, planned_for=?, due_at=?, title_snapshot=?, priority_snapshot=?,
                difficulty_snapshot=?, estimated_minutes_snapshot=?, updated_at=NOW(),
                date_overridden=CASE WHEN ? THEN FALSE ELSE date_overridden END,
                metadata=CASE WHEN ? THEN (metadata - 'movedFrom') || """
            + STAYS_LATE
            + """
                              ELSE metadata END
            WHERE id=? AND status='PENDING'
            """,
        scheduledFor,
        scheduledFor,
        dueAt,
        chore.getTitle(),
        chore.getDefaultPriority().name(),
        chore.getDifficulty(),
        chore.getEstimatedMinutes(),
        deadlineChanged,
        deadlineChanged,
        missed,
        missed,
        occurrence.id());
    if (updatePendingAssignees) {
      updateOneTimeAssignees(schedule, household, occurrence.id(), scheduledFor);
    }
    ensureLegacyAssigneeRelation(occurrence.id(), household.getId());
  }

  /** Before a user edit of a one-time chore, its away pause is lifted (with its usual people). */
  private void unpauseOneTimeForEdit(ChoreSchedule schedule, Household household) {
    List<Map<String, Object>> paused =
        jdbc.queryForList(
            """
                SELECT id, scheduled_for FROM chore_assignments
                WHERE schedule_id=? AND kind_snapshot='CALENDAR' AND status='SKIPPED' AND away_paused
                """,
            schedule.getId());
    for (Map<String, Object> row : paused) {
      UUID id = (UUID) row.get("id");
      LocalDate day = toLocalDate(row.get("scheduled_for"));
      resumeAwayPaused(
          schedule,
          id,
          day,
          new Selection(selectedAssignees(schedule, day, Set.of()), null, false));
    }
  }

  /**
   * Away mode for a one-time chore's single occurrence (from today on, not manually changed): it
   * goes to someone who isn't away, or waits while everyone who would do it is away, and comes back
   * when they aren't. People newly given it are told, as for any one-time assignment.
   */
  private void applyAwayToOneTime(
      ChoreSchedule schedule, Household household, LocalDate today, boolean userInitiatedEdit) {
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            """
                SELECT id, status, scheduled_for FROM chore_assignments
                WHERE schedule_id=? AND kind_snapshot='CALENDAR' AND scheduled_for>=?
                  AND NOT date_overridden AND NOT assignees_overridden
                  AND (status='PENDING' OR (status='SKIPPED' AND away_paused))
                FOR UPDATE
                """,
            schedule.getId(),
            today);
    for (Map<String, Object> row : rows) {
      UUID id = (UUID) row.get("id");
      LocalDate day = toLocalDate(row.get("scheduled_for"));
      PlannedTurns.Turn turn = plannedTurns.one(id);
      BackEarly back = userInitiatedEdit ? null : backEarly(schedule, turn, day, today);
      if (back != null) {
        savePlan(id, turn.awayPlan(), back.plan());
        if (back.stays()) {
          continue;
        }
      }
      Selection selection = back != null ? back.selection() : selection(schedule, day);
      List<UUID> before = currentAssignees(id);
      if ("SKIPPED".equals(row.get("status"))) {
        if (selection.paused()) {
          if (back == null) {
            rememberBefore(schedule, turn, day, null);
          }
        } else {
          resumeAwayPaused(schedule, id, day, selection);
          announceOccurrenceAssignment(
              household.getId(),
              id,
              schedule.getChore().getTitle(),
              day,
              null,
              selection.assignees());
        }
        continue;
      }
      if (back == null) {
        if (!awayRelevant(schedule, turn, day)
            || (!userInitiatedEdit && coverStays(schedule, turn, day))) {
          continue;
        }
        rememberBefore(schedule, turn, day, selection);
      }
      if (selection.paused()) {
        pauseForAway(id);
        continue;
      }
      if (Set.copyOf(before).equals(Set.copyOf(selection.assignees()))) {
        if (!java.util.Objects.equals(turn.awayFrom(), selection.awayFrom())) {
          jdbc.update(
              "UPDATE chore_assignments SET away_from_user_id=?, "
                  + AwayPlan.NO_SLOT
                  + " WHERE id=?",
              selection.awayFrom(),
              id);
          labelCover(schedule, id, day);
        }
        continue;
      }
      jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", id);
      jdbc.update(
          "UPDATE chore_assignments SET assigned_to_user_id=?, away_from_user_id=?, "
              + AwayPlan.NO_SLOT
              + ", updated_at=NOW() WHERE id=? AND status='PENDING'",
          selection.assignees().getFirst(),
          selection.awayFrom(),
          id);
      insertAssignees(id, household.getId(), selection.assignees());
      labelCover(schedule, id, day);
      cancelPendingRemindersFor(
          id, before.stream().filter(userId -> !selection.assignees().contains(userId)).toList());
      announceOccurrenceAssignment(
          household.getId(),
          id,
          schedule.getChore().getTitle(),
          day,
          null,
          selection.assignees().stream().filter(userId -> !before.contains(userId)).toList());
    }
  }

  private void createOneTimeOccurrence(
      ChoreSchedule schedule, Household household, LocalDate scheduledFor) {
    Chore chore = schedule.getChore();
    Selection selection = selection(schedule, scheduledFor);
    List<UUID> assignees = selection.assignees();
    Set<UUID> alreadyAssigned = previouslyAssignedUsers(schedule.getId());
    OffsetDateTime dueAt =
        schedule.getDueTime() == null
            ? null
            : dueAt(scheduledFor, schedule.getDueTime(), ZoneId.of(schedule.getTimezone()));
    UUID occurrenceId = UUID.randomUUID();
    int inserted =
        jdbc.update(
            """
                INSERT INTO chore_assignments
                    (id, household_id, chore_id, schedule_id, assigned_to_user_id,
                     scheduled_for, planned_for, due_at, status, title_snapshot,
                     priority_snapshot, difficulty_snapshot, estimated_minutes_snapshot,
                     away_paused, away_from_user_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                ON CONFLICT (schedule_id, planned_for)
                    WHERE schedule_id IS NOT NULL AND kind_snapshot='CALENDAR' DO NOTHING
                """,
            occurrenceId,
            household.getId(),
            chore.getId(),
            schedule.getId(),
            assignees.isEmpty() ? null : assignees.getFirst(),
            scheduledFor,
            scheduledFor,
            dueAt,
            selection.paused() ? "SKIPPED" : "PENDING",
            chore.getTitle(),
            chore.getDefaultPriority().name(),
            chore.getDifficulty(),
            chore.getEstimatedMinutes(),
            selection.paused(),
            selection.awayFrom());
    if (inserted == 1) {
      LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
      savePlan(
          occurrenceId, AwayPlan.NONE, newTurnPlan(schedule, today, scheduledFor, occurrenceId));
    }
    if (inserted == 0 || selection.paused()) {
      return;
    }
    insertAssignees(occurrenceId, household.getId(), assignees);
    labelCover(schedule, occurrenceId, scheduledFor);
    // A schedule that already had an occurrence (for example one cancelled by a pause and then
    // moved to a new date) announced its assignees then. Only people new to it are told now.
    announceOneTimeAssignment(
        household,
        chore,
        occurrenceId,
        assignees.stream().filter(userId -> !alreadyAssigned.contains(userId)).toList());
  }

  private void announceOneTimeAssignment(
      Household household, Chore chore, UUID occurrenceId, List<UUID> newAssignees) {
    List<UUID> recipients = newAssignees.stream().filter(userId -> !isCreating(userId)).toList();
    if (recipients.isEmpty()) {
      return;
    }
    publishOneTimeAssignment(
        household, occurrenceId, java.util.Map.of("chore_name", chore.getTitle()), recipients);
  }

  private void publishOneTimeAssignment(
      Household household,
      UUID occurrenceId,
      Map<String, String> variables,
      List<UUID> recipients) {
    notificationEventService.publish(
        new NotificationEvent(
            "CHORE_ASSIGNED",
            null,
            household.getId(),
            "CHORE_ASSIGNMENT",
            occurrenceId,
            "CHORE_REMINDER",
            variables,
            recipients));
  }

  /**
   * Resumes a one-time chore's own cancelled occurrence in place (same row, same date). Assignees
   * are recomputed from the current schedule when requested or when a member exit removed them, and
   * only active members are ever assigned. Earlier reminders stay cancelled as history; the
   * notification scheduler plans fresh ones for the current deadline.
   */
  private void reviveOneTimeOccurrence(
      ChoreSchedule schedule,
      Household household,
      UUID occurrenceId,
      boolean updatePendingAssignees) {
    reviveOneTimeOccurrence(schedule, household, occurrenceId, updatePendingAssignees, false);
  }

  /** As above; {@code tellEveryone}: also those who had it before, as it is a new chore to them. */
  private void reviveOneTimeOccurrence(
      ChoreSchedule schedule,
      Household household,
      UUID occurrenceId,
      boolean updatePendingAssignees,
      boolean tellEveryone) {
    boolean exitCancelled =
        Boolean.TRUE.equals(
            jdbc.queryForObject(
                "SELECT cancelled_by_membership_exit FROM chore_assignments WHERE id=?",
                Boolean.class,
                occurrenceId));
    Set<UUID> alreadyAssigned = previouslyAssignedUsers(schedule.getId());
    List<UUID> currentAssignees =
        jdbc.queryForList(
            "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=? ORDER BY user_id",
            UUID.class,
            occurrenceId);
    List<UUID> assignees =
        activeMembersOnly(
            household.getId(),
            updatePendingAssignees || exitCancelled || currentAssignees.isEmpty()
                ? selectedAssignees(schedule, schedule.getStartsOn())
                : currentAssignees);
    if (assignees.isEmpty()) {
      throw new InvalidHouseholdException(
          "Assign this chore to a current household member before activating it.");
    }

    Chore chore = schedule.getChore();
    OffsetDateTime dueAt =
        schedule.getDueTime() == null
            ? null
            : dueAt(
                schedule.getStartsOn(), schedule.getDueTime(), ZoneId.of(schedule.getTimezone()));
    jdbc.update(
        """
            UPDATE chore_assignments
            SET status='PENDING', cancelled_by_membership_exit=FALSE, due_at=?, title_snapshot=?,
                priority_snapshot=?, difficulty_snapshot=?, estimated_minutes_snapshot=?,
                date_overridden=FALSE, assignees_overridden=FALSE,
                metadata=metadata - 'movedFrom' - 'lateDueAt', updated_at=NOW()
            WHERE id=? AND status='CANCELLED'
            """,
        dueAt,
        chore.getTitle(),
        chore.getDefaultPriority().name(),
        chore.getDifficulty(),
        chore.getEstimatedMinutes(),
        occurrenceId);
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", occurrenceId);
    jdbc.update(
        "UPDATE chore_assignments SET assigned_to_user_id=? WHERE id=?",
        assignees.getFirst(),
        occurrenceId);
    insertAssignees(occurrenceId, household.getId(), assignees);
    if (tellEveryone) {
      // A new chore to each of them, also to someone who was told about it once before.
      publishOneTimeAssignment(
          household,
          occurrenceId,
          java.util.Map.of(
              "chore_name",
              chore.getTitle(),
              DefaultNotificationGenerator.DEDUPLICATION_REVISION,
              "r" + schedule.getStartsOn().toEpochDay()),
          assignees);
      return;
    }
    announceOneTimeAssignment(
        household,
        chore,
        occurrenceId,
        assignees.stream().filter(userId -> !alreadyAssigned.contains(userId)).toList());
  }

  private void pauseOneTimeSchedule(ChoreSchedule schedule, Household household, LocalDate today) {
    List<UUID> pending =
        jdbc.queryForList(
            """
                SELECT id FROM chore_assignments
                WHERE schedule_id=? AND household_id=? AND scheduled_for>=? AND status='PENDING'
                """,
            UUID.class,
            schedule.getId(),
            household.getId(),
            today);
    for (UUID occurrenceId : pending) {
      jdbc.update(
          "UPDATE chore_assignments SET status='CANCELLED', updated_at=NOW() "
              + "WHERE id=? AND status='PENDING'",
          occurrenceId);
      cancelPendingOccurrenceReminders(occurrenceId);
    }
  }

  /**
   * Rejects activating a one-time chore whose single occurrence would land in the past. Applies
   * only when the chore has no live or finished occurrence; otherwise activation keeps its existing
   * behaviour.
   */
  @Transactional(readOnly = true)
  public void validateOneTimeActivation(ChoreSchedule schedule) {
    if (!"FREQ=ONCE".equals(schedule.getRecurrenceRule())) {
      return;
    }
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    if (!schedule.getStartsOn().isBefore(today)) {
      return;
    }
    Boolean liveOrFinished =
        jdbc.queryForObject(
            """
                SELECT EXISTS (
                    SELECT 1 FROM chore_assignments
                    WHERE schedule_id=? AND status IN ('PENDING','SUBMITTED','COMPLETED','SKIPPED')
                )
                """,
            Boolean.class,
            schedule.getId());
    if (!Boolean.TRUE.equals(liveOrFinished)) {
      throw new InvalidHouseholdException(PAST_DUE_DATE_MESSAGE);
    }
  }

  /** Everyone who was assigned to, or announced for, any occurrence of this schedule. */
  private Set<UUID> previouslyAssignedUsers(UUID scheduleId) {
    if (scheduleId == null) {
      return Set.of();
    }
    return Set.copyOf(
        jdbc.queryForList(
            """
                SELECT aa.user_id FROM chore_assignment_assignees aa
                JOIN chore_assignments a ON a.id=aa.assignment_id
                WHERE a.schedule_id=?
                UNION
                SELECT a.assigned_to_user_id FROM chore_assignments a
                WHERE a.schedule_id=? AND a.assigned_to_user_id IS NOT NULL
                UNION
                SELECT n.recipient_user_id FROM notifications n
                JOIN chore_assignments a
                  ON n.reference_type='CHORE_ASSIGNMENT' AND n.reference_id=a.id
                WHERE a.schedule_id=? AND n.type='CHORE_ASSIGNED'
                """,
            UUID.class,
            scheduleId,
            scheduleId,
            scheduleId));
  }

  private List<UUID> activeMembersOnly(UUID householdId, List<UUID> userIds) {
    if (userIds.isEmpty()) {
      return List.of();
    }
    List<UUID> active = activeMembers(householdId);
    return userIds.stream().filter(active::contains).distinct().toList();
  }

  /**
   * Applies an edited assignment configuration to a one-time chore's pending occurrence. The edit
   * replaces any earlier reassign, and people who were not on the occurrence before are told they
   * now have it.
   */
  private void updateOneTimeAssignees(
      ChoreSchedule schedule, Household household, UUID occurrenceId, LocalDate scheduledFor) {
    List<UUID> assignees = selectedAssignees(schedule, scheduledFor);
    Set<UUID> previous = Set.copyOf(currentAssignees(occurrenceId));
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", occurrenceId);
    jdbc.update(
        "UPDATE chore_assignments SET assigned_to_user_id=?, assignees_overridden=FALSE WHERE id=?",
        assignees.isEmpty() ? null : assignees.getFirst(),
        occurrenceId);
    insertAssignees(occurrenceId, household.getId(), assignees);
    List<UUID> removed = previous.stream().filter(userId -> !assignees.contains(userId)).toList();
    cancelPendingRemindersFor(occurrenceId, removed);
    List<UUID> added = assignees.stream().filter(userId -> !previous.contains(userId)).toList();
    announceOccurrenceAssignment(
        household.getId(), occurrenceId, schedule.getChore().getTitle(), scheduledFor, null, added);
  }

  private void insertAssignees(UUID occurrenceId, UUID householdId, List<UUID> assignees) {
    for (UUID userId : assignees) {
      jdbc.update(
          """
              INSERT INTO chore_assignment_assignees
                  (household_id, assignment_id, user_id)
              VALUES (?, ?, ?) ON CONFLICT (assignment_id, user_id) DO NOTHING
              """,
          householdId,
          occurrenceId,
          userId);
    }
  }

  private void cancelDuplicatePendingOccurrences(
      List<OneTimeOccurrence> existing, UUID preservedOccurrenceId) {
    for (OneTimeOccurrence occurrence : existing) {
      if ("PENDING".equals(occurrence.status())
          && !java.util.Objects.equals(occurrence.id(), preservedOccurrenceId)) {
        jdbc.update(
            "UPDATE chore_assignments SET status='CANCELLED', updated_at=NOW() "
                + "WHERE id=? AND status='PENDING'",
            occurrence.id());
        cancelObsoleteOccurrenceNotifications(occurrence.id());
      }
    }
  }

  private void cancelObsoleteOccurrenceNotifications(UUID occurrenceId) {
    jdbc.update(
        """
            UPDATE notifications SET status='CANCELLED'
            WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=? AND status='PENDING'
            """,
        occurrenceId);
    jdbc.update(
        """
            UPDATE notification_deliveries d SET status='CANCELLED'
            FROM notifications n
            WHERE d.notification_id=n.id AND n.reference_type='CHORE_ASSIGNMENT'
              AND n.reference_id=? AND d.status IN ('PENDING','FAILED')
            """,
        occurrenceId);
    jdbc.update(
        """
            UPDATE notification_push_delivery_targets t
            SET status='CANCELLED', next_attempt_at=NULL, updated_at=NOW()
            FROM notifications n
            WHERE t.notification_id=n.id AND n.reference_type='CHORE_ASSIGNMENT'
              AND n.reference_id=? AND t.status IN ('PENDING','FAILED')
            """,
        occurrenceId);
  }

  private void cancelPendingOccurrenceReminders(UUID occurrenceId) {
    jdbc.update(
        """
            UPDATE notifications SET status='CANCELLED'
            WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=? AND status='PENDING'
              AND type IN ('CHORE_DUE_SOON','CHORE_DUE_NOW','CHORE_OVERDUE')
            """,
        occurrenceId);
    jdbc.update(
        """
            UPDATE notification_deliveries d SET status='CANCELLED'
            FROM notifications n
            WHERE d.notification_id=n.id AND n.reference_type='CHORE_ASSIGNMENT'
              AND n.reference_id=?
              AND n.type IN ('CHORE_DUE_SOON','CHORE_DUE_NOW','CHORE_OVERDUE')
              AND d.status IN ('PENDING','FAILED')
            """,
        occurrenceId);
    jdbc.update(
        """
            UPDATE notification_push_delivery_targets t
            SET status='CANCELLED', next_attempt_at=NULL, updated_at=NOW()
            FROM notifications n
            WHERE t.notification_id=n.id AND n.reference_type='CHORE_ASSIGNMENT'
              AND n.reference_id=?
              AND n.type IN ('CHORE_DUE_SOON','CHORE_DUE_NOW','CHORE_OVERDUE')
              AND t.status IN ('PENDING','FAILED')
            """,
        occurrenceId);
  }

  private void publishNewRecurringAssigneeAnnouncements(ChoreSchedule schedule, LocalDate today) {
    if (!schedule.isActive()
        || !schedule.getChore().isActive()
        || schedule.getChore().getArchivedAt() != null
        || (schedule.getEndsOn() != null && schedule.getEndsOn().isBefore(today))) {
      return;
    }

    Set<UUID> announced =
        plannedTurns.announced(List.of(schedule.getId())).getOrDefault(schedule.getId(), Set.of());
    for (UUID userId : activeParticipants(schedule)) {
      if (announced.contains(userId)) {
        continue;
      }
      int inserted =
          jdbc.update(
              """
                      INSERT INTO recurring_chore_assignment_announcements (schedule_id, user_id)
                      VALUES (?, ?) ON CONFLICT (schedule_id, user_id) DO NOTHING
                      """,
              schedule.getId(),
              userId);
      // Whoever creates it knows already: noted as told, so no later visit tells them either.
      if (inserted == 1 && !isCreating(userId)) {
        Map<String, String> variables = new LinkedHashMap<>();
        variables.put("chore_name", schedule.getChore().getTitle());
        AssignmentNotice notice = assignmentNotice(schedule);
        variables.put("notification_title", notice.title());
        variables.put("notification_message", notice.message());
        notificationEventService.publish(
            new NotificationEvent(
                "CHORE_ASSIGNED",
                null,
                schedule.getHousehold().getId(),
                "CHORE_SCHEDULE",
                schedule.getId(),
                "CHORE_REMINDER",
                Map.copyOf(variables),
                List.of(userId)));
      }
    }
  }

  /** The wording of a recurring chore's "assigned to you" notice. */
  record AssignmentNotice(String title, String message) {}

  /**
   * "New … chore assigned" worded by how the chore is assigned (F12), in one voice ("We'll remind
   * you…"): a shared job, specific people, take turns, week by week, mix it up or balanced.
   */
  static AssignmentNotice assignmentNotice(ChoreSchedule schedule) {
    String chore = schedule.getChore().getTitle();
    if (schedule.getKind() == ScheduleKind.AS_NEEDED) {
      return new AssignmentNotice(
          "New shared job",
          chore
              + " is now a shared household job. We'll let you know when it's your turn and it"
              + " needs doing.");
    }
    AssignmentStrategy strategy = schedule.getAssignmentStrategy();
    if (strategy == AssignmentStrategy.ROUND_ROBIN
        && RotationConfig.weeks(schedule.getStrategyConfig()) != null) {
      return new AssignmentNotice(
          "New week-by-week chore",
          "You're in the week-by-week rotation for "
              + chore
              + ". We'll remind you when it's your week.");
    }
    return switch (strategy) {
      case ROUND_ROBIN ->
          new AssignmentNotice(
              "New chore to take turns on",
              "You're taking turns on " + chore + ". We'll remind you when it's your turn.");
      case RANDOM ->
          new AssignmentNotice(
              "New mix-it-up chore",
              "You're in the mix for "
                  + chore
                  + ". Each time it's picked at random; we'll remind you when it's yours.");
      case BALANCED ->
          new AssignmentNotice(
              "New balanced chore",
              "You're in the rotation for "
                  + chore
                  + ". It goes to whoever has done least lately; we'll remind you when it's yours.");
      default ->
          new AssignmentNotice(
              fixedRecurringAnnouncementTitle(schedule),
              "You're on " + chore + ". We'll remind you before each due date.");
    };
  }

  private static String fixedRecurringAnnouncementTitle(ChoreSchedule schedule) {
    if (schedule.getKind() != ScheduleKind.CALENDAR) {
      return "New repeating chore assigned";
    }
    RecurrenceRule rule = RecurrenceRule.parse(schedule.getRecurrenceRule());
    if (rule.interval() == 1 && rule.frequency() == RecurrenceRule.Frequency.DAILY) {
      return "New daily chore assigned";
    }
    if (rule.interval() == 1 && rule.frequency() == RecurrenceRule.Frequency.WEEKLY) {
      return "New weekly chore assigned";
    }
    return "New recurring chore assigned";
  }

  // ---- "After it's done" and "When needed": one open copy ------------------------------------
  //
  // An AFTER_COMPLETION or AS_NEEDED schedule has exactly one open occurrence (PENDING or
  // SUBMITTED) while it is active, enforced by ux_schedule_single_open_occurrence. Nothing is
  // generated ahead: completing (or, for AFTER_COMPLETION, skipping) the open one creates the next
  // in the same transaction. Its planned day is the day it was done, in the schedule's time zone,
  // plus the interval (or the backstop days); its deadline is that day at the due time, or 23:59
  // local when no due time is set. A "When needed" chore with the backstop off has no deadline and
  // so no reminders. Generation (on read, hourly, and on edits) only repairs a missing open copy
  // and keeps the open one in step with the settings. The day the plan was counted from is kept in
  // the row's metadata ("basedOn") so a settings edit can re-plan from the last completion.
  //
  // "When needed" rolls instead after a completion: the next deadline is the exact completion
  // instant plus the backstop days, added in the schedule's time zone (the wall-clock time is kept
  // across DST), and the due time is not used. Such a copy also stores the instant ("basedOnAt")
  // and the settings it was planned with ("plannedBackstop", "plannedDueTime"), so an edit can
  // tell a backstop change (re-plan from the instant) from a due-time change (the new time on the
  // copy's planned day). The first copy, and copies created before this rule (no "basedOnAt"),
  // keep the date-and-due-time plan until their next completion.

  /** Deadline used when an open-copy chore has no due time: the end of its day. */
  static final java.time.LocalTime END_OF_DAY = java.time.LocalTime.of(23, 59);

  static final String ALREADY_DONE_MESSAGE_PREFIX = "Already done by ";
  static final java.time.Duration FLAG_REPEAT_WINDOW = java.time.Duration.ofHours(2);

  /** How long someone has to do a When needed chore after "Needs doing". */
  static final java.time.Duration NEEDS_DOING_TIME = java.time.Duration.ofHours(12);

  /** Deadline of an open-copy occurrence planned for {@code day}. */
  static OffsetDateTime openCopyDeadline(LocalDate day, java.time.LocalTime dueTime, ZoneId zone) {
    return dueAt(day, dueTime == null ? END_OF_DAY : dueTime, zone);
  }

  private record OpenCopy(
      UUID id,
      String status,
      LocalDate plannedFor,
      LocalDate scheduledFor,
      OffsetDateTime dueAt,
      boolean dateOverridden,
      boolean assigneesOverridden,
      OffsetDateTime flaggedAt,
      /** The deadline "Needs doing" left it with ({@link FlagDeadline}), or null. */
      OffsetDateTime flagDueAt,
      LocalDate basedOn,
      /** A rolling "When needed" copy: the completion it counts from and the settings it used. */
      OffsetDateTime basedOnAt,
      Integer plannedBackstop,
      java.time.LocalTime plannedDueTime) {}

  /** {@code basedOnAt} is set only for a rolling "When needed" plan. */
  private record Plan(
      LocalDate day, OffsetDateTime dueAt, LocalDate basedOn, OffsetDateTime basedOnAt) {
    Plan(LocalDate day, OffsetDateTime dueAt, LocalDate basedOn) {
      this(day, dueAt, basedOn, null);
    }
  }

  /** Tests pin the completion clock; {@code null} restores the system clock. */
  void useClock(java.time.Clock testClock) {
    this.clock = testClock == null ? java.time.Clock.systemUTC() : testClock;
  }

  /** The clock generation plans with (pinned in tests). */
  java.time.Clock clock() {
    return clock;
  }

  private boolean scheduleEnabled(ChoreSchedule schedule) {
    return schedule.isActive()
        && schedule.getChore().isActive()
        && schedule.getChore().getArchivedAt() == null;
  }

  private void synchronizeOpenCopySchedule(
      ChoreSchedule schedule, boolean updatePendingAssignees, boolean userInitiatedEdit) {
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    LocalDate today = LocalDate.now(clock.withZone(zone));
    cancelOtherKindOpenOccurrences(schedule, today);
    OpenCopy open = lockOpenCopy(schedule);
    if (!scheduleEnabled(schedule)) {
      // Pause or archive: the open copy goes with its pending reminders and any flag.
      if (open != null && "PENDING".equals(open.status())) {
        jdbc.update(
            """
                UPDATE chore_assignments
                SET status='CANCELLED', flagged_at=NULL, flagged_by_user_id=NULL, updated_at=NOW()
                WHERE id=? AND status='PENDING'
                """,
            open.id());
        cancelPendingOccurrenceReminders(open.id());
      }
      return;
    }
    if (open == null) {
      // A user action (create, edit, activate) starts fresh; background generation repairs a
      // copy lost to a member exit from where the series was.
      Plan plan = userInitiatedEdit ? freshPlan(schedule, today) : repairPlan(schedule, today);
      if (replanningExit.get()
          && plan.dueAt() != null
          && !plan.dueAt().isAfter(OffsetDateTime.now(clock))) {
        // It was overdue when its person left: whoever gets it now isn't late for it.
        LocalDate day = today.plusDays(1);
        plan =
            new Plan(
                day,
                openCopyDeadline(day, schedule.getDueTime(), ZoneId.of(schedule.getTimezone())),
                plan.basedOn(),
                plan.basedOnAt());
      }
      createOpenCopy(schedule, plan, null, null);
      publishNewRecurringAssigneeAnnouncements(schedule, today);
      return;
    }
    if (!"PENDING".equals(open.status())) {
      return;
    }
    if (userInitiatedEdit) {
      replanOpenCopy(schedule, open, today);
    }
    List<UUID> current = currentAssignees(open.id());
    List<UUID> participants = activeParticipants(schedule);
    boolean holderGone =
        current.isEmpty()
            || activeMembersOnly(schedule.getHousehold().getId(), current).size() != current.size();
    boolean keepOverride = open.assigneesOverridden() && participants.containsAll(current);
    if (holderGone || (updatePendingAssignees && !keepOverride)) {
      LocalDate turnDay = turnDay(schedule, open.plannedFor(), today);
      List<UUID> turn =
          nextTurn(schedule, awayOn(schedule.getHousehold().getId(), turnDay), turnDay, open.id());
      if (!turn.isEmpty() && !Set.copyOf(turn).equals(Set.copyOf(current))) {
        setOpenCopyAssignees(schedule, open.id(), current, turn, null);
      }
    }
    applyAwayToOpenCopy(schedule, today);
    publishNewRecurringAssigneeAnnouncements(schedule, today);
  }

  /** The open copy of the schedule's current kind, locked. */
  private OpenCopy lockOpenCopy(ChoreSchedule schedule) {
    List<OpenCopy> rows =
        jdbc.query(
            """
                SELECT id, status, planned_for, scheduled_for, due_at, date_overridden,
                       assignees_overridden, flagged_at, metadata->>'flagDueAt' flag_due_at,
                       metadata->>'basedOn' based_on,
                       metadata->>'basedOnAt' based_on_at,
                       metadata->>'plannedBackstop' planned_backstop,
                       metadata->>'plannedDueTime' planned_due_time
                FROM chore_assignments
                WHERE schedule_id=? AND kind_snapshot=? AND status IN ('PENDING','SUBMITTED')
                ORDER BY created_at DESC, id
                FOR UPDATE
                """,
            (rs, row) ->
                new OpenCopy(
                    rs.getObject("id", UUID.class),
                    rs.getString("status"),
                    rs.getObject("planned_for", LocalDate.class),
                    rs.getObject("scheduled_for", LocalDate.class),
                    rs.getObject("due_at", OffsetDateTime.class),
                    rs.getBoolean("date_overridden"),
                    rs.getBoolean("assignees_overridden"),
                    rs.getObject("flagged_at", OffsetDateTime.class),
                    FlagDeadline.parse(rs.getString("flag_due_at")),
                    rs.getString("based_on") == null
                        ? null
                        : LocalDate.parse(rs.getString("based_on")),
                    rs.getString("based_on_at") == null
                        ? null
                        : OffsetDateTime.parse(rs.getString("based_on_at")),
                    rs.getString("planned_backstop") == null
                        ? null
                        : Integer.valueOf(rs.getString("planned_backstop")),
                    rs.getString("planned_due_time") == null
                        ? null
                        : java.time.LocalTime.parse(rs.getString("planned_due_time"))),
            schedule.getId(),
            schedule.getKind().name());
    return rows.isEmpty() ? null : rows.getFirst();
  }

  /**
   * A kind change keeps history and ends what was still to do under the old kind: occurrences of
   * another kind planned from today on (the usual series-edit rule), and any open copy of an
   * open-copy kind whatever its date, since that copy was the whole series.
   */
  private void cancelOtherKindOpenOccurrences(ChoreSchedule schedule, LocalDate today) {
    List<UUID> stale =
        jdbc.queryForList(
            """
                SELECT id FROM chore_assignments
                WHERE schedule_id=? AND kind_snapshot<>? AND status='PENDING'
                  AND (planned_for>=? OR kind_snapshot<>'CALENDAR')
                """,
            UUID.class,
            schedule.getId(),
            schedule.getKind().name(),
            today);
    for (UUID id : stale) {
      jdbc.update(
          """
              UPDATE chore_assignments
              SET status='CANCELLED', flagged_at=NULL, flagged_by_user_id=NULL, updated_at=NOW()
              WHERE id=? AND status='PENDING'
              """,
          id);
      cancelPendingOccurrenceReminders(id);
    }
  }

  /**
   * Plan for an open copy counted from {@code basedOn}, the day the previous one was done or
   * skipped. Without one: the first due date for AFTER_COMPLETION, and today for AS_NEEDED.
   */
  private Plan planFrom(ChoreSchedule schedule, LocalDate basedOn, LocalDate today) {
    return planFrom(schedule, basedOn, null, today);
  }

  /**
   * As above; for "When needed", a {@code basedOnAt} completion instant gives the rolling plan:
   * that instant plus the backstop days in the schedule's zone, planned on the deadline's local
   * day.
   */
  private Plan planFrom(
      ChoreSchedule schedule, LocalDate basedOn, OffsetDateTime basedOnAt, LocalDate today) {
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    if (schedule.getKind() == ScheduleKind.AS_NEEDED && basedOnAt != null) {
      LocalDate doneOn = basedOnAt.atZoneSameInstant(zone).toLocalDate();
      if (schedule.getBackstopDays() == null) {
        return new Plan(doneOn, null, doneOn, basedOnAt);
      }
      OffsetDateTime due =
          basedOnAt
              .atZoneSameInstant(zone)
              .plusDays(schedule.getBackstopDays())
              .toOffsetDateTime()
              .withOffsetSameInstant(ZoneOffset.UTC);
      return new Plan(due.atZoneSameInstant(zone).toLocalDate(), due, doneOn, basedOnAt);
    }
    if (schedule.getKind() == ScheduleKind.AFTER_COMPLETION) {
      int count = schedule.getIntervalCount() == null ? 1 : schedule.getIntervalCount();
      LocalDate day =
          basedOn == null
              ? schedule.getStartsOn()
              : schedule.getIntervalUnit() == IntervalUnit.WEEK
                  ? basedOn.plusWeeks(count)
                  : basedOn.plusDays(count);
      return new Plan(day, openCopyDeadline(day, schedule.getDueTime(), zone), basedOn);
    }
    LocalDate from = basedOn == null ? today : basedOn;
    if (schedule.getBackstopDays() == null) {
      return new Plan(from, null, from);
    }
    LocalDate day = from.plusDays(schedule.getBackstopDays());
    return new Plan(day, openCopyDeadline(day, schedule.getDueTime(), zone), from);
  }

  /** A fresh start (create, kind change, activation): never due before today. */
  private Plan freshPlan(ChoreSchedule schedule, LocalDate today) {
    if (schedule.getKind() == ScheduleKind.AFTER_COMPLETION
        && schedule.getStartsOn().isBefore(today)) {
      ZoneId zone = ZoneId.of(schedule.getTimezone());
      return new Plan(today, openCopyDeadline(today, schedule.getDueTime(), zone), null);
    }
    return planFrom(schedule, null, today);
  }

  /** Background repair: continue from the latest occurrence of the current kind. */
  private Plan repairPlan(ChoreSchedule schedule, LocalDate today) {
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    List<Map<String, Object>> latest =
        jdbc.queryForList(
            """
                SELECT a.status, a.metadata->>'basedOn' based_on,
                       a.metadata->>'basedOnAt' based_on_at,
                       (a.updated_at AT TIME ZONE ?)::date updated_on,
                       (SELECT (MAX(c.completed_at) AT TIME ZONE ?)::date
                        FROM chore_completions c WHERE c.assignment_id=a.id) done_on,
                       (SELECT MAX(c.completed_at)
                        FROM chore_completions c WHERE c.assignment_id=a.id) done_at
                FROM chore_assignments a
                WHERE a.schedule_id=? AND a.kind_snapshot=?
                  AND a.status IN ('COMPLETED','SKIPPED','CANCELLED')
                ORDER BY a.created_at DESC, a.id
                LIMIT 1
                """,
            zone.getId(),
            zone.getId(),
            schedule.getId(),
            schedule.getKind().name());
    if (latest.isEmpty()) {
      return freshPlan(schedule, today);
    }
    Map<String, Object> row = latest.getFirst();
    String status = (String) row.get("status");
    LocalDate basedOn =
        switch (status) {
          case "COMPLETED" ->
              row.get("done_on") == null
                  ? toLocalDate(row.get("updated_on"))
                  : toLocalDate(row.get("done_on"));
          case "SKIPPED" -> toLocalDate(row.get("updated_on"));
          default ->
              row.get("based_on") == null ? null : LocalDate.parse((String) row.get("based_on"));
        };
    // "When needed" rolls from the completion instant (or the cancelled copy's own).
    OffsetDateTime basedOnAt =
        switch (status) {
          case "COMPLETED" -> toOffsetDateTime(row.get("done_at"));
          case "CANCELLED" ->
              row.get("based_on_at") == null
                  ? null
                  : OffsetDateTime.parse((String) row.get("based_on_at"));
          default -> null;
        };
    return planFrom(schedule, basedOn, basedOnAt, today);
  }

  private static OffsetDateTime toOffsetDateTime(Object value) {
    if (value instanceof OffsetDateTime instant) {
      return instant;
    }
    if (value instanceof java.sql.Timestamp timestamp) {
      return timestamp.toInstant().atOffset(ZoneOffset.UTC);
    }
    return value instanceof java.time.Instant instant ? instant.atOffset(ZoneOffset.UTC) : null;
  }

  private static LocalDate toLocalDate(Object value) {
    if (value instanceof java.sql.Date date) {
      return date.toLocalDate();
    }
    return value instanceof LocalDate date ? date : null;
  }

  /**
   * Keeps the open copy's deadline in step with the settings (interval, backstop, due time),
   * counted from the same last completion. A move and a "Needs doing" flag are kept: a When needed
   * chore someone asked for keeps its deadline, late or not, unless the edit gives it an earlier
   * one that is still ahead. So no edit gives more than the tap's 12 hours, or makes it late at
   * once. On a scheduled chore the stored flag is a reminder ("Remind Sam") and only its cooldown,
   * so it never moves the deadline.
   */
  private void replanOpenCopy(ChoreSchedule schedule, OpenCopy open, LocalDate today) {
    boolean flagIsDeadline =
        schedule.getKind() == ScheduleKind.AS_NEEDED && open.flaggedAt() != null;
    if (open.dateOverridden() && !flagIsDeadline) {
      return;
    }
    Plan plan =
        schedule.getKind() == ScheduleKind.AS_NEEDED && open.basedOnAt() != null
            ? rollingReplan(schedule, open)
            : planFrom(schedule, open.basedOn(), today);
    OffsetDateTime dueAt = plan.dueAt();
    LocalDate day = plan.day();
    if (flagIsDeadline) {
      if (open.dueAt() != null
          && (dueAt == null
              || !dueAt.isBefore(open.dueAt())
              || !dueAt.isAfter(OffsetDateTime.now(clock)))) {
        dueAt = open.dueAt();
      }
      // Still on the day it was asked for.
      day = open.scheduledFor();
    }
    boolean dueChanged =
        open.dueAt() == null ? dueAt != null : dueAt == null || !open.dueAt().isEqual(dueAt);
    Chore chore = schedule.getChore();
    jdbc.update(
        """
            UPDATE chore_assignments
            SET planned_for=?, scheduled_for=?, due_at=?, title_snapshot=?, priority_snapshot=?,
                difficulty_snapshot=?, estimated_minutes_snapshot=?, updated_at=NOW(),
                metadata=metadata - 'awayShiftedDue'
            WHERE id=? AND status='PENDING'
            """,
        plan.day(),
        day,
        dueAt,
        chore.getTitle(),
        chore.getDefaultPriority().name(),
        chore.getDifficulty(),
        chore.getEstimatedMinutes(),
        open.id());
    if (plan.basedOnAt() != null) {
      // The settings this copy is now planned with, so the next edit compares against them.
      jdbc.update(
          "UPDATE chore_assignments SET metadata=metadata || ?::jsonb WHERE id=?",
          openCopyMetadata(plan, schedule),
          open.id());
    }
    if (dueChanged
        && FlagDeadline.fromFlag(
            schedule.getKind().name(),
            open.status(),
            open.flaggedAt(),
            open.flagDueAt(),
            open.dueAt())) {
      // Asked for, and now due sooner: still the deadline "Needs doing" gave.
      jdbc.update(
          "UPDATE chore_assignments SET metadata=metadata"
              + " || jsonb_build_object('flagDueAt', ?::timestamptz) WHERE id=?",
          dueAt,
          open.id());
    }
    if (dueChanged) {
      // The scheduler plans reminders for the new deadline; delivered ones are never re-sent.
      cancelPendingOccurrenceReminders(open.id());
    }
  }

  /**
   * A rolling "When needed" copy after an edit. A backstop change re-plans from the completion
   * instant; a due-time change puts the deadline at the new time on the (re-)planned day, the
   * user's explicit choice for this one; anything else keeps the deadline. Turning the backstop off
   * removes it. The caller keeps a flagged copy's own deadline when that is earlier.
   */
  private Plan rollingReplan(ChoreSchedule schedule, OpenCopy open) {
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    Integer backstop = schedule.getBackstopDays();
    if (backstop == null) {
      return planFrom(schedule, open.basedOn(), open.basedOnAt(), null);
    }
    boolean backstopChanged = !backstop.equals(open.plannedBackstop());
    boolean timeChanged = !java.util.Objects.equals(schedule.getDueTime(), open.plannedDueTime());
    LocalDate doneOn = open.basedOnAt().atZoneSameInstant(zone).toLocalDate();
    Plan plan;
    if (backstopChanged || open.dueAt() == null) {
      plan = planFrom(schedule, open.basedOn(), open.basedOnAt(), null);
    } else {
      plan = new Plan(open.plannedFor(), open.dueAt(), doneOn, open.basedOnAt());
    }
    if (timeChanged) {
      plan =
          new Plan(
              plan.day(),
              openCopyDeadline(plan.day(), schedule.getDueTime(), zone),
              doneOn,
              open.basedOnAt());
    }
    return plan;
  }

  /** The metadata of an open copy planned by {@code plan}. */
  private static String openCopyMetadata(Plan plan, ChoreSchedule schedule) {
    if (plan.basedOn() == null) {
      return "{}";
    }
    StringBuilder json = new StringBuilder("{\"basedOn\":\"").append(plan.basedOn()).append('"');
    if (plan.basedOnAt() != null) {
      json.append(",\"basedOnAt\":\"")
          .append(plan.basedOnAt().withOffsetSameInstant(ZoneOffset.UTC))
          .append('"')
          .append(",\"plannedBackstop\":")
          .append(schedule.getBackstopDays() == null ? "null" : schedule.getBackstopDays())
          .append(",\"plannedDueTime\":")
          .append(schedule.getDueTime() == null ? "null" : "\"" + schedule.getDueTime() + "\"");
    }
    return json.append('}').toString();
  }

  /**
   * Creates the open copy for {@code plan} with the turn from {@link #nextTurn}. A concurrent
   * creator loses on the single-open index and nothing is inserted. {@code previousTurn} gets an
   * in-app "your turn" line to whoever now has it, when it changed hands (never the actor).
   */
  private UUID createOpenCopy(
      ChoreSchedule schedule, Plan plan, List<UUID> previousTurn, UUID actorId) {
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    LocalDate turnDay = turnDay(schedule, plan.day(), today);
    Set<UUID> away = awayOn(schedule.getHousehold().getId(), turnDay);
    List<UUID> turn = nextTurn(schedule, away, turnDay, null);
    UUID awayFrom = null;
    if (!away.isEmpty() && schedule.getAssignmentStrategy() != AssignmentStrategy.RANDOM) {
      List<UUID> usual = nextTurn(schedule, Set.of(), turnDay, null);
      if (!usual.isEmpty() && away.contains(usual.getFirst()) && !turn.equals(usual)) {
        awayFrom = usual.getFirst();
      }
    }
    if (turn.isEmpty()) {
      log.warn(
          "Schedule {} has no active participants; no open occurrence created", schedule.getId());
      return null;
    }
    Chore chore = schedule.getChore();
    Household household = schedule.getHousehold();
    UUID occurrenceId = UUID.randomUUID();
    int inserted =
        jdbc.update(
            """
                INSERT INTO chore_assignments
                    (id, household_id, chore_id, schedule_id, assigned_to_user_id,
                     scheduled_for, planned_for, due_at, status, title_snapshot,
                     priority_snapshot, difficulty_snapshot, estimated_minutes_snapshot,
                     kind_snapshot, metadata)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, 'PENDING', ?, ?, ?, ?, ?, ?::jsonb)
                ON CONFLICT (schedule_id)
                    WHERE schedule_id IS NOT NULL AND kind_snapshot <> 'CALENDAR'
                      AND status IN ('PENDING', 'SUBMITTED')
                DO NOTHING
                """,
            occurrenceId,
            household.getId(),
            chore.getId(),
            schedule.getId(),
            turn.getFirst(),
            plan.day(),
            plan.day(),
            plan.dueAt(),
            chore.getTitle(),
            chore.getDefaultPriority().name(),
            chore.getDifficulty(),
            chore.getEstimatedMinutes(),
            schedule.getKind().name(),
            openCopyMetadata(plan, schedule));
    if (inserted == 0) {
      return null;
    }
    insertAssignees(occurrenceId, household.getId(), turn);
    noteAssigned(schedule, occurrenceId, plan.day(), turn);
    savePlan(occurrenceId, AwayPlan.NONE, newTurnPlan(schedule, today, turnDay, occurrenceId));
    if (awayFrom != null) {
      jdbc.update(
          "UPDATE chore_assignments SET away_from_user_id=?, " + AwayPlan.NO_SLOT + " WHERE id=?",
          awayFrom,
          occurrenceId);
    }
    labelCover(schedule, occurrenceId, turnDay);
    if (previousTurn != null && !Set.copyOf(previousTurn).equals(Set.copyOf(turn))) {
      announceTurn(household.getId(), occurrenceId, chore.getTitle(), actorId, turn);
    }
    applyAwayToOpenCopy(schedule, today);
    return occurrenceId;
  }

  /** Gives the open copy to {@code turn}; removed people stop getting its reminders. */
  private void setOpenCopyAssignees(
      ChoreSchedule schedule,
      UUID occurrenceId,
      List<UUID> previous,
      List<UUID> turn,
      UUID actorId) {
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", occurrenceId);
    jdbc.update(
        "UPDATE chore_assignments SET assigned_to_user_id=?, assignees_overridden=FALSE, "
            + "updated_at=NOW() WHERE id=? AND status='PENDING'",
        turn.getFirst(),
        occurrenceId);
    insertAssignees(occurrenceId, schedule.getHousehold().getId(), turn);
    PlanningRun run = planningRun.get();
    if (run != null && run.workloads.containsKey(schedule.getHousehold().getId())) {
      noteAssigned(
          schedule,
          occurrenceId,
          jdbc.queryForObject(
              "SELECT scheduled_for FROM chore_assignments WHERE id=?",
              LocalDate.class,
              occurrenceId),
          turn);
    }
    cancelPendingRemindersFor(
        occurrenceId, previous.stream().filter(userId -> !turn.contains(userId)).toList());
    announceTurn(
        schedule.getHousehold().getId(),
        occurrenceId,
        schedule.getChore().getTitle(),
        actorId,
        turn.stream().filter(userId -> !previous.contains(userId)).toList());
  }

  /**
   * An in-app line telling people it is now their turn. Turn changes on these kinds never send a
   * CHORE_ASSIGNED push; CHORE_TURN is in-app only (see WebPushNotificationProvider).
   */
  private void announceTurn(
      UUID householdId, UUID occurrenceId, String title, UUID actorId, List<UUID> recipients) {
    publishPerRecipient(
        "CHORE_TURN",
        actorId,
        householdId,
        occurrenceId,
        Map.of(
            "chore_name",
            title,
            "notification_title",
            "Your turn",
            "notification_message",
            "It's your turn for " + title + "."),
        recipients.stream().filter(userId -> !userId.equals(actorId)).toList());
  }

  /** Configured participants who are still active members, in rotation order. */
  private List<UUID> activeParticipants(ChoreSchedule schedule) {
    return activeMembersOnly(schedule.getHousehold().getId(), participantIds(schedule));
  }

  /**
   * Whose turn the next open copy is. FIXED: the fixed person. RANDOM: anyone in the pool. Rotate:
   * the participant with the fewest completions of this chore (plus their baseline offset), ties
   * going to whoever completed it longest ago (never counts as longest ago), then rotation order.
   * Credit goes to whoever completed, so covering for someone leaves the turn with them.
   */
  List<UUID> nextTurn(ChoreSchedule schedule) {
    return nextTurn(schedule, Set.of());
  }

  /**
   * As above, leaving out the {@code away} members (E10). A fixed person keeps it while away (the
   * deadline waits for them instead). When everyone is away it is the turn of whoever is back
   * first; if several are back that day, the usual rule decides between them.
   */
  List<UUID> nextTurn(ChoreSchedule schedule, Set<UUID> away) {
    return nextTurn(schedule, away, null, null);
  }

  /**
   * As above for a copy whose turn day is {@code day} (Balanced weighs work up to then); {@code
   * exclude} is the copy being re-picked, whose own effort doesn't count against its holder.
   */
  private List<UUID> nextTurn(ChoreSchedule schedule, Set<UUID> away, LocalDate day, UUID exclude) {
    List<UUID> participants = activeParticipants(schedule);
    if (participants.isEmpty()) {
      return List.of();
    }
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.FIXED) {
      UUID fixed = schedule.getFixedAssignee() == null ? null : schedule.getFixedAssignee().getId();
      return List.of(participants.contains(fixed) ? fixed : participants.getFirst());
    }
    List<UUID> eligible = participants.stream().filter(userId -> !away.contains(userId)).toList();
    if (eligible.isEmpty()) {
      eligible = backFirst(schedule, participants, day);
      List<UUID> holders = exclude == null ? List.of() : currentAssignees(exclude);
      if (!holders.isEmpty() && eligible.containsAll(holders)) {
        return holders; // It waits for them already.
      }
    }
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.RANDOM) {
      return List.of(eligible.get(RANDOM.nextInt(eligible.size())));
    }
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.BALANCED) {
      return balancedPick(schedule, eligible, day, 1, exclude);
    }
    Map<UUID, Integer> counts = completionCounts(schedule.getId());
    Map<UUID, Integer> offsets = turnOffsets(schedule.getStrategyConfig());
    return List.of(pickTurn(eligible, counts, offsets, lastCompletions(schedule.getId())));
  }

  /** Those of {@code people}, all away on {@code day}, who are back first. */
  private List<UUID> backFirst(ChoreSchedule schedule, List<UUID> people, LocalDate day) {
    UUID householdId = schedule.getHousehold().getId();
    LocalDate from =
        day != null ? day : LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    Map<UUID, LocalDate> back = new java.util.HashMap<>();
    people.forEach(person -> back.put(person, backOn(householdId, person, from)));
    LocalDate first = Collections.min(back.values());
    return people.stream().filter(person -> back.get(person).equals(first)).toList();
  }

  /** The first day from {@code day} on that {@code person} isn't away. */
  private LocalDate backOn(UUID householdId, UUID person, LocalDate day) {
    LocalDate back = day;
    while (awayOn(householdId, back).contains(person)) {
      back = back.plusDays(1);
    }
    return back;
  }

  /**
   * The day whose away status decides an open copy's turn: today for "When needed" (it can be
   * needed any day), the due day for "After it's done" (never before today).
   */
  private static LocalDate turnDay(ChoreSchedule schedule, LocalDate plannedDay, LocalDate today) {
    return schedule.getKind() == ScheduleKind.AS_NEEDED
            || plannedDay == null
            || plannedDay.isBefore(today)
        ? today
        : plannedDay;
  }

  /**
   * Away mode for the open copy (not moved or reassigned by hand). If its holder is away on its
   * turn day, it passes to the next eligible person (an in-app line, no push, as for any turn
   * change). If nobody else can take it (a fixed person, or everyone away: then whoever is back
   * first has it), its deadline waits for the return day at the usual due time, with no reminders
   * before then; that wait is undone when the dates change. An "After it's done" copy covered for
   * someone goes back when the dates change so that its due day is no longer an away day.
   */
  private void applyAwayToOpenCopy(ChoreSchedule schedule, LocalDate today) {
    OpenCopy open = lockOpenCopy(schedule);
    if (open == null
        || !"PENDING".equals(open.status())
        || open.dateOverridden()
        || open.assigneesOverridden()) {
      return;
    }
    UUID householdId = schedule.getHousehold().getId();
    Map<String, Object> state =
        jdbc.queryForMap(
            "SELECT a.away_from_user_id label, "
                + PlannedTurns.SLOT
                + " slot, a.metadata->>'awayShiftedDue' shifted_due"
                + " FROM chore_assignments a WHERE a.id=?",
            open.id());
    UUID awayFrom = (UUID) state.get("slot");
    UUID label = (UUID) state.get("label");
    OffsetDateTime shiftedDue =
        state.get("shifted_due") == null
            ? null
            : OffsetDateTime.parse((String) state.get("shifted_due"));
    OffsetDateTime planDue = shiftedDue != null ? shiftedDue : open.dueAt();
    LocalDate day = turnDay(schedule, open.plannedFor(), today);
    Set<UUID> away = awayOn(householdId, day);
    List<UUID> current = currentAssignees(open.id());
    if (openCopyBackEarly(schedule, open, day, today)) {
      current = currentAssignees(open.id());
      awayFrom = null;
      label = null;
    }
    UUID awayHolder = current.stream().filter(away::contains).findFirst().orElse(null);
    if (awayHolder != null) {
      List<UUID> turn = nextTurn(schedule, away, day, open.id());
      if (!turn.isEmpty() && !Set.copyOf(turn).equals(Set.copyOf(current))) {
        rememberBefore(
            schedule, plannedTurns.one(open.id()), day, new Selection(turn, awayHolder, false));
        setOpenCopyAssignees(schedule, open.id(), current, turn, null);
        jdbc.update(
            "UPDATE chore_assignments SET away_from_user_id=?, " + AwayPlan.NO_SLOT + " WHERE id=?",
            awayHolder,
            open.id());
        labelCover(schedule, open.id(), day);
        current = turn;
      }
    } else if (awayFrom == null && label != null && !away.contains(label)) {
      jdbc.update("UPDATE chore_assignments SET away_from_user_id=NULL WHERE id=?", open.id());
    } else if (awayFrom != null && !away.contains(awayFrom)) {
      // The person it was covered for isn't away any more: the note goes. "After it's done" goes
      // back to them when the dates changed so its due day is no longer an away day; a "When
      // needed" turn that passed stays with whoever has it.
      if (schedule.getKind() == ScheduleKind.AFTER_COMPLETION
          && schedule.getAssignmentStrategy() != AssignmentStrategy.RANDOM
          && !open.plannedFor().isBefore(today)) {
        List<UUID> turn = nextTurn(schedule, Set.of(), day, open.id());
        if (!turn.isEmpty() && !Set.copyOf(turn).equals(Set.copyOf(current))) {
          setOpenCopyAssignees(schedule, open.id(), current, turn, null);
          current = turn;
        }
      }
      jdbc.update(
          "UPDATE chore_assignments SET away_from_user_id=NULL, "
              + AwayPlan.NO_SLOT
              + " WHERE id=?",
          open.id());
    }

    // Only them (or everyone away): the deadline waits for the return day.
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    boolean waited =
        shiftedDue != null
            && schedule.getKind() == ScheduleKind.AFTER_COMPLETION
            && open.plannedFor().isBefore(today);
    LocalDate returnsOn =
        current.stream()
            .map(holder -> backOn(householdId, holder, day))
            .filter(day::isBefore)
            .max(java.util.Comparator.naturalOrder())
            .orElse(null);
    if (waited && returnsOn == null) {
      // The wait is over: due today at the latest, never on the day it was planned for.
      if (open.dueAt() != null
          && open.dueAt().atZoneSameInstant(zone).toLocalDate().isAfter(today)) {
        jdbc.update(
            "UPDATE chore_assignments SET scheduled_for=?, due_at=?, updated_at=NOW()"
                + " WHERE id=? AND status='PENDING'",
            today,
            openCopyDeadline(today, schedule.getDueTime(), zone),
            open.id());
        cancelPendingOccurrenceReminders(open.id());
      }
      jdbc.update(
          "UPDATE chore_assignments SET metadata=metadata - 'awayShiftedDue' WHERE id=?",
          open.id());
      return;
    }
    // Only a When needed flag ("Needs doing") sets a deadline; on a scheduled chore the stored flag
    // is a reminder's cooldown and the away wait still applies.
    boolean flagIsDeadline =
        schedule.getKind() == ScheduleKind.AS_NEEDED && open.flaggedAt() != null;
    boolean wait =
        returnsOn != null
            && planDue != null
            && !flagIsDeadline
            && planDue.atZoneSameInstant(zone).toLocalDate().isBefore(returnsOn);
    if (wait) {
      OffsetDateTime waitDue = openCopyDeadline(returnsOn, schedule.getDueTime(), zone);
      if (open.dueAt() == null || !open.dueAt().isEqual(waitDue)) {
        jdbc.update(
            """
                UPDATE chore_assignments
                SET scheduled_for=?, due_at=?,
                    metadata=metadata || jsonb_build_object('awayShiftedDue', ?::text),
                    updated_at=NOW()
                WHERE id=? AND status='PENDING'
                """,
            returnsOn,
            waitDue,
            planDue.withOffsetSameInstant(ZoneOffset.UTC).toString(),
            open.id());
        cancelPendingOccurrenceReminders(open.id());
      }
    } else if (shiftedDue != null && flagIsDeadline) {
      // "Needs doing" set its own deadline; the wait is simply forgotten.
      jdbc.update(
          "UPDATE chore_assignments SET metadata=metadata - 'awayShiftedDue' WHERE id=?",
          open.id());
    } else if (shiftedDue != null) {
      jdbc.update(
          """
              UPDATE chore_assignments
              SET scheduled_for=?, due_at=?, metadata=metadata - 'awayShiftedDue',
                  updated_at=NOW()
              WHERE id=? AND status='PENDING'
              """,
          shiftedDue.atZoneSameInstant(zone).toLocalDate(),
          shiftedDue,
          open.id());
      cancelPendingOccurrenceReminders(open.id());
    }
  }

  /**
   * The open copy when someone's away days are cut short: an "After it's done" one due after the
   * days that stay as they are goes back to whoever had it before, a "When needed" one stays.
   * Returns whether those away days had touched it (it is no longer covered for them then).
   */
  private boolean openCopyBackEarly(
      ChoreSchedule schedule, OpenCopy open, LocalDate day, LocalDate today) {
    PlanningRun run = planningRun.get();
    AwayChange change = run == null ? null : run.awayChange;
    if (change == null
        || !change.back()
        || schedule.getAssignmentStrategy() == AssignmentStrategy.FIXED) {
      return false;
    }
    UUID person = change.userId();
    Set<UUID> away = awayOn(schedule.getHousehold().getId(), day);
    PlannedTurns.Turn turn = plannedTurns.one(open.id());
    AwayPlan.Before before = turn.awayPlan().before(person);
    if (away.contains(person) || (before == null && !turn.covers(person))) {
      return false;
    }
    savePlan(open.id(), turn.awayPlan(), turn.awayPlan().undo(person));
    if (schedule.getKind() == ScheduleKind.AFTER_COMPLETION
        && !open.plannedFor().isBefore(today.plusDays(DAYS_KEPT_ON_RETURN))
        && !hasTickedSteps(open.id())) {
      List<UUID> had = before == null || before.people() == null ? List.of() : before.people();
      List<UUID> next =
          !had.isEmpty() && freeParticipants(schedule, away).containsAll(had)
              ? had
              : nextTurn(schedule, away, day, open.id());
      if (!next.isEmpty() && !Set.copyOf(next).equals(Set.copyOf(turn.people()))) {
        setOpenCopyAssignees(schedule, open.id(), turn.people(), next, null);
      }
    }
    if (turn.covers(person)) {
      jdbc.update(
          "UPDATE chore_assignments SET away_from_user_id=NULL, "
              + AwayPlan.NO_SLOT
              + " WHERE id=?",
          open.id());
    }
    labelCover(schedule, open.id(), day);
    return true;
  }

  /**
   * "Coming back level": on a member's return from {@code period}, raises their standing in this
   * rotation (calendar turns or open-copy completions, plus offsets) to the lowest standing among
   * the others, never lowering it, by adding to their stored {@code turnOffsets}. Missed turns are
   * written off. Returns whether the schedule's config changed (the caller saves it).
   */
  boolean levelOnReturn(
      ChoreSchedule schedule, AwayPeriods.Period period, List<AwayPeriods.Period> periods) {
    if (schedule.getAssignmentStrategy() != AssignmentStrategy.ROUND_ROBIN) {
      return false;
    }
    List<UUID> participants = participantIds(schedule);
    if (!participants.contains(period.userId())) {
      return false;
    }
    Map<UUID, Integer> offsets = turnOffsets(schedule.getStrategyConfig());
    int credit;
    if (schedule.getKind() == ScheduleKind.CALENDAR) {
      // Exactly the credit generation has been planning with (see calendarStanding).
      PlannedTurns.History history = history(schedule);
      int planned =
          calendarStanding(schedule, history, period.returnsOn()).getOrDefault(period.userId(), 0);
      int stored =
          turnCounts(schedule, history, period.returnsOn()).getOrDefault(period.userId(), 0)
              + offsets.getOrDefault(period.userId(), 0);
      credit = Math.max(0, planned - stored);
    } else {
      credit =
          levelCredit(
              period, periods, participants, plus(completionCounts(schedule.getId()), offsets));
    }
    if (credit == 0) {
      return false;
    }
    Map<String, Integer> stored = new LinkedHashMap<>();
    offsets.forEach((userId, offset) -> stored.put(userId.toString(), offset));
    stored.merge(period.userId().toString(), credit, Integer::sum);
    Map<String, Object> config =
        schedule.getStrategyConfig() == null
            ? new LinkedHashMap<>()
            : new LinkedHashMap<>(schedule.getStrategyConfig());
    config.put(TURN_OFFSETS, stored);
    schedule.setStrategyConfig(config);
    return true;
  }

  /**
   * Fewest completions plus offset. A tie goes to whoever completed it longest ago (never completed
   * counts as longest ago), so whoever just covered a turn doesn't get the next one too; if that's
   * equal as well, the earlier participant in rotation order.
   */
  static UUID pickTurn(
      List<UUID> participants,
      Map<UUID, Integer> counts,
      Map<UUID, Integer> offsets,
      Map<UUID, OffsetDateTime> lastCompleted) {
    UUID best = null;
    int bestScore = Integer.MAX_VALUE;
    OffsetDateTime bestLast = null;
    for (UUID participant : participants) {
      int score = counts.getOrDefault(participant, 0) + offsets.getOrDefault(participant, 0);
      OffsetDateTime last = lastCompleted.get(participant);
      if (score < bestScore || (score == bestScore && completedLongerAgo(last, bestLast))) {
        best = participant;
        bestScore = score;
        bestLast = last;
      }
    }
    return best;
  }

  /** Whether {@code last} is strictly longer ago than {@code other}; null is never completed. */
  private static boolean completedLongerAgo(OffsetDateTime last, OffsetDateTime other) {
    if (other == null) {
      return false;
    }
    return last == null || last.isBefore(other);
  }

  /** Each person's latest completion of this schedule, credited as in {@link #completionCounts}. */
  private Map<UUID, OffsetDateTime> lastCompletions(UUID scheduleId) {
    Map<UUID, OffsetDateTime> last = new java.util.HashMap<>();
    if (scheduleId == null) {
      return last;
    }
    jdbc.query(
        """
            SELECT cr.user_id, MAX(last.completed_at)
            FROM chore_assignments a
            JOIN LATERAL (SELECT id, completed_at FROM chore_completions c
                          WHERE c.assignment_id=a.id
                          ORDER BY c.completed_at DESC, c.attempt_number DESC LIMIT 1) last ON TRUE
            JOIN completion_credits cr ON cr.completion_id=last.id
            WHERE a.schedule_id=? AND a.status='COMPLETED'
            GROUP BY cr.user_id
            """,
        rs -> {
          last.put(rs.getObject(1, UUID.class), rs.getObject(2, OffsetDateTime.class));
        },
        scheduleId);
    return last;
  }

  /** Completions of this schedule's occurrences, per person credited with each one. */
  private Map<UUID, Integer> completionCounts(UUID scheduleId) {
    Map<UUID, Integer> counts = new java.util.HashMap<>();
    if (scheduleId == null) {
      return counts;
    }
    jdbc.query(
        """
            SELECT cr.user_id, COUNT(*) n
            FROM chore_assignments a
            JOIN LATERAL (SELECT id FROM chore_completions c
                          WHERE c.assignment_id=a.id
                          ORDER BY c.completed_at DESC, c.attempt_number DESC LIMIT 1) last ON TRUE
            JOIN completion_credits cr ON cr.completion_id=last.id
            WHERE a.schedule_id=? AND a.status='COMPLETED'
            GROUP BY cr.user_id
            """,
        rs -> {
          counts.put(rs.getObject(1, UUID.class), rs.getInt(2));
        },
        scheduleId);
    return counts;
  }

  static final String TURN_OFFSETS = "turnOffsets";

  static Map<UUID, Integer> turnOffsets(Map<String, Object> config) {
    Map<UUID, Integer> offsets = new java.util.HashMap<>();
    Object value = config == null ? null : config.get(TURN_OFFSETS);
    if (value instanceof Map<?, ?> map) {
      map.forEach(
          (key, offset) -> {
            if (offset instanceof Number number) {
              try {
                offsets.put(UUID.fromString(String.valueOf(key)), number.intValue());
              } catch (IllegalArgumentException ignored) {
                // A malformed key is ignored; the person simply has no offset.
              }
            }
          });
    }
    return offsets;
  }

  /**
   * Baseline offsets for the rotation after an edit, stored in strategy_config as {@value
   * #TURN_OFFSETS}: {"userId": offset}. Someone who joins the rotation later starts level with the
   * current lowest (completions plus offset) of the people already in it, so they do not get a
   * burst of turns. On a fresh start (new chore or kind change) everyone starts level at zero.
   * People who leave are dropped. Existing people keep their offsets.
   */
  @Transactional(readOnly = true)
  public Map<String, Integer> rebaseTurnOffsets(
      ChoreSchedule schedule, List<UUID> participants, boolean freshStart) {
    Map<UUID, Integer> counts = completionCounts(schedule.getId());
    Map<UUID, Integer> previous = freshStart ? Map.of() : turnOffsets(schedule.getStrategyConfig());
    List<UUID> previousParticipants = freshStart ? List.of() : participantIds(schedule);
    List<UUID> staying = participants.stream().filter(previousParticipants::contains).toList();
    int floor =
        staying.stream()
            .mapToInt(userId -> counts.getOrDefault(userId, 0) + previous.getOrDefault(userId, 0))
            .min()
            .orElse(0);
    Map<String, Integer> result = new LinkedHashMap<>();
    for (UUID userId : participants) {
      int offset =
          staying.contains(userId)
              ? previous.getOrDefault(userId, 0)
              : floor - counts.getOrDefault(userId, 0);
      result.put(userId.toString(), offset);
    }
    return result;
  }

  /**
   * Creates the next open copy after the current one was completed or skipped on {@code day};
   * {@code doneAt} is the completion instant (null for a skip), which "When needed" rolls from.
   */
  private UUID continueOpenCopySeries(
      ChoreSchedule schedule,
      LocalDate day,
      OffsetDateTime doneAt,
      List<UUID> previousTurn,
      UUID actorId) {
    if (schedule == null || !scheduleEnabled(schedule)) {
      return null;
    }
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    return createOpenCopy(schedule, planFrom(schedule, day, doneAt, today), previousTurn, actorId);
  }

  static final String REMIND_NOT_OVERDUE =
      "You can remind someone about their chore once it's overdue.";
  static final String REMIND_YOUR_OWN = "This chore is yours, so there's nobody to remind.";

  /**
   * "Needs doing" on a When-needed chore's open occurrence: any active member may press it. The
   * person whose turn it is gets an immediate notification (in-app and push, by their preferences),
   * and the deadline is pulled to {@link #NEEDS_DOING_TIME} from now unless it is already earlier,
   * so everything that follows the deadline (points, streaks, the week it counts for, overdue
   * reminders) follows by itself. One already late stays as it is. Pressing again within two hours
   * changes nothing, and later never gives more time than the first tap did.
   *
   * <p>"Needs doing" on a housemate's scheduled chore is the same flag as a reminder: allowed once
   * it is someone else's and overdue, with the same two-hour limit per chore. Every assignee but
   * the sender is notified; its deadline stays where it is.
   */
  @Transactional
  public AssignmentResponse flag(
      UUID householdId, UUID assignmentId, Authentication authentication) {
    ActionContext context = lockForAction(householdId, assignmentId, authentication);
    LockedOccurrence occurrence = context.occurrence();
    if (!"PENDING".equals(occurrence.status()) && !"SUBMITTED".equals(occurrence.status())) {
      throw new InvalidHouseholdException("This chore is already done.");
    }
    OffsetDateTime now = OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
    boolean asNeeded = "AS_NEEDED".equals(occurrence.kind());
    if (!asNeeded) {
      if (context.assigned() || context.assignees().isEmpty()) {
        throw new InvalidHouseholdException(REMIND_YOUR_OWN);
      }
      // Overdue as the dashboard shows it (AssignmentResponse.overdue): past its deadline.
      if (occurrence.dueAt() == null || !occurrence.dueAt().isBefore(now)) {
        throw new InvalidHouseholdException(REMIND_NOT_OVERDUE);
      }
    }
    if (occurrence.flaggedAt() != null
        && occurrence.flaggedAt().isAfter(now.minus(FLAG_REPEAT_WINDOW))) {
      throw new DuplicateResourceException(
          "Already flagged at "
              + TIME_FORMAT.format(occurrence.flaggedAt().atZoneSameInstant(context.zone()))
              + ".");
    }
    OffsetDateTime dueAt = occurrence.dueAt();
    LocalDate day = occurrence.scheduledFor();
    // Asked for before: that tap's deadline and day stay. (Its marker is written again, for flags
    // from before there was one.)
    boolean needsDoing =
        FlagDeadline.fromFlag(
            occurrence.kind(),
            occurrence.status(),
            occurrence.flaggedAt(),
            occurrence.flagDueAt(),
            dueAt);
    boolean timeFromFlag =
        FlagDeadline.timeFromFlag(
            occurrence.kind(),
            occurrence.status(),
            occurrence.flaggedAt(),
            occurrence.flagGaveDueAt(),
            dueAt);
    if (asNeeded && !needsDoing && (dueAt == null || now.isBefore(dueAt))) {
      OffsetDateTime limit = now.plus(NEEDS_DOING_TIME);
      timeFromFlag = dueAt == null || limit.isBefore(dueAt);
      dueAt = timeFromFlag ? limit : dueAt;
      day = context.today();
      needsDoing = true;
    }
    boolean dueChanged = !java.util.Objects.equals(dueAt, occurrence.dueAt());
    OffsetDateTime flagDueAt = needsDoing ? dueAt : null;
    OffsetDateTime flagGaveDueAt = timeFromFlag ? dueAt : null;
    jdbc.update(
        """
            UPDATE chore_assignments
            SET flagged_at=?, flagged_by_user_id=?,
                due_at=?, scheduled_for=?,
                metadata=CASE WHEN ?::timestamptz IS NULL THEN metadata
                              ELSE metadata || jsonb_build_object('flagDueAt', ?::timestamptz)
                         END
                         || CASE WHEN ?::timestamptz IS NULL THEN '{}'::jsonb
                                 ELSE jsonb_build_object('flagGaveDueAt', ?::timestamptz)
                            END,
                updated_at=NOW()
            WHERE id=? AND status IN ('PENDING','SUBMITTED')
            """,
        now,
        context.actorId(),
        dueAt,
        day,
        flagDueAt,
        flagDueAt,
        flagGaveDueAt,
        flagGaveDueAt,
        occurrence.id());
    recordAction(occurrence.id(), "FLAG", context.actorId());
    if (asNeeded) {
      // On a scheduled chore the same button only reminds its people, which isn't activity.
      recordTurn(
          context,
          ActivityType.CHORE_NEEDS_DOING,
          ActivityDetails.titled(occurrence.title())
              .turn(occurrence.id(), day, dueAt)
              .assignees(context.assignees())
              .change(Field.DAY, occurrence.scheduledFor(), day)
              .change(Field.DUE_AT, occurrence.dueAt(), dueAt));
    }
    if (dueChanged) {
      // Pending reminders for the old deadline go; the scheduler plans the ones for the new
      // deadline. Reminders already delivered are never sent again.
      cancelPendingOccurrenceReminders(occurrence.id());
    }
    publishPerRecipient(
        "CHORE_NEEDS_DOING",
        context.actorId(),
        householdId,
        occurrence.id(),
        Map.of(
            "chore_name",
            occurrence.title(),
            "notification_title",
            occurrence.title() + " needs doing",
            "notification_message",
            occurrence.title() + " needs doing. It's your turn."),
        context.assignees().stream().filter(userId -> !userId.equals(context.actorId())).toList());
    // Same enrichment as the other reads, so the job's lastDone keeps its thanks.
    return withThanks(
            householdId,
            context.actorId(),
            List.of(List.of(assignmentResponse(occurrence.id(), context.actorId()))))
        .getFirst()
        .getFirst();
  }

  @Transactional
  public List<AssignmentResponse> myChores(
      UUID householdId, String status, Authentication authentication) {
    HouseholdMembership actor = requireActiveMember(householdId, authentication);
    generateHousehold(householdId);
    // Besides their own occurrences, everyone in a "When needed" rotation sees its open copy (so
    // they can do it when it is someone else's turn). Completed lists what the viewer is credited
    // with, whatever the kind (completion_credits), and the viewer's own chores
    // someone else did for them (to thank them).
    // How the status is asked matters, here and in the lists below: with IN (or = 'COMPLETED')
    // PostgreSQL also reads the index of every home's open (or done) occurrences.
    String predicate =
        switch (status == null ? "UPCOMING" : status) {
          case "UPCOMING" ->
              """
              (a.status='PENDING' OR a.status='SUBMITTED')
              AND (EXISTS (SELECT 1 FROM chore_assignment_assignees aa
                           WHERE aa.assignment_id=a.id AND aa.user_id=?)
                   OR (a.kind_snapshot='AS_NEEDED' AND EXISTS (
                           SELECT 1 FROM chore_schedules s
                           WHERE s.id=a.schedule_id AND s.is_active
                             AND jsonb_exists(s.strategy_config->'participantUserIds', ?::text))))
              """;
          case "COMPLETED" ->
              """
              (a.status='COMPLETED') IS TRUE
              AND (EXISTS (SELECT 1 FROM chore_completions c
                           JOIN completion_credits cr ON cr.completion_id=c.id
                           WHERE c.assignment_id=a.id AND cr.household_id=? AND cr.user_id=?::uuid)
                   OR EXISTS (SELECT 1 FROM chore_assignment_assignees aa
                              WHERE aa.assignment_id=a.id AND aa.user_id=?::uuid))
              """;
          default -> throw new InvalidHouseholdException("Status must be UPCOMING or COMPLETED.");
        };
    UUID viewerId = actor.getUser().getId();
    List<UUID> ids =
        jdbc.query(
            """
                SELECT a.id FROM chore_assignments a
                WHERE a.household_id=? AND %s
                ORDER BY a.scheduled_for, a.due_at NULLS LAST, a.id
                """
                .formatted(predicate),
            (rs, row) -> rs.getObject("id", UUID.class),
            "COMPLETED".equals(status)
                ? new Object[] {householdId, householdId, viewerId.toString(), viewerId.toString()}
                : new Object[] {householdId, viewerId, viewerId.toString()});
    return withThanks(householdId, viewerId, assignmentLists(viewerId, List.of(ids))).getFirst();
  }

  /**
   * The lists with each COMPLETED occurrence's thanks summary attached (Progress phase 7), all
   * looked up in one batch; unchanged while Progress is off.
   */
  private List<List<AssignmentResponse>> withThanks(
      UUID householdId, UUID viewerId, List<List<AssignmentResponse>> lists) {
    Set<UUID> completed = new java.util.LinkedHashSet<>();
    lists.forEach(
        list ->
            list.stream()
                .filter(item -> "COMPLETED".equals(item.status()))
                .forEach(item -> completed.add(item.id())));
    // Household jobs (open copies) carry their last completion's thanks on lastDone.
    Set<UUID> lastDone = new java.util.LinkedHashSet<>();
    lists.forEach(
        list ->
            list.stream()
                .filter(item -> !"COMPLETED".equals(item.status()) && item.lastDone() != null)
                .map(item -> item.lastDone().completionId())
                .filter(java.util.Objects::nonNull)
                .forEach(lastDone::add));
    Map<UUID, ThanksSummary> summaries = thanks.forOccurrences(householdId, viewerId, completed);
    Map<UUID, ThanksSummary> byCompletion = thanks.forCompletions(householdId, viewerId, lastDone);
    if (summaries.isEmpty() && byCompletion.isEmpty()) {
      return lists;
    }
    return lists.stream()
        .map(
            list ->
                list.stream()
                    .map(
                        item -> {
                          if (summaries.containsKey(item.id())) {
                            return item.withThanks(summaries.get(item.id()));
                          }
                          if (item.lastDone() != null
                              && !"COMPLETED".equals(item.status())
                              && byCompletion.containsKey(item.lastDone().completionId())) {
                            return item.withLastDoneThanks(
                                byCompletion.get(item.lastDone().completionId()));
                          }
                          return item;
                        })
                    .toList())
        .toList();
  }

  @Transactional
  public DashboardResponse dashboard(UUID householdId, Authentication authentication) {
    HouseholdMembership actor = requireActiveMember(householdId, authentication);
    generateHousehold(householdId);
    ZoneId zone = ZoneId.of(actor.getHousehold().getTimezone());
    LocalDate today = LocalDate.now(clock.withZone(zone));
    LocalDate monday = today.with(DayOfWeek.MONDAY);
    LocalDate nextMonday = monday.plusDays(7);
    // The house card shows exactly what Progress shows: the open Progress week's house totals
    // (Monday to Sunday, open until Monday 12:00 household time).
    java.time.Instant now = clock.instant();
    WeekSnapshotReader.Snapshot houseWeek =
        weekSnapshots.readLive(householdId, zone, ProgressWeeks.openWeek(now, zone), now);
    long completed = houseWeek.houseDone();
    long total = houseWeek.houseDue();
    double percentage = total == 0 ? 0 : Math.round(completed * 1000.0 / total) / 10.0;
    UUID viewerId = actor.getUser().getId();
    // "Your week" is the viewer's own line of that same open Progress week.
    DashboardResponse.PersonalWeek personalWeek = personalWeek(houseWeek, viewerId);
    List<List<AssignmentResponse>> lists =
        withThanks(
            householdId,
            viewerId,
            assignmentLists(
                viewerId,
                List.of(
                    assignmentIds(householdId, today, today.plusDays(1)),
                    assignmentIds(householdId, monday, nextMonday),
                    overdueAssignmentIds(householdId, viewerId),
                    householdJobs(householdId),
                    jobsDoneToday(householdId, viewerId, today, zone),
                    houseOverdue(householdId, viewerId))));
    return new DashboardResponse(
        new DashboardResponse.WeekSummary(completed, total, percentage),
        personalWeek,
        lists.get(0),
        lists.get(1),
        lists.get(2),
        lists.get(3),
        myWeeks(householdId, viewerId, today),
        hasChores(householdId),
        lists.get(4),
        memberCount(householdId),
        lists.get(5));
  }

  /**
   * Housemates' open chores past their deadline, from any day: someone else's, with at least one
   * assignee, the viewer not among them. "When needed" jobs have their own list. The most recent
   * {@link #HOUSE_OVERDUE_LIMIT}, so a chore ignored for months doesn't grow every Home load.
   */
  static final int HOUSE_OVERDUE_LIMIT = 20;

  private List<UUID> houseOverdue(UUID householdId, UUID viewerId) {
    return jdbc.queryForList(
        """
                SELECT a.id FROM chore_assignments a
                WHERE a.household_id=? AND a.kind_snapshot<>'AS_NEEDED'
                  AND (a.status='PENDING' OR a.status='SUBMITTED')
                  AND a.due_at IS NOT NULL AND a.due_at<?
                  AND EXISTS (SELECT 1 FROM chore_assignment_assignees aa WHERE aa.assignment_id=a.id)
                  AND NOT EXISTS (SELECT 1 FROM chore_assignment_assignees aa
                                  WHERE aa.assignment_id=a.id AND aa.user_id=?)
                ORDER BY a.due_at DESC, a.id
                LIMIT ?
                """,
        UUID.class,
        householdId,
        OffsetDateTime.now(clock),
        viewerId,
        HOUSE_OVERDUE_LIMIT);
  }

  /** The "When needed" occurrences the viewer is credited with today, household time. */
  private List<UUID> jobsDoneToday(UUID householdId, UUID viewerId, LocalDate today, ZoneId zone) {
    List<UUID> ids =
        jdbc.queryForList(
            """
                SELECT a.id FROM chore_assignments a
                JOIN chore_completions c ON c.assignment_id=a.id
                JOIN completion_credits cr ON cr.completion_id=c.id
                WHERE a.household_id=? AND a.kind_snapshot='AS_NEEDED'
                  AND (a.status='COMPLETED') IS TRUE
                  AND cr.user_id=? AND c.completed_at>=? AND c.completed_at<?
                ORDER BY c.completed_at, a.id
                """,
            UUID.class,
            householdId,
            viewerId,
            today.atStartOfDay(zone).toOffsetDateTime(),
            today.plusDays(1).atStartOfDay(zone).toOffsetDateTime());
    return ids.stream().distinct().toList();
  }

  private long memberCount(UUID householdId) {
    Long count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
            Long.class,
            householdId);
    return count == null ? 0 : count;
  }

  /** Whether the household has any chore, for every member. */
  @Transactional(readOnly = true)
  public ChoreStatusResponse choreStatus(UUID householdId, Authentication authentication) {
    HouseholdMembership actor = requireActiveMember(householdId, authentication);
    ZoneId zone = ZoneId.of(actor.getHousehold().getTimezone());
    java.time.Instant now = clock.instant();
    WeekSnapshotReader.Snapshot week =
        weekSnapshots.readLive(householdId, zone, ProgressWeeks.openWeek(now, zone), now);
    return new ChoreStatusResponse(
        hasChores(householdId), personalWeek(week, actor.getUser().getId()));
  }

  private boolean hasChores(UUID householdId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM chores WHERE household_id=? AND archived_at IS NULL)",
            Boolean.class,
            householdId));
  }

  /**
   * The active Week by week chores the viewer has this period, with when it ends and who has it
   * next, in the order their periods end, then by name.
   */
  private List<DashboardResponse.MyWeek> myWeeks(UUID householdId, UUID viewerId, LocalDate today) {
    record WeekChore(UUID scheduleId, String title, String category) {}
    List<WeekChore> chores =
        jdbc.query(
            """
                SELECT s.id, c.title, cat.name category_name
                FROM chore_schedules s JOIN chores c ON c.id=s.chore_id
                LEFT JOIN chore_categories cat ON cat.id=c.category_id
                WHERE s.household_id=? AND s.is_active AND c.is_active AND c.archived_at IS NULL
                  AND s.kind='CALENDAR' AND s.assignment_strategy='ROUND_ROBIN'
                  AND jsonb_exists(s.strategy_config, 'rotationWeeks')
                ORDER BY LOWER(c.title), s.id
                """,
            (rs, row) ->
                new WeekChore(
                    rs.getObject("id", UUID.class),
                    rs.getString("title"),
                    rs.getString("category_name")),
            householdId);
    if (chores.isEmpty()) {
      return List.of();
    }
    Map<UUID, java.util.NavigableMap<LocalDate, UUID>> owners =
        plannedTurns.owners(
            chores.stream().map(WeekChore::scheduleId).toList(),
            today.minusWeeks(RotationConfig.MAX_WEEKS));
    Map<UUID, java.util.NavigableMap<LocalDate, UUID>> doers =
        plannedTurns.doers(chores.stream().map(WeekChore::scheduleId).toList(), today);
    Map<UUID, String> names = new java.util.HashMap<>();
    List<DashboardResponse.MyWeek> result = new ArrayList<>();
    for (WeekChore chore : chores) {
      ChoreSchedule schedule = scheduleRepository.findById(chore.scheduleId()).orElse(null);
      if (schedule == null || !isWeekByWeek(schedule)) {
        continue;
      }
      int weeks = RotationConfig.weeks(schedule.getStrategyConfig());
      LocalDate anchor = RotationConfig.startsOn(schedule.getStrategyConfig());
      if (today.isBefore(anchor)) {
        // Its first period hasn't started yet (switched this week): nobody has it yet.
        continue;
      }
      LocalDate start = RotationConfig.periodStart(anchor, weeks, today);
      LocalDate next = start.plusWeeks(weeks);
      List<UUID> pool = participantIds(schedule);
      java.util.NavigableMap<LocalDate, UUID> days =
          owners.getOrDefault(schedule.getId(), Collections.emptyNavigableMap());
      if (pool.isEmpty() || !viewerId.equals(periodOwner(schedule, days, start, next, pool))) {
        continue;
      }
      LocalDate end = next.plusWeeks(weeks);
      UUID nextOwner =
          periodDoer(
              schedule,
              // Planned only in part, its first days say nothing about the rest of it.
              end.isAfter(today.plusDays(horizonDays))
                  ? List.of()
                  : doers
                      .getOrDefault(schedule.getId(), Collections.emptyNavigableMap())
                      .subMap(next, end)
                      .values(),
              periodOwner(schedule, days, next, end, pool),
              next,
              end,
              pool);
      result.add(
          new DashboardResponse.MyWeek(
              schedule.getChore().getId(),
              chore.title(),
              chore.category(),
              next.minusDays(1),
              nextOwner == null || nextOwner.equals(viewerId)
                  ? null
                  : new AssignmentResponse.Person(
                      nextOwner,
                      names.computeIfAbsent(
                          nextOwner,
                          id ->
                              jdbc.queryForObject(
                                  "SELECT display_name FROM users WHERE id=?",
                                  String.class,
                                  id)))));
    }
    result.sort(java.util.Comparator.comparing(DashboardResponse.MyWeek::until));
    return result;
  }

  /**
   * Who really does the Week by week period {@code [start, end)} of {@code owner}: whoever has the
   * most of its {@code planned} days, the owner when that is even. Not planned to its end: the
   * owner, or whoever would cover all of it. Null when nobody can.
   */
  private UUID periodDoer(
      ChoreSchedule schedule,
      java.util.Collection<UUID> planned,
      UUID owner,
      LocalDate start,
      LocalDate end,
      List<UUID> pool) {
    if (planned.isEmpty()) {
      UUID householdId = schedule.getHousehold().getId();
      if (!isAwayThroughout(owner, start, end, awayPeriodsOf(householdId))) {
        return owner;
      }
      return weekByWeekPick(schedule, start, pool, awayOn(householdId, start)).stream()
          .findFirst()
          .orElse(null);
    }
    return planned.stream()
        .distinct()
        .max(
            java.util.Comparator.<UUID>comparingInt(
                    person -> Collections.frequency(planned, person))
                .thenComparing(person -> person.equals(owner)))
        .orElse(owner);
  }

  /**
   * Who has the Week by week period {@code [start, end)}: the person on its first planned day that
   * wasn't given away by hand ({@code days}), else who the rotation would pick for it.
   */
  private UUID periodOwner(
      ChoreSchedule schedule,
      java.util.NavigableMap<LocalDate, UUID> days,
      LocalDate start,
      LocalDate end,
      List<UUID> pool) {
    Map.Entry<LocalDate, UUID> first = days.ceilingEntry(start);
    return first != null && first.getKey().isBefore(end)
        ? first.getValue()
        : weekOwner(schedule, start, pool);
  }

  /** Open copies of the household's active "When needed" chores, for every member. */
  private List<UUID> householdJobs(UUID householdId) {
    return jdbc.queryForList(
        """
                SELECT a.id FROM chore_assignments a
                JOIN chore_schedules s ON s.id=a.schedule_id AND s.kind='AS_NEEDED' AND s.is_active
                WHERE a.household_id=? AND (a.kind_snapshot='AS_NEEDED') IS TRUE
                  AND (a.status='PENDING' OR a.status='SUBMITTED')
                ORDER BY a.flagged_at IS NULL, a.due_at NULLS LAST, LOWER(a.title_snapshot), a.id
                """,
        UUID.class,
        householdId);
  }

  @Transactional(readOnly = true)
  public List<HouseholdMemberStatsResponse> members(
      UUID householdId, Authentication authentication) {
    HouseholdMembership actor = requireActiveMember(householdId, authentication);
    ZoneId zone = ZoneId.of(actor.getHousehold().getTimezone());
    // Each member's counts are their line of the open Progress week, exactly as Progress, Home's
    // "Your week" and its house card read it (WeekSnapshotReader).
    java.time.Instant now = clock.instant();
    WeekSnapshotReader.Snapshot week =
        weekSnapshots.readLive(householdId, zone, ProgressWeeks.openWeek(now, zone), now);
    return jdbc.query(
        """
            SELECT m.user_id, u.display_name, m.role, m.joined_at, m.created_at,
                aw.starts_on away_starts_on, aw.ends_on away_ends_on
            FROM household_memberships m JOIN users u ON u.id=m.user_id
            LEFT JOIN LATERAL (
                SELECT w.starts_on, w.ends_on FROM member_away_periods w
                WHERE w.household_id=m.household_id AND w.user_id=m.user_id AND w.ends_on>=?
                ORDER BY w.starts_on LIMIT 1) aw ON TRUE
            WHERE m.household_id=? AND m.status='ACTIVE'
            ORDER BY m.joined_at, u.display_name
            """,
        (rs, row) -> {
          UUID userId = rs.getObject("user_id", UUID.class);
          DashboardResponse.PersonalWeek counts = personalWeek(week, userId);
          return new HouseholdMemberStatsResponse(
              userId,
              rs.getString("display_name"),
              HouseholdRole.valueOf(rs.getString("role")),
              rs.getObject("joined_at", OffsetDateTime.class),
              rs.getObject("created_at", OffsetDateTime.class),
              counts.assignedCount(),
              counts.completedCount(),
              rs.getObject("away_starts_on", LocalDate.class),
              rs.getObject("away_ends_on", LocalDate.class));
        },
        LocalDate.now(clock.withZone(zone)),
        householdId);
  }

  /**
   * A member's counted and done chores in a read of the open Progress week (the one credit rule,
   * {@link com.dirtyduty.app.progress.CreditRules}); zero when they weren't present in it.
   */
  private static DashboardResponse.PersonalWeek personalWeek(
      WeekSnapshotReader.Snapshot week, UUID userId) {
    WeekSnapshotReader.MemberWeek member = week.member(userId);
    return member == null
        ? new DashboardResponse.PersonalWeek(0, 0)
        : new DashboardResponse.PersonalWeek(member.counted(), member.done());
  }

  /**
   * "I did it", credited to the person tapping alone. Transactional itself: the call below is on
   * {@code this}, so it doesn't go through the proxy.
   */
  @Transactional
  public AssignmentResponse complete(
      UUID householdId, UUID assignmentId, Authentication authentication) {
    return complete(householdId, assignmentId, null, authentication);
  }

  static final String CREDIT_NOT_ON_TURN =
      "Only someone on this turn can say who did it with them.";
  static final String CREDIT_NOT_SHARED = "Only a turn shared by two or more people can be shared.";
  static final String CREDIT_WITHOUT_YOU = "Include yourself in who did it.";
  static final String CREDIT_NOT_ASSIGNEE = "Everyone you include must be on this turn.";
  static final String CREDIT_AWAY = "Someone you included is away that day.";

  /** The notice a credited co-doer gets ("Farhan marked Bins done with you"). */
  public static final String DONE_WITH_YOU = "CHORE_DONE_WITH_YOU";

  /**
   * "I did it". {@code creditedUserIds} (null: the tapper alone) is everyone who did a shared turn
   * together ("Who did it?"): the tapper must be one of its two or more assignees and included, and
   * everyone named a current assignee not away then ({@link #awayForCredit}); otherwise nothing is
   * written. Each person named is credited (completion_credits) in this transaction, and each but
   * the tapper is told ({@link #DONE_WITH_YOU}).
   */
  @Transactional
  public AssignmentResponse complete(
      UUID householdId,
      UUID assignmentId,
      List<UUID> creditedUserIds,
      Authentication authentication) {
    lockHousehold(householdId);
    HouseholdMembership actor = requireActiveMember(householdId, authentication);
    // Lock order: household, schedule, occurrence (as in lockForAction).
    List<UUID> scheduleIds =
        jdbc.query(
            "SELECT schedule_id FROM chore_assignments WHERE id=? AND household_id=?",
            (rs, row) -> rs.getObject("schedule_id", UUID.class),
            assignmentId,
            householdId);
    if (scheduleIds.isEmpty()) {
      throw new ResourceNotFoundException("Assignment was not found in this household.");
    }
    ChoreSchedule schedule = null;
    if (scheduleIds.getFirst() != null) {
      schedule = scheduleRepository.findByIdForUpdate(scheduleIds.getFirst()).orElse(null);
      if (schedule != null) {
        entityManager.refresh(schedule, LockModeType.PESSIMISTIC_WRITE);
      }
    }
    List<String[]> rows =
        jdbc.query(
            "SELECT status, kind_snapshot FROM chore_assignments "
                + "WHERE id=? AND household_id=? FOR UPDATE",
            (rs, row) -> new String[] {rs.getString("status"), rs.getString("kind_snapshot")},
            assignmentId,
            householdId);
    String status = rows.getFirst()[0];
    String kind = rows.getFirst()[1];
    boolean openCopyKind = !"CALENDAR".equals(kind);
    UUID actorId = actor.getUser().getId();
    // When it's done: read once, with every lock held, so the day the away check uses and the
    // completed_at written are the same instant, even across household midnight.
    java.time.Instant doneAt = clock.instant();
    if (openCopyKind && "COMPLETED".equals(status)) {
      // One completion wins; a double tap by the same person is answered with the result.
      List<Map<String, Object>> done =
          jdbc.queryForList(
              """
                  SELECT c.completed_by_user_id, u.display_name FROM chore_completions c
                  JOIN users u ON u.id=c.completed_by_user_id
                  WHERE c.assignment_id=? ORDER BY c.completed_at DESC LIMIT 1
                  """,
              assignmentId);
      if (!done.isEmpty() && !actorId.equals(done.getFirst().get("completed_by_user_id"))) {
        throw new DuplicateResourceException(
            ALREADY_DONE_MESSAGE_PREFIX + done.getFirst().get("display_name") + ".");
      }
      return assignmentResponse(assignmentId, actorId);
    }
    if ("CANCELLED".equals(status)) {
      // Said plainly, before the assignee check: a cancelled turn has nobody on it any more.
      throw new InvalidHouseholdException(CANCELLED_TURN_MESSAGE);
    }
    // Checked before anything is written, under the same locks (the turn's assignees can't change
    // meanwhile). A repeat on a done turn is answered below without checking it again.
    List<UUID> credited =
        "PENDING".equals(status) || "SUBMITTED".equals(status)
            ? creditsFor(householdId, assignmentId, actorId, creditedUserIds, doneAt)
            : List.of(actorId);
    boolean participant =
        "AS_NEEDED".equals(kind) && schedule != null && participantIds(schedule).contains(actorId);
    Boolean assigned =
        jdbc.queryForObject(
            """
                SELECT EXISTS(SELECT 1 FROM chore_assignment_assignees
                              WHERE assignment_id=? AND household_id=? AND user_id=?)
                """,
            Boolean.class,
            assignmentId,
            householdId,
            actor.getUser().getId());
    // Assignees only (covering for someone away and an accepted hand-off or swap make you one), or
    // anyone in a "When needed" rotation: a housemate's scheduled chore is never taken over.
    if (!Boolean.TRUE.equals(assigned) && !participant) {
      throw new HouseholdAccessDeniedException(
          "AS_NEEDED".equals(kind)
              ? "Only people in this chore's rotation can complete it."
              : "Only an assigned household member may complete this chore.");
    }
    List<UUID> previousTurn = currentAssignees(assignmentId);
    if (!"COMPLETED".equals(status)) {
      if (!"PENDING".equals(status) && !"SUBMITTED".equals(status)) {
        throw new InvalidHouseholdException("This assignment cannot be completed.");
      }
      OffsetDateTime now = doneAt.atOffset(ZoneOffset.UTC);
      Integer attempt =
          jdbc.queryForObject(
              "SELECT COALESCE(MAX(attempt_number), 0) + 1 FROM chore_completions WHERE assignment_id=?",
              Integer.class,
              assignmentId);
      List<UUID> completionIds =
          jdbc.queryForList(
              """
                    INSERT INTO chore_completions
                        (household_id, assignment_id, attempt_number, completed_by_user_id,
                         completed_at, effort_points)
                    SELECT ?, a.id, ?, ?, ?, COALESCE(c.difficulty, a.difficulty_snapshot)
                    FROM chore_assignments a LEFT JOIN chores c ON c.id=a.chore_id
                    WHERE a.id=?
                    ON CONFLICT (assignment_id, attempt_number) DO NOTHING
                    RETURNING id
                    """,
              UUID.class,
              householdId,
              attempt,
              actor.getUser().getId(),
              now,
              assignmentId);
      // Who is credited with it (done, points, effort), in the same transaction: whoever tapped,
      // and anyone they said did it with them; completed_by_user_id stays who tapped. Progress
      // points are scored after this transaction commits, in their own transaction.
      for (UUID completionId : completionIds) {
        for (UUID userId : credited) {
          jdbc.update(
              """
                  INSERT INTO completion_credits (completion_id, household_id, user_id, created_at)
                  VALUES (?, ?, ?, ?)
                  ON CONFLICT (completion_id, user_id) DO NOTHING
                  """,
              completionId,
              householdId,
              userId,
              now);
        }
        events.publishEvent(new ChoreCompletedEvent(completionId));
      }
      jdbc.update(
          "UPDATE chore_assignments SET status='COMPLETED', updated_at=NOW() "
              + "WHERE id=? AND household_id=? AND status IN ('PENDING','SUBMITTED')",
          assignmentId,
          householdId);
      // History keeps how much of the checklist was ticked ("4 of 5 steps").
      choreSteps.snapshot(assignmentId);
      cancelPendingNotifications(assignmentId);
      if (openCopyKind) {
        UUID next = null;
        if (schedule != null) {
          ZoneId zone = ZoneId.of(schedule.getTimezone());
          LocalDate doneOn = now.atZoneSameInstant(zone).toLocalDate();
          // A "When needed" copy without a deadline is dated on the day it was done (week
          // totals); the day it had is kept for Undo.
          jdbc.update(
              "UPDATE chore_assignments SET scheduled_for=?, metadata = metadata || "
                  + "jsonb_build_object('scheduledBeforeDone', scheduled_for::text) "
                  + "WHERE id=? AND due_at IS NULL AND kind_snapshot='AS_NEEDED'",
              doneOn,
              assignmentId);
          if (kind.equals(schedule.getKind().name())) {
            next = continueOpenCopySeries(schedule, doneOn, now, previousTurn, actorId);
          }
        }
        // Undo takes back the copy this completion opened, and only that one. Always recorded
        // ("none" when it opened none: no schedule, or its kind has changed since), since undo
        // refuses a completion without it rather than guess which copy is its successor.
        jdbc.update(
            "UPDATE chore_assignments SET metadata = metadata || "
                + "jsonb_build_object('nextCopyId', ?::text) WHERE id=?",
            next == null ? NO_NEXT_COPY : next.toString(),
            assignmentId);
      }
      for (UUID completionId : completionIds) {
        recordCompletion(
            householdId, actorId, completionId, assignmentId, now, previousTurn, credited);
      }
      String title =
          jdbc.queryForObject(
              "SELECT title_snapshot FROM chore_assignments WHERE id=? AND household_id=?",
              String.class,
              assignmentId,
              householdId);
      // Everyone else hears it was done; the people credited with it get "done with you"
      // instead, so nobody gets both.
      List<UUID> recipients =
          jdbc
              .query(
                  """
                    SELECT user_id FROM household_memberships
                    WHERE household_id=? AND status='ACTIVE' AND user_id<>?
                    """,
                  (rs, row) -> rs.getObject("user_id", UUID.class),
                  householdId,
                  actor.getUser().getId())
              .stream()
              .filter(userId -> !credited.contains(userId))
              .toList();
      notificationEventService.publish(
          new NotificationEvent(
              "CHORE_COMPLETED",
              actor.getUser().getId(),
              householdId,
              "CHORE_ASSIGNMENT",
              assignmentId,
              "CHORE_COMPLETION",
              java.util.Map.of("chore_name", title),
              recipients));
      List<UUID> coDoers = credited.stream().filter(userId -> !userId.equals(actorId)).toList();
      if (!coDoers.isEmpty()) {
        notificationEventService.publish(
            new NotificationEvent(
                DONE_WITH_YOU,
                actorId,
                householdId,
                "CHORE_ASSIGNMENT",
                assignmentId,
                "CHORE_COMPLETION",
                java.util.Map.of(
                    "chore_name",
                    title,
                    "notification_title",
                    doneWithYouTitle(actor.getUser().getDisplayName(), title),
                    "notification_message",
                    doneWithYouMessage(credited.size(), progressEnabled(householdId))),
                coDoers));
      }
    }
    choreRequests.closeChanged(householdId, actor.getUser().getId());
    return assignmentResponse(assignmentId, actor.getUser().getId());
  }

  /** After this moment it is done late ({@link ProgressWeeks#lateFrom}); null is never. */
  private static OffsetDateTime lateFrom(ResultSet rs) throws SQLException {
    return ProgressWeeks.lateFrom(
        rs.getObject("judged_due_at", OffsetDateTime.class),
        rs.getObject("scheduled_for", LocalDate.class),
        rs.getString("kind_snapshot"),
        ZoneId.of(rs.getString("timezone")));
  }

  /** Same details as the V56 backfill gives an older completion. */
  private void recordCompletion(
      UUID householdId,
      UUID actorId,
      UUID completionId,
      UUID assignmentId,
      OffsetDateTime doneAt,
      List<UUID> assignees,
      List<UUID> credited) {
    jdbc.query(
        """
            SELECT a.chore_id, a.title_snapshot, a.scheduled_for, a.due_at, a.away_from_user_id,
                   a.kind_snapshot, h.timezone, """
            + OccurrenceCredits.DUE_AT
            + """
                AS judged_due_at
            FROM chore_assignments a JOIN households h ON h.id=a.household_id WHERE a.id=?
            """,
        rs -> {
          OffsetDateTime dueAt = rs.getObject("due_at", OffsetDateTime.class);
          activity.recordCompletion(
              householdId,
              actorId,
              completionId,
              rs.getObject("chore_id", UUID.class),
              doneAt,
              ActivityDetails.titled(rs.getString("title_snapshot"))
                  .turn(assignmentId, rs.getObject("scheduled_for", LocalDate.class), dueAt)
                  .assignees(assignees)
                  .creditedTo(credited)
                  .coveredFor(rs.getObject("away_from_user_id", UUID.class))
                  .onTime(CreditRules.onTime(assignees.contains(actorId), doneAt, lateFrom(rs))));
        },
        assignmentId);
  }

  static String doneWithYouTitle(String tapper, String chore) {
    return com.dirtyduty.app.notification.PersonNames.firstName(tapper)
        + " marked "
        + chore
        + " done with you";
  }

  /**
   * The body of a "done with you" notice: points are mentioned only when the household shows
   * Progress, since without it nobody sees them.
   */
  static String doneWithYouMessage(int credited, boolean progressEnabled) {
    if (!progressEnabled) {
      return "Done together. Thanks for pitching in";
    }
    return credited > 2 ? "You all got the points" : "You both got the points";
  }

  private boolean progressEnabled(UUID householdId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT progress_enabled FROM households WHERE id=?", Boolean.class, householdId));
  }

  /**
   * Who a completion credits: the tapper alone without a list; otherwise the list (duplicates
   * ignored, the tapper first), refused (400, nothing written) unless the tapper is one of the
   * turn's two or more assignees and included, and everyone named is a current assignee who is an
   * active member and isn't away ({@link #awayForCredit}). Called under the household, schedule and
   * occurrence locks.
   */
  private List<UUID> creditsFor(
      UUID householdId,
      UUID assignmentId,
      UUID actorId,
      List<UUID> requested,
      java.time.Instant doneAt) {
    if (requested == null) {
      return List.of(actorId);
    }
    if (requested.stream().anyMatch(java.util.Objects::isNull)) {
      throw new InvalidHouseholdException(CREDIT_NOT_ASSIGNEE);
    }
    List<UUID> assignees = currentAssignees(assignmentId);
    if (!assignees.contains(actorId)) {
      throw new InvalidHouseholdException(CREDIT_NOT_ON_TURN);
    }
    if (assignees.size() < 2) {
      throw new InvalidHouseholdException(CREDIT_NOT_SHARED);
    }
    if (!requested.contains(actorId)) {
      throw new InvalidHouseholdException(CREDIT_WITHOUT_YOU);
    }
    java.util.LinkedHashSet<UUID> credited = new java.util.LinkedHashSet<>();
    credited.add(actorId);
    credited.addAll(requested);
    Set<UUID> active =
        Set.copyOf(
            jdbc.queryForList(
                "SELECT user_id FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
                UUID.class,
                householdId));
    Set<UUID> away = awayOnCreditDays(householdId, assignmentId, doneAt);
    for (UUID userId : credited) {
      if (!assignees.contains(userId) || !active.contains(userId)) {
        throw new InvalidHouseholdException(CREDIT_NOT_ASSIGNEE);
      }
      // The tapper is evidently here; anyone else away that day can't have done it with them.
      if (!userId.equals(actorId) && away.contains(userId)) {
        throw new InvalidHouseholdException(CREDIT_AWAY);
      }
    }
    return List.copyOf(credited);
  }

  /**
   * Who can't be credited with this occurrence for being away: on its household-local due date (the
   * credit rule's day), its scheduled day, or the household-local day of {@code doneAt} (when it's
   * done). The same days hold back their "done with you" notice ({@link AwayPeriods#suppresses}),
   * so nobody is credited unheard.
   */
  private static Set<UUID> awayForCredit(
      List<AwayPeriods.Period> periods,
      OffsetDateTime dueAt,
      LocalDate scheduledFor,
      ZoneId zone,
      java.time.Instant doneAt) {
    Set<UUID> away = AwayPeriods.awayOn(periods, ProgressWeeks.dueDate(dueAt, scheduledFor, zone));
    away.addAll(AwayPeriods.awayOn(periods, scheduledFor));
    away.addAll(AwayPeriods.awayOn(periods, LocalDate.ofInstant(doneAt, zone)));
    return away;
  }

  private Set<UUID> awayOnCreditDays(
      UUID householdId, UUID assignmentId, java.time.Instant doneAt) {
    Map<String, Object> day =
        jdbc.queryForMap(
            """
                SELECT a.due_at, a.scheduled_for, h.timezone FROM chore_assignments a
                JOIN households h ON h.id=a.household_id WHERE a.id=? AND a.household_id=?
                """,
            assignmentId,
            householdId);
    Object dueAt = day.get("due_at");
    return awayForCredit(
        awayPeriods.household(householdId),
        dueAt == null ? null : toOffsetDateTime(dueAt),
        ((java.sql.Date) day.get("scheduled_for")).toLocalDate(),
        ZoneId.of((String) day.get("timezone")),
        doneAt);
  }

  // ---- Undo a completion -----------------------------------------------------------------------

  static final String UNDO_NOT_YOURS = "Only the person who did it can undo it.";
  static final String UNDO_TOO_LATE = "It's past midnight, so this can't be undone any more.";
  static final String UNDO_WEEK_CLOSED =
      "That week's results are already in, so this can't be undone.";
  static final String UNDO_SERIES_MOVED =
      "The next one has already been done, so this can't be undone.";
  static final String UNDO_NOT_DONE = "Only a finished chore can be undone.";

  /**
   * Undoes "I did it": only the person who completed it, and only until midnight household-local on
   * the day they did it. The occurrence is to do again and everything the completion caused goes:
   * its completion row (with its thanks and Clutch Save evaluation), its points, quests and medals
   * it paid for ({@link CompletionUndo}), the next open copy it started (the turn is derived from
   * completions, so it goes back by itself), its "done" notifications not yet sent; its reminders
   * are planned again by the scheduler. Pressing it again, or twice at once, returns the chore as
   * it is: the household lock serialises them and the second finds it to do.
   */
  @Transactional
  public AssignmentResponse uncomplete(
      UUID householdId, UUID assignmentId, Authentication authentication) {
    lockHousehold(householdId);
    HouseholdMembership actor = requireActiveMember(householdId, authentication);
    UUID actorId = actor.getUser().getId();
    // Lock order: household, schedule, occurrence (as in complete).
    List<UUID> scheduleIds =
        jdbc.query(
            "SELECT schedule_id FROM chore_assignments WHERE id=? AND household_id=?",
            (rs, row) -> rs.getObject("schedule_id", UUID.class),
            assignmentId,
            householdId);
    if (scheduleIds.isEmpty()) {
      throw new ResourceNotFoundException("Assignment was not found in this household.");
    }
    ChoreSchedule schedule = null;
    if (scheduleIds.getFirst() != null) {
      schedule = scheduleRepository.findByIdForUpdate(scheduleIds.getFirst()).orElse(null);
      if (schedule != null) {
        entityManager.refresh(schedule, LockModeType.PESSIMISTIC_WRITE);
      }
    }
    Map<String, Object> row =
        jdbc.queryForMap(
            """
                SELECT a.status, a.kind_snapshot, a.metadata->>'nextCopyId' next_copy_id,
                       h.timezone
                FROM chore_assignments a JOIN households h ON h.id=a.household_id
                WHERE a.id=? AND a.household_id=? FOR UPDATE OF a
                """,
            assignmentId,
            householdId);
    String status = (String) row.get("status");
    String kind = (String) row.get("kind_snapshot");
    if ("PENDING".equals(status) || "SUBMITTED".equals(status)) {
      // Already undone (a repeat, or a concurrent undo that went first).
      return withThanks(
              householdId, actorId, List.of(List.of(assignmentResponse(assignmentId, actorId))))
          .getFirst()
          .getFirst();
    }
    if (!"COMPLETED".equals(status)) {
      throw new InvalidHouseholdException(UNDO_NOT_DONE);
    }
    List<Map<String, Object>> latest =
        jdbc.queryForList(
            """
                SELECT id, completed_by_user_id, completed_at FROM chore_completions
                WHERE assignment_id=? ORDER BY completed_at DESC, attempt_number DESC LIMIT 1
                """,
            assignmentId);
    if (latest.isEmpty()) {
      throw new InvalidHouseholdException(UNDO_NOT_DONE);
    }
    UUID completionId = (UUID) latest.getFirst().get("id");
    if (!actorId.equals(latest.getFirst().get("completed_by_user_id"))) {
      throw new HouseholdAccessDeniedException(UNDO_NOT_YOURS);
    }
    ZoneId zone = ZoneId.of((String) row.get("timezone"));
    OffsetDateTime completedAt = toOffsetDateTime(latest.getFirst().get("completed_at"));
    if (!completedAt
        .atZoneSameInstant(zone)
        .toLocalDate()
        .equals(LocalDate.now(clock.withZone(zone)))) {
      throw new InvalidHouseholdException(UNDO_TOO_LATE);
    }
    if (completionUndo.scoringWeekClosed(householdId, completionId, zone)) {
      throw new InvalidHouseholdException(UNDO_WEEK_CLOSED);
    }
    UUID copyToRemove = null;
    if (!"CALENDAR".equals(kind) && schedule != null) {
      Successor successor =
          successor(
              schedule.getId(), assignmentId, (String) row.get("next_copy_id"), completedAt, true);
      if (successor.moved()) {
        throw new InvalidHouseholdException(UNDO_SERIES_MOVED);
      }
      copyToRemove = successor.copy();
    }
    // Everyone whose quests or medals this completion fed, read before anything goes.
    java.util.Set<UUID> affected = new java.util.LinkedHashSet<>();
    affected.add(actorId);
    affected.addAll(completionUndo.credited(completionId));
    affected.addAll(currentAssignees(assignmentId));
    affected.addAll(completionUndo.thankers(completionId));
    affected.addAll(completionUndo.questOwnersCounting(householdId, assignmentId));

    // Both group changes below (the removed copy's group, then the undone chore's notice) wait for
    // their people's group locks: taken together first, in one order, so two undos never deadlock.
    com.dirtyduty.app.notification.AssignmentNoticeGroups.lockGroupsForAssignments(
        jdbc,
        copyToRemove == null
            ? java.util.List.of(assignmentId)
            : java.util.List.of(assignmentId, copyToRemove));
    if (copyToRemove != null) {
      // It never happened: its "your turn" lines go too (deliveries cascade), as do its
      // assignees, step ticks and requests (ON DELETE CASCADE). Other chores grouped under its
      // "assigned" notice (F13) show on their own again.
      com.dirtyduty.app.notification.AssignmentNoticeGroups.releaseGroupsLedBy(jdbc, copyToRemove);
      jdbc.update(
          "DELETE FROM notifications WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=?",
          copyToRemove);
      jdbc.update(
          "DELETE FROM chore_assignments WHERE id=? AND household_id=?", copyToRemove, householdId);
    }
    completionUndo.removePoints(completionId);
    // Its thanks go with it (trg_chore_completions_drop_thanks), and its Clutch Save evaluation.
    jdbc.update("DELETE FROM chore_completions WHERE id=?", completionId);
    jdbc.update(
        """
            UPDATE chore_assignments
            SET status='PENDING',
                scheduled_for=COALESCE(CAST(metadata->>'scheduledBeforeDone' AS date), scheduled_for),
                steps_total=NULL, steps_ticked=NULL,
                metadata=metadata - 'scheduledBeforeDone' - 'nextCopyId',
                updated_at=NOW()
            WHERE id=? AND household_id=? AND status='COMPLETED'
            """,
        assignmentId,
        householdId);
    // "Done" notifications still waiting (quiet hours) never go; reminders are planned again.
    cancelPendingNotifications(assignmentId);
    // To do again: its "assigned" notice names it again, in its group or on its own (F13).
    com.dirtyduty.app.notification.AssignmentNoticeGroups.renameAfterUndo(jdbc, assignmentId);
    // "Done with you" didn't happen either: its in-app line goes too, with any push not yet sent
    // (deliveries and push targets cascade).
    jdbc.update(
        "DELETE FROM notifications WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=?"
            + " AND type=?",
        assignmentId,
        DONE_WITH_YOU);
    recordAction(assignmentId, "UNCOMPLETE", actorId);
    jdbc.query(
        "SELECT chore_id, title_snapshot, scheduled_for, due_at FROM chore_assignments WHERE id=?",
        rs -> {
          activity.record(
              householdId,
              actorId,
              ActivityType.CHORE_UNDONE,
              ActivityEntity.CHORE,
              rs.getObject("chore_id", UUID.class),
              ActivityDetails.titled(rs.getString("title_snapshot"))
                  .turn(
                      assignmentId,
                      rs.getObject("scheduled_for", LocalDate.class),
                      rs.getObject("due_at", OffsetDateTime.class))
                  .assignees(currentAssignees(assignmentId)));
        },
        assignmentId);
    completionUndo.settle(householdId, affected);
    return withThanks(
            householdId, actorId, List.of(List.of(assignmentResponse(assignmentId, actorId))))
        .getFirst()
        .getFirst();
  }

  /**
   * The open copy this completion started, which undo deletes; null when there is none. Only the
   * copy the completion recorded ({@code nextCopyId}) is ever deleted, never one picked by timing.
   * Refuses ({@link #UNDO_SERIES_MOVED}) when the series has moved on or the successor is unknown:
   * nothing was recorded, a later copy of the series has been done, the recorded copy was itself
   * done (or skipped), or another copy is open now. {@code lock} takes the open copies FOR UPDATE
   * (the undo itself); without it this is the dashboard's read-side check.
   */
  private static final String NO_NEXT_COPY = "none";

  private record Successor(UUID copy, boolean moved) {}

  private Successor successor(
      UUID scheduleId,
      UUID assignmentId,
      String recorded,
      OffsetDateTime completedAt,
      boolean lock) {
    Successor moved = new Successor(null, true);
    if (recorded == null) {
      return moved;
    }
    List<UUID> open =
        jdbc.queryForList(
            """
                SELECT id FROM chore_assignments
                WHERE schedule_id=? AND kind_snapshot<>'CALENDAR'
                  AND status IN ('PENDING','SUBMITTED') AND id<>?
                ORDER BY id
                """
                + (lock ? " FOR UPDATE" : ""),
            UUID.class,
            scheduleId,
            assignmentId);
    Boolean laterDone =
        jdbc.queryForObject(
            """
                SELECT EXISTS(SELECT 1 FROM chore_completions c
                              JOIN chore_assignments a2 ON a2.id=c.assignment_id
                              WHERE a2.schedule_id=? AND a2.id<>?
                                AND a2.kind_snapshot<>'CALENDAR' AND c.completed_at > ?)
                """,
            Boolean.class,
            scheduleId,
            assignmentId,
            completedAt);
    if (Boolean.TRUE.equals(laterDone)) {
      return moved;
    }
    if (NO_NEXT_COPY.equals(recorded)) {
      // It opened none; an open copy now came from elsewhere, and only one may be open.
      return open.isEmpty() ? new Successor(null, false) : moved;
    }
    UUID next = UUID.fromString(recorded);
    if (open.contains(next)) {
      return new Successor(next, false);
    }
    Boolean exists =
        jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM chore_assignments WHERE id=?)", Boolean.class, next);
    // Gone without being done (a settings change removed it) and nothing else open: nothing to
    // take back.
    return Boolean.TRUE.equals(exists) || !open.isEmpty() ? moved : new Successor(null, false);
  }

  // ---- Checklist ticks (E12) -------------------------------------------------------------------

  static final String STEP_NOT_FOUND = "This step is no longer on the chore.";

  static final String CANCELLED_TURN_MESSAGE = "This chore was cancelled, so it can't be done.";
  static final String STEP_NOT_OPEN = "Steps can only be ticked while the chore is still to do.";
  static final String STEP_NOT_YOURS = "Only the people doing this chore can tick its steps.";

  /**
   * Ticks or unticks one step on an open occurrence. Who may tick is who may complete it: its
   * assignees, or anyone in the rotation for When needed. Ticks are shared, so on a group chore
   * everyone sees who ticked each step. Someone outside the household gets "not found".
   */
  @Transactional
  public AssignmentResponse tickStep(
      UUID householdId,
      UUID assignmentId,
      UUID stepId,
      boolean ticked,
      Authentication authentication) {
    UUID viewerId = memberOrNotFound(householdId, authentication);
    lockHousehold(householdId);
    List<String> statuses =
        jdbc.queryForList(
            "SELECT status FROM chore_assignments WHERE id=? AND household_id=? FOR UPDATE",
            String.class,
            assignmentId,
            householdId);
    if (statuses.isEmpty()) {
      throw new ResourceNotFoundException("Assignment was not found in this household.");
    }
    if (!choreSteps.belongsTo(stepId, assignmentId)) {
      throw new ResourceNotFoundException(STEP_NOT_FOUND);
    }
    String status = statuses.getFirst();
    if (!"PENDING".equals(status) && !"SUBMITTED".equals(status)) {
      throw new InvalidHouseholdException(STEP_NOT_OPEN);
    }
    AssignmentResponse current = assignmentResponse(assignmentId, viewerId);
    if (current.steps() == null || !current.steps().canTick()) {
      throw new HouseholdAccessDeniedException(STEP_NOT_YOURS);
    }
    choreSteps.setTick(
        assignmentId,
        stepId,
        viewerId,
        ticked,
        OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC));
    return assignmentResponse(assignmentId, viewerId);
  }

  /** The viewer's id when they are an active member; "not found" for anyone else. */
  private UUID memberOrNotFound(UUID householdId, Authentication authentication) {
    try {
      return requireActiveMember(householdId, authentication).getUser().getId();
    } catch (HouseholdAccessDeniedException exception) {
      throw new ResourceNotFoundException("Assignment was not found in this household.");
    }
  }

  // ---- Single-occurrence actions -------------------------------------------------------------
  //
  // Every action takes the household lock, then the schedule row, then the occurrence row, the
  // same order generation and series edits use, so it cannot interleave with completion, a
  // member exit or background generation. Updates are guarded by status, so a cancelled or
  // completed occurrence is never revived by a racing action.

  /** One occurrence as the given member sees it, including the actions they may take. */
  @Transactional(readOnly = true)
  public AssignmentResponse occurrence(
      UUID householdId, UUID assignmentId, Authentication authentication) {
    HouseholdMembership viewer = requireActiveMember(householdId, authentication);
    Boolean exists =
        jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM chore_assignments WHERE id=? AND household_id=?)",
            Boolean.class,
            assignmentId,
            householdId);
    if (!Boolean.TRUE.equals(exists)) {
      throw new ResourceNotFoundException("Assignment was not found in this household.");
    }
    UUID viewerId = viewer.getUser().getId();
    return withThanks(
            householdId, viewerId, List.of(List.of(assignmentResponse(assignmentId, viewerId))))
        .getFirst()
        .getFirst();
  }

  /**
   * What a new deadline adds to an occurrence's metadata: the {@link #missedDeadline} (given twice;
   * null adds nothing), the first time that happens. Moving a late chore doesn't make it on time
   * again ({@link com.dirtyduty.app.progress.OccurrenceCredits#DUE_AT}).
   */
  private static final String STAYS_LATE =
      """
          CASE WHEN ?::timestamptz IS NOT NULL AND NOT jsonb_exists(metadata, 'lateDueAt')
               THEN jsonb_build_object('lateDueAt', ?::timestamptz) ELSE '{}'::jsonb END""";

  /**
   * The deadline an open occurrence has missed by now, or null. One without a time is late once its
   * week has closed ({@link ProgressWeeks#lateFrom}); it then missed the end of its day.
   */
  private OffsetDateTime missedDeadline(OffsetDateTime dueAt, LocalDate scheduledFor, ZoneId zone) {
    java.time.Instant now = clock.instant();
    if (dueAt != null) {
      return dueAt.toInstant().isBefore(now) ? dueAt : null;
    }
    java.time.Instant closes = ProgressWeeks.closesAt(ProgressWeeks.mondayOf(scheduledFor), zone);
    return closes.isAfter(now)
        ? null
        : scheduledFor
            .plusDays(1)
            .atStartOfDay(zone)
            .minusSeconds(1)
            .toOffsetDateTime()
            .withOffsetSameInstant(ZoneOffset.UTC);
  }

  /** Moves one pending occurrence to another day, optionally with a new due time. */
  @Transactional
  public AssignmentResponse move(
      UUID householdId,
      UUID assignmentId,
      LocalDate date,
      java.time.LocalTime time,
      Authentication authentication) {
    ActionContext context = lockForAction(householdId, assignmentId, authentication);
    LockedOccurrence occurrence = context.occurrence();
    if (!context.admin() && !context.assigned()) {
      throw new InvalidHouseholdException("You can only move chores that are assigned to you.");
    }
    if ("AS_NEEDED".equals(occurrence.kind())) {
      throw new InvalidHouseholdException("A When needed chore can't be moved.");
    }
    requirePending(occurrence, "moved");
    if (date == null) {
      throw new InvalidHouseholdException("Choose a day to move this chore to.");
    }
    if (date.isBefore(context.today())) {
      throw new InvalidHouseholdException("Choose today or a later day.");
    }
    boolean oneTime = context.oneTime();
    LocalDate firstDay =
        oneTime
            ? (occurrence.movedFrom() == null ? occurrence.scheduledFor() : occurrence.movedFrom())
            : occurrence.plannedFor();
    if (!context.admin()
        && Math.abs(java.time.temporal.ChronoUnit.DAYS.between(firstDay, date))
            > MOVE_WINDOW_DAYS) {
      throw new InvalidHouseholdException(
          "You can move your chore up to 7 days before or after its original day.");
    }
    if (!"AFTER_COMPLETION".equals(occurrence.kind()) && dayTaken(context, date)) {
      throw new InvalidHouseholdException(OCCUPIED_DAY_MESSAGE);
    }

    ZoneId zone = context.zone();
    java.time.LocalTime effectiveTime =
        time != null
            ? time
            : occurrence.dueAt() == null
                ? null
                : occurrence.dueAt().atZoneSameInstant(zone).toLocalTime();
    OffsetDateTime newDueAt = effectiveTime == null ? null : dueAt(date, effectiveTime, zone);
    boolean dateChanged = !date.equals(occurrence.scheduledFor());
    boolean dueChanged =
        occurrence.dueAt() == null
            ? newDueAt != null
            : newDueAt == null || !occurrence.dueAt().isEqual(newDueAt);
    if (!dateChanged && !dueChanged) {
      return assignmentResponse(occurrence.id(), context.actorId());
    }
    OffsetDateTime missed = missedDeadline(occurrence.dueAt(), occurrence.scheduledFor(), zone);

    if (oneTime) {
      // A one-time chore's single occurrence follows its schedule: moving it is a due-date edit
      // (same row, reminders re-planned). The first day is remembered for the "moved" hint and
      // the assignee's move window.
      ChoreSchedule schedule = context.schedule();
      Boolean cancelledThere =
          jdbc.queryForObject(
              """
                  SELECT EXISTS(SELECT 1 FROM chore_assignments
                                WHERE schedule_id=? AND id<>? AND planned_for=?)
                  """,
              Boolean.class,
              schedule.getId(),
              occurrence.id(),
              date);
      if (Boolean.TRUE.equals(cancelledThere)) {
        throw new InvalidHouseholdException(
            "The selected due date has a cancelled assignment. Choose another due date.");
      }
      schedule.setStartsOn(date);
      if (time != null) {
        schedule.setDueTime(time);
      }
      if (schedule.getEndsOn() != null && schedule.getEndsOn().isBefore(date)) {
        schedule.setEndsOn(date);
      }
      scheduleRepository.saveAndFlush(schedule);
      boolean backToFirstDay = date.equals(firstDay);
      jdbc.update(
          """
              UPDATE chore_assignments
              SET scheduled_for=?, planned_for=?, due_at=?, date_overridden=?,
                  metadata=CASE WHEN ? THEN metadata - 'movedFrom'
                                ELSE metadata || jsonb_build_object('movedFrom', ?::text) END
                           || """
              + STAYS_LATE
              + """
                  , updated_at=NOW()
              WHERE id=? AND status='PENDING'
              """,
          date,
          date,
          newDueAt,
          !backToFirstDay,
          backToFirstDay,
          firstDay.toString(),
          missed,
          missed,
          occurrence.id());
    } else {
      boolean overridden =
          !date.equals(occurrence.plannedFor())
              || !java.util.Objects.equals(effectiveTime, context.schedule().getDueTime());
      jdbc.update(
          """
              UPDATE chore_assignments
              SET scheduled_for=?, due_at=?, date_overridden=?,
                  metadata=metadata || """
              + STAYS_LATE
              + """
                  , updated_at=NOW()
              WHERE id=? AND status='PENDING'
              """,
          date,
          newDueAt,
          overridden,
          missed,
          missed,
          occurrence.id());
    }
    recordAction(occurrence.id(), "MOVE", context.actorId());
    recordTurn(
        context,
        ActivityType.TURN_MOVED,
        ActivityDetails.titled(occurrence.title())
            .turn(occurrence.id(), date, newDueAt)
            .assignees(context.assignees())
            .change(Field.DAY, occurrence.scheduledFor(), date)
            .change(Field.DUE_AT, occurrence.dueAt(), newDueAt));
    if (dueChanged) {
      // Reminders follow the new deadline: pending ones go now and the notification scheduler
      // plans replacements. Delivered reminders are never sent again.
      cancelPendingOccurrenceReminders(occurrence.id());
    }
    String newDate = DAY_FORMAT.format(date);
    if (time != null && newDueAt != null) {
      newDate = newDate + " at " + TIME_FORMAT.format(newDueAt.atZoneSameInstant(zone));
    }
    notifyAssignees(
        context,
        "CHORE_OCCURRENCE_MOVED",
        Map.of(
            "chore_name",
            occurrence.title(),
            "new_date",
            newDate,
            "notification_title",
            occurrence.title() + " moved",
            "notification_message",
            occurrence.title() + " moved to " + newDate));
    choreRequests.closeChanged(householdId, context.actorId());
    return assignmentResponse(occurrence.id(), context.actorId());
  }

  /** Skips one pending occurrence. It still counts as that person's turn in a rotation. */
  @Transactional
  public AssignmentResponse skip(
      UUID householdId, UUID assignmentId, Authentication authentication) {
    ActionContext context = lockForAction(householdId, assignmentId, authentication);
    requireAdmin(context, "skip");
    LockedOccurrence occurrence = context.occurrence();
    if ("AS_NEEDED".equals(occurrence.kind())) {
      throw new InvalidHouseholdException("A When needed chore can't be skipped.");
    }
    requirePending(occurrence, "skipped");
    jdbc.update(
        "UPDATE chore_assignments SET status='SKIPPED', updated_at=NOW() "
            + "WHERE id=? AND status='PENDING'",
        occurrence.id());
    recordAction(occurrence.id(), "SKIP", context.actorId());
    recordTurn(
        context, ActivityType.TURN_SKIPPED, turnDetails(occurrence).assignees(context.assignees()));
    cancelPendingOccurrenceReminders(occurrence.id());
    if ("AFTER_COMPLETION".equals(occurrence.kind())
        && context.schedule() != null
        && context.schedule().getKind() == ScheduleKind.AFTER_COMPLETION) {
      // The next one is counted from the day of the skip.
      continueOpenCopySeries(
          context.schedule(), context.today(), null, context.assignees(), context.actorId());
    }
    String day = DAY_FORMAT.format(occurrence.scheduledFor());
    notifyAssignees(
        context,
        "CHORE_OCCURRENCE_SKIPPED",
        Map.of(
            "chore_name",
            occurrence.title(),
            "original_day",
            day,
            "notification_title",
            occurrence.title() + " skipped",
            "notification_message",
            occurrence.title() + " on " + day + " was skipped"));
    choreRequests.closeChanged(householdId, context.actorId());
    return assignmentResponse(occurrence.id(), context.actorId());
  }

  /** Brings back a skipped occurrence while its day is today or later. */
  @Transactional
  public AssignmentResponse unskip(
      UUID householdId, UUID assignmentId, Authentication authentication) {
    ActionContext context = lockForAction(householdId, assignmentId, authentication);
    requireAdmin(context, "restore");
    LockedOccurrence occurrence = context.occurrence();
    if (!"SKIPPED".equals(occurrence.status())) {
      throw new InvalidHouseholdException("Only a skipped chore can be restored.");
    }
    if (!"CALENDAR".equals(occurrence.kind())) {
      throw new InvalidHouseholdException(
          "This chore has already moved on to its next one, so the skip can't be undone.");
    }
    if (occurrence.scheduledFor().isBefore(context.today())) {
      throw new InvalidHouseholdException("This day has passed, so the skip can't be undone.");
    }
    ChoreSchedule schedule = context.schedule();
    if (schedule != null
        && (!schedule.isActive()
            || !schedule.getChore().isActive()
            || schedule.getChore().getArchivedAt() != null)) {
      throw new InvalidHouseholdException(
          "Turn this chore back on before restoring a skipped day.");
    }
    if (schedule != null
        && !context.oneTime()
        && !occurrence.plannedFor().isBefore(context.today())
        && !producesOn(schedule, occurrence.plannedFor())) {
      throw new InvalidHouseholdException("This day is no longer part of the chore's schedule.");
    }
    if (dayTaken(context, occurrence.scheduledFor())) {
      throw new InvalidHouseholdException(OCCUPIED_DAY_MESSAGE);
    }
    jdbc.update(
        "UPDATE chore_assignments SET status='PENDING', updated_at=NOW() "
            + "WHERE id=? AND status='SKIPPED'",
        occurrence.id());
    // It isn't skipped after all: the "was skipped" line goes, with any push not yet sent
    // (deliveries and push targets cascade), as undoing a completion does with its own.
    jdbc.update(
        "DELETE FROM notifications WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=?"
            + " AND type='CHORE_OCCURRENCE_SKIPPED'",
        occurrence.id());
    recordAction(occurrence.id(), "UNSKIP", context.actorId());
    recordTurn(
        context,
        ActivityType.TURN_UNSKIPPED,
        turnDetails(occurrence).assignees(context.assignees()));
    return assignmentResponse(occurrence.id(), context.actorId());
  }

  /** Gives one pending occurrence to 1 to N current members, N being the chore's people needed. */
  @Transactional
  public AssignmentResponse reassign(
      UUID householdId, UUID assignmentId, List<UUID> userIds, Authentication authentication) {
    ActionContext context = lockForAction(householdId, assignmentId, authentication);
    requireAdmin(context, "reassign");
    LockedOccurrence occurrence = context.occurrence();
    requirePending(occurrence, "reassigned");
    int maxPeople = context.schedule() == null ? 1 : peopleNeeded(context.schedule());
    List<UUID> chosen = userIds == null ? List.of() : userIds.stream().distinct().toList();
    if (chosen.isEmpty() || chosen.size() > maxPeople || chosen.contains(null)) {
      throw new InvalidHouseholdException(
          maxPeople == 1
              ? "Choose one person for this chore."
              : "Choose between 1 and " + maxPeople + " people for this chore.");
    }
    if (activeMembersOnly(householdId, chosen).size() != chosen.size()) {
      throw new InvalidHouseholdException(
          "Everyone you choose must be a current household member.");
    }
    if ("AS_NEEDED".equals(occurrence.kind())
        && context.schedule() != null
        && !participantIds(context.schedule()).containsAll(chosen)) {
      throw new InvalidHouseholdException("Choose someone in this chore's rotation.");
    }
    List<UUID> previous = context.assignees();
    if (Set.copyOf(previous).equals(Set.copyOf(chosen))) {
      return assignmentResponse(occurrence.id(), context.actorId());
    }
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", occurrence.id());
    jdbc.update(
        """
            UPDATE chore_assignments
            SET assigned_to_user_id=?, assigned_by_user_id=?, assignees_overridden=TRUE,
                metadata=metadata - 'awayPlan', updated_at=NOW()
            WHERE id=? AND status='PENDING'
            """,
        chosen.getFirst(),
        context.actorId(),
        occurrence.id());
    insertAssignees(occurrence.id(), householdId, chosen);
    recordAction(occurrence.id(), "REASSIGN", context.actorId());
    recordTurn(
        context,
        ActivityType.TURN_REASSIGNED,
        turnDetails(occurrence).changePeople(Field.PEOPLE, previous, chosen));
    // Removed people stop getting reminders now; the scheduler plans the new people's reminders.
    cancelPendingRemindersFor(
        occurrence.id(), previous.stream().filter(userId -> !chosen.contains(userId)).toList());
    if (!"CALENDAR".equals(occurrence.kind())) {
      // A turn change: an in-app line only, and nobody's completion count changes.
      announceTurn(
          householdId,
          occurrence.id(),
          occurrence.title(),
          context.actorId(),
          chosen.stream().filter(userId -> !previous.contains(userId)).toList());
      choreRequests.closeChanged(householdId, context.actorId());
      return assignmentResponse(occurrence.id(), context.actorId());
    }
    announceOccurrenceAssignment(
        householdId,
        occurrence.id(),
        occurrence.title(),
        occurrence.scheduledFor(),
        context.actorId(),
        chosen.stream().filter(userId -> !previous.contains(userId)).toList());
    choreRequests.closeChanged(householdId, context.actorId());
    return assignmentResponse(occurrence.id(), context.actorId());
  }

  /**
   * Re-anchors a COUNT series when a series edit changes its rule or start date, so the series
   * still ends after COUNT occurrences in total. Occurrences already produced are counted: every
   * non-cancelled occurrence planned before today, plus finished ones (completed, submitted or
   * skipped) planned from today on a day the new rule no longer produces. The remainder is then
   * produced from today, anchored on the original start date so intervals keep their weeks. Without
   * COUNT the anchor is cleared.
   */
  @Transactional
  public void anchorCountRemainder(ChoreSchedule schedule) {
    RecurrenceRule rule = RecurrenceRule.parse(schedule.getRecurrenceRule());
    if (rule.count().isEmpty() || rule.isOneTime() || schedule.getId() == null) {
      schedule.setCountRebasedOn(null);
      schedule.setCountProducedBefore(null);
      return;
    }
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    Integer before =
        jdbc.queryForObject(
            """
                SELECT COUNT(*) FROM chore_assignments
                WHERE schedule_id=? AND planned_for<? AND status<>'CANCELLED'
                """,
            Integer.class,
            schedule.getId(),
            today);
    List<LocalDate> finishedLater =
        jdbc.queryForList(
            """
                SELECT planned_for FROM chore_assignments
                WHERE schedule_id=? AND planned_for>=?
                  AND status IN ('COMPLETED','SUBMITTED','SKIPPED')
                """,
            LocalDate.class,
            schedule.getId(),
            today);
    RecurrenceRule uncapped = rule.withoutCount();
    long offRule =
        finishedLater.stream()
            .filter(day -> !uncapped.occursOn(schedule.getStartsOn(), day))
            .count();
    schedule.setCountRebasedOn(today);
    schedule.setCountProducedBefore((before == null ? 0 : before) + (int) offRule);
  }

  /** Dates the schedule produces in [from, untilExclusive), honouring COUNT and its re-anchor. */
  private List<LocalDate> scheduleDates(
      ChoreSchedule schedule, LocalDate from, LocalDate untilExclusive) {
    return scheduleDates(
        RecurrenceRule.parse(schedule.getRecurrenceRule()),
        schedule.getStartsOn(),
        schedule.getCountRebasedOn(),
        schedule.getCountProducedBefore(),
        from,
        untilExclusive);
  }

  /** As above, from the schedule's rule fields (also used by the calendar's projections). */
  static List<LocalDate> scheduleDates(
      RecurrenceRule rule,
      LocalDate startsOn,
      LocalDate countRebasedOn,
      Integer countProducedBefore,
      LocalDate from,
      LocalDate untilExclusive) {
    if (rule.count().isPresent() && countRebasedOn != null && countProducedBefore != null) {
      int remaining = Math.max(0, rule.count().get() - countProducedBefore);
      if (remaining == 0) {
        return List.of();
      }
      LocalDate anchor = countRebasedOn.isAfter(startsOn) ? countRebasedOn : startsOn;
      return rule.withoutCount().datesBetween(startsOn, anchor, untilExclusive).stream()
          .limit(remaining)
          .filter(day -> !day.isBefore(from))
          .toList();
    }
    return rule.datesBetween(startsOn, from, untilExclusive);
  }

  /** Whether an active schedule's rule produces {@code date} (within its end date). */
  private boolean producesOn(ChoreSchedule schedule, LocalDate date) {
    if (!schedule.isActive()
        || !schedule.getChore().isActive()
        || schedule.getChore().getArchivedAt() != null
        || date.isBefore(schedule.getStartsOn())
        || (schedule.getEndsOn() != null && date.isAfter(schedule.getEndsOn()))) {
      return false;
    }
    return scheduleDates(schedule, date, date.plusDays(1)).contains(date);
  }

  /**
   * Whether another occurrence of the same chore already holds {@code date}: a live one (to do,
   * submitted or done) on that day, or a rule date that has not been generated yet.
   */
  private boolean dayTaken(ActionContext context, LocalDate date) {
    ChoreSchedule schedule = context.schedule();
    if (schedule == null) {
      return false;
    }
    LockedOccurrence occurrence = context.occurrence();
    return dayTaken(schedule, occurrence.id(), occurrence.plannedFor(), context.oneTime(), date);
  }

  private boolean dayTaken(
      ChoreSchedule schedule,
      UUID occurrenceId,
      LocalDate plannedFor,
      boolean oneTime,
      LocalDate date) {
    Boolean live =
        jdbc.queryForObject(
            """
                SELECT EXISTS(SELECT 1 FROM chore_assignments
                              WHERE schedule_id=? AND id<>? AND scheduled_for=?
                                AND status IN ('PENDING','SUBMITTED','COMPLETED'))
                """,
            Boolean.class,
            schedule.getId(),
            occurrenceId,
            date);
    if (Boolean.TRUE.equals(live)) {
      return true;
    }
    if (oneTime || date.equals(plannedFor)) {
      return false;
    }
    Boolean planned =
        jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM chore_assignments WHERE schedule_id=? AND planned_for=?)",
            Boolean.class,
            schedule.getId(),
            date);
    return !Boolean.TRUE.equals(planned) && producesOn(schedule, date);
  }

  private ActionContext lockForAction(
      UUID householdId, UUID assignmentId, Authentication authentication) {
    lockHousehold(householdId);
    HouseholdMembership actor = requireActiveMember(householdId, authentication);
    List<UUID> scheduleIds =
        jdbc.query(
            "SELECT schedule_id FROM chore_assignments WHERE id=? AND household_id=?",
            (rs, row) -> rs.getObject("schedule_id", UUID.class),
            assignmentId,
            householdId);
    if (scheduleIds.isEmpty()) {
      throw new ResourceNotFoundException("Assignment was not found in this household.");
    }
    ChoreSchedule schedule = null;
    if (scheduleIds.getFirst() != null) {
      schedule = scheduleRepository.findByIdForUpdate(scheduleIds.getFirst()).orElse(null);
      if (schedule != null) {
        entityManager.refresh(schedule, LockModeType.PESSIMISTIC_WRITE);
      }
    }
    LockedOccurrence occurrence =
        jdbc.queryForObject(
            """
                SELECT id, chore_id, status, scheduled_for, planned_for, due_at, title_snapshot,
                       metadata->>'movedFrom' moved_from, kind_snapshot, flagged_at,
                       metadata->>'flagDueAt' flag_due_at,
                       metadata->>'flagGaveDueAt' flag_gave_due_at
                FROM chore_assignments WHERE id=? AND household_id=? FOR UPDATE
                """,
            (rs, row) ->
                new LockedOccurrence(
                    rs.getObject("id", UUID.class),
                    rs.getObject("chore_id", UUID.class),
                    rs.getString("status"),
                    rs.getObject("scheduled_for", LocalDate.class),
                    rs.getObject("planned_for", LocalDate.class),
                    rs.getObject("due_at", OffsetDateTime.class),
                    rs.getString("title_snapshot"),
                    rs.getString("moved_from") == null
                        ? null
                        : LocalDate.parse(rs.getString("moved_from")),
                    rs.getString("kind_snapshot"),
                    rs.getObject("flagged_at", OffsetDateTime.class),
                    FlagDeadline.parse(rs.getString("flag_due_at")),
                    FlagDeadline.parse(rs.getString("flag_gave_due_at"))),
            assignmentId,
            householdId);
    UUID actorId = actor.getUser().getId();
    List<UUID> assignees = currentAssignees(assignmentId);
    ZoneId zone =
        ZoneId.of(schedule != null ? schedule.getTimezone() : actor.getHousehold().getTimezone());
    return new ActionContext(
        actorId,
        actor.getRole() == HouseholdRole.OWNER || actor.getRole() == HouseholdRole.ADMIN,
        assignees.contains(actorId),
        assignees,
        schedule,
        schedule != null && "FREQ=ONCE".equals(schedule.getRecurrenceRule()),
        occurrence,
        zone,
        LocalDate.now(clock.withZone(zone)),
        householdId);
  }

  private static void requireAdmin(ActionContext context, String verb) {
    if (!context.admin()) {
      throw new InvalidHouseholdException(
          "Only household owners and admins can " + verb + " a chore.");
    }
  }

  private static void requirePending(LockedOccurrence occurrence, String participle) {
    if (!"PENDING".equals(occurrence.status())) {
      throw new InvalidHouseholdException(
          "Only a chore that is still to do can be " + participle + ".");
    }
  }

  private static ActivityDetails turnDetails(LockedOccurrence occurrence) {
    return ActivityDetails.titled(occurrence.title())
        .turn(occurrence.id(), occurrence.scheduledFor(), occurrence.dueAt());
  }

  private void recordTurn(ActionContext context, ActivityType type, ActivityDetails details) {
    activity.record(
        context.householdId(),
        context.actorId(),
        type,
        ActivityEntity.CHORE,
        context.occurrence().choreId(),
        details);
  }

  /** Records who acted last, by id only, for audit. Nothing is logged. */
  private void recordAction(UUID occurrenceId, String action, UUID actorId) {
    jdbc.update(
        """
            UPDATE chore_assignments
            SET metadata = metadata || jsonb_build_object('lastAction', jsonb_build_object(
                    'type', ?::text, 'byUserId', ?::text, 'at', NOW()))
            WHERE id=?
            """,
        action,
        actorId.toString(),
        occurrenceId);
  }

  private List<UUID> currentAssignees(UUID occurrenceId) {
    return jdbc.queryForList(
        """
            SELECT user_id FROM chore_assignment_assignees
            WHERE assignment_id=? ORDER BY created_at, user_id
            """,
        UUID.class,
        occurrenceId);
  }

  /** Tells the occurrence's assignees about a change someone else made. */
  private void notifyAssignees(ActionContext context, String type, Map<String, String> variables) {
    List<UUID> recipients =
        context.assignees().stream().filter(userId -> !userId.equals(context.actorId())).toList();
    publishPerRecipient(
        type,
        context.actorId(),
        context.householdId(),
        context.occurrence().id(),
        variables,
        recipients);
  }

  /** CHORE_ASSIGNED for people newly given one occurrence (never the person who acted). */
  private void announceOccurrenceAssignment(
      UUID householdId,
      UUID occurrenceId,
      String title,
      LocalDate day,
      UUID actorId,
      List<UUID> recipients) {
    List<UUID> others =
        recipients.stream().filter(userId -> !userId.equals(actorId)).distinct().toList();
    publishPerRecipient(
        "CHORE_ASSIGNED",
        actorId,
        householdId,
        occurrenceId,
        Map.of(
            "chore_name",
            title,
            "notification_title",
            "Chore assigned",
            "notification_message",
            "You're assigned " + title + " on " + DAY_FORMAT.format(day) + "."),
        others);
  }

  /**
   * Publishes one event per recipient. A repeat of the same type for the same occurrence and person
   * (a second move, or being reassigned back) gets a versioned deduplication key so it is delivered
   * instead of being dropped as a duplicate of the first.
   */
  private void publishPerRecipient(
      String type,
      UUID actorId,
      UUID householdId,
      UUID occurrenceId,
      Map<String, String> variables,
      List<UUID> recipients) {
    for (UUID recipient : recipients.stream().distinct().toList()) {
      Map<String, String> eventVariables = new java.util.HashMap<>(variables);
      com.dirtyduty.app.notification.NotificationRevisions.next(
              jdbc, "CHORE_ASSIGNMENT", occurrenceId, recipient, type)
          .ifPresent(
              revision ->
                  eventVariables.put(
                      com.dirtyduty.app.notification.DefaultNotificationGenerator
                          .DEDUPLICATION_REVISION,
                      revision));
      notificationEventService.publish(
          new NotificationEvent(
              type,
              actorId,
              householdId,
              "CHORE_ASSIGNMENT",
              occurrenceId,
              "CHORE_REMINDER",
              Map.copyOf(eventVariables),
              List.of(recipient)));
    }
  }

  /** Cancels pending reminders of one occurrence for the given people only. */
  private void cancelPendingRemindersFor(UUID occurrenceId, List<UUID> userIds) {
    for (UUID userId : userIds) {
      jdbc.update(
          """
              UPDATE notifications SET status='CANCELLED'
              WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=? AND recipient_user_id=?
                AND status='PENDING' AND type IN ('CHORE_DUE_SOON','CHORE_DUE_NOW','CHORE_OVERDUE')
              """,
          occurrenceId,
          userId);
      jdbc.update(
          """
              UPDATE notification_deliveries d SET status='CANCELLED'
              FROM notifications n
              WHERE d.notification_id=n.id AND n.reference_type='CHORE_ASSIGNMENT'
                AND n.reference_id=? AND n.recipient_user_id=?
                AND n.type IN ('CHORE_DUE_SOON','CHORE_DUE_NOW','CHORE_OVERDUE')
                AND d.status IN ('PENDING','FAILED')
              """,
          occurrenceId,
          userId);
      jdbc.update(
          """
              UPDATE notification_push_delivery_targets t
              SET status='CANCELLED', next_attempt_at=NULL, updated_at=NOW()
              FROM notifications n
              WHERE t.notification_id=n.id AND n.reference_type='CHORE_ASSIGNMENT'
                AND n.reference_id=? AND n.recipient_user_id=?
                AND n.type IN ('CHORE_DUE_SOON','CHORE_DUE_NOW','CHORE_OVERDUE')
                AND t.status IN ('PENDING','FAILED')
              """,
          occurrenceId,
          userId);
    }
  }

  private static final java.time.format.DateTimeFormatter DAY_FORMAT =
      java.time.format.DateTimeFormatter.ofPattern("EEE, MMM d", java.util.Locale.ENGLISH);
  private static final java.time.format.DateTimeFormatter TIME_FORMAT =
      java.time.format.DateTimeFormatter.ofPattern("h:mm a", java.util.Locale.ENGLISH);

  private record LockedOccurrence(
      UUID id,
      UUID choreId,
      String status,
      LocalDate scheduledFor,
      LocalDate plannedFor,
      OffsetDateTime dueAt,
      String title,
      LocalDate movedFrom,
      String kind,
      OffsetDateTime flaggedAt,
      OffsetDateTime flagDueAt,
      OffsetDateTime flagGaveDueAt) {}

  private record ActionContext(
      UUID actorId,
      boolean admin,
      boolean assigned,
      List<UUID> assignees,
      ChoreSchedule schedule,
      boolean oneTime,
      LockedOccurrence occurrence,
      ZoneId zone,
      LocalDate today,
      UUID householdId) {}

  @Transactional
  public void generateHousehold(UUID householdId) {
    boolean ownsRun = beginRun();
    try {
      generateHouseholdInRun(householdId);
      choreRequests.closeChanged(householdId, null);
    } finally {
      endRun(ownsRun);
    }
  }

  private void generateHouseholdInRun(UUID householdId) {
    lockHousehold(householdId);
    // Balanced schedules go last, so their workloads include what the others assigned this run.
    List<UUID> scheduleIds =
        jdbc.query(
            "SELECT id FROM chore_schedules WHERE household_id=? AND is_active=TRUE "
                + "ORDER BY assignment_strategy='BALANCED', id FOR UPDATE",
            (rs, row) -> rs.getObject("id", UUID.class),
            householdId);
    if (scheduleIds.isEmpty()) {
      return;
    }
    List<ChoreSchedule> schedules = lockedSchedules(householdId, scheduleIds);
    LocalDate from =
        schedules.stream()
            .filter(OccurrenceService::hasSupportedRule)
            .map(schedule -> LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone()))))
            .min(java.util.Comparator.naturalOrder())
            .orElseGet(() -> LocalDate.now(clock));
    Map<UUID, List<PlannedTurns.Turn>> turns =
        plannedTurns.household(
            householdId,
            scheduleIds,
            schedules.stream()
                .filter(schedule -> "FREQ=ONCE".equals(schedule.getRecurrenceRule()))
                .map(ChoreSchedule::getId)
                .toList(),
            from);
    Map<UUID, Set<UUID>> announced = plannedTurns.announced(scheduleIds);
    for (ChoreSchedule schedule : schedules) {
      if (!hasSupportedRule(schedule)) {
        // A stored rule the parser rejects (e.g. legacy data) must not fail generation for the
        // rest of the household. Skip it: nothing new is generated and its existing occurrences
        // are left untouched. Saving still rejects such rules. Only the id is logged.
        log.warn(
            "Skipping occurrence generation for schedule {}: unsupported recurrence rule",
            schedule.getId());
        continue;
      }
      // One schedule's pass never changes another's turns, so what was read above holds for each.
      if (!settled(
          schedule,
          turns.getOrDefault(schedule.getId(), List.of()),
          announced.getOrDefault(schedule.getId(), Set.of()))) {
        synchronizeLockedSchedule(schedule, false, false);
      }
    }
  }

  /**
   * The schedules just locked, in that order, with their chores, as they are in the database now:
   * what this session had already loaded, perhaps before the lock, is read again.
   */
  private List<ChoreSchedule> lockedSchedules(UUID householdId, List<UUID> scheduleIds) {
    Set<Object> loadedBefore = new java.util.HashSet<>();
    for (Object key :
        entityManager.unwrap(org.hibernate.Session.class).getStatistics().getEntityKeys()) {
      loadedBefore.add(((org.hibernate.engine.spi.EntityKey) key).getIdentifier());
    }
    Map<UUID, ChoreSchedule> byId = new java.util.HashMap<>();
    for (ChoreSchedule schedule : scheduleRepository.findActiveWithChores(householdId)) {
      if (loadedBefore.contains(schedule.getId())) {
        entityManager.refresh(schedule);
      }
      if (loadedBefore.contains(schedule.getChore().getId())) {
        entityManager.refresh(schedule.getChore());
      }
      byId.put(schedule.getId(), schedule);
    }
    List<ChoreSchedule> schedules =
        scheduleIds.stream()
            .map(
                id -> {
                  if (!byId.containsKey(id)) {
                    throw new IllegalStateException("A locked chore schedule disappeared.");
                  }
                  return byId.get(id);
                })
            .toList();
    entityManager.refresh(schedules.getFirst().getHousehold());
    return schedules;
  }

  // ---- Someone left (leave, removal, account deletion)
  // ---------------------------------------------------------------------------------------

  /**
   * After a member left: a chore that still has people carries on with them at once, with no gaps.
   * A calendar rotation (Take turns, Week by week) is re-picked the way a join re-plans it (Week by
   * week from the next period, so whoever has this one keeps it; the leaver's own turns are always
   * re-picked); other chores only fill the turns the leaver had. A one-time chore that was only
   * theirs goes to someone still in it. Runs in the caller's transaction, under its household and
   * schedule locks.
   */
  @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
  public void replanAfterExit(ChoreSchedule schedule) {
    entityManager.refresh(schedule.getChore());
    if (!scheduleEnabled(schedule) || schedule.isNeedsSomeone() || !hasSupportedRule(schedule)) {
      return;
    }
    if ("FREQ=ONCE".equals(schedule.getRecurrenceRule())) {
      reviveExitCancelledOneTime(schedule);
      return;
    }
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    boolean rotation =
        schedule.getKind() == ScheduleKind.CALENDAR
            && schedule.getAssignmentStrategy() == AssignmentStrategy.ROUND_ROBIN;
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.BALANCED
        || schedule.getAssignmentStrategy() == AssignmentStrategy.RANDOM) {
      fillTurnsShortOfPeople(schedule, today);
    }
    replanningExit.set(true);
    try {
      synchronizeSchedule(
          schedule, rotation, false, rotation ? weekByWeekBoundary(schedule, today) : null);
    } finally {
      replanningExit.remove();
    }
  }

  /**
   * A turn for several people that the leaver shared: whoever was in it with them keeps it, and
   * someone else takes the free place. Not where an admin chose the people by hand, and not once it
   * is late: that would count against someone who never had it in time.
   */
  private void fillTurnsShortOfPeople(ChoreSchedule schedule, LocalDate today) {
    int needed = peopleNeeded(schedule);
    if (needed < 2) {
      return;
    }
    UUID householdId = schedule.getHousehold().getId();
    Map<UUID, LocalDate> turns = new LinkedHashMap<>();
    jdbc.query(
        """
            SELECT a.id, a.scheduled_for FROM chore_assignments a
            WHERE a.schedule_id=? AND a.status='PENDING' AND a.kind_snapshot='CALENDAR'
              AND a.scheduled_for>=? AND NOT a.assignees_overridden
              AND (SELECT COUNT(*) FROM chore_assignment_assignees aa
                   WHERE aa.assignment_id=a.id) BETWEEN 1 AND ?
              AND (%1$s IS NULL OR %1$s>?)
            ORDER BY a.scheduled_for, a.id
            """
            .formatted(OccurrenceCredits.DUE_AT),
        rs -> {
          turns.put(rs.getObject("id", UUID.class), rs.getObject("scheduled_for", LocalDate.class));
        },
        schedule.getId(),
        today,
        needed - 1,
        OffsetDateTime.now(clock));
    turns.forEach(
        (id, day) -> {
          List<UUID> people = new ArrayList<>(currentAssignees(id));
          Set<UUID> others = new HashSet<>(awayOn(householdId, day));
          others.addAll(people);
          List<UUID> added =
              selectedAssignees(schedule, day, others, id).stream()
                  .limit(needed - people.size())
                  .toList();
          if (added.isEmpty()) {
            return;
          }
          insertAssignees(id, householdId, added);
          people.addAll(added);
          noteAssigned(schedule, id, day, people);
        });
  }

  /** The instant and the household's day everything here is planned by. */
  OffsetDateTime now() {
    return OffsetDateTime.now(clock);
  }

  /**
   * A one-time chore that was overdue when its only person left (its turn is cancelled by the exit
   * already) goes to the next person by its way of sharing, due tomorrow at the same time: it isn't
   * late for them. With everyone away tomorrow, on the first day someone isn't. When nobody is left
   * in it, only its date moves, for whoever is chosen. Returns who has it now.
   */
  @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
  List<UUID> handOnOverdueOneTime(
      ChoreSchedule schedule, UUID occurrenceId, java.time.LocalTime dueTime) {
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    LocalDate day = today.plusDays(1);
    List<UUID> people = activeParticipants(schedule);
    if (!people.isEmpty()) {
      day =
          people.stream()
              .map(person -> backOn(schedule.getHousehold().getId(), person, today.plusDays(1)))
              .min(java.util.Comparator.naturalOrder())
              .orElseThrow();
    }
    schedule.setStartsOn(day);
    schedule.setDueTime(dueTime);
    if (schedule.getEndsOn() != null && schedule.getEndsOn().isBefore(day)) {
      schedule.setEndsOn(null);
    }
    scheduleRepository.save(schedule);
    entityManager.flush();
    jdbc.update(
        """
            UPDATE chore_assignments a
            SET scheduled_for=?, flagged_at=NULL, flagged_by_user_id=NULL,
                metadata=a.metadata - 'movedFrom' - 'lateDueAt' - 'awayPlan' - 'flagDueAt' - 'flagGaveDueAt',
                away_from_user_id=NULL,
                planned_for=CASE WHEN EXISTS (
                    SELECT 1 FROM chore_assignments o
                    WHERE o.schedule_id=a.schedule_id AND o.id<>a.id AND o.planned_for=?)
                  THEN a.planned_for ELSE ? END
            WHERE a.id=? AND a.status='CANCELLED'
            """,
        day,
        day,
        day,
        occurrenceId);
    if (people.isEmpty() || !scheduleEnabled(schedule) || schedule.isNeedsSomeone()) {
      return List.of();
    }
    reviveOneTimeOccurrence(schedule, schedule.getHousehold(), occurrenceId, true, true);
    return currentAssignees(occurrenceId);
  }

  private void reviveExitCancelledOneTime(ChoreSchedule schedule) {
    Household household = schedule.getHousehold();
    LocalDate today = LocalDate.now(clock.withZone(ZoneId.of(schedule.getTimezone())));
    if (schedule.getStartsOn().isBefore(today)) {
      return;
    }
    List<UUID> cancelled =
        jdbc.queryForList(
            """
                SELECT id FROM chore_assignments a
                WHERE a.schedule_id=? AND a.household_id=? AND a.kind_snapshot='CALENDAR'
                  AND a.scheduled_for=? AND a.status='CANCELLED' AND a.cancelled_by_membership_exit
                  AND NOT EXISTS (
                      SELECT 1 FROM chore_assignments o
                      WHERE o.schedule_id=a.schedule_id
                        AND o.status IN ('PENDING','SUBMITTED','COMPLETED','SKIPPED'))
                """,
            UUID.class,
            schedule.getId(),
            household.getId(),
            schedule.getStartsOn());
    // Who is still in it, away or not: a chore whose people are only away for now comes back
    // paused for away mode, and away mode gives it back to them when they return.
    if (cancelled.isEmpty()
        || activeMembersOnly(
                household.getId(), selectedAssignees(schedule, schedule.getStartsOn(), Set.of()))
            .isEmpty()) {
      return;
    }
    Selection selection = selection(schedule, schedule.getStartsOn());
    if (selection.paused()) {
      revivePausedForAway(schedule, cancelled.getFirst());
      return;
    }
    if (activeMembersOnly(household.getId(), selection.assignees()).isEmpty()) {
      return;
    }
    reviveOneTimeOccurrence(schedule, household, cancelled.getFirst(), true);
  }

  /**
   * A one-time chore's exit-cancelled occurrence whose people are all away on its day: back in
   * place, waiting for them (skipped for away mode, nobody told yet). {@link #applyAwayToOneTime}
   * resumes and announces it when someone can do it.
   */
  private void revivePausedForAway(ChoreSchedule schedule, UUID occurrenceId) {
    Chore chore = schedule.getChore();
    OffsetDateTime dueAt =
        schedule.getDueTime() == null
            ? null
            : dueAt(
                schedule.getStartsOn(), schedule.getDueTime(), ZoneId.of(schedule.getTimezone()));
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", occurrenceId);
    jdbc.update(
        """
            UPDATE chore_assignments
            SET status='SKIPPED', away_paused=TRUE, cancelled_by_membership_exit=FALSE,
                assigned_to_user_id=NULL, away_from_user_id=NULL, due_at=?, title_snapshot=?,
                priority_snapshot=?, difficulty_snapshot=?, estimated_minutes_snapshot=?,
                date_overridden=FALSE, assignees_overridden=FALSE,
                metadata=metadata - 'movedFrom' - 'lateDueAt', updated_at=NOW()
            WHERE id=? AND status='CANCELLED'
            """,
        dueAt,
        chore.getTitle(),
        chore.getDefaultPriority().name(),
        chore.getDifficulty(),
        chore.getEstimatedMinutes(),
        occurrenceId);
  }

  // ---- Away mode (E10)
  // ---------------------------------------------------------------------------

  /**
   * Re-plans the household after an away period was set, changed or ended: every active schedule
   * goes through the usual reconcile path. Calendar rotations are re-picked in date order (so turns
   * stay balanced) from {@code firstAffectedDay} on, the first day the away dates add: turns
   * planned before it keep their people. Null re-picks from today. When days are no longer away
   * days ({@link AwayChange#back}) nothing is re-picked but what {@link #backEarly} gives back.
   * Everything else changes only where away mode matters, and turns someone covers stay theirs.
   * Lock order: household, then each schedule, then its occurrences. {@code change} is null when no
   * dates changed.
   */
  @Transactional
  public void replanForAway(UUID householdId, LocalDate firstAffectedDay, AwayChange change) {
    boolean ownsRun = beginRun();
    PlanningRun run = planningRun.get();
    run.awayChange = change;
    run.awayReplan = true;
    if (change != null) {
      run.awayPeriods.put(householdId, change.periods());
    }
    try {
      replanForAwayInRun(householdId, firstAffectedDay, change == null || !change.back());
      choreRequests.closeChanged(householdId, null);
    } finally {
      run.awayChange = null;
      run.awayReplan = false;
      endRun(ownsRun);
    }
  }

  @Transactional
  public void replanForAway(UUID householdId, LocalDate firstAffectedDay) {
    replanForAway(householdId, firstAffectedDay, null);
  }

  private void replanForAwayInRun(
      UUID householdId, LocalDate firstAffectedDay, boolean rotationsAnew) {
    lockHousehold(householdId);
    AwayChange change = planningRun.get().awayChange;
    if (change != null && !change.back()) {
      rememberPlannedForTheirReturn(householdId, change);
    }
    List<UUID> scheduleIds =
        jdbc.queryForList(
            "SELECT id FROM chore_schedules WHERE household_id=? AND is_active=TRUE "
                + "ORDER BY assignment_strategy='BALANCED', id",
            UUID.class,
            householdId);
    for (UUID scheduleId : scheduleIds) {
      ChoreSchedule schedule =
          scheduleRepository
              .findByIdForUpdate(scheduleId)
              .orElseThrow(() -> new IllegalStateException("A locked chore schedule disappeared."));
      entityManager.refresh(schedule, LockModeType.PESSIMISTIC_WRITE);
      entityManager.refresh(schedule.getChore());
      entityManager.refresh(schedule.getHousehold());
      if (!schedule.isActive() || !hasSupportedRule(schedule)) {
        continue;
      }
      boolean rotation =
          rotationsAnew
              && schedule.getKind() == ScheduleKind.CALENDAR
              && schedule.getAssignmentStrategy() == AssignmentStrategy.ROUND_ROBIN
              && !"FREQ=ONCE".equals(schedule.getRecurrenceRule());
      synchronizeSchedule(schedule, rotation, false, rotation ? firstAffectedDay : null);
    }
  }

  /**
   * What happens to {@code userId}'s chores while away from {@code from} to {@code until}
   * (inclusive): their turns skip them, someone covers their slot in a fixed group, or the chore
   * waits until they're back. Only chores that would come to them in those dates are listed.
   */
  public record AwayEffect(
      UUID choreId,
      String title,
      String categoryIcon,
      String effect,
      LocalDate resumesOn,
      String coveredBy) {}

  public static final String SKIPS_YOU = "SKIPS_YOU";
  public static final String COVERED = "COVERED";
  public static final String PAUSED = "PAUSED";

  @Transactional(readOnly = true)
  public List<AwayEffect> awayEffects(
      UUID householdId, UUID userId, LocalDate from, LocalDate until) {
    List<UUID> scheduleIds =
        jdbc.queryForList(
            """
                SELECT s.id FROM chore_schedules s JOIN chores c ON c.id=s.chore_id
                WHERE s.household_id=? AND s.is_active AND c.is_active AND c.archived_at IS NULL
                ORDER BY LOWER(c.title), s.id
                """,
            UUID.class,
            householdId);
    Set<UUID> active =
        Set.copyOf(
            jdbc.queryForList(
                "SELECT user_id FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
                UUID.class,
                householdId));
    LocalDate returnsOn = until.plusDays(1);
    List<AwayEffect> effects = new ArrayList<>();
    for (UUID scheduleId : scheduleIds) {
      ChoreSchedule schedule = scheduleRepository.findById(scheduleId).orElse(null);
      if (schedule == null || !hasSupportedRule(schedule)) {
        continue;
      }
      List<UUID> pool = participantIds(schedule).stream().filter(active::contains).toList();
      UUID fixed = schedule.getFixedAssignee() == null ? null : schedule.getFixedAssignee().getId();
      if (!pool.contains(userId) && !userId.equals(fixed)) {
        continue;
      }
      String effect = null;
      String coveredBy = null;
      AssignmentStrategy strategy = schedule.getAssignmentStrategy();
      if (schedule.getKind() == ScheduleKind.CALENDAR) {
        LocalDate start = schedule.getStartsOn().isAfter(from) ? schedule.getStartsOn() : from;
        boolean anyDate =
            "FREQ=ONCE".equals(schedule.getRecurrenceRule())
                ? !schedule.getStartsOn().isBefore(from) && !schedule.getStartsOn().isAfter(until)
                : !start.isAfter(until) && !scheduleDates(schedule, start, returnsOn).isEmpty();
        if (!anyDate) {
          continue;
        }
        if (strategy == AssignmentStrategy.FIXED) {
          List<UUID> group = pool.subList(0, Math.min(peopleNeeded(schedule), pool.size()));
          if (!group.contains(userId)) {
            continue;
          }
          List<UUID> others = group.stream().filter(id -> !id.equals(userId)).toList();
          if (others.isEmpty()) {
            effect = PAUSED;
          } else {
            effect = COVERED;
            coveredBy = displayNames(others);
          }
        } else {
          effect = pool.size() > 1 ? SKIPS_YOU : PAUSED;
        }
      } else if (strategy == AssignmentStrategy.FIXED || pool.size() <= 1) {
        // Only them: the open copy waits for their return when it would be due while away.
        if (!userId.equals(fixed) && strategy == AssignmentStrategy.FIXED) {
          continue;
        }
        LocalDate due =
            jdbc.query(
                """
                    SELECT scheduled_for FROM chore_assignments
                    WHERE schedule_id=? AND kind_snapshot=? AND status='PENDING'
                      AND due_at IS NOT NULL
                    ORDER BY created_at DESC LIMIT 1
                    """,
                rs -> rs.next() ? rs.getObject(1, LocalDate.class) : null,
                scheduleId,
                schedule.getKind().name());
        if (due == null || due.isAfter(until)) {
          continue;
        }
        effect = PAUSED;
      } else {
        effect = SKIPS_YOU;
      }
      String icon =
          jdbc.query(
              """
                  SELECT cc.icon_key FROM chores c
                  LEFT JOIN chore_categories cc ON cc.id=c.category_id WHERE c.id=?
                  """,
              rs -> rs.next() ? rs.getString(1) : null,
              schedule.getChore().getId());
      effects.add(
          new AwayEffect(
              schedule.getChore().getId(),
              schedule.getChore().getTitle(),
              icon,
              effect,
              PAUSED.equals(effect) ? returnsOn : null,
              coveredBy));
    }
    return effects;
  }

  private String displayNames(List<UUID> userIds) {
    List<String> names =
        userIds.stream()
            .map(
                id ->
                    jdbc.query(
                        "SELECT display_name FROM users WHERE id=?",
                        rs -> rs.next() ? rs.getString(1) : "Someone",
                        id))
            .toList();
    if (names.size() <= 1) {
      return names.isEmpty() ? "" : names.getFirst();
    }
    return String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.getLast();
  }

  private static boolean hasSupportedRule(ChoreSchedule schedule) {
    if (schedule.getKind() != ScheduleKind.CALENDAR) {
      // "After it's done" and "When needed" have no rule; their settings are checked by the
      // database (ck_schedule_kind_settings).
      return true;
    }
    try {
      RecurrenceRule.parse(schedule.getRecurrenceRule());
      return true;
    } catch (InvalidHouseholdException exception) {
      return false;
    }
  }

  private void lockHousehold(UUID householdId) {
    if (jdbc.query(
            "SELECT id FROM households WHERE id=? FOR UPDATE",
            (rs, row) -> rs.getObject("id", UUID.class),
            householdId)
        .isEmpty()) {
      throw new HouseholdAccessDeniedException("You are not an ACTIVE household member.");
    }
  }

  private void synchronizeLockedSchedule(
      ChoreSchedule schedule, boolean updatePendingAssignees, boolean userInitiatedEdit) {
    synchronizeSchedule(schedule, updatePendingAssignees, userInitiatedEdit);
  }

  private List<UUID> assignmentIds(UUID householdId, LocalDate from, LocalDate until) {
    return jdbc.query(
        """
                SELECT a.id FROM chore_assignments a
                WHERE a.household_id=? AND a.scheduled_for>=? AND a.scheduled_for<?
                  AND a.status<>'CANCELLED' AND a.kind_snapshot<>'AS_NEEDED'
                  AND NOT a.away_paused
                ORDER BY a.scheduled_for, a.due_at NULLS LAST, a.id
                """,
        (rs, row) -> rs.getObject("id", UUID.class),
        householdId,
        from,
        until);
  }

  private List<UUID> overdueAssignmentIds(UUID householdId, UUID userId) {
    return jdbc.query(
        """
                SELECT a.id FROM chore_assignments a
                JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id
                WHERE a.household_id=? AND aa.user_id=?
                  AND (a.status='PENDING' OR a.status='SUBMITTED')
                  AND a.due_at IS NOT NULL AND a.due_at<?
                ORDER BY a.due_at, a.scheduled_for, a.id
                """,
        (rs, row) -> rs.getObject("id", UUID.class),
        householdId,
        userId,
        OffsetDateTime.now(clock));
  }

  private void cancelPendingNotifications(UUID assignmentId) {
    // A grouped "assigned" push not yet sent goes on for the chores still to do (F13).
    com.dirtyduty.app.notification.AssignmentNoticeGroups.handOverUnsentPush(jdbc, assignmentId);
    jdbc.update(
        """
                UPDATE notifications SET status='CANCELLED'
                WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=? AND status='PENDING'
                """,
        assignmentId);
    jdbc.update(
        """
                UPDATE notification_deliveries d
                SET status='CANCELLED', quiet_held_until=NULL, next_attempt_at=NULL
                FROM notifications n
                WHERE d.notification_id=n.id AND n.reference_type='CHORE_ASSIGNMENT'
                  AND n.reference_id=? AND d.status IN ('PENDING','FAILED')
                """,
        assignmentId);
    jdbc.update(
        """
                UPDATE notification_push_delivery_targets t
                SET status='CANCELLED', next_attempt_at=NULL, updated_at=NOW()
                FROM notifications n
                WHERE t.notification_id=n.id AND n.reference_type='CHORE_ASSIGNMENT'
                  AND n.reference_id=? AND t.status IN ('PENDING','FAILED')
                """,
        assignmentId);
  }

  private AssignmentResponse assignmentResponse(UUID id, UUID viewerId) {
    AssignmentResponse response = assignmentResponses(List.of(id), viewerId).get(id);
    if (response == null) {
      throw new org.springframework.dao.EmptyResultDataAccessException(1);
    }
    return response;
  }

  /** The lists' occurrences as the viewer sees them; one in several lists is read once. */
  private List<List<AssignmentResponse>> assignmentLists(UUID viewerId, List<List<UUID>> lists) {
    Map<UUID, AssignmentResponse> responses =
        assignmentResponses(lists.stream().flatMap(List::stream).distinct().toList(), viewerId);
    return lists.stream().map(ids -> ids.stream().map(responses::get).toList()).toList();
  }

  /** What goes with a batch of occurrences, read once for all of them. */
  private record Batch(
      Map<UUID, List<AssigneeResponse>> assignees,
      ChoreRequestService.OpenRequests requests,
      Map<UUID, List<AssignmentResponse.StepItem>> steps,
      Map<UUID, List<AssignmentResponse.Person>> credited,
      Map<UUID, List<AwayPeriods.Period>> awayPeriods) {}

  private Map<UUID, AssignmentResponse> assignmentResponses(List<UUID> ids, UUID viewerId) {
    if (ids.isEmpty()) {
      return Map.of();
    }
    Batch[] batch = new Batch[1];
    Map<UUID, AssignmentResponse> responses = new java.util.HashMap<>();
    jdbc.query(
        """
                SELECT a.id, a.household_id, a.chore_id, a.scheduled_for, a.due_at, a.status,
                       a.title_snapshot, a.priority_snapshot, a.difficulty_snapshot,
                       a.estimated_minutes_snapshot, c.name category_name, c.icon_key category_icon,
                       cc.completed_at,
                       CASE WHEN cu.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=a.household_id AND fm.user_id=cu.id AND fm.status='ACTIVE' OFFSET 0) THEN cu.display_name ELSE 'Former member' END completed_by,
                       cc.completed_by_user_id completed_by_id, cc.id completion_id,
                       (cc.completed_at AT TIME ZONE h.timezone)::date completed_on,
                       a.schedule_id, a.metadata->>'nextCopyId' next_copy_id, h.timezone,
                       (CAST(? AS timestamptz) AT TIME ZONE h.timezone)::date clock_today,
                       a.planned_for, a.date_overridden, a.assignees_overridden,
                       a.metadata->>'movedFrom' moved_from,
                       s.recurrence_rule='FREQ=ONCE' one_time,
                       s.recurrence_rule schedule_recurrence_rule, s.strategy_config->'peopleNeeded'
                           people_needed,
                       (NOW() AT TIME ZONE h.timezone)::date household_today,
                       vm.role viewer_role,
                       a.kind_snapshot, a.flagged_at, a.flagged_by_user_id,
                       a.metadata->>'flagDueAt' flag_due_at,
                       a.metadata->>'flagGaveDueAt' flag_gave_due_at,
                       """
            + OccurrenceCredits.DUE_AT
            + """
                AS judged_due_at,
                       CASE WHEN fu.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=a.household_id AND fm.user_id=fu.id AND fm.status='ACTIVE' OFFSET 0) THEN fu.display_name ELSE 'Former member' END flagged_by,
                       s.interval_count, s.interval_unit,
                       s.backstop_days, s.due_time schedule_due_time,
                       COALESCE(jsonb_exists(s.strategy_config->'participantUserIds', ?::text), FALSE)
                           viewer_participant,
                       ld.completed_at last_done_at, ld.completed_by_user_id last_done_by_id,
                       ld.display_name last_done_by, ld.completion_id last_done_completion_id,
                       a.away_from_user_id,
                       CASE WHEN au.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=a.household_id AND fm.user_id=au.id AND fm.status='ACTIVE' OFFSET 0) THEN au.display_name ELSE 'Former member' END away_from_name,
                       a.metadata->'requestNote'->>'type' request_note_type,
                       a.metadata->'requestNote'->>'userId' request_note_user,
                       s.strategy_config->>'rotationWeeks' rotation_weeks,
                       s.strategy_config->>'rotationStartsOn' rotation_starts_on,
                       -- As PlannedTurns.SLOT.
                       COALESCE(NULLIF(COALESCE(a.metadata->'awayPlan'->>'slot', a.away_from_user_id::text), '')::uuid,
                           a.assigned_to_user_id) week_owner_id,
                       CASE WHEN wo.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=a.household_id AND fm.user_id=wo.id AND fm.status='ACTIVE' OFFSET 0) THEN wo.display_name ELSE 'Former member' END week_owner_name,
                       a.steps_total, a.steps_ticked, ch.reminder_mode
                -- OFFSET 0 in the name checks: without it PostgreSQL first reads every home's
                -- memberships into memory, to look up the handful of people here.
                -- The picked ids come first. PostgreSQL only reorders the first 8 tables of a join, so
                -- with the ids in the WHERE it read every household's occurrences to find these.
                FROM unnest(CAST(? AS uuid[])) picked(id)
                JOIN chore_assignments a ON a.id=picked.id
                LEFT JOIN users au ON au.id=a.away_from_user_id
                LEFT JOIN users wo ON wo.id=COALESCE(NULLIF(COALESCE(a.metadata->'awayPlan'->>'slot', a.away_from_user_id::text), '')::uuid,
                    a.assigned_to_user_id)
                JOIN chores ch ON ch.id=a.chore_id
                JOIN households h ON h.id=a.household_id
                LEFT JOIN chore_schedules s ON s.id=a.schedule_id
                LEFT JOIN household_memberships vm
                    ON vm.household_id=a.household_id AND vm.user_id=? AND vm.status='ACTIVE'
                LEFT JOIN chore_categories c ON c.id=ch.category_id
                LEFT JOIN LATERAL (SELECT id, completed_at, completed_by_user_id
                                   FROM chore_completions WHERE assignment_id=a.id
                                   ORDER BY completed_at DESC, attempt_number DESC LIMIT 1) cc
                    ON TRUE
                LEFT JOIN users cu ON cu.id=cc.completed_by_user_id
                LEFT JOIN users fu ON fu.id=a.flagged_by_user_id
                LEFT JOIN LATERAL (
                    SELECT c2.completed_at, c2.completed_by_user_id,
                           CASE WHEN u2.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=a.household_id AND fm.user_id=u2.id AND fm.status='ACTIVE' OFFSET 0) THEN u2.display_name ELSE 'Former member' END display_name,
                           c2.id completion_id
                    FROM chore_assignments a2
                    JOIN chore_completions c2 ON c2.assignment_id=a2.id
                    JOIN users u2 ON u2.id=c2.completed_by_user_id
                    -- The kind here too, not only in ON: PostgreSQL would first read the whole
                    -- history of every scheduled chore and then drop it.
                    WHERE a.kind_snapshot<>'CALENDAR'
                      AND a2.schedule_id=a.schedule_id AND a2.status='COMPLETED' AND a2.id<>a.id
                      -- Before this one when it is done; any time while it is open (no NOW():
                      -- completion times come from the app's clock, not the database's).
                      AND (cc.completed_at IS NULL OR c2.completed_at <= cc.completed_at)
                    ORDER BY c2.completed_at DESC LIMIT 1) ld
                    ON a.kind_snapshot<>'CALENDAR' AND a.schedule_id IS NOT NULL
                """,
        rs -> {
          if (batch[0] == null) {
            // After the occurrences themselves: one completed in between must not come back as
            // done with the credits it had before.
            batch[0] =
                new Batch(
                    assigneesOf(ids),
                    choreRequests.openFor(ids),
                    choreSteps.itemsFor(ids),
                    creditedPeople(ids),
                    new java.util.HashMap<>());
          }
          AssignmentResponse response = mapAssignment(rs, viewerId, batch[0]);
          responses.put(response.id(), response);
        },
        OffsetDateTime.now(clock),
        viewerId.toString(),
        PlannedTurns.array(ids),
        viewerId);
    return responses;
  }

  private Map<UUID, List<AssigneeResponse>> assigneesOf(List<UUID> ids) {
    Map<UUID, List<AssigneeResponse>> assignees = new java.util.HashMap<>();
    jdbc.query(
        """
            SELECT aa.assignment_id, aa.user_id, CASE WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=aa.household_id AND fm.user_id=u.id AND fm.status='ACTIVE' OFFSET 0) THEN u.display_name ELSE 'Former member' END display_name
            FROM chore_assignment_assignees aa
            JOIN users u ON u.id=aa.user_id
            WHERE aa.assignment_id IN (SELECT unnest(CAST(? AS uuid[])))
            ORDER BY aa.created_at, aa.user_id
            """,
        rs -> {
          assignees
              .computeIfAbsent(rs.getObject("assignment_id", UUID.class), id -> new ArrayList<>())
              .add(
                  new AssigneeResponse(
                      rs.getObject("user_id", UUID.class), rs.getString("display_name")));
        },
        PlannedTurns.array(ids));
    return assignees;
  }

  /** The read side of uncomplete's week and series checks, for a same-day completion. */
  private boolean undoStillPossible(ResultSet rs, UUID householdId, UUID assignmentId, String kind)
      throws SQLException {
    UUID completionId = rs.getObject("completion_id", UUID.class);
    if (completionUndo.scoringWeekClosed(
        householdId, completionId, ZoneId.of(rs.getString("timezone")))) {
      return false;
    }
    UUID scheduleId = rs.getObject("schedule_id", UUID.class);
    if ("CALENDAR".equals(kind) || scheduleId == null) {
      return true;
    }
    return !successor(
            scheduleId,
            assignmentId,
            rs.getString("next_copy_id"),
            rs.getObject("completed_at", OffsetDateTime.class),
            false)
        .moved();
  }

  private AssignmentResponse mapAssignment(ResultSet rs, UUID viewerId, Batch batch)
      throws SQLException {
    UUID id = rs.getObject("id", UUID.class);
    UUID householdId = rs.getObject("household_id", UUID.class);
    List<AssigneeResponse> assignees = List.copyOf(batch.assignees().getOrDefault(id, List.of()));
    OffsetDateTime dueAt = rs.getObject("due_at", OffsetDateTime.class);
    String dbStatus = rs.getString("status");
    boolean pending = "PENDING".equals(dbStatus) || "SUBMITTED".equals(dbStatus);
    String kind = rs.getString("kind_snapshot");
    boolean openCopyKind = !"CALENDAR".equals(kind);
    boolean viewerMember = rs.getString("viewer_role") != null;
    boolean viewerOnIt = assignees.stream().anyMatch(a -> a.userId().equals(viewerId));
    // "When needed": anyone in the rotation may do it, and credit goes to whoever does. Anything
    // else only its assignees (covering for someone away and an accepted hand-off or swap make
    // you one); the same people tick its steps.
    boolean canComplete =
        pending
            && (viewerOnIt
                || ("AS_NEEDED".equals(kind)
                    && viewerMember
                    && rs.getBoolean("viewer_participant")));
    // Undo: whoever did it, until midnight household-local on the day they did it, while its week
    // is open and its series hasn't moved on (as uncomplete checks again when it is pressed).
    boolean canUndo =
        "COMPLETED".equals(dbStatus)
            && viewerId.equals(rs.getObject("completed_by_id", UUID.class))
            && rs.getObject("completed_on", LocalDate.class) != null
            && rs.getObject("completed_on", LocalDate.class)
                .equals(rs.getObject("clock_today", LocalDate.class))
            && undoStillPossible(rs, householdId, id, kind);
    boolean overdue = pending && dueAt != null && dueAt.isBefore(OffsetDateTime.now(clock));
    LocalDate scheduledFor = rs.getObject("scheduled_for", LocalDate.class);
    LocalDate original = originalDate(rs, scheduledFor);
    boolean viewerAssigned = assignees.stream().anyMatch(a -> a.userId().equals(viewerId));
    AssignmentResponse.Actions actions =
        actionsFor(
            dbStatus,
            "OWNER".equals(rs.getString("viewer_role"))
                || "ADMIN".equals(rs.getString("viewer_role")),
            viewerAssigned,
            rs.getObject("household_today", LocalDate.class),
            scheduledFor,
            original == null ? rs.getObject("planned_for", LocalDate.class) : original,
            peopleNeeded(rs.getString("people_needed")),
            kind,
            viewerMember);
    // Remind a housemate (the same flag as "Needs doing"): their scheduled chore, once overdue.
    boolean canRemind =
        pending
            && !"AS_NEEDED".equals(kind)
            && viewerMember
            && !viewerOnIt
            && !assignees.isEmpty()
            && overdue;
    actions = actions.with(actions.canFlag() || canRemind, canUndo);
    AssignmentResponse.Person turn =
        openCopyKind && pending && !assignees.isEmpty()
            ? new AssignmentResponse.Person(
                assignees.getFirst().userId(), assignees.getFirst().displayName())
            : null;
    AssignmentResponse.LastDone lastDone =
        openCopyKind && rs.getObject("last_done_at") != null
            ? new AssignmentResponse.LastDone(
                rs.getObject("last_done_at", OffsetDateTime.class),
                rs.getObject("last_done_by_id", UUID.class),
                rs.getString("last_done_by"),
                rs.getObject("last_done_completion_id", UUID.class),
                null)
            : null;
    AssignmentResponse.Flag flag =
        pending && rs.getObject("flagged_at") != null
            ? new AssignmentResponse.Flag(
                rs.getObject("flagged_at", OffsetDateTime.class),
                rs.getObject("flagged_by_user_id", UUID.class),
                rs.getString("flagged_by"))
            : null;
    java.sql.Time scheduleDueTime = rs.getTime("schedule_due_time");
    AssignmentResponse.Repeat repeat =
        openCopyKind
            ? new AssignmentResponse.Repeat(
                (Integer) rs.getObject("interval_count"),
                rs.getString("interval_unit"),
                (Integer) rs.getObject("backstop_days"),
                scheduleDueTime == null
                    ? null
                    : scheduleDueTime
                        .toLocalTime()
                        .format(java.time.format.DateTimeFormatter.ofPattern("HH:mm")))
            : null;
    return new AssignmentResponse(
        id,
        householdId,
        rs.getObject("chore_id", UUID.class),
        rs.getString("category_name"),
        rs.getString("category_icon"),
        rs.getString("title_snapshot"),
        scheduledFor,
        dueAt,
        switch (dbStatus) {
          case "COMPLETED", "CANCELLED", "SKIPPED" -> dbStatus;
          default -> "PENDING";
        },
        ChorePriority.valueOf(rs.getString("priority_snapshot")),
        rs.getShort("difficulty_snapshot"),
        (Integer) rs.getObject("estimated_minutes_snapshot"),
        assignees,
        canComplete,
        overdue,
        FlagDeadline.fromFlag(
            kind,
            dbStatus,
            rs.getObject("flagged_at", OffsetDateTime.class),
            FlagDeadline.parse(rs.getString("flag_due_at")),
            dueAt),
        FlagDeadline.timeFromFlag(
            kind,
            dbStatus,
            rs.getObject("flagged_at", OffsetDateTime.class),
            FlagDeadline.parse(rs.getString("flag_gave_due_at")),
            dueAt),
        rs.getObject("completed_at", OffsetDateTime.class),
        rs.getString("completed_by"),
        rs.getObject("completed_by_id", UUID.class),
        original,
        rs.getBoolean("date_overridden"),
        rs.getBoolean("assignees_overridden"),
        actions,
        kind,
        turn,
        lastDone,
        flag,
        repeat,
        pending && !assignees.isEmpty() && rs.getObject("away_from_user_id") != null
            ? new AssignmentResponse.Person(
                rs.getObject("away_from_user_id", UUID.class), rs.getString("away_from_name"))
            : null,
        choreRequests.stateFor(
            batch.requests(),
            id,
            viewerId,
            dbStatus,
            kind,
            // Past its deadline it's too late to ask anyone.
            viewerAssigned && !overdue,
            rs.getString("request_note_type"),
            rs.getString("request_note_user") == null
                ? null
                : UUID.fromString(rs.getString("request_note_user"))),
        pending && !rs.getBoolean("assignees_overridden") ? week(rs) : null,
        // Checklist (E12): who can tick is who is doing it.
        ChoreStepService.stateFor(
            batch.steps().getOrDefault(id, List.of()),
            pending,
            canComplete,
            (Integer) rs.getObject("steps_total"),
            (Integer) rs.getObject("steps_ticked")),
        rs.getString("reminder_mode"),
        null,
        "COMPLETED".equals(dbStatus)
            ? batch.credited().getOrDefault(rs.getObject("completion_id", UUID.class), List.of())
            : List.of(),
        // "Who did it?" leaves out the others on a shared turn who are away (awayForCredit).
        pending && assignees.size() > 1 && viewerOnIt
            ? awayForCredit(
                    batch.awayPeriods().computeIfAbsent(householdId, awayPeriods::household),
                    dueAt,
                    scheduledFor,
                    ZoneId.of(rs.getString("timezone")),
                    // Offered as if done now.
                    clock.instant())
                .stream()
                .filter(userId -> assignees.stream().anyMatch(a -> a.userId().equals(userId)))
                .sorted()
                .toList()
            : List.of(),
        // A calendar chore's repeat, for "Kitchen · every day" (Who did it? header).
        "CALENDAR".equals(kind) ? rs.getString("schedule_recurrence_rule") : null,
        lateFrom(rs));
  }

  /** Everyone each completion is credited to, whoever marked it first, then by name. */
  private Map<UUID, List<AssignmentResponse.Person>> creditedPeople(List<UUID> occurrenceIds) {
    Map<UUID, List<AssignmentResponse.Person>> credited = new java.util.HashMap<>();
    jdbc.query(
        """
            SELECT cr.completion_id, cr.user_id,
                   CASE WHEN EXISTS (SELECT 1 FROM household_memberships fm
                                     WHERE fm.household_id=cr.household_id AND fm.user_id=u.id
                                       AND fm.status='ACTIVE' OFFSET 0)
                        THEN u.display_name ELSE 'Former member' END display_name
            FROM completion_credits cr
            JOIN chore_completions c ON c.id=cr.completion_id
            JOIN users u ON u.id=cr.user_id
            WHERE c.assignment_id IN (SELECT unnest(CAST(? AS uuid[])))
            ORDER BY cr.user_id=c.completed_by_user_id DESC, u.display_name, cr.user_id
            """,
        rs -> {
          credited
              .computeIfAbsent(rs.getObject("completion_id", UUID.class), id -> new ArrayList<>())
              .add(
                  new AssignmentResponse.Person(
                      rs.getObject("user_id", UUID.class), rs.getString("display_name")));
        },
        PlannedTurns.array(occurrenceIds));
    return credited;
  }

  /** Week by week: whose period this occurrence is in, and its last day; null otherwise. */
  private static AssignmentResponse.Week week(ResultSet rs) throws SQLException {
    if (!"CALENDAR".equals(rs.getString("kind_snapshot"))
        || rs.getString("rotation_weeks") == null
        || rs.getString("rotation_starts_on") == null
        || rs.getObject("week_owner_id") == null) {
      return null;
    }
    Map<String, Object> config =
        Map.of(
            RotationConfig.WEEKS,
            Integer.parseInt(rs.getString("rotation_weeks")),
            RotationConfig.STARTS_ON,
            rs.getString("rotation_starts_on"));
    Integer weeks = RotationConfig.weeks(config);
    LocalDate anchor = RotationConfig.startsOn(config);
    if (weeks == null || anchor == null) {
      return null;
    }
    LocalDate planned = rs.getObject("planned_for", LocalDate.class);
    if (planned.isBefore(anchor)) {
      // Planned before the chore became Week by week (this week, after a switch): no one's week.
      return null;
    }
    return new AssignmentResponse.Week(
        new AssignmentResponse.Person(
            rs.getObject("week_owner_id", UUID.class), rs.getString("week_owner_name")),
        RotationConfig.nextBoundary(anchor, weeks, planned).minusDays(1));
  }

  /**
   * The day an occurrence was originally due when it has been moved to another day, else null. A
   * recurring occurrence keeps its planned date; a one-time chore's single occurrence follows its
   * due date, so the day before its first move is kept in metadata.
   */
  private static LocalDate originalDate(ResultSet rs, LocalDate scheduledFor) throws SQLException {
    if ("AS_NEEDED".equals(rs.getString("kind_snapshot"))) {
      // A When needed chore is never moved; a "Needs doing" flag brings its day forward.
      return null;
    }
    LocalDate original =
        rs.getBoolean("one_time")
            ? (rs.getString("moved_from") == null
                ? null
                : LocalDate.parse(rs.getString("moved_from")))
            : rs.getObject("planned_for", LocalDate.class);
    return original == null || original.equals(scheduledFor) ? null : original;
  }

  /**
   * What the viewer may do with one occurrence. Only PENDING occurrences (overdue included) can be
   * moved, skipped or reassigned. The assignee may move their own within {@link #MOVE_WINDOW_DAYS}
   * of the original date and never before today; OWNER and ADMIN may move to any day from today.
   */
  static AssignmentResponse.Actions actionsFor(
      String status,
      boolean admin,
      boolean assigned,
      LocalDate today,
      LocalDate scheduledFor,
      LocalDate anchor,
      int peopleNeeded) {
    return actionsFor(
        status, admin, assigned, today, scheduledFor, anchor, peopleNeeded, "CALENDAR", true);
  }

  /**
   * Per kind: AFTER_COMPLETION allows move, skip and reassign on the open copy, never unskip (the
   * series has moved on). AS_NEEDED allows reassign (whose turn it is) and "Needs doing" only.
   */
  static AssignmentResponse.Actions actionsFor(
      String status,
      boolean admin,
      boolean assigned,
      LocalDate today,
      LocalDate scheduledFor,
      LocalDate anchor,
      int peopleNeeded,
      String kind,
      boolean member) {
    boolean open = "PENDING".equals(status) || "SUBMITTED".equals(status);
    if ("AS_NEEDED".equals(kind)) {
      return new AssignmentResponse.Actions(
          false, false, false, "PENDING".equals(status) && admin, null, null, 1, open && member);
    }
    boolean calendar = !"AFTER_COMPLETION".equals(kind);
    boolean pending = "PENDING".equals(status);
    LocalDate earliest = null;
    LocalDate latest = null;
    boolean canMove = false;
    if (pending && admin) {
      canMove = true;
      earliest = today;
    } else if (pending && assigned) {
      LocalDate windowStart = anchor.minusDays(MOVE_WINDOW_DAYS);
      earliest = windowStart.isBefore(today) ? today : windowStart;
      latest = anchor.plusDays(MOVE_WINDOW_DAYS);
      canMove = !latest.isBefore(earliest);
      if (!canMove) {
        earliest = null;
        latest = null;
      }
    }
    return new AssignmentResponse.Actions(
        canMove,
        pending && admin,
        calendar && admin && "SKIPPED".equals(status) && !scheduledFor.isBefore(today),
        pending && admin,
        earliest,
        latest,
        peopleNeeded,
        false);
  }

  private static int peopleNeeded(String value) {
    try {
      return value == null ? 1 : Math.max(1, Integer.parseInt(value.trim()));
    } catch (NumberFormatException exception) {
      return 1;
    }
  }

  private void ensureLegacyAssigneeRelation(UUID assignmentId, UUID householdId) {
    jdbc.update(
        """
                INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)
                SELECT household_id, id, assigned_to_user_id FROM chore_assignments
                WHERE id=? AND household_id=? AND assigned_to_user_id IS NOT NULL
                ON CONFLICT (assignment_id, user_id) DO NOTHING
                """,
        assignmentId,
        householdId);
  }

  private String status(UUID occurrenceId) {
    return jdbc.queryForObject(
        "SELECT status FROM chore_assignments WHERE id=?", String.class, occurrenceId);
  }

  /**
   * Who does the occurrence on {@code date}, with members away that day left out (E10). {@code
   * awayFrom} is the away member whose slot someone else covers; {@code paused} means everyone who
   * would do it is away, so the occurrence waits (skipped, counted for nobody).
   */
  record Selection(List<UUID> assignees, UUID awayFrom, boolean paused) {}

  Selection selection(ChoreSchedule schedule, LocalDate date) {
    return selection(schedule, date, null);
  }

  /** One pick that reads the schedule's history once, however often the pick looks at it. */
  private Selection selectionOnce(ChoreSchedule schedule, LocalDate date, UUID exclude) {
    holdHistory(schedule);
    try {
      return selection(schedule, date, exclude);
    } finally {
      releaseHistory();
    }
  }

  /**
   * As above; {@code exclude} is the occurrence being re-picked (Balanced leaves its effort out).
   */
  private Selection selection(ChoreSchedule schedule, LocalDate date, UUID exclude) {
    Set<UUID> away = awayOn(schedule.getHousehold().getId(), date);
    if (away.isEmpty()) {
      return new Selection(selectedAssignees(schedule, date, Set.of(), exclude), null, false);
    }
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.RANDOM) {
      // Away members are simply left out of the draw.
      List<UUID> drawn = selectedAssignees(schedule, date, away);
      boolean anyone = !selectedAssignees(schedule, date, Set.of()).isEmpty();
      return new Selection(drawn, null, drawn.isEmpty() && anyone);
    }
    List<UUID> usual = selectedAssignees(schedule, date, Set.of(), exclude);
    UUID awayFrom = usual.stream().filter(away::contains).findFirst().orElse(null);
    if (awayFrom == null) {
      // Nobody it would go to is away: the usual pick, unchanged.
      return new Selection(usual, null, false);
    }
    List<UUID> covered = selectedAssignees(schedule, date, away, exclude);
    return covered.isEmpty()
        ? new Selection(List.of(), null, true)
        : new Selection(covered, awayFrom, false);
  }

  // ---- Balanced (E8)
  // ------------------------------------------------------------------------------------

  /**
   * The household's Balanced workloads for this run, read once and then kept up to date as
   * occurrences are assigned. Outside a run they are read for this one pick.
   */
  private EffortLedger.Workloads workloads(ChoreSchedule schedule) {
    UUID householdId = schedule.getHousehold().getId();
    PlanningRun run = planningRun.get();
    EffortLedger.Workloads cached = run == null ? null : run.workloads.get(householdId);
    if (cached != null) {
      return cached;
    }
    ZoneId zone = ZoneId.of(schedule.getTimezone());
    OffsetDateTime now = OffsetDateTime.now(clock);
    EffortLedger.Workloads loaded =
        effortLedger.workloads(householdId, zone, LocalDate.now(clock.withZone(zone)), now);
    if (run != null) {
      run.workloads.put(householdId, loaded);
    }
    return loaded;
  }

  /**
   * Balanced: the {@code count} people (from {@code eligible}, in participant order) with the least
   * effort per present day lately for an occurrence on {@code day}. See {@link
   * EffortLedger.Workloads#workload}.
   */
  private List<UUID> balancedPick(
      ChoreSchedule schedule, List<UUID> eligible, LocalDate day, int count, UUID exclude) {
    EffortLedger.Workloads workloads = workloads(schedule);
    Map<UUID, OffsetDateTime> lastDone =
        schedule.getId() == null
            ? Map.of()
            : workloads.lastDone(schedule.getId(), this::lastCompletions);
    return workloads.pick(
        eligible, day == null ? workloads.today() : day, count, lastDone, exclude);
  }

  /**
   * Keeps this run's Balanced workloads in step after an occurrence's people changed (an empty
   * list: it no longer counts for anyone). Nothing to do when no workloads were read yet: they will
   * be read from the database, which already has the change.
   */
  private void noteAssigned(
      ChoreSchedule schedule, UUID occurrenceId, LocalDate day, List<UUID> assignees) {
    PlanningRun run = planningRun.get();
    EffortLedger.Workloads cached =
        run == null ? null : run.workloads.get(schedule.getHousehold().getId());
    if (cached != null) {
      cached.assigned(occurrenceId, day, schedule.getChore().getDifficulty(), assignees);
    }
  }

  private boolean isAwayPaused(UUID occurrenceId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT away_paused FROM chore_assignments WHERE id=?", Boolean.class, occurrenceId));
  }

  /** Everyone who would do it is away: it waits, skipped, with no people and no reminders. */
  private void pauseForAway(UUID occurrenceId) {
    jdbc.update("DELETE FROM chore_assignment_assignees WHERE assignment_id=?", occurrenceId);
    jdbc.update(
        """
            UPDATE chore_assignments
            SET status='SKIPPED', away_paused=TRUE, assigned_to_user_id=NULL,
                away_from_user_id=NULL, metadata=metadata #- '{awayPlan,slot}', updated_at=NOW()
            WHERE id=? AND status='PENDING'
            """,
        occurrenceId);
    cancelPendingOccurrenceReminders(occurrenceId);
  }

  /** A paused occurrence whose people are back (or whose dates changed) is pending again. */
  private void resumeAwayPaused(
      ChoreSchedule schedule, UUID occurrenceId, LocalDate day, Selection selection) {
    int resumed =
        jdbc.update(
            """
                UPDATE chore_assignments
                SET status='PENDING', away_paused=FALSE, assigned_to_user_id=?,
                    away_from_user_id=?, metadata=metadata #- '{awayPlan,slot}',
                    updated_at=NOW()
                WHERE id=? AND status='SKIPPED' AND away_paused
                """,
            selection.assignees().isEmpty() ? null : selection.assignees().getFirst(),
            selection.awayFrom(),
            occurrenceId);
    if (resumed == 1) {
      insertAssignees(occurrenceId, schedule.getHousehold().getId(), selection.assignees());
      labelCover(schedule, occurrenceId, day);
    }
  }

  private List<UUID> selectedAssignees(ChoreSchedule schedule, LocalDate date) {
    return selection(schedule, date).assignees();
  }

  private List<UUID> selectedAssignees(ChoreSchedule schedule, LocalDate date, Set<UUID> away) {
    return selectedAssignees(schedule, date, away, null);
  }

  private List<UUID> selectedAssignees(
      ChoreSchedule schedule, LocalDate date, Set<UUID> away, UUID exclude) {
    int needed = peopleNeeded(schedule);
    List<UUID> pool = new ArrayList<>(participantIds(schedule));
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.ROUND_ROBIN
        && isWeekByWeek(schedule)) {
      return weekByWeekPick(schedule, date, pool, away);
    }
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.FIXED) {
      if (pool.isEmpty() && schedule.getFixedAssignee() != null) {
        pool = List.of(schedule.getFixedAssignee().getId());
      }
      // A fixed group carries on without an away member; nobody else steps in.
      return pool.subList(0, Math.min(needed, pool.size())).stream()
          .filter(userId -> !away.contains(userId))
          .toList();
    }
    pool.removeIf(away::contains);
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.BALANCED) {
      // Only active members can be picked; they are kept in participant order for ties.
      pool = new ArrayList<>(activeMembersOnly(schedule.getHousehold().getId(), pool));
    }
    // With fewer people available than needed, as many as are available do it.
    int available = Math.min(needed, pool.size());
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.BALANCED) {
      return available == 0 ? List.of() : balancedPick(schedule, pool, date, available, exclude);
    }
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.RANDOM) {
      Collections.shuffle(pool, RANDOM);
      return List.copyOf(pool.subList(0, available));
    }
    if (schedule.getAssignmentStrategy() == AssignmentStrategy.ROUND_ROBIN) {
      if (available == 0) {
        return List.of();
      }
      PlannedTurns.History history = history(schedule);
      Map<UUID, Integer> standing = calendarStanding(schedule, history, date);
      List<Integer> counts = pool.stream().map(userId -> standing.getOrDefault(userId, 0)).toList();
      Map<String, Integer> pairCounts = history.pairsBefore(date);
      return rotate(pool, available, occurrenceIndex(schedule, date), counts, pairCounts);
    }
    return List.of();
  }

  // ---- Week by week and "everyone"
  // ---------------------------------------------------------------------------------

  static LocalDate min(LocalDate first, LocalDate second) {
    return first.isBefore(second) ? first : second;
  }

  private static boolean isWeekByWeek(ChoreSchedule schedule) {
    return schedule.getKind() == ScheduleKind.CALENDAR
        && RotationConfig.weeks(schedule.getStrategyConfig()) != null
        && RotationConfig.startsOn(schedule.getStrategyConfig()) != null;
  }

  /** The next Week by week period boundary after {@code today}, or null for other chores. */
  private static LocalDate weekByWeekBoundary(ChoreSchedule schedule, LocalDate today) {
    if (!isWeekByWeek(schedule)) {
      return null;
    }
    return RotationConfig.nextBoundary(
        RotationConfig.startsOn(schedule.getStrategyConfig()),
        RotationConfig.weeks(schedule.getStrategyConfig()),
        today);
  }

  /**
   * Week by week on {@code date}: the period's owner, unless they are away that day, when {@link
   * #weekCover} says who covers it (the owner keeps the rest of the period). Nobody, when everyone
   * is away.
   */
  private List<UUID> weekByWeekPick(
      ChoreSchedule schedule, LocalDate date, List<UUID> pool, Set<UUID> away) {
    if (pool.isEmpty()) {
      return List.of();
    }
    UUID owner = weekOwner(schedule, date, pool);
    if (!away.contains(owner)) {
      return List.of(owner);
    }
    int weeks = RotationConfig.weeks(schedule.getStrategyConfig());
    LocalDate anchor = RotationConfig.startsOn(schedule.getStrategyConfig());
    LocalDate start = RotationConfig.periodStart(anchor, weeks, date);
    LocalDate next = start.plusWeeks(weeks);
    List<AwayPeriods.Period> periods = awayPeriodsOf(schedule.getHousehold().getId());
    PlannedTurns.History history = history(schedule);
    PlannedTurns.History others = history.without(start, next);
    Map<UUID, Integer> standing = new java.util.HashMap<>(calendarStanding(schedule, others, next));
    if (!isAwayThroughout(owner, start, next, periods)) {
      standing.merge(owner, 1, Integer::sum);
    }
    return weekCover(
        pool,
        owner,
        away,
        date,
        next,
        periods,
        history.coverer(owner, start, date),
        history.doers(start.minusWeeks(weeks), start),
        weekOwner(schedule, next, pool, others, standing));
  }

  /** Whether {@code person} is away on every day of {@code [from, until)}. */
  static boolean isAwayThroughout(
      UUID person, LocalDate from, LocalDate until, List<AwayPeriods.Period> periods) {
    return from.datesUntil(until)
        .allMatch(day -> AwayPeriods.awayOn(periods, day).contains(person));
  }

  /**
   * Who covers a Week by week period's {@code date} for its {@code owner}: whoever covers it
   * already ({@code covering}), so one person has all of it if they can. Otherwise someone free who
   * didn't have the period before ({@code before}) and doesn't have the one after ({@code after});
   * only when nobody else is free, one of them. Among equals, someone free on all of the owner's
   * away days until {@code next}, then rotation order from the owner.
   */
  static List<UUID> weekCover(
      List<UUID> pool,
      UUID owner,
      Set<UUID> away,
      LocalDate date,
      LocalDate next,
      List<AwayPeriods.Period> periods,
      UUID covering,
      Set<UUID> before,
      UUID after) {
    if (covering != null && pool.contains(covering) && !away.contains(covering)) {
      return List.of(covering);
    }
    List<Set<UUID>> awayDays =
        date.datesUntil(next)
            .map(day -> AwayPeriods.awayOn(periods, day))
            .filter(day -> day.contains(owner))
            .toList();
    int start = pool.indexOf(owner);
    return java.util.stream.IntStream.range(1, pool.size())
        .mapToObj(step -> pool.get(Math.floorMod(start + step, pool.size())))
        .filter(person -> !away.contains(person))
        .min(
            java.util.Comparator.<UUID>comparingInt(
                    person -> (before.contains(person) ? 1 : 0) + (person.equals(after) ? 1 : 0))
                .thenComparing(person -> awayDays.stream().anyMatch(day -> day.contains(person))))
        .map(List::of)
        .orElse(List.of());
  }

  /**
   * Who has the Week by week period holding {@code date}: whoever has an earlier day of it (covered
   * days count for the person they cover for; days given away by hand don't count), so a period
   * never changes hands part way through. Otherwise the usual rotation rule, counting one turn per
   * period: the fewest periods (plus offsets and away credit), ties in rotation order.
   */
  private UUID weekOwner(ChoreSchedule schedule, LocalDate date, List<UUID> pool) {
    return weekOwner(schedule, date, pool, history(schedule), null);
  }

  /** As above from {@code history}; {@code known} null reads the rotation's own. */
  private UUID weekOwner(
      ChoreSchedule schedule,
      LocalDate date,
      List<UUID> pool,
      PlannedTurns.History history,
      Map<UUID, Integer> known) {
    int weeks = RotationConfig.weeks(schedule.getStrategyConfig());
    LocalDate anchor = RotationConfig.startsOn(schedule.getStrategyConfig());
    LocalDate start = RotationConfig.periodStart(anchor, weeks, date);
    UUID earlier = history.lastOwner(start, date);
    if (earlier != null && pool.contains(earlier)) {
      return earlier;
    }
    Map<UUID, Integer> standing =
        known != null ? known : calendarStanding(schedule, history, start);
    List<Integer> counts = pool.stream().map(userId -> standing.getOrDefault(userId, 0)).toList();
    int index = (int) RotationConfig.periodIndex(anchor, weeks, date);
    return rotate(pool, 1, index, counts, Map.of()).getFirst();
  }

  /**
   * Turns had before {@code date}: occurrences for a Take turns chore, periods (of the current
   * length, history before a switch included) someone did it in for a Week by week one. Covered
   * days and days given away by hand don't make a period someone's.
   */
  private static Map<UUID, Integer> turnCounts(
      ChoreSchedule schedule, PlannedTurns.History history, LocalDate date) {
    return isWeekByWeek(schedule)
        ? history.periodsBefore(
            RotationConfig.startsOn(schedule.getStrategyConfig()),
            7 * RotationConfig.weeks(schedule.getStrategyConfig()),
            date)
        : history.turnsBefore(date);
  }

  /**
   * "Everyone": makes the stored people the household's active members again. People still in it
   * keep their place and offsets; people who joined go at the end, level with the lowest standing
   * (Week by week: at the next period, which is when they come in); people who left drop out.
   * Returns whether anything changed (the caller re-plans).
   */
  private boolean syncEveryone(ChoreSchedule schedule, LocalDate today) {
    UUID householdId = schedule.getHousehold().getId();
    List<UUID> stored = participantIds(schedule);
    List<UUID> members = activeMembers(householdId);
    List<UUID> staying = stored.stream().filter(members::contains).toList();
    List<UUID> joiners = members.stream().filter(userId -> !stored.contains(userId)).toList();
    if (joiners.isEmpty() && staying.size() == stored.size()) {
      return false;
    }
    Map<UUID, Integer> offsets = turnOffsets(schedule.getStrategyConfig());
    offsets.keySet().retainAll(members);
    List<UUID> next = new ArrayList<>(staying);
    next.addAll(joiners);
    Map<String, Integer> stored0 = new LinkedHashMap<>();
    if (!joiners.isEmpty()
        && schedule.getAssignmentStrategy() == AssignmentStrategy.ROUND_ROBIN
        && schedule.getId() != null) {
      if (schedule.getKind() == ScheduleKind.CALENDAR) {
        LocalDate boundary = weekByWeekBoundary(schedule, today);
        LocalDate at = boundary == null ? today : boundary;
        PlannedTurns.History history = history(schedule);
        Map<UUID, Integer> standing = calendarStanding(schedule, history, at);
        Map<UUID, Integer> counts = turnCounts(schedule, history, at);
        java.util.OptionalInt floor =
            staying.stream().mapToInt(userId -> standing.getOrDefault(userId, 0)).min();
        for (UUID joiner : joiners) {
          int own = counts.getOrDefault(joiner, 0) + offsets.getOrDefault(joiner, 0);
          int credit = floor.isEmpty() ? 0 : Math.max(0, floor.getAsInt() - own);
          if (credit > 0) {
            offsets.merge(joiner, credit, Integer::sum);
          }
        }
      } else {
        rebaseTurnOffsets(schedule, next, false)
            .forEach((userId, offset) -> offsets.put(UUID.fromString(userId), offset));
      }
    }
    offsets.forEach(
        (userId, offset) -> {
          if (next.contains(userId) && offset != 0) {
            stored0.put(userId.toString(), offset);
          }
        });
    Map<String, Object> config =
        schedule.getStrategyConfig() == null
            ? new LinkedHashMap<>()
            : new LinkedHashMap<>(schedule.getStrategyConfig());
    config.put("participantUserIds", next.stream().map(UUID::toString).toList());
    if (stored0.isEmpty()) {
      config.remove(TURN_OFFSETS);
    } else {
      config.put(TURN_OFFSETS, stored0);
    }
    schedule.setStrategyConfig(config);
    scheduleRepository.saveAndFlush(schedule);
    return true;
  }

  /**
   * A calendar rotation's standing before {@code date}: turns had, plus the stored offsets, plus
   * the "level on return" credit of anyone back from an away period by then whose credit isn't
   * stored yet (it is stored by {@link #levelOnReturn} on their return day, with the same value).
   */
  private Map<UUID, Integer> calendarStanding(
      ChoreSchedule schedule, PlannedTurns.History history, LocalDate date) {
    Map<UUID, Integer> offsets = turnOffsets(schedule.getStrategyConfig());
    Map<UUID, Integer> credits = new java.util.HashMap<>();
    List<UUID> participants = participantIds(schedule);
    List<AwayPeriods.Period> periods = awayPeriodsOf(schedule.getHousehold().getId());
    for (AwayPeriods.Period period : periods) {
      if (period.levelled()
          || !participants.contains(period.userId())
          || period.returnsOn().isAfter(date)) {
        continue;
      }
      Map<UUID, Integer> atReturn =
          plus(turnCounts(schedule, history, period.returnsOn()), offsets, credits);
      credits.merge(
          period.userId(), levelCredit(period, periods, participants, atReturn), Integer::sum);
    }
    return plus(turnCounts(schedule, history, date), offsets, credits);
  }

  @SafeVarargs
  private static Map<UUID, Integer> plus(Map<UUID, Integer>... parts) {
    Map<UUID, Integer> sum = new java.util.HashMap<>();
    for (Map<UUID, Integer> part : parts) {
      part.forEach((userId, value) -> sum.merge(userId, value, Integer::sum));
    }
    return sum;
  }

  /**
   * How far a member back from {@code period} is raised so they start level with the others: up to
   * the lowest standing among the other participants who aren't away on the return day; never down.
   * {@code atReturn} is the rotation's standing on the return day (turns or completions, plus
   * offsets). Missed turns are written off, not owed.
   */
  static int levelCredit(
      AwayPeriods.Period period,
      List<AwayPeriods.Period> periods,
      List<UUID> participants,
      Map<UUID, Integer> atReturn) {
    java.util.OptionalInt floor =
        participants.stream()
            .filter(userId -> !userId.equals(period.userId()))
            .filter(
                userId ->
                    periods.stream()
                        .noneMatch(
                            other ->
                                other.userId().equals(userId) && other.covers(period.returnsOn())))
            .mapToInt(userId -> atReturn.getOrDefault(userId, 0))
            .min();
    if (floor.isEmpty()) {
      return 0;
    }
    return Math.max(0, floor.getAsInt() - atReturn.getOrDefault(period.userId(), 0));
  }

  static List<UUID> rotate(List<UUID> pool, int peopleNeeded, int occurrenceIndex) {
    return rotate(
        pool, peopleNeeded, occurrenceIndex, Collections.nCopies(pool.size(), 0), Map.of());
  }

  static List<UUID> rotate(
      List<UUID> pool,
      int peopleNeeded,
      int occurrenceIndex,
      List<Integer> priorCounts,
      Map<String, Integer> priorPairCounts) {
    List<UUID> selected = new ArrayList<>(peopleNeeded);
    for (int i = 0; i < peopleNeeded; i++) {
      UUID best = null;
      int bestCount = Integer.MAX_VALUE;
      int bestPairCount = Integer.MAX_VALUE;
      int bestRank = Integer.MAX_VALUE;
      for (int offset = 0; offset < pool.size(); offset++) {
        UUID candidate = pool.get(Math.floorMod(occurrenceIndex + offset, pool.size()));
        if (selected.contains(candidate)) {
          continue;
        }
        int count = priorCounts.get(pool.indexOf(candidate));
        int pairCount =
            selected.stream()
                .mapToInt(
                    selectedUser ->
                        priorPairCounts.getOrDefault(pairKey(candidate, selectedUser), 0))
                .sum();
        if (count < bestCount || (count == bestCount && pairCount < bestPairCount)) {
          best = candidate;
          bestCount = count;
          bestPairCount = pairCount;
          bestRank = offset;
        } else if (count == bestCount && pairCount == bestPairCount && offset < bestRank) {
          best = candidate;
          bestRank = offset;
        }
      }
      selected.add(best);
    }
    return List.copyOf(selected);
  }

  static String pairKey(UUID first, UUID second) {
    return first.compareTo(second) < 0 ? first + ":" + second : second + ":" + first;
  }

  static OffsetDateTime dueAt(LocalDate date, java.time.LocalTime time, ZoneId zone) {
    return date.atTime(time).atZone(zone).toOffsetDateTime();
  }

  /** Number of dates the schedule produced before {@code target}, for ROUND_ROBIN turns. */
  private int occurrenceIndex(ChoreSchedule schedule, LocalDate target) {
    // Uncapped, so a COUNT series re-anchored by an edit keeps rotating past its first COUNT days.
    return RecurrenceRule.parse(schedule.getRecurrenceRule())
        .withoutCount()
        .countBefore(schedule.getStartsOn(), target);
  }

  static boolean occurs(String rule, LocalDate startsOn, LocalDate date) {
    return RecurrenceRule.parse(rule).occursOn(startsOn, date);
  }

  private List<UUID> participantIds(ChoreSchedule schedule) {
    Object value =
        schedule.getStrategyConfig() == null
            ? null
            : schedule.getStrategyConfig().get("participantUserIds");
    if (value instanceof List<?> ids) {
      return ids.stream().map(Object::toString).map(UUID::fromString).toList();
    }
    return schedule.getFixedAssignee() == null
        ? new ArrayList<>()
        : new ArrayList<>(List.of(schedule.getFixedAssignee().getId()));
  }

  private int peopleNeeded(ChoreSchedule schedule) {
    Object value =
        schedule.getStrategyConfig() == null
            ? null
            : schedule.getStrategyConfig().get("peopleNeeded");
    if (value instanceof Number number) {
      return Math.max(1, number.intValue());
    }
    return 1;
  }

  private HouseholdMembership requireActiveMember(UUID householdId, Authentication authentication) {
    if (authentication == null || authentication.getName() == null) {
      throw new HouseholdAccessDeniedException("You are not authorized to view household chores.");
    }
    User user =
        userRepository
            .findByEmailIgnoreCase(authentication.getName())
            .filter(found -> found.getAccountStatus() == AccountStatus.ACTIVE)
            .orElseThrow(
                () ->
                    new HouseholdAccessDeniedException(
                        "You are not authorized to view household chores."));
    return membershipRepository
        .findByHousehold_IdAndUser_Id(householdId, user.getId())
        .filter(membership -> membership.getStatus() == MembershipStatus.ACTIVE)
        .orElseThrow(
            () -> new HouseholdAccessDeniedException("You are not an ACTIVE household member."));
  }

  private record FutureOccurrence(UUID id, LocalDate plannedFor) {}

  private record OverrideState(
      boolean exitCancelled,
      OffsetDateTime dueAt,
      boolean dateOverridden,
      boolean assigneesOverridden,
      LocalDate scheduledFor) {}

  private record OneTimeOccurrence(
      UUID id, LocalDate scheduledFor, OffsetDateTime dueAt, String status) {}
}
