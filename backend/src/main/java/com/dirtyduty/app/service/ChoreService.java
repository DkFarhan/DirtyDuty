package com.dirtyduty.app.service;

import com.dirtyduty.app.activity.ActivityDetails;
import com.dirtyduty.app.activity.ActivityDetails.Field;
import com.dirtyduty.app.activity.ActivityEntity;
import com.dirtyduty.app.activity.ActivityRecorder;
import com.dirtyduty.app.activity.ActivityType;
import com.dirtyduty.app.analytics.ProductEvents;
import com.dirtyduty.app.dto.chore.ChoreCategoryOrderRequest;
import com.dirtyduty.app.dto.chore.ChoreCategoryRequest;
import com.dirtyduty.app.dto.chore.ChoreCategoryResponse;
import com.dirtyduty.app.dto.chore.ChoreManagementOptionsResponse;
import com.dirtyduty.app.dto.chore.ChoreMemberOptionResponse;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreResponse;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.chore.ChoreScheduleResponse;
import com.dirtyduty.app.entity.Chore;
import com.dirtyduty.app.entity.ChoreCategory;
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
import com.dirtyduty.app.exception.ChoreEditConflictException;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.repository.ChoreCategoryRepository;
import com.dirtyduty.app.repository.ChoreRepository;
import com.dirtyduty.app.repository.ChoreScheduleRepository;
import com.dirtyduty.app.repository.HouseholdMembershipRepository;
import com.dirtyduty.app.repository.UserRepository;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ChoreService {
  static final int MAX_DESCRIPTION = 2000;
  static final int MAX_CHORES = 300;

  /** Archived ones included. */
  static final int MAX_NEW_CHORES_A_DAY = 400;

  static final String TOO_MANY_NEW_CHORES =
      "That's a lot of new chores for one day. Try again tomorrow.";

  private static final String DESCRIPTION_TOO_LONG =
      "Notes can be at most " + MAX_DESCRIPTION + " characters.";
  private static final String TOO_MANY_CHORES =
      "A household can have at most " + MAX_CHORES + " chores. Archive one to make room.";

  static final String BALANCED_NOT_FOR_AS_NEEDED =
      "Balanced isn't available for When needed chores. Choose Take turns instead.";
  static final String WEEK_BY_WEEK_CALENDAR_ONLY =
      "Week by week is only for chores on a schedule. Choose Take turns instead.";
  static final String WEEK_BY_WEEK_REPEATING_ONLY = "Week by week needs a chore that repeats.";
  static final String WEEK_BY_WEEK_ONE_PERSON = "Week by week is one person at a time.";
  static final String WEEK_BY_WEEK_LENGTH = "Choose between 1 and 8 weeks for each person.";
  static final String EVERYONE_NEEDS_ROTATION =
      "Everyone only works with Take turns, Week by week, Balanced or Mix it up.";
  static final String BATCH_SIZE = "Choose between 1 and 10 chores to add.";
  static final int MAX_BATCH = 10;

  static final int MAX_CATEGORIES = 40;
  static final int MAX_CATEGORY_NAME_LENGTH = 40;
  static final String DUPLICATE_CATEGORY_NAME = "A category with this name already exists.";

  private final ChoreRepository choreRepository;
  private final ChoreCategoryRepository choreCategoryRepository;
  private final ChoreScheduleRepository choreScheduleRepository;
  private final HouseholdMembershipRepository membershipRepository;
  private final UserRepository userRepository;
  private final OccurrenceService occurrenceService;
  private final ChoreStepService choreSteps;
  private final JdbcTemplate jdbc;
  private final ProductEvents productEvents;
  private final ActivityRecorder activity;
  private final SentRequests sentRequests;

  public ChoreService(
      ChoreRepository choreRepository,
      ChoreCategoryRepository choreCategoryRepository,
      ChoreScheduleRepository choreScheduleRepository,
      HouseholdMembershipRepository membershipRepository,
      UserRepository userRepository,
      OccurrenceService occurrenceService,
      ChoreStepService choreSteps,
      JdbcTemplate jdbc,
      ProductEvents productEvents,
      ActivityRecorder activity,
      SentRequests sentRequests) {
    this.choreRepository = choreRepository;
    this.choreCategoryRepository = choreCategoryRepository;
    this.choreScheduleRepository = choreScheduleRepository;
    this.membershipRepository = membershipRepository;
    this.userRepository = userRepository;
    this.occurrenceService = occurrenceService;
    this.choreSteps = choreSteps;
    this.jdbc = jdbc;
    this.productEvents = productEvents;
    this.activity = activity;
    this.sentRequests = sentRequests;
  }

  // Defaults are seeded only when a household is created (HouseholdService), never on read, so a
  // household that deletes every category keeps an empty list.
  @Transactional(readOnly = true)
  public List<ChoreCategoryResponse> listCategories(
      UUID householdId, Authentication authentication) {
    authorize(householdId, authentication);
    return categoriesFor(householdId);
  }

  @Transactional
  public ChoreCategoryResponse createCategory(
      UUID householdId, ChoreCategoryRequest request, Authentication authentication) {
    lockHousehold(householdId);
    HouseholdMembership actor = authorize(householdId, authentication);
    Household household = actor.getHousehold();
    String name = validCategoryName(request);
    String iconKey = validCategoryIcon(request);
    List<ChoreCategory> existing =
        choreCategoryRepository.findByHousehold_IdOrderBySortOrderAscNameAsc(householdId);
    if (existing.size() >= MAX_CATEGORIES) {
      throw new InvalidHouseholdException(
          "A household can have at most %d categories.".formatted(MAX_CATEGORIES));
    }
    rejectDuplicateCategoryName(householdId, name, null);
    ChoreCategory category = new ChoreCategory();
    category.setHousehold(household);
    category.setName(name);
    category.setIconKey(iconKey);
    category.setSortOrder(
        existing.stream().mapToInt(ChoreCategory::getSortOrder).max().orElse(-1) + 1);
    saveCategory(category);
    recordCategory(
        actor, ActivityType.CATEGORY_CREATED, category.getId(), ActivityDetails.titled(name));
    return categoryResponse(category, choreCounts(householdId));
  }

  private void recordCategory(
      HouseholdMembership actor, ActivityType type, UUID categoryId, ActivityDetails details) {
    activity.record(
        actor.getHousehold().getId(),
        actor.getUser().getId(),
        type,
        ActivityEntity.CHORE_CATEGORY,
        categoryId,
        details);
  }

  @Transactional
  public ChoreCategoryResponse updateCategory(
      UUID householdId,
      UUID categoryId,
      ChoreCategoryRequest request,
      Authentication authentication) {
    lockHousehold(householdId);
    HouseholdMembership actor = authorize(householdId, authentication);
    ChoreCategory category = findCategory(householdId, categoryId);
    String name = validCategoryName(request);
    String iconKey = validCategoryIcon(request);
    rejectDuplicateCategoryName(householdId, name, categoryId);
    ActivityDetails details =
        ActivityDetails.titled(name)
            .change(Field.TITLE, category.getName(), name)
            .change(Field.ICON, category.getIconKey(), iconKey);
    category.setName(name);
    category.setIconKey(iconKey);
    saveCategory(category);
    if (details.changed()) {
      recordCategory(actor, ActivityType.CATEGORY_EDITED, categoryId, details);
    }
    return categoryResponse(category, choreCounts(householdId));
  }

  @Transactional
  public List<ChoreCategoryResponse> reorderCategories(
      UUID householdId, ChoreCategoryOrderRequest request, Authentication authentication) {
    lockHousehold(householdId);
    authorize(householdId, authentication);
    List<ChoreCategory> categories =
        choreCategoryRepository.findByHousehold_IdOrderBySortOrderAscNameAsc(householdId);
    List<UUID> order = request == null ? null : request.categoryIds();
    Map<UUID, ChoreCategory> byId = new HashMap<>();
    categories.forEach(category -> byId.put(category.getId(), category));
    if (order == null
        || order.size() != categories.size()
        || order.stream().distinct().count() != order.size()
        || !byId.keySet().containsAll(order)) {
      throw new InvalidHouseholdException(
          "The new order must list every category in this household exactly once.");
    }
    for (int index = 0; index < order.size(); index++) {
      byId.get(order.get(index)).setSortOrder(index);
    }
    choreCategoryRepository.saveAll(categories);
    return categoriesFor(householdId);
  }

  @Transactional
  public void deleteCategory(UUID householdId, UUID categoryId, Authentication authentication) {
    lockHousehold(householdId);
    HouseholdMembership actor = authorize(householdId, authentication);
    ChoreCategory category = findCategory(householdId, categoryId);
    // Every chore keeps working without a category, whatever its state (active, paused or
    // archived). Assignments join categories live, so past occurrences simply show none.
    jdbc.update(
        "UPDATE chores SET category_id=NULL WHERE household_id=? AND category_id=?",
        householdId,
        categoryId);
    jdbc.update(
        "DELETE FROM chore_categories WHERE id=? AND household_id=?",
        category.getId(),
        householdId);
    recordCategory(
        actor,
        ActivityType.CATEGORY_DELETED,
        categoryId,
        ActivityDetails.titled(category.getName()));
  }

  @Transactional
  public ChoreManagementOptionsResponse managementOptions(
      UUID householdId, Authentication authentication) {
    authorize(householdId, authentication);
    List<ChoreMemberOptionResponse> activeMembers =
        membershipRepository
            .findByHousehold_IdAndStatus(householdId, MembershipStatus.ACTIVE)
            .stream()
            .map(
                membership ->
                    new ChoreMemberOptionResponse(
                        membership.getUser().getId(), membership.getUser().getDisplayName()))
            .toList();
    return new ChoreManagementOptionsResponse(
        categoriesFor(householdId), activeMembers, householdDefaultReminderMode(householdId));
  }

  // One snapshot (repeatable read) for each chore, its schedule and its steps, so a response never
  // pairs older fields with a newer version (an edit form would resubmit them unchallenged).
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public List<ChoreResponse> listChores(
      UUID householdId, boolean includeArchived, Authentication authentication) {
    authorize(householdId, authentication);
    List<Chore> chores =
        includeArchived
            ? choreRepository.findByHousehold_IdOrderByCreatedAtDesc(householdId)
            : choreRepository.findByHousehold_IdAndArchivedAtIsNullOrderByCreatedAtDesc(
                householdId);
    // Read once for all of them, not once per chore.
    List<UUID> ids = chores.stream().map(Chore::getId).toList();
    Map<UUID, ChoreSchedule> schedules =
        ids.isEmpty()
            ? Map.of()
            : choreScheduleRepository.findOfChores(householdId, ids).stream()
                .collect(Collectors.toMap(s -> s.getChore().getId(), s -> s));
    Map<UUID, List<ChoreResponse.Step>> steps = choreSteps.stepsOf(ids);
    return chores.stream()
        .map(
            chore ->
                toResponse(
                    chore,
                    Optional.ofNullable(schedules.get(chore.getId())),
                    steps.getOrDefault(chore.getId(), List.of())))
        .toList();
  }

  @Transactional
  public ChoreResponse createChore(
      UUID householdId, ChoreRequest request, Authentication authentication) {
    return createChore(householdId, request, authentication, null);
  }

  /**
   * As above. {@code requestKey}: what was already saved with it is the answer, not a second chore
   * (see {@link SentRequests}).
   */
  @Transactional
  public ChoreResponse createChore(
      UUID householdId, ChoreRequest request, Authentication authentication, UUID requestKey) {
    lockHousehold(householdId);
    HouseholdMembership actorMembership = authorize(householdId, authentication);
    UUID actorId = actorMembership.getUser().getId();
    Optional<List<UUID>> saved =
        sentRequests.saved(actorId, requestKey, SentRequests.Kind.CHORE, householdId);
    if (saved.isPresent()) {
      return stillThere(householdId, saved.get()).getFirst();
    }
    Household household = actorMembership.getHousehold();
    requireRoomForAnotherChore(householdId);
    choreSteps.validate(request.steps());
    Chore chore = new Chore();
    chore.setHousehold(household);
    chore.setCreatedByUser(actorMembership.getUser());
    String reminderMode = ReminderModes.parse(request.reminderMode());
    chore.setReminderMode(
        reminderMode == null ? householdDefaultReminderMode(householdId) : reminderMode);
    applyChoreFields(chore, householdId, request);
    // In the database before its steps, which are written without JPA.
    choreRepository.saveAndFlush(chore);
    applySchedule(
        chore, household, householdId, request.schedule(), actorMembership.getUser().getId());
    choreSteps.replace(chore.getId(), request.steps());
    ChoreResponse created = toResponse(chore);
    recordChore(
        actorMembership,
        ActivityType.CHORE_CREATED,
        chore,
        repeats(ActivityDetails.titled(created.title()), null, created.schedule()));
    productEvents.choreActive(householdId);
    sentRequests.remember(
        actorId, requestKey, SentRequests.Kind.CHORE, householdId, List.of(created.id()));
    return created;
  }

  /**
   * Creates several chores in one go, all or none ("Start with the basics"): any problem with one
   * of them rolls every one back. Owners and admins only, like a single create.
   */
  @Transactional
  public List<ChoreResponse> createChores(
      UUID householdId, List<ChoreRequest> requests, Authentication authentication) {
    return createChores(householdId, requests, authentication, null);
  }

  /** As above; {@code requestKey} as for a single one. */
  @Transactional
  public List<ChoreResponse> createChores(
      UUID householdId,
      List<ChoreRequest> requests,
      Authentication authentication,
      UUID requestKey) {
    lockHousehold(householdId);
    UUID actorId = authorize(householdId, authentication).getUser().getId();
    Optional<List<UUID>> saved =
        sentRequests.saved(actorId, requestKey, SentRequests.Kind.CHORES, householdId);
    if (saved.isPresent()) {
      return stillThere(householdId, saved.get());
    }
    if (requests == null || requests.isEmpty() || requests.size() > MAX_BATCH) {
      throw new InvalidHouseholdException(BATCH_SIZE);
    }
    List<ChoreResponse> created = new ArrayList<>();
    for (ChoreRequest request : requests) {
      created.add(createChore(householdId, request, authentication));
    }
    sentRequests.remember(
        actorId,
        requestKey,
        SentRequests.Kind.CHORES,
        householdId,
        created.stream().map(ChoreResponse::id).toList());
    return created;
  }

  /** Those of these chores that weren't archived since; says so if none is left. */
  private List<ChoreResponse> stillThere(UUID householdId, List<UUID> choreIds) {
    List<ChoreResponse> left =
        choreIds.stream()
            .map(id -> choreRepository.findByIdAndHousehold_Id(id, householdId))
            .flatMap(Optional::stream)
            .filter(chore -> chore.getArchivedAt() == null)
            .map(this::toResponse)
            .toList();
    if (left.isEmpty()) {
      throw SentRequests.removedSince();
    }
    return left;
  }

  // One snapshot: see listChores.
  @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
  public ChoreResponse getChore(UUID householdId, UUID choreId, Authentication authentication) {
    authorize(householdId, authentication);
    return toResponse(findChore(householdId, choreId));
  }

  @Transactional
  public ChoreResponse updateChore(
      UUID householdId, UUID choreId, ChoreRequest request, Authentication authentication) {
    return updateChore(householdId, choreId, request, authentication, false);
  }

  /**
   * As above. {@code versionRequired} (the API): an edit must say which version it was based on,
   * checked after permission so someone who can't edit is told that first.
   */
  @Transactional
  public ChoreResponse updateChore(
      UUID householdId,
      UUID choreId,
      ChoreRequest request,
      Authentication authentication,
      boolean versionRequired) {
    lockHousehold(householdId);
    HouseholdMembership actor = authorize(householdId, authentication);
    Chore chore = findMutableChore(householdId, choreId);
    if (versionRequired && request.version() == null) {
      throw new InvalidHouseholdException("This page is out of date. Reload to edit this chore.");
    }
    // Optimistic locking (under the household lock, so two saves are checked one after the
    // other): an edit based on an older version is refused rather than overwriting the other one.
    // The version lives on the chore, so a chore without a schedule is checked too.
    if (request.version() != null && request.version().longValue() != chore.getVersion()) {
      throw new ChoreEditConflictException();
    }
    choreSteps.validate(request.steps());
    String reminderMode = ReminderModes.parse(request.reminderMode());
    ChoreResponse before = toResponse(chore);
    String categoryBefore = categoryName(chore);
    applyChoreFields(chore, householdId, request);
    if (request.schedule() != null) {
      applySchedule(chore, chore.getHousehold(), householdId, request.schedule(), null);
    }
    choreSteps.replace(chore.getId(), request.steps());
    if (reminderMode != null && !reminderMode.equals(chore.getReminderMode())) {
      chore.setReminderMode(reminderMode);
      choreRepository.save(chore);
      cancelPlannedReminders(chore.getId());
    }
    bumpVersion(chore);
    ChoreResponse after = toResponse(chore);
    ActivityDetails details = choreChanges(before, after, categoryBefore, categoryName(chore));
    if (details.changed()) {
      recordChore(actor, ActivityType.CHORE_EDITED, chore, details);
    }
    return after;
  }

  /** Every saved change to a chore makes edit forms opened before it stale. */
  private void bumpVersion(Chore chore) {
    chore.setVersion(chore.getVersion() + 1);
    choreRepository.saveAndFlush(chore);
  }

  @Transactional
  public ChoreResponse pauseChore(UUID householdId, UUID choreId, Authentication authentication) {
    lockHousehold(householdId);
    HouseholdMembership actor = authorize(householdId, authentication);
    Chore chore = findMutableChore(householdId, choreId);
    boolean wasRunning = running(chore);
    chore.setActive(false);
    choreScheduleRepository
        .findByChore_IdAndHousehold_IdForUpdate(choreId, householdId)
        .ifPresent(
            schedule -> {
              schedule.setActive(false);
              occurrenceService.synchronizeSchedule(schedule);
            });
    bumpVersion(chore);
    if (wasRunning) {
      recordChore(
          actor, ActivityType.CHORE_PAUSED, chore, ActivityDetails.titled(chore.getTitle()));
    }
    return toResponse(chore);
  }

  @Transactional
  public ChoreResponse activateChore(
      UUID householdId, UUID choreId, Authentication authentication) {
    lockHousehold(householdId);
    HouseholdMembership actor = authorize(householdId, authentication);
    Chore chore = findMutableChore(householdId, choreId);
    boolean wasRunning = running(chore);
    choreScheduleRepository
        .findByChore_IdAndHousehold_IdForUpdate(choreId, householdId)
        .ifPresent(
            schedule -> {
              validateScheduleConfiguration(
                  householdId,
                  schedule.getAssignmentStrategy(),
                  participantIds(schedule.getStrategyConfig()),
                  peopleNeeded(schedule.getStrategyConfig()),
                  schedule.getFixedAssignee() == null ? null : schedule.getFixedAssignee().getId());
              occurrenceService.validateOneTimeActivation(schedule);
              chore.setActive(true);
              schedule.setActive(true);
              // Its people were just checked, so it no longer needs someone.
              schedule.setNeedsSomeone(false);
              occurrenceService.synchronizeSchedule(schedule, true, true);
            });
    chore.setActive(true);
    bumpVersion(chore);
    if (!wasRunning) {
      recordChore(
          actor, ActivityType.CHORE_ACTIVATED, chore, ActivityDetails.titled(chore.getTitle()));
    }
    productEvents.choreActive(householdId);
    return toResponse(chore);
  }

  @Transactional
  public ChoreResponse archiveChore(UUID householdId, UUID choreId, Authentication authentication) {
    lockHousehold(householdId);
    HouseholdMembership actor = authorize(householdId, authentication);
    Chore chore = findChore(householdId, choreId);
    if (chore.getArchivedAt() == null) {
      chore.setActive(false);
      chore.setArchivedAt(OffsetDateTime.now(ZoneOffset.UTC));
      choreScheduleRepository
          .findByChore_IdAndHousehold_IdForUpdate(choreId, householdId)
          .ifPresent(
              schedule -> {
                schedule.setActive(false);
                occurrenceService.synchronizeSchedule(schedule);
              });
      recordChore(
          actor, ActivityType.CHORE_ARCHIVED, chore, ActivityDetails.titled(chore.getTitle()));
    }
    return toResponse(chore);
  }

  // ---- Activity --------------------------------------------------------------------------------

  private void recordChore(
      HouseholdMembership actor, ActivityType type, Chore chore, ActivityDetails details) {
    activity.record(
        actor.getHousehold().getId(),
        actor.getUser().getId(),
        type,
        ActivityEntity.CHORE,
        chore.getId(),
        details);
  }

  /** Not paused, by a person or because it needs someone (which pauses only its schedule). */
  private boolean running(Chore chore) {
    return chore.isActive()
        && choreScheduleRepository
            .findByChore_IdAndHousehold_Id(chore.getId(), chore.getHousehold().getId())
            .map(ChoreSchedule::isActive)
            .orElse(true);
  }

  private static String categoryName(Chore chore) {
    return chore.getCategory() == null ? null : chore.getCategory().getName();
  }

  /** What an edit changed. Notes and steps are only named as changed. */
  private static ActivityDetails choreChanges(
      ChoreResponse before, ChoreResponse after, String categoryBefore, String categoryAfter) {
    ActivityDetails details =
        ActivityDetails.titled(after.title())
            .change(Field.TITLE, before.title(), after.title())
            .change(
                Field.NOTES, blankToNull(before.description()), blankToNull(after.description()))
            .change(Field.CATEGORY, categoryBefore, categoryAfter)
            .change(Field.PRIORITY, before.defaultPriority(), after.defaultPriority())
            .change(Field.DIFFICULTY, before.difficulty(), after.difficulty())
            .change(Field.MINUTES, before.estimatedMinutes(), after.estimatedMinutes())
            .change(Field.VERIFICATION, before.requiresVerification(), after.requiresVerification())
            .change(Field.REMINDERS, before.reminderMode(), after.reminderMode())
            .change(Field.STEPS, stepTexts(before), stepTexts(after));
    ChoreScheduleResponse was = before.schedule();
    ChoreScheduleResponse now = after.schedule();
    if (now == null) {
      return details;
    }
    return repeats(details, was, now)
        .change(Field.DUE_TIME, was == null ? null : was.dueTime(), now.dueTime())
        .change(
            Field.STRATEGY, was == null ? null : was.assignmentStrategy(), now.assignmentStrategy())
        // In rotation order, which is part of the choice.
        .change(
            Field.PEOPLE, was == null ? null : was.participantUserIds(), now.participantUserIds())
        .change(Field.PEOPLE_NEEDED, was == null ? null : was.peopleNeeded(), now.peopleNeeded())
        .change(Field.EVERYONE, was == null ? null : was.everyone(), now.everyone())
        .change(
            Field.ROTATION_WEEKS, was == null ? null : was.rotationWeeks(), now.rotationWeeks());
  }

  /** How often and between which days. {@code was} is null for a new chore. */
  private static ActivityDetails repeats(
      ActivityDetails details, ChoreScheduleResponse was, ChoreScheduleResponse now) {
    if (now == null) {
      return details;
    }
    return details
        .change(Field.KIND, was == null ? null : was.kind(), now.kind())
        .change(Field.REPEAT, was == null ? null : was.recurrenceRule(), now.recurrenceRule())
        .change(Field.INTERVAL, was == null ? null : interval(was), interval(now))
        .change(Field.BACKSTOP_DAYS, was == null ? null : was.backstopDays(), now.backstopDays())
        .change(Field.STARTS_ON, was == null ? null : was.startsOn(), now.startsOn())
        .change(Field.ENDS_ON, was == null ? null : was.endsOn(), now.endsOn());
  }

  private static String interval(ChoreScheduleResponse schedule) {
    return schedule.intervalCount() == null
        ? null
        : schedule.intervalCount() + " " + schedule.intervalUnit();
  }

  private static List<String> stepTexts(ChoreResponse chore) {
    return chore.steps() == null
        ? List.of()
        : chore.steps().stream().map(ChoreResponse.Step::text).toList();
  }

  private static String blankToNull(String text) {
    return text == null || text.isBlank() ? null : text;
  }

  /** Paused chores count too: they can be turned back on. Under the household lock. */
  private void requireRoomForAnotherChore(UUID householdId) {
    if (choreRepository.countByHousehold_IdAndCreatedAtAfter(
            householdId, OffsetDateTime.now(ZoneOffset.UTC).minusDays(1))
        >= MAX_NEW_CHORES_A_DAY) {
      throw new InvalidHouseholdException(TOO_MANY_NEW_CHORES);
    }
    if (choreRepository.countByHousehold_IdAndArchivedAtIsNull(householdId) >= MAX_CHORES) {
      throw new InvalidHouseholdException(TOO_MANY_CHORES);
    }
  }

  private void applyChoreFields(Chore chore, UUID householdId, ChoreRequest request) {
    chore.setTitle(request.title().strip());
    String description = request.description() == null ? null : request.description().strip();
    // Longer notes saved before this limit stay, and don't get in the way of other edits.
    if (description != null
        && description.length() > MAX_DESCRIPTION
        && !description.equals(chore.getDescription())) {
      throw new InvalidHouseholdException(DESCRIPTION_TOO_LONG);
    }
    chore.setDescription(description);
    chore.setDefaultPriority(
        request.defaultPriority() == null ? ChorePriority.NORMAL : request.defaultPriority());
    chore.setDifficulty((short) (request.difficulty() == null ? 1 : request.difficulty()));
    chore.setEstimatedMinutes(request.estimatedMinutes());
    chore.setRequiresVerification(Boolean.TRUE.equals(request.requiresVerification()));
    if (request.categoryId() == null) {
      chore.setCategory(null);
    } else {
      ChoreCategory category =
          choreCategoryRepository
              .findById(request.categoryId())
              .filter(candidate -> candidate.getHousehold().getId().equals(householdId))
              .orElseThrow(
                  () ->
                      new InvalidHouseholdException(
                          "Category must belong to the authorized household."));
      chore.setCategory(category);
    }
  }

  /** {@code createdBy} is set while the chore is being created: they aren't told about it. */
  private void applySchedule(
      Chore chore,
      Household household,
      UUID householdId,
      ChoreScheduleRequest request,
      UUID createdBy) {
    if (request == null) {
      return;
    }
    lockHousehold(householdId);
    ChoreSchedule schedule =
        choreScheduleRepository
            .findByChore_IdAndHousehold_IdForUpdate(chore.getId(), householdId)
            .orElseGet(() -> createSchedule(chore, household));
    ScheduleKind kind = request.kind() == null ? ScheduleKind.CALENDAR : request.kind();
    if (household.getTimezone() == null
        || !ZoneId.getAvailableZoneIds().contains(household.getTimezone())) {
      throw new InvalidHouseholdException(
          "A schedule requires a supported recurrence rule, household timezone, and start date.");
    }
    java.time.LocalDate startsOn = request.startsOn();
    RecurrenceRule parsedRule = null;
    String recurrenceRule = null;
    Integer intervalCount = null;
    IntervalUnit intervalUnit = null;
    Integer backstopDays = null;
    if (kind == ScheduleKind.CALENDAR) {
      if (request.recurrenceRule() == null
          || request.recurrenceRule().isBlank()
          || request.startsOn() == null) {
        throw new InvalidHouseholdException(
            "A schedule requires a supported recurrence rule, household timezone, and start date.");
      }
      // Parsing validates the rule with a specific message; the canonical form is what we store.
      parsedRule = RecurrenceRule.parse(request.recurrenceRule());
      recurrenceRule = parsedRule.toString();
      if (request.endsOn() != null && request.endsOn().isBefore(request.startsOn())) {
        throw new InvalidHouseholdException("Schedule end date cannot be before its start date.");
      }
      if (parsedRule.count().isPresent() && request.endsOn() != null) {
        throw new InvalidHouseholdException(
            "Choose either an end date or a number of times, not both.");
      }
      if (!parsedRule.isOneTime() && parsedRule.firstDate(request.startsOn()).isEmpty()) {
        throw new InvalidHouseholdException(
            "This schedule never produces a date. Check its start date and active months.");
      }
    } else {
      validateOpenCopySettings(kind, request);
      if (kind == ScheduleKind.AFTER_COMPLETION) {
        intervalCount = request.intervalCount();
        intervalUnit = request.intervalUnit();
      } else {
        boolean backstop = !Boolean.FALSE.equals(request.backstopEnabled());
        backstopDays =
            backstop ? (request.backstopDays() == null ? 2 : request.backstopDays()) : null;
        if (startsOn == null) {
          startsOn =
              java.time.LocalDate.now(
                  occurrenceService.clock().withZone(ZoneId.of(household.getTimezone())));
        }
      }
    }
    AssignmentStrategy strategy =
        request.assignmentStrategy() == null
            ? AssignmentStrategy.MANUAL
            : request.assignmentStrategy();
    if (kind == ScheduleKind.AS_NEEDED && strategy == AssignmentStrategy.BALANCED) {
      throw new InvalidHouseholdException(BALANCED_NOT_FOR_AS_NEEDED);
    }
    if (kind == ScheduleKind.AS_NEEDED
        && strategy != AssignmentStrategy.ROUND_ROBIN
        && strategy != AssignmentStrategy.FIXED) {
      throw new InvalidHouseholdException(
          "A When needed chore either rotates or has one fixed person.");
    }
    if (kind == ScheduleKind.AFTER_COMPLETION && strategy == AssignmentStrategy.MANUAL) {
      throw new InvalidHouseholdException(
          "Choose who does this chore: one fixed person, random, or a rotation.");
    }
    boolean everyone = Boolean.TRUE.equals(request.everyone());
    if (everyone
        && strategy != AssignmentStrategy.ROUND_ROBIN
        && strategy != AssignmentStrategy.BALANCED
        && strategy != AssignmentStrategy.RANDOM) {
      throw new InvalidHouseholdException(EVERYONE_NEEDS_ROTATION);
    }
    // Only a rotation (Take turns, Week by week) has an order to keep. Random and Balanced use join
    // order, so reordering the same people is not a change and doesn't redraw anything.
    List<UUID> participantIds =
        everyone
            ? strategy == AssignmentStrategy.ROUND_ROBIN
                ? everyoneInOrder(householdId, request.participantUserIds())
                : activeMembersInJoinOrder(householdId)
            : request.participantUserIds() == null ? List.of() : request.participantUserIds();
    int peopleNeeded = request.peopleNeeded() == null ? 1 : request.peopleNeeded();
    Integer rotationWeeks = request.rotationWeeks();
    if (rotationWeeks != null) {
      if (kind != ScheduleKind.CALENDAR || strategy != AssignmentStrategy.ROUND_ROBIN) {
        throw new InvalidHouseholdException(WEEK_BY_WEEK_CALENDAR_ONLY);
      }
      if (parsedRule != null && parsedRule.isOneTime()) {
        throw new InvalidHouseholdException(WEEK_BY_WEEK_REPEATING_ONLY);
      }
      if (peopleNeeded != 1) {
        throw new InvalidHouseholdException(WEEK_BY_WEEK_ONE_PERSON);
      }
      if (rotationWeeks < 1 || rotationWeeks > RotationConfig.MAX_WEEKS) {
        throw new InvalidHouseholdException(WEEK_BY_WEEK_LENGTH);
      }
    }
    if (kind != ScheduleKind.CALENDAR && peopleNeeded != 1) {
      throw new InvalidHouseholdException("This chore type is done by one person at a time.");
    }
    if (peopleNeeded < 1 || peopleNeeded > 50) {
      throw new InvalidHouseholdException("People Needed must be between 1 and 50.");
    }
    if (participantIds.stream().distinct().count() != participantIds.size()) {
      throw new InvalidHouseholdException("Schedule participants cannot contain duplicates.");
    }

    User fixedAssignee;
    if (strategy == AssignmentStrategy.FIXED) {
      if (participantIds.isEmpty() && request.fixedAssigneeUserId() != null && peopleNeeded == 1) {
        participantIds = List.of(request.fixedAssigneeUserId());
      }
      if (request.fixedAssigneeUserId() != null
          && !participantIds.contains(request.fixedAssigneeUserId())) {
        throw new InvalidHouseholdException(
            "The fixed assignee must be one of the selected participants.");
      }
    } else if (request.fixedAssigneeUserId() != null) {
      throw new InvalidHouseholdException("A fixed assignee is only valid for FIXED assignment.");
    }
    ScheduleConfiguration configuration =
        validateScheduleConfiguration(
            householdId,
            strategy,
            participantIds,
            peopleNeeded,
            strategy == AssignmentStrategy.FIXED && request.fixedAssigneeUserId() == null
                ? (participantIds.isEmpty() ? null : participantIds.getFirst())
                : request.fixedAssigneeUserId());
    participantIds = configuration.participantIds();
    fixedAssignee = configuration.fixedAssignee();
    List<UUID> validatedParticipants = configuration.participantIds();
    String previousRecurrenceRule = schedule.getRecurrenceRule();
    java.time.LocalDate previousStartsOn = schedule.getStartsOn();
    ScheduleKind previousKind = schedule.getKind();
    occurrenceService.validateScheduleFrequencyChange(
        schedule, previousKind, previousRecurrenceRule, recurrenceRule);
    boolean kindChanged = schedule.getId() != null && previousKind != kind;
    Integer previousWeeks = RotationConfig.weeks(schedule.getStrategyConfig());
    boolean weeksChanged =
        schedule.getId() != null && !Objects.equals(previousWeeks, rotationWeeks);
    boolean assignmentConfigChanged =
        schedule.getId() != null
            && (kindChanged
                || weeksChanged
                || schedule.getAssignmentStrategy() != strategy
                || peopleNeeded(schedule.getStrategyConfig()) != peopleNeeded
                || !participantIds(schedule.getStrategyConfig()).equals(validatedParticipants));
    // Week by week periods: a new chore counts them from the Monday of its first week. Switching an
    // existing chore to or from Week by week, or changing its length or people, re-plans from the
    // next period boundary, so whoever has it now keeps this period.
    java.time.LocalDate today =
        java.time.LocalDate.now(
            occurrenceService.clock().withZone(ZoneId.of(household.getTimezone())));
    java.time.LocalDate previousAnchor = RotationConfig.startsOn(schedule.getStrategyConfig());
    java.time.LocalDate boundary =
        previousWeeks != null && previousAnchor != null
            ? RotationConfig.nextBoundary(previousAnchor, previousWeeks, today)
            : RotationConfig.nextMonday(today);
    java.time.LocalDate rotationStartsOn = null;
    if (rotationWeeks != null) {
      rotationStartsOn =
          schedule.getId() == null
              ? RotationConfig.monday(startsOn)
              : !weeksChanged && previousAnchor != null ? previousAnchor : boundary;
    }
    java.time.LocalDate repickFrom =
        assignmentConfigChanged && (previousWeeks != null || rotationWeeks != null)
            ? boundary
            : null;
    // Rotation baselines for the open-copy kinds: a newcomer starts level with the lowest count.
    // A calendar rotation keeps only what away mode stored ("level on return") for people still in
    // it; Week by week counts periods instead of turns, so a switch or new length starts afresh.
    Map<String, Integer> turnOffsets =
        kind == ScheduleKind.CALENDAR
            ? keptCalendarOffsets(schedule, validatedParticipants, kindChanged || weeksChanged)
            : occurrenceService.rebaseTurnOffsets(
                schedule, validatedParticipants, schedule.getId() == null || kindChanged);
    schedule.setKind(kind);
    schedule.setRecurrenceRule(recurrenceRule);
    schedule.setIntervalCount(intervalCount);
    schedule.setIntervalUnit(intervalUnit);
    schedule.setBackstopDays(backstopDays);
    schedule.setTimezone(household.getTimezone());
    schedule.setStartsOn(startsOn);
    schedule.setEndsOn(request.endsOn());
    schedule.setDueTime(request.dueTime());
    schedule.setAssignmentStrategy(strategy);
    schedule.setFixedAssignee(fixedAssignee);
    Map<String, Object> config = new HashMap<>();
    config.put("participantUserIds", validatedParticipants.stream().map(UUID::toString).toList());
    config.put("peopleNeeded", peopleNeeded);
    if (turnOffsets != null) {
      config.put(OccurrenceService.TURN_OFFSETS, turnOffsets);
    }
    if (everyone) {
      config.put(RotationConfig.EVERYONE, true);
    }
    if (rotationWeeks != null) {
      config.put(RotationConfig.WEEKS, rotationWeeks);
      config.put(RotationConfig.STARTS_ON, rotationStartsOn.toString());
    }
    schedule.setStrategyConfig(config);
    schedule.setActive(chore.isActive());
    // The people were chosen (and checked above): a chore that needed someone has them now, and
    // the revival below brings its cancelled turns back.
    schedule.setNeedsSomeone(false);
    // A COUNT series keeps its total across rule edits (see anchorCountRemainder); an edit that
    // leaves the rule and start date alone keeps the existing anchor.
    if (parsedRule == null || parsedRule.count().isEmpty()) {
      schedule.setCountRebasedOn(null);
      schedule.setCountProducedBefore(null);
    } else if (schedule.getId() != null
        && (!recurrenceRule.equals(previousRecurrenceRule)
            || !request.startsOn().equals(previousStartsOn))) {
      occurrenceService.anchorCountRemainder(schedule);
    }
    choreScheduleRepository.saveAndFlush(schedule);
    occurrenceService.synchronizeSchedule(
        schedule, assignmentConfigChanged, true, repickFrom, createdBy);
  }

  /**
   * The people for an "everyone" rotation: the active members the client listed, in its order (the
   * rotation order picked in the form), then any other active member in join order. Unknown or
   * departed ids in the list are dropped, as are repeats.
   */
  private List<UUID> everyoneInOrder(UUID householdId, List<UUID> requested) {
    List<UUID> members = activeMembersInJoinOrder(householdId);
    java.util.LinkedHashSet<UUID> ordered = new java.util.LinkedHashSet<>();
    if (requested != null) {
      requested.stream().filter(members::contains).forEach(ordered::add);
    }
    ordered.addAll(members);
    return List.copyOf(ordered);
  }

  /** Active members, earliest to join first: the rotation order for "everyone". */
  private List<UUID> activeMembersInJoinOrder(UUID householdId) {
    return jdbc.queryForList(
        """
            SELECT user_id FROM household_memberships
            WHERE household_id=? AND status='ACTIVE'
            ORDER BY joined_at NULLS FIRST, created_at, user_id
            """,
        UUID.class,
        householdId);
  }

  private static Map<String, Integer> keptCalendarOffsets(
      ChoreSchedule schedule, List<UUID> participants, boolean kindChanged) {
    if (schedule.getId() == null || kindChanged) {
      return null;
    }
    Map<String, Integer> kept = new java.util.LinkedHashMap<>();
    OccurrenceService.turnOffsets(schedule.getStrategyConfig())
        .forEach(
            (userId, offset) -> {
              if (participants.contains(userId) && offset != 0) {
                kept.put(userId.toString(), offset);
              }
            });
    return kept.isEmpty() ? null : kept;
  }

  /** Settings checks for AFTER_COMPLETION and AS_NEEDED, with messages the form can show. */
  private static void validateOpenCopySettings(ScheduleKind kind, ChoreScheduleRequest request) {
    if (request.endsOn() != null) {
      throw new InvalidHouseholdException("An end date doesn't apply to this chore type.");
    }
    if (request.recurrenceRule() != null && request.recurrenceRule().contains("COUNT=")) {
      throw new InvalidHouseholdException("A number of times doesn't apply to this chore type.");
    }
    if (kind == ScheduleKind.AFTER_COMPLETION) {
      if (request.intervalUnit() == null || request.intervalCount() == null) {
        throw new InvalidHouseholdException("Choose how long after it's done the next one is due.");
      }
      if (request.intervalUnit() == IntervalUnit.DAY
          && (request.intervalCount() < 1 || request.intervalCount() > 365)) {
        throw new InvalidHouseholdException("Choose between 1 and 365 days after it's done.");
      }
      if (request.intervalUnit() == IntervalUnit.WEEK
          && (request.intervalCount() < 1 || request.intervalCount() > 52)) {
        throw new InvalidHouseholdException("Choose between 1 and 52 weeks after it's done.");
      }
      if (request.startsOn() == null) {
        throw new InvalidHouseholdException("Choose the first due date.");
      }
      if (request.backstopEnabled() != null || request.backstopDays() != null) {
        throw new InvalidHouseholdException(
            "\"Do at least every\" only applies to When needed chores.");
      }
    } else {
      if (request.intervalCount() != null || request.intervalUnit() != null) {
        throw new InvalidHouseholdException(
            "An interval after it's done doesn't apply to When needed chores.");
      }
      if (!Boolean.FALSE.equals(request.backstopEnabled())
          && request.backstopDays() != null
          && (request.backstopDays() < 1 || request.backstopDays() > 30)) {
        throw new InvalidHouseholdException("Choose \"at least every\" between 1 and 30 days.");
      }
    }
  }

  private ChoreSchedule createSchedule(Chore chore, Household household) {
    ChoreSchedule schedule = new ChoreSchedule();
    schedule.setHousehold(household);
    schedule.setChore(chore);
    return schedule;
  }

  private User validateActiveMember(UUID householdId, UUID userId) {
    if (!membershipRepository.existsByHousehold_IdAndUser_IdAndStatus(
        householdId, userId, MembershipStatus.ACTIVE)) {
      throw new InvalidHouseholdException(
          "Every selected participant must be an ACTIVE member of this household.");
    }
    return userRepository
        .findById(userId)
        .orElseThrow(
            () ->
                new InvalidHouseholdException(
                    "Every selected participant must be an ACTIVE member of this household."));
  }

  private ScheduleConfiguration validateScheduleConfiguration(
      UUID householdId,
      AssignmentStrategy strategy,
      List<UUID> selectedParticipantIds,
      int peopleNeeded,
      UUID fixedAssigneeId) {
    if (peopleNeeded < 1 || peopleNeeded > 50) {
      throw new InvalidHouseholdException("People Needed must be between 1 and 50.");
    }
    List<UUID> participantIds = new ArrayList<>(selectedParticipantIds);
    if (participantIds.stream().distinct().count() != participantIds.size()) {
      throw new InvalidHouseholdException("Schedule participants cannot contain duplicates.");
    }
    if (strategy == AssignmentStrategy.FIXED
        && participantIds.isEmpty()
        && fixedAssigneeId != null
        && peopleNeeded == 1) {
      participantIds.add(fixedAssigneeId);
    }
    if (strategy == AssignmentStrategy.FIXED) {
      if (participantIds.size() != peopleNeeded) {
        throw new InvalidHouseholdException(
            "FIXED assignment requires exactly People Needed distinct members.");
      }
      if (fixedAssigneeId == null || !participantIds.contains(fixedAssigneeId)) {
        throw new InvalidHouseholdException(
            "Choose a fixed assignee from the selected participants before activating this chore.");
      }
    } else if (strategy == AssignmentStrategy.ROUND_ROBIN
        || strategy == AssignmentStrategy.RANDOM
        || strategy == AssignmentStrategy.BALANCED) {
      if (participantIds.size() < peopleNeeded) {
        throw new InvalidHouseholdException(
            "Rotation and random pools must contain at least People Needed members.");
      }
      if (fixedAssigneeId != null) {
        throw new InvalidHouseholdException("A fixed assignee is only valid for FIXED assignment.");
      }
    } else if (!participantIds.isEmpty() || fixedAssigneeId != null) {
      throw new InvalidHouseholdException(
          "Participants are only valid for FIXED, ROUND_ROBIN, RANDOM or BALANCED assignment.");
    }
    for (UUID participantId : participantIds) {
      validateActiveMember(householdId, participantId);
    }
    return new ScheduleConfiguration(
        List.copyOf(participantIds),
        fixedAssigneeId == null ? null : validateActiveMember(householdId, fixedAssigneeId));
  }

  /** The household's level for new chores (E13); STANDARD when it has none. */
  private String householdDefaultReminderMode(UUID householdId) {
    String mode =
        jdbc.query(
            "SELECT default_reminder_mode FROM households WHERE id=?",
            rs -> rs.next() ? rs.getString(1) : null,
            householdId);
    return mode == null || !ReminderModes.CHOOSABLE.contains(mode) ? ReminderModes.DEFAULT : mode;
  }

  /**
   * A chore's reminder level changed (E13): cancels the reminders planned but not yet sent for its
   * open occurrences, and the notification scheduler plans the new level's on its next run (the
   * same path as a moved deadline). Sent reminders, and done or skipped occurrences, are untouched;
   * a slot both levels share is planned again under a versioned key, never sent twice.
   */
  private void cancelPlannedReminders(UUID choreId) {
    String open =
        """
            SELECT id FROM chore_assignments
            WHERE chore_id=? AND status IN ('PENDING', 'SUBMITTED')
            """;
    String timed = "('CHORE_DUE_SOON','CHORE_DUE_NOW','CHORE_OVERDUE')";
    jdbc.update(
        """
            UPDATE notification_deliveries d SET status='CANCELLED'
            FROM notifications n
            WHERE d.notification_id=n.id AND n.status='PENDING'
              AND n.reference_type='CHORE_ASSIGNMENT' AND n.type IN %s
              AND n.reference_id IN (%s) AND d.status IN ('PENDING','FAILED')
            """
            .formatted(timed, open),
        choreId);
    jdbc.update(
        """
            UPDATE notification_push_delivery_targets t
            SET status='CANCELLED', next_attempt_at=NULL, updated_at=NOW()
            FROM notifications n
            WHERE t.notification_id=n.id AND n.status='PENDING'
              AND n.reference_type='CHORE_ASSIGNMENT' AND n.type IN %s
              AND n.reference_id IN (%s) AND t.status IN ('PENDING','FAILED')
            """
            .formatted(timed, open),
        choreId);
    jdbc.update(
        """
            UPDATE notifications SET status='CANCELLED'
            WHERE status='PENDING' AND reference_type='CHORE_ASSIGNMENT' AND type IN %s
              AND reference_id IN (%s)
            """
            .formatted(timed, open),
        choreId);
  }

  private void lockHousehold(UUID householdId) {
    if (jdbc.query(
            "SELECT id FROM households WHERE id=? FOR UPDATE",
            (rs, row) -> rs.getObject("id", UUID.class),
            householdId)
        .isEmpty()) {
      throw new HouseholdAccessDeniedException("You are not authorized to manage chores.");
    }
  }

  private HouseholdMembership authorize(UUID householdId, Authentication authentication) {
    if (authentication == null || authentication.getName() == null) {
      throw new HouseholdAccessDeniedException("You are not authorized to manage chores.");
    }
    User user =
        userRepository
            .findByEmailIgnoreCase(authentication.getName())
            .filter(found -> found.getAccountStatus() == AccountStatus.ACTIVE)
            .orElseThrow(
                () ->
                    new HouseholdAccessDeniedException("You are not authorized to manage chores."));
    HouseholdMembership membership =
        membershipRepository
            .findByHousehold_IdAndUser_Id(householdId, user.getId())
            .filter(found -> found.getStatus() == MembershipStatus.ACTIVE)
            .filter(
                found ->
                    found.getRole() == HouseholdRole.OWNER
                        || found.getRole() == HouseholdRole.ADMIN)
            .orElseThrow(
                () ->
                    new HouseholdAccessDeniedException("You are not authorized to manage chores."));
    return membership;
  }

  private Chore findChore(UUID householdId, UUID choreId) {
    return choreRepository
        .findByIdAndHousehold_Id(choreId, householdId)
        .orElseThrow(() -> new ResourceNotFoundException("Chore was not found in this household."));
  }

  private Chore findMutableChore(UUID householdId, UUID choreId) {
    Chore chore = findChore(householdId, choreId);
    if (chore.getArchivedAt() != null) {
      throw new ResourceNotFoundException("Chore was not found in this household.");
    }
    return chore;
  }

  private ChoreResponse toResponse(Chore chore) {
    return toResponse(
        chore,
        choreScheduleRepository.findByChore_IdAndHousehold_Id(
            chore.getId(), chore.getHousehold().getId()),
        choreSteps.stepsOf(chore.getId()));
  }

  private ChoreResponse toResponse(
      Chore chore, Optional<ChoreSchedule> stored, List<ChoreResponse.Step> steps) {
    ChoreScheduleResponse scheduleResponse =
        stored
            .map(
                schedule ->
                    new ChoreScheduleResponse(
                        schedule.getRecurrenceRule(),
                        schedule.getTimezone(),
                        schedule.getStartsOn(),
                        schedule.getEndsOn(),
                        schedule.getDueTime(),
                        schedule.getAssignmentStrategy(),
                        schedule.getFixedAssignee() == null
                            ? null
                            : schedule.getFixedAssignee().getId(),
                        participantIds(schedule.getStrategyConfig()),
                        schedule.isActive(),
                        peopleNeeded(schedule.getStrategyConfig()),
                        schedule.getKind(),
                        schedule.getIntervalCount(),
                        schedule.getIntervalUnit(),
                        schedule.getBackstopDays(),
                        RotationConfig.everyone(schedule.getStrategyConfig()),
                        RotationConfig.weeks(schedule.getStrategyConfig()),
                        schedule.isNeedsSomeone()))
            .orElse(null);
    return new ChoreResponse(
        chore.getId(),
        chore.getHousehold().getId(),
        chore.getCategory() == null ? null : chore.getCategory().getId(),
        chore.getTitle(),
        chore.getDescription(),
        chore.getDefaultPriority(),
        chore.getDifficulty(),
        chore.getEstimatedMinutes(),
        chore.isRequiresVerification(),
        chore.isActive(),
        chore.getArchivedAt(),
        chore.getCreatedAt(),
        chore.getUpdatedAt(),
        scheduleResponse,
        steps,
        chore.getReminderMode(),
        chore.getVersion());
  }

  private List<ChoreCategoryResponse> categoriesFor(UUID householdId) {
    Map<UUID, Long> counts = choreCounts(householdId);
    return choreCategoryRepository
        .findByHousehold_IdOrderBySortOrderAscNameAsc(householdId)
        .stream()
        .map(category -> categoryResponse(category, counts))
        .toList();
  }

  private static ChoreCategoryResponse categoryResponse(
      ChoreCategory category, Map<UUID, Long> counts) {
    return new ChoreCategoryResponse(
        category.getId(),
        category.getName(),
        category.getIconKey(),
        category.getSortOrder(),
        category.getCreatedAt(),
        counts.getOrDefault(category.getId(), 0L));
  }

  /** Non-archived (active or paused) chores per category. */
  private Map<UUID, Long> choreCounts(UUID householdId) {
    Map<UUID, Long> counts = new HashMap<>();
    jdbc.query(
        """
            SELECT category_id, COUNT(*) AS chores FROM chores
            WHERE household_id=? AND category_id IS NOT NULL AND archived_at IS NULL
            GROUP BY category_id
            """,
        rs -> {
          counts.put(rs.getObject("category_id", UUID.class), rs.getLong("chores"));
        },
        householdId);
    return counts;
  }

  private ChoreCategory findCategory(UUID householdId, UUID categoryId) {
    return choreCategoryRepository
        .findById(categoryId)
        .filter(category -> category.getHousehold().getId().equals(householdId))
        .orElseThrow(
            () -> new ResourceNotFoundException("Category was not found in this household."));
  }

  private static String validCategoryName(ChoreCategoryRequest request) {
    String name = request == null || request.name() == null ? "" : request.name().strip();
    if (name.isEmpty()) {
      throw new InvalidHouseholdException("Enter a category name.");
    }
    if (name.length() > MAX_CATEGORY_NAME_LENGTH) {
      throw new InvalidHouseholdException(
          "Category names can be at most %d characters.".formatted(MAX_CATEGORY_NAME_LENGTH));
    }
    return name;
  }

  private static String validCategoryIcon(ChoreCategoryRequest request) {
    String iconKey = request == null ? null : request.iconKey();
    if (!ChoreCategoryIcons.isAllowed(iconKey)) {
      throw new InvalidHouseholdException("Choose an icon for this category.");
    }
    return iconKey;
  }

  private void rejectDuplicateCategoryName(UUID householdId, String name, UUID exceptCategoryId) {
    // LOWER() on both sides matches ux_category_name_per_household exactly.
    Boolean taken =
        jdbc.queryForObject(
            """
                SELECT EXISTS (
                  SELECT 1 FROM chore_categories
                  WHERE household_id=? AND LOWER(name)=LOWER(?) AND id IS DISTINCT FROM ?
                )
                """,
            Boolean.class,
            householdId,
            name,
            exceptCategoryId);
    if (Boolean.TRUE.equals(taken)) {
      throw new DuplicateResourceException(DUPLICATE_CATEGORY_NAME);
    }
  }

  private void saveCategory(ChoreCategory category) {
    try {
      choreCategoryRepository.saveAndFlush(category);
    } catch (DataIntegrityViolationException exception) {
      // A concurrent writer that bypassed the household lock can still win the unique index.
      if (String.valueOf(exception.getMostSpecificCause().getMessage())
          .contains("ux_category_name_per_household")) {
        throw new DuplicateResourceException(DUPLICATE_CATEGORY_NAME);
      }
      throw exception;
    }
  }

  private List<UUID> participantIds(Map<String, Object> config) {
    Object value = config == null ? null : config.get("participantUserIds");
    if (!(value instanceof List<?> ids)) {
      return List.of();
    }
    return ids.stream().map(Object::toString).map(UUID::fromString).toList();
  }

  private int peopleNeeded(Map<String, Object> config) {
    Object value = config == null ? null : config.get("peopleNeeded");
    return value instanceof Number number ? number.intValue() : 1;
  }

  private record ScheduleConfiguration(List<UUID> participantIds, User fixedAssignee) {}
}
