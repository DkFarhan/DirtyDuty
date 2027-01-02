package com.dirtyduty.app.service;

import com.dirtyduty.app.activity.ActivityDetails;
import com.dirtyduty.app.activity.ActivityDetails.Field;
import com.dirtyduty.app.activity.ActivityEntity;
import com.dirtyduty.app.activity.ActivityRecorder;
import com.dirtyduty.app.activity.ActivityType;
import com.dirtyduty.app.dto.board.BoardMemberResponse;
import com.dirtyduty.app.dto.board.BoardPostRequest;
import com.dirtyduty.app.dto.board.BoardPostResponse;
import com.dirtyduty.app.dto.board.BoardPostSeriesResponse;
import com.dirtyduty.app.dto.board.BoardReaderResponse;
import com.dirtyduty.app.dto.board.BoardResponse;
import com.dirtyduty.app.dto.progress.ThanksSummary;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.notification.DefaultNotificationGenerator;
import com.dirtyduty.app.notification.NotificationEvent;
import com.dirtyduty.app.notification.NotificationEventService;
import com.dirtyduty.app.notification.NotificationRevisions;
import com.dirtyduty.app.progress.ThanksService;
import com.dirtyduty.app.repository.UserRepository;
import java.sql.Array;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Household Board: posts the whole house needs to know or act on that aren't chores.
 *
 * <p>Lifecycle. A post is active while {@code past_at} is null. Events become Past when their date
 * has ended in the household's time zone, heads-ups after 7 days, problems when marked fixed; a
 * pinned post never does, and unpinning one that would already be Past moves it there at that
 * moment. {@code past_at} is set lazily whenever the household's board is read, and by {@link
 * #runRetention} from the nightly retention job, which also hard-deletes posts that have been Past
 * for 30 days. Away mode's heads-up stays until its {@code active_until} day has ended instead of
 * for 7 days.
 *
 * <p>Repeating events (C1). A series ({@code board_post_series}) holds what its dates look like;
 * only its next date exists as a post. When a series has no post that isn't Past (its post went
 * Past, or was deleted with "Just this one"), the first rule date after {@code current_on} that
 * isn't behind today becomes its post: on every board read and in the hourly {@link
 * BoardSeriesScheduler}, so a missed run never leaves a gap. Those later posts send no "new post"
 * push, only the event reminders.
 *
 * <p>Lock order matches the rest of the app: the household row first (FOR UPDATE for writes, FOR
 * SHARE for reads so they still wait for a member exit), then post rows, then series rows, then
 * notification rows.
 */
@Service
public class BoardPostService {
  static final Duration REMIND_REPEAT_WINDOW = Duration.ofHours(2);
  static final Duration URGENT_WINDOW = Duration.ofHours(1);
  static final Duration HEADS_UP_LIFETIME = Duration.ofDays(7);
  static final Duration PAST_RETENTION = Duration.ofDays(30);
  static final LocalTime EVENING_REMINDER = LocalTime.of(19, 0);
  static final LocalTime MORNING_REMINDER = LocalTime.of(8, 0);
  static final int MAX_TITLE_LENGTH = 120;
  static final int MAX_DETAILS_LENGTH = 2000;
  static final int MAX_SEEN_BATCH = 100;
  static final String FORMER_MEMBER = "Former member";
  static final String REFERENCE_TYPE = "BOARD_POST";
  static final String CATEGORY = "BOARD";

  private static final DateTimeFormatter DAY_FORMAT =
      DateTimeFormatter.ofPattern("EEE, MMM d", Locale.ENGLISH);
  private static final DateTimeFormatter TIME_FORMAT =
      DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH);
  private static final DateTimeFormatter HOUR_FORMAT =
      DateTimeFormatter.ofPattern("h a", Locale.ENGLISH);

  /** The post columns every read selects, aliased on {@code p}. */
  private static final String POST_COLUMNS =
      """
      p.id, p.household_id, p.author_user_id, p.type, p.title, p.details, p.event_date,
      p.start_time, p.end_time, p.pinned, p.notify_mode, p.handler_user_id, p.fixed_at,
      p.fixed_by_user_id, p.last_reminded_at, p.past_at, p.edited_at, p.created_at, p.urgent,
      p.series_id
      """;

  /** The series columns every series read selects. */
  private static final String SERIES_COLUMNS =
      """
      id, household_id, author_user_id, title, details, start_time, end_time, notify_mode,
      recurrence_rule, starts_on, ends_on, current_on, stopped_at
      """;

  /** Active, unpinned posts whose time is up (household {@code h} joined on {@code p}). */
  private static final String EXPIRED_PREDICATE =
      """
      p.past_at IS NULL AND NOT p.pinned AND (
          (p.type='EVENT' AND ((p.event_date + 1)::timestamp AT TIME ZONE h.timezone) <= ?)
          OR (p.type='HEADS_UP' AND CASE WHEN p.active_until IS NULL
                  THEN p.created_at + INTERVAL '7 days'
                  ELSE (p.active_until + 1)::timestamp AT TIME ZONE h.timezone END <= ?)
          OR (p.type='PROBLEM' AND p.fixed_at IS NOT NULL)
      )
      """;

  private final JdbcTemplate jdbc;
  private final UserRepository userRepository;
  private final MembershipExitCleanupService membershipLocks;
  private final NotificationEventService notificationEventService;
  private final BoardListService boardListService;
  private final ThanksService thanks;
  private final ActivityRecorder activity;
  private final SentRequests sentRequests;
  private Clock clock = Clock.systemUTC();

  public BoardPostService(
      JdbcTemplate jdbc,
      UserRepository userRepository,
      MembershipExitCleanupService membershipLocks,
      NotificationEventService notificationEventService,
      BoardListService boardListService,
      ThanksService thanks,
      ActivityRecorder activity,
      SentRequests sentRequests) {
    this.jdbc = jdbc;
    this.userRepository = userRepository;
    this.membershipLocks = membershipLocks;
    this.notificationEventService = notificationEventService;
    this.boardListService = boardListService;
    this.thanks = thanks;
    this.activity = activity;
    this.sentRequests = sentRequests;
  }

  /** Tests pin the clock; {@code null} restores the system clock. */
  void useClock(Clock testClock) {
    this.clock = testClock == null ? Clock.systemUTC() : testClock;
  }

  private OffsetDateTime now() {
    return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
  }

  // ---- Reads -----------------------------------------------------------------------------------

  @Transactional
  public BoardResponse board(UUID householdId, Authentication authentication) {
    Actor actor = readActor(householdId, authentication);
    refresh(householdId, actor);
    List<PostRow> rows =
        jdbc.query(
            "SELECT "
                + POST_COLUMNS
                + " FROM board_posts p WHERE p.household_id=? AND p.past_at IS NULL"
                + " ORDER BY p.created_at DESC, p.id",
            this::postRow,
            householdId);
    Integer pastCount =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM board_posts WHERE household_id=? AND past_at IS NOT NULL",
            Integer.class,
            householdId);
    List<BoardPostResponse> posts = responses(rows, actor);
    int unseen = (int) posts.stream().filter(post -> !post.viewer().seen()).count();
    return new BoardResponse(
        posts,
        pastCount == null ? 0 : pastCount,
        unseen,
        actor.admin(),
        actor.members().values().stream()
            .map(member -> new BoardMemberResponse(member.userId(), member.name(), member.role()))
            .toList(),
        boardListService.toBuyCount(householdId),
        boardListService.shoppingSummary(householdId, actor.zone()));
  }

  /** Past posts, most recently Past first. */
  @Transactional
  public List<BoardPostResponse> past(UUID householdId, Authentication authentication) {
    Actor actor = readActor(householdId, authentication);
    refresh(householdId, actor);
    List<PostRow> rows =
        jdbc.query(
            "SELECT "
                + POST_COLUMNS
                + " FROM board_posts p WHERE p.household_id=? AND p.past_at IS NOT NULL"
                + " ORDER BY p.past_at DESC, p.id",
            this::postRow,
            householdId);
    return responses(rows, actor);
  }

  /** Active posts the viewer has not seen yet (the author counts as having seen their own). */
  @Transactional
  public int unseenCount(UUID householdId, Authentication authentication) {
    Actor actor = readActor(householdId, authentication);
    refresh(householdId, actor);
    Integer count =
        jdbc.queryForObject(
            """
                SELECT COUNT(*) FROM board_posts p
                WHERE p.household_id=? AND p.past_at IS NULL
                  AND p.author_user_id IS DISTINCT FROM ?
                  AND NOT EXISTS (
                      SELECT 1 FROM board_post_reads r WHERE r.post_id=p.id AND r.user_id=?
                  )
                """,
            Integer.class,
            householdId,
            actor.userId(),
            actor.userId());
    return count == null ? 0 : count;
  }

  @Transactional
  public BoardPostResponse get(UUID householdId, UUID postId, Authentication authentication) {
    Actor actor = readActor(householdId, authentication);
    refresh(householdId, actor);
    return response(requirePost(householdId, postId, false), actor);
  }

  // ---- Create, edit, delete --------------------------------------------------------------------

  @Transactional
  public BoardPostResponse create(
      UUID householdId, BoardPostRequest request, Authentication authentication) {
    return create(householdId, request, authentication, null);
  }

  /**
   * As above. {@code requestKey}: what was already saved with it is the answer, not a second post
   * (see {@link SentRequests}).
   */
  @Transactional
  public BoardPostResponse create(
      UUID householdId, BoardPostRequest request, Authentication authentication, UUID requestKey) {
    Actor actor = writeActor(householdId, authentication);
    OffsetDateTime now = now();
    // Before the checks: a date that was fine then may have passed since.
    Optional<List<UUID>> saved =
        sentRequests.saved(actor.userId(), requestKey, SentRequests.Kind.BOARD_POST, householdId);
    if (saved.isPresent()) {
      refresh(householdId, actor);
      return findPost(householdId, saved.get().getFirst(), false)
          .map(post -> response(post, actor))
          .orElseThrow(SentRequests::removedSince);
    }
    Draft draft = validate(request, actor, null, true);
    UUID postId = UUID.randomUUID();
    boolean urgent = request != null && Boolean.TRUE.equals(request.urgent());
    if (urgent) {
      requireUrgentAllowance(actor, now);
    }
    UUID seriesId = null;
    if (draft.repeat() != null) {
      // The first post is the first date on or after the chosen one that isn't already behind.
      LocalDate first = firstSeriesDate(draft, today(actor));
      seriesId = UUID.randomUUID();
      jdbc.update(
          """
              INSERT INTO board_post_series
                  (id, household_id, author_user_id, title, details, start_time, end_time,
                   notify_mode, recurrence_rule, starts_on, ends_on, current_on, created_at,
                   updated_at)
              VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
              """,
          seriesId,
          householdId,
          actor.userId(),
          draft.title(),
          draft.details(),
          draft.startTime(),
          draft.endTime(),
          draft.notifyMode(),
          draft.repeat().toString(),
          draft.eventDate(),
          draft.repeatEndsOn(),
          first,
          now,
          now);
      replaceSeriesRecipients(seriesId, draft.recipients());
      draft = draft.on(first);
    }
    jdbc.update(
        """
            INSERT INTO board_posts
                (id, household_id, author_user_id, type, title, details, event_date, start_time,
                 end_time, pinned, notify_mode, created_at, updated_at, urgent, series_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """,
        postId,
        householdId,
        actor.userId(),
        draft.type(),
        draft.title(),
        draft.details(),
        draft.eventDate(),
        draft.startTime(),
        draft.endTime(),
        draft.pinned(),
        draft.notifyMode(),
        now,
        now,
        urgent,
        seriesId);
    replaceRecipients(postId, draft.recipients());
    PostRow post = requirePost(householdId, postId, false);
    record(actor, ActivityType.POST_CREATED, post, details(post));
    // Creating a series sends the usual "new post" push, once; later dates only get reminders.
    for (UUID recipient : notifyRecipients(post, actor.members().keySet(), Set.of())) {
      publish(
          "BOARD_POST_NEW",
          actor.userId(),
          post,
          recipient,
          Map.of("post_when", whenSuffix(post)),
          null);
    }
    planEventReminders(post, actor);
    sentRequests.remember(
        actor.userId(), requestKey, SentRequests.Kind.BOARD_POST, householdId, List.of(postId));
    return response(post, actor);
  }

  /**
   * Edits a post. For a post of a repeating event, {@code scope} THIS (the default) changes only
   * this date, which stays part of the series; ALL_FUTURE changes the series and this post. With
   * ALL_FUTURE, a new repeat or a new date restarts the series from the chosen date (this post
   * moves to its first date), and "Doesn't repeat" stops it (this post stays, on its own).
   */
  @Transactional
  public BoardPostResponse update(
      UUID householdId, UUID postId, BoardPostRequest request, Authentication authentication) {
    Actor actor = writeActor(householdId, authentication);
    refresh(householdId, actor);
    PostRow before = requirePost(householdId, postId, true);
    requireAuthorOrAdmin(before, actor, "edit");
    requireActive(before, "edited");
    String scope = scopeOf(request == null ? null : request.scope(), "THIS", "ALL_FUTURE");
    SeriesRow series = before.seriesId() == null ? null : lockSeries(before.seriesId());
    boolean allFuture = series != null && "ALL_FUTURE".equals(scope);
    if (allFuture) {
      requireSeriesManager(series, actor);
    }
    List<UUID> notifiedBefore = recipientsOf(postId);
    // The repeat fields count when changing the whole series, or turning repeat on.
    Draft draft = validate(request, actor, before, series == null || allFuture);
    String ruleAfter = draft.repeat() == null ? null : draft.repeat().toString();
    // An edit for all future dates replaces the series' values too, where they differ.
    SeriesRow replacedSeries = allFuture && draft.repeat() != null ? series : null;
    List<UUID> seriesNotifiedBefore =
        replacedSeries == null
            ? notifiedBefore
            : jdbc.queryForList(
                "SELECT user_id FROM board_post_series_recipients WHERE series_id=?",
                UUID.class,
                series.id());
    if (series != null && !allFuture && !"EVENT".equals(draft.type())) {
      throw new InvalidHouseholdException(
          "A repeating event stays an event. Stop repeating it first.");
    }
    OffsetDateTime now = now();
    UUID seriesId = before.seriesId();
    if (series == null && draft.repeat() != null) {
      // Turning repeat on: a new series from the chosen date; this post becomes its first date.
      LocalDate first = firstSeriesDate(draft, today(actor));
      seriesId = UUID.randomUUID();
      jdbc.update(
          """
              INSERT INTO board_post_series
                  (id, household_id, author_user_id, title, details, start_time, end_time,
                   notify_mode, recurrence_rule, starts_on, ends_on, current_on, created_at,
                   updated_at)
              VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
              """,
          seriesId,
          householdId,
          before.authorUserId(),
          draft.title(),
          draft.details(),
          draft.startTime(),
          draft.endTime(),
          draft.notifyMode(),
          draft.repeat().toString(),
          draft.eventDate(),
          draft.repeatEndsOn(),
          first,
          now,
          now);
      replaceSeriesRecipients(seriesId, draft.recipients());
      draft = draft.on(first);
    } else if (allFuture && draft.repeat() == null) {
      // "Doesn't repeat" for all future: the series stops and this post stays on its own.
      stopSeries(series.id(), now);
      seriesId = null;
    } else if (allFuture) {
      RecurrenceRule current = RecurrenceRule.parse(series.rule());
      boolean restart =
          !draft.repeat().equals(current) || !draft.eventDate().equals(before.eventDate());
      LocalDate startsOn = series.startsOn();
      LocalDate currentOn = series.currentOn();
      RecurrenceRule rule = draft.repeat();
      if (restart) {
        rule = carriedCount(rule, current, series);
        startsOn = draft.eventDate();
        currentOn = firstSeriesDate(draft.withRepeat(rule), today(actor));
        draft = draft.on(currentOn);
      }
      ruleAfter = rule.toString();
      jdbc.update(
          """
              UPDATE board_post_series
              SET title=?, details=?, start_time=?, end_time=?, notify_mode=?, recurrence_rule=?,
                  starts_on=?, ends_on=?, current_on=?, updated_at=?
              WHERE id=?
              """,
          draft.title(),
          draft.details(),
          draft.startTime(),
          draft.endTime(),
          draft.notifyMode(),
          rule.toString(),
          startsOn,
          draft.repeatEndsOn(),
          currentOn,
          now,
          series.id());
      replaceSeriesRecipients(series.id(), draft.recipients());
    }
    boolean wasEvent = "EVENT".equals(before.type());
    boolean isEvent = "EVENT".equals(draft.type());
    boolean whenChanged =
        wasEvent
            && isEvent
            && (!before.eventDate().equals(draft.eventDate())
                || !java.util.Objects.equals(before.startTime(), draft.startTime())
                || !java.util.Objects.equals(before.endTime(), draft.endTime()));
    boolean problem = "PROBLEM".equals(draft.type());
    jdbc.update(
        """
            UPDATE board_posts
            SET type=?, title=?, details=?, event_date=?, start_time=?, end_time=?, pinned=?,
                notify_mode=?,
                handler_user_id=CASE WHEN ? THEN handler_user_id END,
                fixed_at=CASE WHEN ? THEN fixed_at END,
                fixed_by_user_id=CASE WHEN ? THEN fixed_by_user_id END,
                series_id=?, edited_at=?, updated_at=?
            WHERE id=?
            """,
        draft.type(),
        draft.title(),
        draft.details(),
        draft.eventDate(),
        draft.startTime(),
        draft.endTime(),
        draft.pinned(),
        draft.notifyMode(),
        problem,
        problem,
        problem,
        seriesId,
        now,
        now,
        postId);
    replaceRecipients(postId, draft.recipients());
    if (before.pinned() && !draft.pinned()) {
      // Unpinned after its time was up: it becomes Past now, so retention counts from today.
      jdbc.update(
          "UPDATE board_posts p SET past_at=?, updated_at=? FROM households h"
              + " WHERE h.id=p.household_id AND p.id=? AND "
              + EXPIRED_PREDICATE,
          now,
          now,
          postId,
          now,
          now);
    }
    PostRow after = requirePost(householdId, postId, false);
    // A repeat is only part of the edit when it could change: for all future dates, or turned on.
    Repeat repeatBefore =
        series == null ? new Repeat(null, null) : new Repeat(series.rule(), series.endsOn());
    Repeat repeatAfter = repeatBefore;
    if (series == null || allFuture) {
      repeatAfter =
          ruleAfter == null ? new Repeat(null, null) : new Repeat(ruleAfter, draft.repeatEndsOn());
    }
    recordEdit(
        actor,
        before,
        after,
        replacedSeries,
        repeatBefore,
        repeatAfter,
        // The same people on the post but not on the series: the series is what changed.
        Set.copyOf(notifiedBefore).equals(Set.copyOf(draft.recipients()))
            ? seriesNotifiedBefore
            : notifiedBefore,
        draft.recipients(),
        allFuture);
    if (whenChanged) {
      // Everyone confirms the new date again, and the people notified hear that it moved.
      jdbc.update("UPDATE board_post_reads SET got_it_at=NULL WHERE post_id=?", postId);
      for (UUID recipient :
          notifyRecipients(after, actor.members().keySet(), Set.of(actor.userId()))) {
        publish(
            "BOARD_POST_CHANGED",
            actor.userId(),
            after,
            recipient,
            Map.of("post_when_long", whenLong(after)),
            null);
      }
    }
    cancelPendingNotifications(postId, List.of("BOARD_EVENT_REMINDER"));
    planEventReminders(after, actor);
    return response(after, actor);
  }

  /** Deletes a post that doesn't repeat, or "Just this one" of a repeating event. */
  @Transactional
  public void delete(UUID householdId, UUID postId, Authentication authentication) {
    delete(householdId, postId, null, null, authentication);
  }

  @Transactional
  public void delete(UUID householdId, UUID postId, String scope, Authentication authentication) {
    delete(householdId, postId, scope, null, authentication);
  }

  /**
   * Deletes a post. For a post of a repeating event, {@code scope} THIS (the default) deletes this
   * date and makes the next one straight away; ALL_FUTURE ends the series and deletes this post and
   * any upcoming one (Past posts stay); STOP ends the series and keeps this post on its own.
   *
   * <p>ALL_FUTURE and STOP act on a series, so they never delete a post that has none, and {@code
   * seriesId}, the series the person confirmed, must still be the post's: a repeat that was stopped
   * (or replaced) meanwhile is a conflict, not a different series to end. A STOP repeated after it
   * worked (the post no longer repeats) changes nothing.
   */
  @Transactional
  public void delete(
      UUID householdId, UUID postId, String scope, UUID seriesId, Authentication authentication) {
    Actor actor = writeActor(householdId, authentication);
    PostRow post = requirePost(householdId, postId, true);
    requireAuthorOrAdmin(post, actor, "delete");
    String chosen = scopeOf(scope, "THIS", "ALL_FUTURE", "STOP");
    if (!"THIS".equals(chosen)) {
      if ("STOP".equals(chosen) && post.seriesId() == null) {
        return;
      }
      if (post.seriesId() == null || (seriesId != null && !seriesId.equals(post.seriesId()))) {
        throw new DuplicateResourceException(
            "This event's repeat has changed. Check it and try again.");
      }
    }
    SeriesRow series = post.seriesId() == null ? null : lockSeries(post.seriesId());
    if (series == null || "THIS".equals(chosen)) {
      cancelPendingNotifications(postId, null);
      record(actor, ActivityType.POST_DELETED, post, details(post));
      jdbc.update("DELETE FROM board_posts WHERE id=?", postId);
      if (series != null) {
        advanceSeries(series.id(), actor);
      }
      return;
    }
    requireSeriesManager(series, actor);
    OffsetDateTime now = now();
    if ("STOP".equals(chosen)) {
      stopSeries(series.id(), now);
      // A Past date keeps its stopped series, so the same request can come again.
      if (series.stoppedAt() == null) {
        record(
            actor,
            ActivityType.POST_EDITED,
            post,
            details(post).allFuture(true).change(Field.REPEAT, series.rule(), null));
      }
      return;
    }
    List<UUID> doomed =
        jdbc.query(
            "SELECT id FROM board_posts WHERE series_id=? AND (past_at IS NULL OR id=?)"
                + " ORDER BY id FOR UPDATE",
            (rs, row) -> rs.getObject("id", UUID.class),
            series.id(),
            postId);
    jdbc.update(
        "UPDATE board_post_series SET stopped_at=?, updated_at=? WHERE id=?",
        now,
        now,
        series.id());
    for (UUID id : doomed) {
      cancelPendingNotifications(id, null);
      PostRow doomedPost = requirePost(householdId, id, false);
      record(actor, ActivityType.POST_DELETED, doomedPost, details(doomedPost).allFuture(true));
      jdbc.update("DELETE FROM board_posts WHERE id=?", id);
    }
  }

  // ---- Activity --------------------------------------------------------------------------------

  private void record(Actor actor, ActivityType type, PostRow post, ActivityDetails details) {
    activity.record(
        post.householdId(), actor.userId(), type, ActivityEntity.BOARD_POST, post.id(), details);
  }

  private ActivityDetails details(PostRow post) {
    return (isAwayNotice(post.id())
            ? ActivityDetails.awayNotice()
            : ActivityDetails.titled(post.title()))
        .postType(post.type());
  }

  /** Only away mode's heads-up has an active_until, and its title says who is away. */
  private boolean isAwayNotice(UUID postId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT active_until IS NOT NULL FROM board_posts WHERE id=?", Boolean.class, postId));
  }

  /** How a post repeats: no rule when it doesn't. */
  private record Repeat(String rule, LocalDate endsOn) {}

  /** The value an edit replaced: the post's, or the series' when only that one was different. */
  private static <T> T replaced(T onPost, T onSeries, T now, SeriesRow series) {
    return series != null && java.util.Objects.equals(onPost, now) ? onSeries : onPost;
  }

  private void recordEdit(
      Actor actor,
      PostRow before,
      PostRow after,
      SeriesRow series,
      Repeat repeatBefore,
      Repeat repeatAfter,
      List<UUID> notifiedBefore,
      List<UUID> notifiedAfter,
      boolean allFuture) {
    ActivityDetails details = details(after).allFuture(allFuture);
    if (isAwayNotice(after.id())) {
      details.changedWithoutValues(Field.TITLE, before.title(), after.title());
    } else {
      details.change(
          Field.TITLE,
          replaced(before.title(), series == null ? null : series.title(), after.title(), series),
          after.title());
    }
    details
        .change(
            Field.NOTES,
            replaced(
                before.details(),
                series == null ? null : series.details(),
                after.details(),
                series),
            after.details())
        .change(Field.TYPE, before.type(), after.type())
        .change(Field.DAY, before.eventDate(), after.eventDate())
        .change(
            Field.START_TIME,
            replaced(
                before.startTime(),
                series == null ? null : series.startTime(),
                after.startTime(),
                series),
            after.startTime())
        .change(
            Field.END_TIME,
            replaced(
                before.endTime(),
                series == null ? null : series.endTime(),
                after.endTime(),
                series),
            after.endTime())
        .change(Field.REPEAT, repeatBefore.rule(), repeatAfter.rule())
        .change(Field.ENDS_ON, repeatBefore.endsOn(), repeatAfter.endsOn())
        .change(Field.PINNED, before.pinned(), after.pinned())
        .change(
            Field.NOTIFY,
            replaced(
                before.notifyMode(),
                series == null ? null : series.notifyMode(),
                after.notifyMode(),
                series),
            after.notifyMode())
        .changePeople(Field.NOTIFIED_PEOPLE, notifiedBefore, notifiedAfter);
    if (details.changed()) {
      record(actor, ActivityType.POST_EDITED, after, details);
    }
  }

  // ---- Repeating events (C1) -------------------------------------------------------------------

  /**
   * Makes sure every running series of this household has its next post: one whose series has no
   * post that isn't Past gets the first rule date after its {@code current_on} that isn't behind
   * today. Idempotent; the series row lock (taken under the household lock, as every caller holds
   * it) makes concurrent readers create it once, and the (series_id, event_date) unique index backs
   * that up (a reader that finds the series locked leaves it to the one holding it). Cheap when
   * nothing is due: one indexed query.
   */
  private void materializeSeries(UUID householdId, Actor context) {
    List<UUID> due =
        jdbc.query(
            """
                SELECT s.id FROM board_post_series s
                WHERE s.household_id=? AND s.stopped_at IS NULL
                  AND NOT EXISTS (
                      SELECT 1 FROM board_posts p WHERE p.series_id=s.id AND p.past_at IS NULL)
                ORDER BY s.id
                """,
            (rs, row) -> rs.getObject("id", UUID.class),
            householdId);
    for (UUID seriesId : due) {
      advanceSeries(seriesId, context);
    }
  }

  /**
   * Creates the series' next post, if it has none that isn't Past. The new post sends no "new post"
   * push: only the usual event reminders to the series' Notify audience (any already behind are
   * skipped). A series with no dates left stops.
   */
  private void advanceSeries(UUID seriesId, Actor context) {
    // Skipped when another board read holds it: that one is making the post. Waiting could
    // deadlock with that reader's own post locks (expiry, Got it).
    SeriesRow series = lockSeries(seriesId, true);
    if (series == null || series.stoppedAt() != null) {
      return;
    }
    Integer live =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM board_posts WHERE series_id=? AND past_at IS NULL",
            Integer.class,
            seriesId);
    if (live != null && live > 0) {
      return;
    }
    RecurrenceRule rule = RecurrenceRule.parse(series.rule());
    LocalDate today = today(context);
    LocalDate after = series.currentOn();
    OffsetDateTime now = now();
    // A date can only be taken by an older post of the series (its unique index); then the one
    // after it is next. Bounded, so a surprise can never loop.
    for (int attempt = 0; attempt < 3; attempt++) {
      LocalDate from = after.plusDays(1).isAfter(today) ? after.plusDays(1) : today;
      LocalDate next =
          rule.firstDateOnOrAfter(series.startsOn(), from)
              .filter(date -> series.endsOn() == null || !date.isAfter(series.endsOn()))
              .orElse(null);
      if (next == null) {
        jdbc.update(
            "UPDATE board_post_series SET stopped_at=?, updated_at=? WHERE id=?",
            now,
            now,
            seriesId);
        return;
      }
      jdbc.update(
          "UPDATE board_post_series SET current_on=?, updated_at=? WHERE id=?",
          next,
          now,
          seriesId);
      UUID postId = UUID.randomUUID();
      int inserted =
          jdbc.update(
              """
                  INSERT INTO board_posts
                      (id, household_id, author_user_id, type, title, details, event_date,
                       start_time, end_time, pinned, notify_mode, created_at, updated_at, urgent,
                       series_id)
                  VALUES (?, ?, ?, 'EVENT', ?, ?, ?, ?, ?, FALSE, ?, ?, ?, FALSE, ?)
                  ON CONFLICT (series_id, event_date) WHERE series_id IS NOT NULL DO NOTHING
                  """,
              postId,
              series.householdId(),
              series.authorUserId(),
              series.title(),
              series.details(),
              next,
              series.startTime(),
              series.endTime(),
              series.notifyMode(),
              now,
              now,
              seriesId);
      if (inserted == 0) {
        after = next;
        continue;
      }
      // The picked people who are still members.
      jdbc.update(
          """
              INSERT INTO board_post_recipients (post_id, user_id)
              SELECT ?, r.user_id FROM board_post_series_recipients r
              JOIN household_memberships m
                ON m.user_id=r.user_id AND m.household_id=? AND m.status='ACTIVE'
              WHERE r.series_id=?
              """,
          postId,
          series.householdId(),
          seriesId);
      planEventReminders(requirePost(series.householdId(), postId, false), context);
      return;
    }
  }

  /** The series' first post date: on or after the chosen date, and not behind today. */
  private LocalDate firstSeriesDate(Draft draft, LocalDate today) {
    LocalDate from = draft.eventDate().isBefore(today) ? today : draft.eventDate();
    return draft
        .repeat()
        .firstDateOnOrAfter(draft.eventDate(), from)
        .filter(date -> draft.repeatEndsOn() == null || !date.isAfter(draft.repeatEndsOn()))
        .orElseThrow(
            () ->
                new InvalidHouseholdException(
                    "This repeat has no dates left. Choose a later start or end."));
  }

  /**
   * "Ends after N times" when All future restarts the series: an unchanged count carries over as
   * the dates still to come, this one included (a series 2 of 6 in that moves keeps 5); a count the
   * person changed counts from the new start date.
   */
  private static RecurrenceRule carriedCount(
      RecurrenceRule requested, RecurrenceRule current, SeriesRow series) {
    if (requested.count().isEmpty() || !requested.count().equals(current.count())) {
      return requested;
    }
    int done = current.countBefore(series.startsOn(), series.currentOn());
    int remaining = Math.max(1, current.count().get() - done);
    return RecurrenceRule.parse(requested.withoutCount() + ";COUNT=" + remaining);
  }

  /**
   * Ends a series: no more dates. Its upcoming post stays, on its own; Past posts keep the link.
   */
  private void stopSeries(UUID seriesId, OffsetDateTime now) {
    jdbc.update(
        "UPDATE board_post_series SET stopped_at=COALESCE(stopped_at, ?), updated_at=? WHERE id=?",
        now,
        now,
        seriesId);
    jdbc.update(
        "UPDATE board_posts SET series_id=NULL, updated_at=? WHERE series_id=? AND past_at IS NULL",
        now,
        seriesId);
  }

  private SeriesRow lockSeries(UUID seriesId) {
    return lockSeries(seriesId, false);
  }

  private SeriesRow lockSeries(UUID seriesId, boolean skipLocked) {
    List<SeriesRow> rows =
        jdbc.query(
            "SELECT "
                + SERIES_COLUMNS
                + " FROM board_post_series WHERE id=? FOR UPDATE"
                + (skipLocked ? " SKIP LOCKED" : ""),
            this::seriesRow,
            seriesId);
    return rows.isEmpty() ? null : rows.getFirst();
  }

  private static void requireSeriesManager(SeriesRow series, Actor actor) {
    if (!actor.userId().equals(series.authorUserId()) && !actor.admin()) {
      throw new HouseholdAccessDeniedException(
          "Only the person who posted it or an owner or admin can change all future dates.");
    }
  }

  private static String scopeOf(String scope, String... allowed) {
    if (scope == null || scope.isBlank()) {
      return allowed[0];
    }
    if (!List.of(allowed).contains(scope)) {
      throw new InvalidHouseholdException("Choose which dates to change.");
    }
    return scope;
  }

  private void replaceSeriesRecipients(UUID seriesId, List<UUID> recipients) {
    jdbc.update("DELETE FROM board_post_series_recipients WHERE series_id=?", seriesId);
    for (UUID userId : recipients) {
      jdbc.update(
          "INSERT INTO board_post_series_recipients (series_id, user_id) VALUES (?, ?)",
          seriesId,
          userId);
    }
  }

  private LocalDate today(Actor actor) {
    return LocalDate.now(clock.withZone(actor.zone()));
  }

  /** Expires this household's posts whose time is up, then makes any series' next post. */
  private void refresh(UUID householdId, Actor actor) {
    expire(householdId);
    materializeSeries(householdId, actor);
  }

  // ---- Away mode's heads-up (E10) ---------------------------------------------------------------

  /**
   * Posts the heads-up for an away period as {@code authorId}: nobody is notified (notify NONE),
   * and it stays on the Board until {@code activeUntil} has ended. Called with the household
   * locked.
   */
  @Transactional
  public UUID postAwayNotice(
      UUID householdId, UUID authorId, String title, String details, LocalDate activeUntil) {
    UUID postId = UUID.randomUUID();
    OffsetDateTime now = now();
    jdbc.update(
        """
            INSERT INTO board_posts
                (id, household_id, author_user_id, type, title, details, pinned, notify_mode,
                 created_at, updated_at, active_until)
            VALUES (?, ?, ?, 'HEADS_UP', ?, ?, FALSE, 'NONE', ?, ?, ?)
            """,
        postId,
        householdId,
        authorId,
        title,
        details,
        now,
        now,
        activeUntil);
    return postId;
  }

  /** Keeps the away heads-up in step with changed dates (brought back if it had gone to Past). */
  @Transactional
  public void updateAwayNotice(UUID postId, String title, String details, LocalDate activeUntil) {
    jdbc.update(
        """
            UPDATE board_posts SET title=?, details=?, active_until=?, past_at=NULL, updated_at=?
            WHERE id=? AND type='HEADS_UP' AND NOT pinned
            """,
        title,
        details,
        activeUntil,
        now(),
        postId);
  }

  /** Ending away mode early: the heads-up moves to Past now. */
  @Transactional
  public void endAwayNotice(UUID postId, LocalDate activeUntil) {
    OffsetDateTime now = now();
    jdbc.update(
        """
            UPDATE board_posts SET active_until=?,
                past_at=CASE WHEN pinned THEN NULL ELSE COALESCE(past_at, ?) END, updated_at=?
            WHERE id=? AND type='HEADS_UP'
            """,
        activeUntil,
        now,
        now,
        postId);
  }

  /** Removing upcoming away dates removes their heads-up. */
  @Transactional
  public void deleteAwayNotice(UUID postId) {
    cancelPendingNotifications(postId, null);
    jdbc.update("DELETE FROM board_posts WHERE id=?", postId);
  }

  // ---- Seen and Got it -------------------------------------------------------------------------

  /**
   * Records that the viewer saw these posts. Idempotent: ids already seen, the viewer's own posts
   * and ids from other households are ignored. In the order of their ids, so that two tabs sending
   * the same posts at once can't block each other.
   */
  @Transactional
  public void seen(UUID householdId, List<UUID> postIds, Authentication authentication) {
    Actor actor = readActor(householdId, authentication);
    List<UUID> ids = postIds == null ? List.of() : postIds.stream().distinct().toList();
    if (ids.isEmpty()) {
      return;
    }
    if (ids.size() > MAX_SEEN_BATCH) {
      throw new InvalidHouseholdException("Send at most " + MAX_SEEN_BATCH + " posts at a time.");
    }
    jdbc.update(
        """
            INSERT INTO board_post_reads (post_id, user_id, seen_at)
            SELECT p.id, ?, ? FROM board_posts p
            WHERE p.household_id=? AND p.id = ANY(?)
              AND p.author_user_id IS DISTINCT FROM ?
            ORDER BY p.id
            ON CONFLICT (post_id, user_id) DO NOTHING
            """,
        ps -> {
          ps.setObject(1, actor.userId());
          ps.setObject(2, now());
          ps.setObject(3, householdId);
          ps.setArray(4, uuidArray(ps.getConnection(), ids));
          ps.setObject(5, actor.userId());
        });
  }

  @Transactional
  public BoardPostResponse gotIt(UUID householdId, UUID postId, Authentication authentication) {
    Actor actor = readActor(householdId, authentication);
    refresh(householdId, actor);
    PostRow post = requirePost(householdId, postId, true);
    requireActive(post, "confirmed");
    if (!actor.userId().equals(post.authorUserId())) {
      OffsetDateTime now = now();
      jdbc.update(
          """
              INSERT INTO board_post_reads (post_id, user_id, seen_at, got_it_at)
              VALUES (?, ?, ?, ?)
              ON CONFLICT (post_id, user_id)
              DO UPDATE SET got_it_at=COALESCE(board_post_reads.got_it_at, EXCLUDED.got_it_at)
              """,
          postId,
          actor.userId(),
          now,
          now);
    }
    return response(post, actor);
  }

  // ---- Problems --------------------------------------------------------------------------------

  /** "I'll handle it": one handler at a time. */
  @Transactional
  public BoardPostResponse handle(UUID householdId, UUID postId, Authentication authentication) {
    Actor actor = writeActor(householdId, authentication);
    refresh(householdId, actor);
    PostRow post = requireOpenProblem(householdId, postId);
    if (post.handlerUserId() != null && !post.handlerUserId().equals(actor.userId())) {
      Member handler = actor.members().get(post.handlerUserId());
      throw new DuplicateResourceException(
          (handler == null ? "Someone" : handler.name()) + " is already handling it.");
    }
    if (post.handlerUserId() == null) {
      record(
          actor,
          ActivityType.POST_HANDLED,
          post,
          details(post).change(Field.HANDLER, null, actor.userId()));
    }
    jdbc.update(
        "UPDATE board_posts SET handler_user_id=?, updated_at=? WHERE id=?",
        actor.userId(),
        now(),
        postId);
    return response(requirePost(householdId, postId, false), actor);
  }

  /** Any member may release the handler, so a problem never stays stuck with someone. */
  @Transactional
  public BoardPostResponse release(UUID householdId, UUID postId, Authentication authentication) {
    Actor actor = writeActor(householdId, authentication);
    refresh(householdId, actor);
    PostRow post = requireOpenProblem(householdId, postId);
    if (post.handlerUserId() != null) {
      record(
          actor,
          ActivityType.POST_RELEASED,
          post,
          details(post).change(Field.HANDLER, post.handlerUserId(), null));
    }
    jdbc.update(
        "UPDATE board_posts SET handler_user_id=NULL, updated_at=? WHERE id=?", now(), postId);
    return response(requirePost(householdId, postId, false), actor);
  }

  @Transactional
  public BoardPostResponse fix(UUID householdId, UUID postId, Authentication authentication) {
    Actor actor = writeActor(householdId, authentication);
    refresh(householdId, actor);
    PostRow post = requirePost(householdId, postId, true);
    if (!"PROBLEM".equals(post.type())) {
      throw new InvalidHouseholdException("Only a problem can be marked fixed.");
    }
    if (post.fixedAt() != null) {
      Member fixer =
          post.fixedByUserId() == null ? null : actor.members().get(post.fixedByUserId());
      throw new DuplicateResourceException(
          "Already fixed by " + (fixer == null ? FORMER_MEMBER : fixer.name()) + ".");
    }
    record(actor, ActivityType.POST_FIXED, post, details(post));
    OffsetDateTime now = now();
    jdbc.update(
        """
            UPDATE board_posts
            SET fixed_at=?, fixed_by_user_id=?, past_at=CASE WHEN pinned THEN NULL ELSE ? END,
                updated_at=?
            WHERE id=?
            """,
        now,
        actor.userId(),
        now,
        now,
        postId);
    return response(requirePost(householdId, postId, false), actor);
  }

  // ---- Remind ----------------------------------------------------------------------------------

  /**
   * One push to everyone the post is for who hasn't seen it yet: the picked people for a PICKED
   * post, every active member otherwise, never the author. The author or an owner/admin may send
   * it, at most once per post every 2 hours.
   */
  @Transactional
  public BoardPostResponse remind(UUID householdId, UUID postId, Authentication authentication) {
    Actor actor = writeActor(householdId, authentication);
    refresh(householdId, actor);
    PostRow post = requirePost(householdId, postId, true);
    if (!actor.userId().equals(post.authorUserId()) && !actor.admin()) {
      throw new HouseholdAccessDeniedException(
          "Only the person who posted it or an owner or admin can send a reminder.");
    }
    requireActive(post, "reminded about");
    OffsetDateTime now = now();
    if (post.lastRemindedAt() != null
        && post.lastRemindedAt().isAfter(now.minus(REMIND_REPEAT_WINDOW))) {
      throw new DuplicateResourceException(
          "Already reminded at "
              + TIME_FORMAT.format(post.lastRemindedAt().atZoneSameInstant(actor.zone()))
              + ".");
    }
    Set<UUID> seen =
        new LinkedHashSet<>(
            jdbc.query(
                "SELECT user_id FROM board_post_reads WHERE post_id=?",
                (rs, row) -> rs.getObject("user_id", UUID.class),
                postId));
    // A PICKED post reminds only the picked people; EVERYONE and NONE remind every active member.
    Collection<UUID> audience =
        "PICKED".equals(post.notifyMode()) ? recipientsOf(postId) : actor.members().keySet();
    List<UUID> unseen =
        audience.stream()
            .filter(actor.members()::containsKey)
            .filter(userId -> !userId.equals(post.authorUserId()) && !seen.contains(userId))
            .toList();
    if (unseen.isEmpty()) {
      throw new InvalidHouseholdException("Everyone has seen this post.");
    }
    jdbc.update(
        "UPDATE board_posts SET last_reminded_at=?, updated_at=? WHERE id=?", now, now, postId);
    for (UUID recipient : unseen) {
      publish("BOARD_POST_REMIND", actor.userId(), post, recipient, Map.of(), null);
    }
    return response(requirePost(householdId, postId, false), actor);
  }

  // ---- Retention -------------------------------------------------------------------------------

  /**
   * Nightly: moves posts whose time is up to Past and hard-deletes posts that have been Past for 30
   * days. Runs inside the existing notification retention job's transaction, for the {@link
   * #retentionHouseholds()} it has locked.
   */
  @Transactional
  public int runRetention(Collection<UUID> lockedHouseholds) {
    OffsetDateTime now = now();
    OffsetDateTime purgeBefore = now.minus(PAST_RETENTION);
    int purged = 0;
    for (UUID householdId : lockedHouseholds) {
      expire(householdId);
      purged +=
          jdbc.update(
              "DELETE FROM board_posts WHERE household_id=? AND past_at < ?",
              householdId,
              purgeBefore);
      // A stopped series is only kept for its posts.
      jdbc.update(
          """
              DELETE FROM board_post_series s WHERE s.household_id=? AND s.stopped_at IS NOT NULL
                AND NOT EXISTS (SELECT 1 FROM board_posts p WHERE p.series_id=s.id)
              """,
          householdId);
    }
    return purged;
  }

  /** The households {@link #runRetention} has work in. */
  @Transactional(readOnly = true)
  public List<UUID> retentionHouseholds() {
    OffsetDateTime now = now();
    // Households with posts to expire or purge, or a stopped series with no posts left (one that
    // "Delete this and all future" emptied). Repeating events get their next date from the hourly
    // series job (seriesHouseholdsDue, advanceHousehold), each household on its own.
    return jdbc.query(
        "SELECT p.household_id FROM board_posts p JOIN households h"
            + " ON h.id=p.household_id WHERE ("
            + EXPIRED_PREDICATE
            + ") OR p.past_at < ?"
            + " UNION SELECT s.household_id FROM board_post_series s"
            + " WHERE s.stopped_at IS NOT NULL"
            + " AND NOT EXISTS (SELECT 1 FROM board_posts p WHERE p.series_id=s.id)"
            + " ORDER BY 1",
        (rs, row) -> rs.getObject("household_id", UUID.class),
        now,
        now,
        now.minus(PAST_RETENTION));
  }

  /**
   * Households with a running series whose next date is due: it has no post that isn't Past, or its
   * only live post's time is up. At most {@code limit}, in id order.
   */
  @Transactional(readOnly = true)
  public List<UUID> seriesHouseholdsDue(int limit) {
    OffsetDateTime now = now();
    return jdbc.query(
        "SELECT DISTINCT s.household_id FROM board_post_series s"
            + " WHERE s.stopped_at IS NULL AND NOT EXISTS ("
            + " SELECT 1 FROM board_posts p JOIN households h ON h.id=p.household_id"
            + " WHERE p.series_id=s.id AND p.past_at IS NULL AND NOT COALESCE(("
            + EXPIRED_PREDICATE
            + "), false)) ORDER BY 1 LIMIT ?",
        (rs, row) -> rs.getObject("household_id", UUID.class),
        now,
        now,
        limit);
  }

  /**
   * One household's share of the series job: under its lock, moves posts whose time is up to Past
   * and creates each running series' next date (with its reminders). Its own transaction, so one
   * household's failure never holds up another's, and a household someone else has locked is
   * skipped (it stays due, so the next pass or a board read picks it up). Returns whether it ran.
   */
  @Transactional
  public boolean advanceHousehold(UUID householdId) {
    if (jdbc.query(
            // NO KEY UPDATE: still waits out writers (FOR UPDATE) and board reads (FOR SHARE),
            // but not the FOR KEY SHARE every insert referencing the household takes.
            "SELECT id FROM households WHERE id=? FOR NO KEY UPDATE SKIP LOCKED",
            (rs, row) -> rs.getObject("id", UUID.class),
            householdId)
        .isEmpty()) {
      return false;
    }
    expire(householdId);
    materializeSeries(householdId, householdContext(householdId));
    return true;
  }

  /** Sets {@code past_at} on this household's posts whose time is up. */
  private void expire(UUID householdId) {
    OffsetDateTime now = now();
    // Rows are locked in id order and skipped when another reader is already expiring them, so two
    // concurrent board reads never deadlock on each other.
    List<UUID> due =
        jdbc.query(
            "SELECT p.id FROM board_posts p JOIN households h ON h.id=p.household_id"
                + " WHERE p.household_id=? AND "
                + EXPIRED_PREDICATE
                + " ORDER BY p.id FOR NO KEY UPDATE OF p SKIP LOCKED",
            (rs, row) -> rs.getObject("id", UUID.class),
            householdId,
            now,
            now);
    if (due.isEmpty()) {
      return;
    }
    jdbc.update(
        """
            UPDATE board_posts p
            SET past_at = CASE p.type
                    WHEN 'EVENT' THEN (p.event_date + 1)::timestamp AT TIME ZONE h.timezone
                    WHEN 'HEADS_UP' THEN CASE WHEN p.active_until IS NULL
                        THEN p.created_at + INTERVAL '7 days'
                        ELSE (p.active_until + 1)::timestamp AT TIME ZONE h.timezone END
                    ELSE p.fixed_at
                END,
                updated_at = ?
            FROM households h
            WHERE h.id=p.household_id AND p.id = ANY(?) AND p.past_at IS NULL AND NOT p.pinned
            """,
        ps -> {
          ps.setObject(1, now);
          ps.setArray(2, uuidArray(ps.getConnection(), due));
        });
  }

  // ---- Notifications ---------------------------------------------------------------------------

  /**
   * Who hears about a post: nobody for NONE, the picked people for PICKED, everyone otherwise;
   * always current members only, and never the author (or anyone in {@code exclude}).
   */
  private List<UUID> notifyRecipients(PostRow post, Set<UUID> activeMembers, Set<UUID> exclude) {
    Collection<UUID> candidates =
        switch (post.notifyMode()) {
          case "NONE" -> List.of();
          case "PICKED" -> recipientsOf(post.id());
          default -> activeMembers;
        };
    return candidates.stream()
        .filter(activeMembers::contains)
        .filter(userId -> !userId.equals(post.authorUserId()))
        .filter(userId -> !exclude.contains(userId))
        .distinct()
        .toList();
  }

  /**
   * The evening-before (7 PM) and morning-of (8 AM) reminders in the household's time zone, for an
   * active event that notifies anyone. Slots already passed are skipped; pending reminders were
   * cancelled by the caller, and a new deduplication revision keeps re-planned rows unique. Unlike
   * the other board notices, whoever posted the event is reminded too.
   */
  private void planEventReminders(PostRow post, Actor actor) {
    if (!"EVENT".equals(post.type()) || post.pastAt() != null) {
      return;
    }
    List<UUID> recipients =
        new ArrayList<>(notifyRecipients(post, actor.members().keySet(), Set.of()));
    if (!"NONE".equals(post.notifyMode())
        && post.authorUserId() != null
        && actor.members().containsKey(post.authorUserId())) {
      recipients.add(post.authorUserId());
    }
    if (recipients.isEmpty()) {
      return;
    }
    OffsetDateTime now = now();
    LocalDate day = post.eventDate();
    // The evening before, then the morning of the event.
    OffsetDateTime[] slots = {
      day.minusDays(1).atTime(EVENING_REMINDER).atZone(actor.zone()).toOffsetDateTime(),
      day.atTime(MORNING_REMINDER).atZone(actor.zone()).toOffsetDateTime()
    };
    String at =
        post.startTime() == null
            ? ""
            : " at " + com.dirtyduty.app.notification.ClockTime.format(post.startTime());
    for (int index = 0; index < slots.length; index++) {
      if (!slots[index].isAfter(now)) {
        continue;
      }
      String when = (index == 0 ? "tomorrow" : "today") + at;
      for (UUID recipient : recipients) {
        publish(
            "BOARD_EVENT_REMINDER",
            null,
            post,
            recipient,
            Map.of("reminder_when", when),
            slots[index].withOffsetSameInstant(ZoneOffset.UTC));
      }
    }
  }

  /**
   * Publishes one notification. Every row after the first for the same type, post and recipient
   * gets a new deduplication revision, so a moved date, a second reminder or a re-planned slot is
   * never swallowed by an earlier (possibly cancelled) row.
   */
  private void publish(
      String type,
      UUID actorId,
      PostRow post,
      UUID recipient,
      Map<String, String> extra,
      OffsetDateTime scheduledAt) {
    Map<String, String> variables = new HashMap<>(extra);
    variables.put("post_title", post.title());
    if (scheduledAt != null) {
      variables.put("scheduled_at", scheduledAt.toString());
    }
    NotificationRevisions.next(jdbc, REFERENCE_TYPE, post.id(), recipient, type)
        .ifPresent(
            revision ->
                variables.put(DefaultNotificationGenerator.DEDUPLICATION_REVISION, revision));
    notificationEventService.publish(
        new NotificationEvent(
            type,
            actorId,
            post.householdId(),
            REFERENCE_TYPE,
            post.id(),
            CATEGORY,
            Map.copyOf(variables),
            List.of(recipient)));
  }

  /** Cancels this post's pending notifications of the given types (all types when null). */
  private void cancelPendingNotifications(UUID postId, List<String> types) {
    String typeFilter =
        types == null
            ? ""
            : " AND n.type IN (" + String.join(",", types.stream().map(t -> "?").toList()) + ")";
    List<Object> args = new ArrayList<>();
    args.add(REFERENCE_TYPE);
    args.add(postId);
    if (types != null) {
      args.addAll(types);
    }
    jdbc.update(
        "UPDATE notifications n SET status='CANCELLED' WHERE n.reference_type=?"
            + " AND n.reference_id=? AND n.status='PENDING'"
            + typeFilter,
        args.toArray());
    jdbc.update(
        "UPDATE notification_deliveries d SET status='CANCELLED' FROM notifications n"
            + " WHERE d.notification_id=n.id AND n.reference_type=? AND n.reference_id=?"
            + " AND n.status='CANCELLED' AND d.status IN ('PENDING','FAILED')"
            + typeFilter,
        args.toArray());
    jdbc.update(
        "UPDATE notification_push_delivery_targets t"
            + " SET status='CANCELLED', next_attempt_at=NULL, updated_at=NOW()"
            + " FROM notifications n WHERE t.notification_id=n.id AND n.reference_type=?"
            + " AND n.reference_id=? AND n.status='CANCELLED' AND t.status IN ('PENDING','FAILED')"
            + typeFilter,
        args.toArray());
  }

  /** " · Thu, Nov 27, 10 AM–12 PM" for events, "" otherwise. */
  private static String whenSuffix(PostRow post) {
    return "EVENT".equals(post.type()) ? " · " + whenLong(post) : "";
  }

  /** "Fri, Nov 28", "Fri, Nov 28, 10 AM" or "Fri, Nov 28, 10 AM–12 PM". */
  static String whenLong(PostRow post) {
    String day = DAY_FORMAT.format(post.eventDate());
    if (post.startTime() == null) {
      return day;
    }
    String time = clockTime(post.startTime());
    if (post.endTime() != null) {
      time += "–" + clockTime(post.endTime());
    }
    return day + ", " + time;
  }

  /** "10 AM" on the hour, "10:30 AM" otherwise. */
  static String clockTime(LocalTime time) {
    return (time.getMinute() == 0 ? HOUR_FORMAT : TIME_FORMAT).format(time);
  }

  // ---- Validation ------------------------------------------------------------------------------

  /**
   * Checks a post's fields. {@code allowRepeat}: the request's repeat fields count (creating,
   * changing all future dates, or turning repeat on); otherwise a post of a series keeps repeating
   * and only this date changes.
   */
  private Draft validate(
      BoardPostRequest request, Actor actor, PostRow before, boolean allowRepeat) {
    if (request == null) {
      throw new InvalidHouseholdException("Enter what's happening.");
    }
    String title = request.title() == null ? "" : request.title().strip();
    if (title.isEmpty()) {
      throw new InvalidHouseholdException("Enter what's happening.");
    }
    if (title.length() > MAX_TITLE_LENGTH) {
      throw new InvalidHouseholdException("Keep it to 120 characters.");
    }
    String details = request.details() == null ? null : request.details().strip();
    if (details != null && details.isEmpty()) {
      details = null;
    }
    if (details != null && details.length() > MAX_DETAILS_LENGTH) {
      throw new InvalidHouseholdException("Details can be at most 2000 characters.");
    }
    String type = request.type() == null || request.type().isBlank() ? "HEADS_UP" : request.type();
    if (!Set.of("EVENT", "PROBLEM", "HEADS_UP").contains(type)) {
      throw new InvalidHouseholdException("Choose Event, Problem or Heads-up.");
    }
    RecurrenceRule repeat = null;
    LocalDate repeatEndsOn = null;
    if (allowRepeat && request.repeatRule() != null && !request.repeatRule().isBlank()) {
      if (!"EVENT".equals(type)) {
        throw new InvalidHouseholdException("Only events can repeat.");
      }
      repeat = RecurrenceRule.parse(request.repeatRule());
      if (repeat.isOneTime()) {
        throw new InvalidHouseholdException("Choose how often it repeats.");
      }
      repeatEndsOn = request.repeatEndsOn();
    }
    boolean repeating =
        repeat != null || (!allowRepeat && before != null && before.seriesId() != null);
    LocalDate eventDate = null;
    LocalTime startTime = null;
    LocalTime endTime = null;
    if ("EVENT".equals(type)) {
      eventDate = request.eventDate();
      startTime = request.startTime();
      endTime = request.endTime();
      if (eventDate == null) {
        throw new InvalidHouseholdException("Choose a date for this event.");
      }
      boolean unchangedDate = before != null && eventDate.equals(before.eventDate());
      // A repeat may start in the past ("Rent due on the 1st", added on the 15th): its first post
      // is then its first date that isn't behind today.
      if (!unchangedDate && repeat == null && eventDate.isBefore(today(actor))) {
        throw new InvalidHouseholdException("Choose today or a later date.");
      }
      if (repeatEndsOn != null && repeatEndsOn.isBefore(eventDate)) {
        throw new InvalidHouseholdException("The end date cannot be before the start date.");
      }
      if (endTime != null && startTime == null) {
        throw new InvalidHouseholdException("Add a start time first.");
      }
      if (endTime != null && !endTime.isAfter(startTime)) {
        throw new InvalidHouseholdException("The end time must be after the start time.");
      }
    }
    boolean pinned =
        request.pinned() == null ? before != null && before.pinned() : request.pinned();
    boolean wasPinned = before != null && before.pinned();
    if (pinned && repeating) {
      throw new InvalidHouseholdException("A repeating event can't be pinned.");
    }
    if (pinned != wasPinned && !actor.admin()) {
      throw new HouseholdAccessDeniedException("Only owners and admins can pin posts.");
    }
    String notifyMode =
        request.notifyMode() == null || request.notifyMode().isBlank()
            ? "EVERYONE"
            : request.notifyMode();
    if (!Set.of("EVERYONE", "PICKED", "NONE").contains(notifyMode)) {
      throw new InvalidHouseholdException("Choose who gets a notification.");
    }
    List<UUID> recipients = List.of();
    if ("PICKED".equals(notifyMode)) {
      UUID authorId = before == null ? actor.userId() : before.authorUserId();
      List<UUID> asked =
          request.recipientUserIds() == null ? List.of() : request.recipientUserIds();
      // Before the author is left out: a post whose author deleted their account has none.
      if (asked.stream().anyMatch(Objects::isNull)) {
        throw new InvalidHouseholdException(
            "Everyone you pick must be a current household member.");
      }
      List<UUID> picked =
          asked.stream().distinct().filter(userId -> !userId.equals(authorId)).toList();
      if (picked.isEmpty()) {
        throw new InvalidHouseholdException("Pick at least one person to notify.");
      }
      if (!actor.members().keySet().containsAll(picked)) {
        throw new InvalidHouseholdException(
            "Everyone you pick must be a current household member.");
      }
      recipients = picked;
    }
    return new Draft(
        type,
        title,
        details,
        eventDate,
        startTime,
        endTime,
        pinned,
        notifyMode,
        recipients,
        repeat,
        repeatEndsOn);
  }

  private void replaceRecipients(UUID postId, List<UUID> recipients) {
    jdbc.update("DELETE FROM board_post_recipients WHERE post_id=?", postId);
    for (UUID userId : recipients) {
      jdbc.update(
          "INSERT INTO board_post_recipients (post_id, user_id) VALUES (?, ?)", postId, userId);
    }
  }

  private List<UUID> recipientsOf(UUID postId) {
    return jdbc.query(
        "SELECT user_id FROM board_post_recipients WHERE post_id=? ORDER BY user_id",
        (rs, row) -> rs.getObject("user_id", UUID.class),
        postId);
  }

  /**
   * One urgent post per member per hour (across households): "You can post one urgent post an hour.
   * Try again at 3:40 PM."
   */
  private void requireUrgentAllowance(Actor actor, OffsetDateTime now) {
    List<OffsetDateTime> recent =
        jdbc.query(
            """
                SELECT created_at FROM board_posts
                WHERE author_user_id=? AND urgent AND created_at > ?
                ORDER BY created_at LIMIT 1
                """,
            (rs, row) -> rs.getObject("created_at", OffsetDateTime.class),
            actor.userId(),
            now.minus(URGENT_WINDOW));
    if (!recent.isEmpty()) {
      OffsetDateTime again = recent.getFirst().plus(URGENT_WINDOW);
      throw new DuplicateResourceException(
          "You can post one urgent post an hour. Try again at "
              + TIME_FORMAT.format(again.atZoneSameInstant(actor.zone()))
              + ".");
    }
  }

  // ---- Access ----------------------------------------------------------------------------------

  /** Writers take the household row FOR UPDATE, like every other household mutation. */
  private Actor writeActor(UUID householdId, Authentication authentication) {
    User user = requireUser(authentication);
    if (!membershipLocks.tryLockHousehold(householdId)) {
      throw new ResourceNotFoundException("Household was not found.");
    }
    return actor(householdId, user);
  }

  /** Readers take it FOR SHARE: they don't block each other but wait for a member exit. */
  private Actor readActor(UUID householdId, Authentication authentication) {
    User user = requireUser(authentication);
    List<UUID> locked =
        jdbc.query(
            "SELECT id FROM households WHERE id=? FOR SHARE",
            (rs, row) -> rs.getObject("id", UUID.class),
            householdId);
    if (locked.isEmpty()) {
      throw new ResourceNotFoundException("Household was not found.");
    }
    return actor(householdId, user);
  }

  private User requireUser(Authentication authentication) {
    if (authentication == null || authentication.getName() == null) {
      throw new HouseholdAccessDeniedException("You are not authorized to view this board.");
    }
    return userRepository
        .findByEmailIgnoreCase(authentication.getName())
        .filter(found -> found.getAccountStatus() == AccountStatus.ACTIVE)
        .orElseThrow(
            () -> new HouseholdAccessDeniedException("You are not authorized to view this board."));
  }

  /** Non-members get 404, so a board's existence isn't revealed. */
  private Actor actor(UUID householdId, User user) {
    Actor household = householdContext(householdId);
    Member self = household.members().get(user.getId());
    if (self == null) {
      throw new ResourceNotFoundException("Household was not found.");
    }
    return new Actor(
        user.getId(),
        "OWNER".equals(self.role()) || "ADMIN".equals(self.role()),
        household.zone(),
        household.members());
  }

  /** The household's members and zone, for work nobody in particular does (the series job). */
  private Actor householdContext(UUID householdId) {
    Map<UUID, Member> members = new LinkedHashMap<>();
    jdbc.query(
        """
            SELECT m.user_id, u.display_name, m.role
            FROM household_memberships m JOIN users u ON u.id=m.user_id
            WHERE m.household_id=? AND m.status='ACTIVE'
            ORDER BY m.joined_at, m.user_id
            """,
        rs -> {
          UUID userId = rs.getObject("user_id", UUID.class);
          members.put(
              userId, new Member(userId, rs.getString("display_name"), rs.getString("role")));
        },
        householdId);
    String timezone =
        jdbc.queryForObject(
            "SELECT timezone FROM households WHERE id=?", String.class, householdId);
    return new Actor(null, false, ZoneId.of(timezone == null ? "UTC" : timezone), members);
  }

  private PostRow requirePost(UUID householdId, UUID postId, boolean forUpdate) {
    return findPost(householdId, postId, forUpdate)
        .orElseThrow(() -> new ResourceNotFoundException("This post is no longer on the board."));
  }

  /** The lock lets others still record that they saw the post ({@link #seen}). */
  private Optional<PostRow> findPost(UUID householdId, UUID postId, boolean forUpdate) {
    return jdbc
        .query(
            "SELECT "
                + POST_COLUMNS
                + " FROM board_posts p WHERE p.id=? AND p.household_id=?"
                + (forUpdate ? " FOR NO KEY UPDATE" : ""),
            this::postRow,
            postId,
            householdId)
        .stream()
        .findFirst();
  }

  private PostRow requireOpenProblem(UUID householdId, UUID postId) {
    PostRow post = requirePost(householdId, postId, true);
    if (!"PROBLEM".equals(post.type())) {
      throw new InvalidHouseholdException("Only a problem can be handled.");
    }
    if (post.fixedAt() != null) {
      throw new InvalidHouseholdException("This problem is already fixed.");
    }
    return post;
  }

  private static void requireAuthorOrAdmin(PostRow post, Actor actor, String verb) {
    if (!actor.userId().equals(post.authorUserId()) && !actor.admin()) {
      throw new HouseholdAccessDeniedException(
          "Only the person who posted it or an owner or admin can " + verb + " this post.");
    }
  }

  private static void requireActive(PostRow post, String participle) {
    if (post.pastAt() != null) {
      throw new InvalidHouseholdException(
          "This post is in Past and can't be " + participle + " anymore.");
    }
  }

  // ---- Responses -------------------------------------------------------------------------------

  private BoardPostResponse response(PostRow post, Actor actor) {
    return responses(List.of(post), actor).getFirst();
  }

  private List<BoardPostResponse> responses(List<PostRow> posts, Actor actor) {
    if (posts.isEmpty()) {
      return List.of();
    }
    List<UUID> ids = posts.stream().map(PostRow::id).toList();
    Map<UUID, List<UUID>> recipients = new HashMap<>();
    jdbc.query(
        "SELECT post_id, user_id FROM board_post_recipients WHERE post_id = ANY(?)"
            + " ORDER BY user_id",
        ps -> ps.setArray(1, uuidArray(ps.getConnection(), ids)),
        rs -> {
          recipients
              .computeIfAbsent(rs.getObject("post_id", UUID.class), key -> new ArrayList<>())
              .add(rs.getObject("user_id", UUID.class));
        });
    Map<UUID, Map<UUID, Read>> reads = new HashMap<>();
    jdbc.query(
        "SELECT post_id, user_id, seen_at, got_it_at FROM board_post_reads WHERE post_id = ANY(?)",
        ps -> ps.setArray(1, uuidArray(ps.getConnection(), ids)),
        rs -> {
          reads
              .computeIfAbsent(rs.getObject("post_id", UUID.class), key -> new HashMap<>())
              .put(
                  rs.getObject("user_id", UUID.class),
                  new Read(
                      rs.getObject("seen_at", OffsetDateTime.class),
                      rs.getObject("got_it_at", OffsetDateTime.class)));
        });
    // Thanks on fixed problems (Progress phase 7), one batch; none while Progress is off.
    List<UUID> fixed =
        posts.stream()
            .filter(post -> "PROBLEM".equals(post.type()) && post.fixedAt() != null)
            .map(PostRow::id)
            .toList();
    Map<UUID, ThanksSummary> thanksByPost =
        fixed.isEmpty()
            ? Map.of()
            : thanks.forBoardPosts(posts.getFirst().householdId(), actor.userId(), fixed);
    // Running series, for the "Repeats …" chip.
    List<UUID> seriesIds =
        posts.stream()
            .map(PostRow::seriesId)
            .filter(java.util.Objects::nonNull)
            .distinct()
            .toList();
    Map<UUID, BoardPostSeriesResponse> seriesById = new HashMap<>();
    if (!seriesIds.isEmpty()) {
      jdbc.query(
          "SELECT "
              + SERIES_COLUMNS
              + " FROM board_post_series WHERE id = ANY(?) AND stopped_at IS NULL",
          ps -> ps.setArray(1, uuidArray(ps.getConnection(), seriesIds)),
          rs -> {
            SeriesRow series = seriesRow(rs, 0);
            seriesById.put(series.id(), seriesResponse(series, actor));
          });
    }
    OffsetDateTime now = now();
    return posts.stream()
        .map(
            post ->
                toResponse(
                    post,
                    actor,
                    recipients.getOrDefault(post.id(), List.of()),
                    reads.getOrDefault(post.id(), Map.of()),
                    now,
                    thanksByPost.get(post.id()),
                    post.seriesId() == null ? null : seriesById.get(post.seriesId())))
        .toList();
  }

  private static BoardPostSeriesResponse seriesResponse(SeriesRow series, Actor actor) {
    RecurrenceRule rule = RecurrenceRule.parse(series.rule());
    Integer remaining =
        rule.count()
            .map(
                count ->
                    Math.max(
                        0, count - rule.countBefore(series.startsOn(), series.currentOn()) - 1))
            .orElse(null);
    return new BoardPostSeriesResponse(
        series.id(),
        series.rule(),
        series.startsOn(),
        series.endsOn(),
        remaining,
        actor.userId().equals(series.authorUserId()) || actor.admin());
  }

  private BoardPostResponse toResponse(
      PostRow post,
      Actor actor,
      List<UUID> recipients,
      Map<UUID, Read> reads,
      OffsetDateTime now,
      ThanksSummary thanksSummary,
      BoardPostSeriesResponse series) {
    Map<UUID, Member> members = actor.members();
    List<BoardReaderResponse> readers = new ArrayList<>();
    int seenCount = 0;
    int gotItCount = 0;
    for (Member member : members.values()) {
      boolean author = member.userId().equals(post.authorUserId());
      Read read = reads.get(member.userId());
      readers.add(
          new BoardReaderResponse(
              member.userId(),
              member.name(),
              author,
              read == null ? null : read.seenAt(),
              read == null ? null : read.gotItAt()));
      if (!author && read != null) {
        seenCount++;
        if (read.gotItAt() != null) {
          gotItCount++;
        }
      }
    }
    // Readers who are the author come first ("Posted"), then everyone else in join order.
    readers.sort(Comparator.comparing(reader -> !reader.author()));
    int audience =
        (int)
            members.keySet().stream().filter(userId -> !userId.equals(post.authorUserId())).count();
    boolean isAuthor = actor.userId().equals(post.authorUserId());
    Read own = reads.get(actor.userId());
    boolean active = post.pastAt() == null;
    boolean manage = isAuthor || actor.admin();
    OffsetDateTime remindAgainAt =
        post.lastRemindedAt() == null ? null : post.lastRemindedAt().plus(REMIND_REPEAT_WINDOW);
    if (remindAgainAt != null && !remindAgainAt.isAfter(now)) {
      remindAgainAt = null;
    }
    Member author = post.authorUserId() == null ? null : members.get(post.authorUserId());
    Member handler = post.handlerUserId() == null ? null : members.get(post.handlerUserId());
    Member fixer = post.fixedByUserId() == null ? null : members.get(post.fixedByUserId());
    return new BoardPostResponse(
        post.id(),
        post.type(),
        post.title(),
        post.details(),
        post.eventDate(),
        post.startTime(),
        post.endTime(),
        post.pinned(),
        post.urgent(),
        post.notifyMode(),
        "PICKED".equals(post.notifyMode()) ? List.copyOf(recipients) : List.of(),
        author == null ? null : author.userId(),
        author == null ? FORMER_MEMBER : author.name(),
        handler == null ? null : handler.userId(),
        handler == null ? null : handler.name(),
        post.fixedAt(),
        post.fixedAt() == null ? null : fixer == null ? FORMER_MEMBER : fixer.name(),
        post.pastAt(),
        post.editedAt(),
        post.createdAt(),
        seenCount,
        gotItCount,
        audience,
        List.copyOf(readers),
        new BoardPostResponse.Viewer(
            isAuthor,
            isAuthor || own != null,
            own != null && own.gotItAt() != null,
            "PICKED".equals(post.notifyMode()) && recipients.contains(actor.userId()),
            manage && active,
            manage,
            manage && active,
            post.lastRemindedAt(),
            remindAgainAt),
        thanksSummary,
        series);
  }

  private PostRow postRow(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
    return new PostRow(
        rs.getObject("id", UUID.class),
        rs.getObject("household_id", UUID.class),
        rs.getObject("author_user_id", UUID.class),
        rs.getString("type"),
        rs.getString("title"),
        rs.getString("details"),
        rs.getObject("event_date", LocalDate.class),
        rs.getObject("start_time", LocalTime.class),
        rs.getObject("end_time", LocalTime.class),
        rs.getBoolean("pinned"),
        rs.getString("notify_mode"),
        rs.getObject("handler_user_id", UUID.class),
        rs.getObject("fixed_at", OffsetDateTime.class),
        rs.getObject("fixed_by_user_id", UUID.class),
        rs.getObject("last_reminded_at", OffsetDateTime.class),
        rs.getObject("past_at", OffsetDateTime.class),
        rs.getObject("edited_at", OffsetDateTime.class),
        rs.getObject("created_at", OffsetDateTime.class),
        rs.getBoolean("urgent"),
        rs.getObject("series_id", UUID.class));
  }

  private SeriesRow seriesRow(java.sql.ResultSet rs, int row) throws java.sql.SQLException {
    return new SeriesRow(
        rs.getObject("id", UUID.class),
        rs.getObject("household_id", UUID.class),
        rs.getObject("author_user_id", UUID.class),
        rs.getString("title"),
        rs.getString("details"),
        rs.getObject("start_time", LocalTime.class),
        rs.getObject("end_time", LocalTime.class),
        rs.getString("notify_mode"),
        rs.getString("recurrence_rule"),
        rs.getObject("starts_on", LocalDate.class),
        rs.getObject("ends_on", LocalDate.class),
        rs.getObject("current_on", LocalDate.class),
        rs.getObject("stopped_at", OffsetDateTime.class));
  }

  private static Array uuidArray(java.sql.Connection connection, List<UUID> ids)
      throws java.sql.SQLException {
    return connection.createArrayOf("uuid", ids.toArray());
  }

  record PostRow(
      UUID id,
      UUID householdId,
      UUID authorUserId,
      String type,
      String title,
      String details,
      LocalDate eventDate,
      LocalTime startTime,
      LocalTime endTime,
      boolean pinned,
      String notifyMode,
      UUID handlerUserId,
      OffsetDateTime fixedAt,
      UUID fixedByUserId,
      OffsetDateTime lastRemindedAt,
      OffsetDateTime pastAt,
      OffsetDateTime editedAt,
      OffsetDateTime createdAt,
      boolean urgent,
      UUID seriesId) {}

  private record Member(UUID userId, String name, String role) {}

  private record Actor(UUID userId, boolean admin, ZoneId zone, Map<UUID, Member> members) {}

  private record Read(OffsetDateTime seenAt, OffsetDateTime gotItAt) {}

  private record Draft(
      String type,
      String title,
      String details,
      LocalDate eventDate,
      LocalTime startTime,
      LocalTime endTime,
      boolean pinned,
      String notifyMode,
      List<UUID> recipients,
      RecurrenceRule repeat,
      LocalDate repeatEndsOn) {

    /** The same draft on another date (a series' first date). */
    Draft on(LocalDate date) {
      return new Draft(
          type,
          title,
          details,
          date,
          startTime,
          endTime,
          pinned,
          notifyMode,
          recipients,
          repeat,
          repeatEndsOn);
    }

    Draft withRepeat(RecurrenceRule rule) {
      return new Draft(
          type,
          title,
          details,
          eventDate,
          startTime,
          endTime,
          pinned,
          notifyMode,
          recipients,
          rule,
          repeatEndsOn);
    }
  }

  record SeriesRow(
      UUID id,
      UUID householdId,
      UUID authorUserId,
      String title,
      String details,
      LocalTime startTime,
      LocalTime endTime,
      String notifyMode,
      String rule,
      LocalDate startsOn,
      LocalDate endsOn,
      LocalDate currentOn,
      OffsetDateTime stoppedAt) {}
}
