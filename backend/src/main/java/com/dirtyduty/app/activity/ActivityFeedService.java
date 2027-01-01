package com.dirtyduty.app.activity;

import com.dirtyduty.app.config.RequestDates;
import com.dirtyduty.app.dto.activity.ActivityPageResponse;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.Cause;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.ChoreSummary;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.Person;
import com.dirtyduty.app.dto.activity.ActivityPeopleResponse;
import com.dirtyduty.app.dto.activity.ActivityPeopleResponse.Choice;
import com.dirtyduty.app.dto.activity.ActivityPeopleResponse.Kind;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.service.MemberNames;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads {@code activity_events}: the household's activity for its owner and admins, and one chore's
 * history for every member. Who may read is checked again on every page.
 *
 * <p>Events one person did in one action, of one type, are one row. Rows are made in the database
 * before they are cut into pages, so a row is never split or shown on two pages.
 */
@Service
public class ActivityFeedService {
  static final int PAGE_SIZE = 30;
  static final int MAX_SEARCH = 100;

  /** In place of a user id: DirtyDuty itself, and everyone whose account is deleted. */
  static final String DIRTYDUTY = "DIRTYDUTY";

  static final String FORMER_MEMBERS = "FORMER_MEMBERS";

  /**
   * Accepting a request says who has the turn now, so the hand-over it made isn't repeated. The
   * accepted requests are read once and hashed; without the NOT NULLs, every event without a person
   * would be compared with all of them (seconds, with a year of events).
   */
  private static final String NOT_SAID_BY_ACCEPTING =
      """
       AND (e.event_type='TURN_REASSIGNED'
            AND e.correlation_id IS NOT NULL AND e.actor_user_id IS NOT NULL
            AND (e.correlation_id, e.entity_id, e.actor_user_id) IN (
                SELECT accepted.correlation_id, accepted.entity_id, accepted.actor_user_id
                FROM activity_events accepted
                WHERE accepted.household_id=? AND accepted.event_type='REQUEST_ACCEPTED'
                  AND accepted.correlation_id IS NOT NULL
                  AND accepted.actor_user_id IS NOT NULL)) IS NOT TRUE
      """;

  private static final String COLUMNS =
      "id, actor_user_id, event_type, entity_type, entity_id, correlation_id,"
          + " metadata::text AS metadata, occurred_at";

  /** What someone does, or what happens to them, that DirtyDuty re-plans the chores for. */
  private static final Set<ActivityType> CAUSES =
      EnumSet.of(
          ActivityType.AWAY_SET,
          ActivityType.AWAY_CHANGED,
          ActivityType.AWAY_ENDED,
          ActivityType.AWAY_CANCELLED,
          ActivityType.MEMBER_JOINED,
          ActivityType.MEMBER_REJOINED,
          ActivityType.MEMBER_LEFT,
          ActivityType.MEMBER_REMOVED);

  private static final Set<String> CAUSE_NAMES =
      CAUSES.stream().map(Enum::name).collect(Collectors.toUnmodifiableSet());

  private static final String PERSON_NAME =
      "CASE WHEN u.account_status='DELETED' THEN '"
          + MemberNames.FORMER_MEMBER
          + "' ELSE u.display_name END";

  private final JdbcTemplate jdbc;
  private final Clock clock;

  public ActivityFeedService(JdbcTemplate jdbc, Clock clock) {
    this.jdbc = jdbc;
    this.clock = clock;
  }

  /** {@code people} are user ids, {@link #DIRTYDUTY} or {@link #FORMER_MEMBERS}. */
  public record Filters(
      String search,
      List<String> people,
      List<ActivityCategory> categories,
      LocalDate from,
      LocalDate to) {
    static final Filters NONE = new Filters(null, null, null, null, null);
  }

  @Transactional(readOnly = true)
  public ActivityPageResponse household(
      UUID householdId, Filters filters, String cursor, Authentication authentication) {
    requireOwnerOrAdmin(householdId, authentication);
    return page(householdScope(householdId, filters), cursor, PAGE_SIZE, null);
  }

  @Transactional(readOnly = true)
  public ActivityPageResponse latest(UUID householdId, Authentication authentication) {
    requireOwnerOrAdmin(householdId, authentication);
    // Only the newest action's few minutes: grouping the whole year for one row would be wasteful.
    OffsetDateTime newest =
        jdbc.queryForObject(
            "SELECT MAX(occurred_at) FROM activity_events WHERE household_id=? AND occurred_at>=?",
            OffsetDateTime.class,
            householdId,
            oldest());
    return newest == null
        ? new ActivityPageResponse(List.of(), null, null)
        : page(new Scope(householdId, newest.minusMinutes(5)), null, 1, null);
  }

  @Transactional(readOnly = true)
  public ActivityPageResponse choreHistory(
      UUID householdId, UUID choreId, String cursor, Authentication authentication) {
    requireMember(householdId, authentication);
    ChoreSummary chore = chore(householdId, choreId);
    Scope scope = new Scope(householdId, oldest());
    scope.and("e.entity_type='CHORE' AND e.entity_id=?", choreId);
    return page(scope, cursor, PAGE_SIZE, isFirst(cursor) ? chore : null);
  }

  /** Members first, as they joined; then people who left, deleted accounts and DirtyDuty. */
  @Transactional(readOnly = true)
  public ActivityPeopleResponse people(UUID householdId, Authentication authentication) {
    requireOwnerOrAdmin(householdId, authentication);
    List<Choice> choices = new ArrayList<>();
    Set<UUID> actors = new HashSet<>();
    jdbc.query(
        "SELECT DISTINCT actor_user_id FROM activity_events"
            + " WHERE household_id=? AND occurred_at>=?",
        rs -> {
          actors.add(rs.getObject(1, UUID.class));
        },
        householdId,
        oldest());
    List<Choice> left = new ArrayList<>();
    boolean[] former = {false};
    jdbc.query(
        """
        SELECT m.user_id, m.role, m.status, u.display_name, u.account_status
        FROM household_memberships m JOIN users u ON u.id=m.user_id
        WHERE m.household_id=?
        ORDER BY m.joined_at, m.user_id
        """,
        rs -> {
          UUID userId = rs.getObject("user_id", UUID.class);
          String name = rs.getString("display_name");
          if ("ACTIVE".equals(rs.getString("status"))) {
            choices.add(
                new Choice(userId.toString(), userId, name, rs.getString("role"), Kind.MEMBER));
          } else if (actors.contains(userId)) {
            if ("DELETED".equals(rs.getString("account_status"))) {
              former[0] = true;
            } else {
              left.add(new Choice(userId.toString(), userId, name, null, Kind.LEFT));
            }
          }
        },
        householdId);
    choices.addAll(left);
    if (former[0]) {
      choices.add(
          new Choice(FORMER_MEMBERS, null, MemberNames.FORMER_MEMBER, null, Kind.FORMER_MEMBERS));
    }
    if (actors.contains(null)) {
      choices.add(new Choice(DIRTYDUTY, null, "DirtyDuty", null, Kind.DIRTYDUTY));
    }
    return new ActivityPeopleResponse(choices);
  }

  // ---- Who may read -----------------------------------------------------------------------------

  private void requireOwnerOrAdmin(UUID householdId, Authentication authentication) {
    String role = requireMember(householdId, authentication);
    if (!"OWNER".equals(role) && !"ADMIN".equals(role)) {
      throw new HouseholdAccessDeniedException("Only owners and admins can see this.");
    }
  }

  private String requireMember(UUID householdId, Authentication authentication) {
    String email = authentication == null ? null : authentication.getName();
    return jdbc
        .query(
            """
            SELECT m.role FROM household_memberships m JOIN users u ON u.id=m.user_id
            WHERE m.household_id=? AND LOWER(u.email)=LOWER(?)
              AND u.account_status='ACTIVE' AND m.status='ACTIVE'
            """,
            (rs, row) -> rs.getString("role"),
            householdId,
            email)
        .stream()
        .findFirst()
        .orElseThrow(
            () ->
                new HouseholdAccessDeniedException(
                    "You are not authorized to view this household."));
  }

  private ChoreSummary chore(UUID householdId, UUID choreId) {
    return jdbc
        .query(
            """
            SELECT c.id, c.title, c.archived_at IS NOT NULL AS archived, s.kind, s.recurrence_rule,
                   s.starts_on, s.ends_on, s.interval_count, s.interval_unit, s.backstop_days
            FROM chores c LEFT JOIN chore_schedules s ON s.chore_id=c.id
            WHERE c.id=? AND c.household_id=?
            ORDER BY s.is_active DESC, s.created_at DESC LIMIT 1
            """,
            (rs, row) ->
                new ChoreSummary(
                    rs.getObject("id", UUID.class),
                    rs.getString("title"),
                    rs.getBoolean("archived"),
                    rs.getString("kind"),
                    rs.getString("recurrence_rule"),
                    rs.getObject("starts_on", LocalDate.class),
                    rs.getObject("ends_on", LocalDate.class),
                    rs.getObject("interval_count", Integer.class),
                    rs.getString("interval_unit"),
                    rs.getObject("backstop_days", Integer.class)),
            choreId,
            householdId)
        .stream()
        .findFirst()
        .orElseThrow(() -> new ResourceNotFoundException("Chore was not found in this household."));
  }

  // ---- What is asked for ------------------------------------------------------------------------

  /** The condition an event must meet, with its arguments. */
  private static final class Scope {
    private final UUID householdId;
    private final StringBuilder where = new StringBuilder("e.household_id=? AND e.occurred_at>=?");
    private final List<Object> args = new ArrayList<>();

    Scope(UUID householdId, OffsetDateTime oldest) {
      this.householdId = householdId;
      args.add(householdId);
      args.add(oldest);
    }

    void and(String condition, Object... values) {
      where.append(" AND (").append(condition).append(')');
      args.addAll(Arrays.asList(values));
    }
  }

  private OffsetDateTime oldest() {
    return OffsetDateTime.now(clock).minus(ActivityRetention.KEPT);
  }

  private Scope householdScope(UUID householdId, Filters filters) {
    Scope scope = new Scope(householdId, oldest());
    if (filters.from() != null || filters.to() != null) {
      dates(scope, filters.from(), filters.to());
    }
    if (filters.categories() != null && !filters.categories().isEmpty()) {
      scope.and(
          "e.event_type = ANY (?::text[])",
          array(
              Arrays.stream(ActivityType.values())
                  .filter(type -> filters.categories().contains(type.category()))
                  .map(Enum::name)
                  .toList()));
    }
    if (filters.people() != null && !filters.people().isEmpty()) {
      people(scope, filters.people());
    }
    String search = filters.search() == null ? "" : filters.search().replace("\0", "").strip();
    if (!search.isEmpty()) {
      search(scope, search);
    }
    return scope;
  }

  /** Whole days where the household lives, the first and the last included. */
  private void dates(Scope scope, LocalDate from, LocalDate to) {
    if (from != null && to != null && to.isBefore(from)) {
      throw new InvalidHouseholdException("The last day can't be before the first.");
    }
    if (from != null && !RequestDates.isReal(from) || to != null && !RequestDates.isReal(to)) {
      throw new InvalidHouseholdException("Choose a date in the last 12 months.");
    }
    ZoneId zone = zone(scope.householdId);
    if (from != null) {
      scope.and("e.occurred_at >= ?", startOf(from, zone));
    }
    if (to != null) {
      scope.and("e.occurred_at < ?", startOf(to.plusDays(1), zone));
    }
  }

  private static OffsetDateTime startOf(LocalDate day, ZoneId zone) {
    if (day.getYear() < 1970 || day.getYear() > 9999) {
      throw new InvalidHouseholdException("Choose a date in the last 12 months.");
    }
    return day.atStartOfDay(zone).toOffsetDateTime();
  }

  private ZoneId zone(UUID householdId) {
    String timezone =
        jdbc.queryForObject(
            "SELECT timezone FROM households WHERE id=?", String.class, householdId);
    try {
      return timezone == null ? ZoneOffset.UTC : ZoneId.of(timezone);
    } catch (DateTimeException exception) {
      return ZoneOffset.UTC;
    }
  }

  private static void people(Scope scope, List<String> keys) {
    List<String> userIds = new ArrayList<>();
    List<String> conditions = new ArrayList<>(List.of("e.actor_user_id = ANY (?::uuid[])"));
    for (String key : keys) {
      switch (key) {
        case DIRTYDUTY -> conditions.add("e.actor_user_id IS NULL");
        case FORMER_MEMBERS ->
            conditions.add(
                "e.actor_user_id IN (SELECT u.id FROM household_memberships m"
                    + " JOIN users u ON u.id=m.user_id"
                    + " WHERE m.household_id=e.household_id AND u.account_status='DELETED')");
        default -> userIds.add(userId(key));
      }
    }
    scope.and(String.join(" OR ", conditions), array(userIds));
  }

  private static String userId(String key) {
    try {
      return UUID.fromString(key).toString();
    } catch (IllegalArgumentException exception) {
      throw new InvalidHouseholdException("That person isn't valid.");
    }
  }

  /**
   * Titles (a rename's old and new one too) and the names of everyone in the event. The names are
   * looked up first: events hold user ids only, and an id found in the metadata is always a person.
   */
  private void search(Scope scope, String search) {
    if (search.length() > MAX_SEARCH) {
      throw new InvalidHouseholdException("Search for up to 100 characters.");
    }
    String like = "%" + search.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
    List<String> named =
        jdbc.query(
            "SELECT u.id FROM household_memberships m JOIN users u ON u.id=m.user_id"
                + " WHERE m.household_id=? AND "
                + PERSON_NAME
                + " ILIKE ?",
            (rs, row) -> rs.getString(1),
            scope.householdId,
            like);
    String automatic =
        "dirtyduty".contains(search.toLowerCase(java.util.Locale.ROOT))
            ? " OR e.actor_user_id IS NULL"
            : "";
    String people =
        named.isEmpty()
            ? ""
            : " OR e.actor_user_id = ANY (?::uuid[]) OR e.entity_id = ANY (?::uuid[])"
                + " OR e.metadata::text LIKE ANY (?::text[])";
    List<Object> values = new ArrayList<>(List.of(like, like, like, like, like, like, like));
    if (!named.isEmpty()) {
      values.add(array(named));
      values.add(array(named));
      values.add(array(named.stream().map(id -> "%" + id + "%").toList()));
    }
    scope.and(
        """
        e.metadata->>'title' ILIKE ? OR e.metadata->>'swapTitle' ILIKE ?
        OR e.metadata->>'listTitle' ILIKE ?
        OR e.metadata#>>'{changes,title,from}' ILIKE ? OR e.metadata#>>'{changes,title,to}' ILIKE ?
        OR e.metadata#>>'{changes,name,from}' ILIKE ? OR e.metadata#>>'{changes,name,to}' ILIKE ?
        """
            + people
            + automatic,
        values.toArray());
  }

  /** A PostgreSQL array literal of ids or type names, which need no quoting. */
  private static String array(Collection<String> values) {
    return values.stream().collect(Collectors.joining(",", "{", "}"));
  }

  // ---- Pages ------------------------------------------------------------------------------------

  /** A place in the list: the newest event of the last row shown. */
  private record Cursor(OffsetDateTime at, UUID id) {
    static Cursor parse(String value) {
      try {
        int split = value.indexOf('_');
        OffsetDateTime at = Instant.parse(value.substring(0, split)).atOffset(ZoneOffset.UTC);
        if (at.getYear() < 1970 || at.getYear() > 9999) {
          throw new IllegalArgumentException("Out of range");
        }
        return new Cursor(at, UUID.fromString(value.substring(split + 1)));
      } catch (DateTimeException | IllegalArgumentException | IndexOutOfBoundsException e) {
        throw new InvalidHouseholdException("That place in the list isn't valid.");
      }
    }

    @Override
    public String toString() {
      return at.toInstant() + "_" + id;
    }
  }

  /** A row before its events are read: their ids, newest first. */
  private record Group(Cursor head, List<UUID> ids) {}

  private static boolean isFirst(String cursor) {
    return cursor == null || cursor.isBlank();
  }

  private ActivityPageResponse page(Scope scope, String cursor, int size, ChoreSummary chore) {
    List<Object> args = new ArrayList<>(scope.args);
    args.add(scope.householdId);
    String after = "";
    if (!isFirst(cursor)) {
      Cursor from = Cursor.parse(cursor);
      after = "WHERE (at, ids[1]) < (?, ?)";
      args.add(from.at());
      args.add(from.id());
    }
    args.add(size + 1);
    // Whole groups first, then the page: a group belongs where its newest event is.
    List<Group> groups =
        jdbc.query(
            "SELECT at, ids FROM (SELECT MAX(e.occurred_at) AS at,"
                + " ARRAY_AGG(e.id ORDER BY e.occurred_at DESC, e.id DESC) AS ids"
                + " FROM activity_events e WHERE "
                + scope.where
                + NOT_SAID_BY_ACCEPTING
                + " GROUP BY COALESCE(e.correlation_id, e.id), e.event_type, e.actor_user_id"
                + ") grouped "
                + after
                + " ORDER BY at DESC, ids[1] DESC LIMIT ?",
            (rs, row) -> {
              List<UUID> ids = List.of((UUID[]) rs.getArray("ids").getArray());
              return new Group(
                  new Cursor(rs.getObject("at", OffsetDateTime.class), ids.getFirst()), ids);
            },
            args.toArray());
    boolean more = groups.size() > size;
    List<Group> shown = more ? groups.subList(0, size) : groups;
    return new ActivityPageResponse(
        rows(scope.householdId, shown), more ? shown.getLast().head().toString() : null, chore);
  }

  private List<ActivityPageResponse.Row> rows(UUID householdId, List<Group> groups) {
    List<String> ids =
        groups.stream().flatMap(group -> group.ids().stream()).map(UUID::toString).toList();
    if (ids.isEmpty()) {
      return List.of();
    }
    Map<UUID, StoredActivity> stored =
        jdbc
            .query(
                "SELECT "
                    + COLUMNS
                    + " FROM activity_events WHERE household_id=? AND id = ANY (?::uuid[])",
                ActivityFeedService::stored,
                householdId,
                array(ids))
            .stream()
            .collect(Collectors.toMap(StoredActivity::id, Function.identity()));
    Map<UUID, StoredActivity> causes = causes(householdId, stored.values());
    Map<UUID, Person> people =
        names(householdId, Stream.concat(stored.values().stream(), causes.values().stream()));
    return groups.stream()
        .map(
            group ->
                new ActivityPageResponse.Row(
                    group.head().id(),
                    group.ids().stream()
                        .map(stored::get)
                        // Retention can delete one between the two reads.
                        .filter(Objects::nonNull)
                        .map(event -> event.response(people, cause(event, causes, people)))
                        .toList()))
        .filter(row -> !row.events().isEmpty())
        .toList();
  }

  private static Cause cause(
      StoredActivity event, Map<UUID, StoredActivity> causes, Map<UUID, Person> people) {
    boolean automatic = event.actorId() == null && !CAUSE_NAMES.contains(event.type());
    StoredActivity cause = automatic ? causes.get(event.correlationId()) : null;
    return cause == null ? null : cause.asCause(people);
  }

  private static StoredActivity stored(ResultSet rs, int row) throws SQLException {
    return new StoredActivity(
        rs.getObject("id", UUID.class),
        rs.getObject("actor_user_id", UUID.class),
        rs.getString("event_type"),
        rs.getString("entity_type"),
        rs.getObject("entity_id", UUID.class),
        rs.getObject("correlation_id", UUID.class),
        StoredActivity.parse(rs.getString("metadata")),
        rs.getObject("occurred_at", OffsetDateTime.class));
  }

  /** Everyone on the page in one query: current names, also of people who left. */
  private Map<UUID, Person> names(UUID householdId, Stream<StoredActivity> events) {
    Set<UUID> ids = new HashSet<>();
    events.forEach(event -> event.collectPeople(ids));
    Map<UUID, Person> people = new HashMap<>();
    jdbc.query(
        "SELECT u.id, u.account_status, u.display_name AS name"
            + " FROM household_memberships m JOIN users u ON u.id=m.user_id"
            + " WHERE m.household_id=? AND u.id = ANY (?::uuid[])",
        rs -> {
          UUID id = rs.getObject("id", UUID.class);
          if (!"DELETED".equals(rs.getString("account_status"))) {
            people.put(id, new Person(id, rs.getString("name")));
          }
        },
        householdId,
        array(ids.stream().map(UUID::toString).toList()));
    // Deleted accounts are numbered, so the same one can be told from another without its id.
    int former = 0;
    for (UUID id : ids) {
      if (!people.containsKey(id)) {
        former++;
        people.put(id, new Person(null, MemberNames.FORMER_MEMBER, "former-" + former));
      }
    }
    return people;
  }

  /**
   * What made DirtyDuty do something, by action: the event of the same action in which someone went
   * away, came back, joined or left. Automatic events don't name that person themselves. One action
   * can hold several, such as two people back at once: then nobody is named rather than a guess.
   */
  private Map<UUID, StoredActivity> causes(UUID householdId, Collection<StoredActivity> events) {
    List<StoredActivity> automatic =
        events.stream()
            .filter(event -> event.actorId() == null && event.correlationId() != null)
            .toList();
    if (automatic.isEmpty()) {
      return new HashMap<>();
    }
    List<OffsetDateTime> times =
        automatic.stream().map(StoredActivity::occurredAt).sorted().toList();
    return jdbc
        .query(
            "SELECT "
                + COLUMNS
                + " FROM activity_events WHERE household_id=? AND occurred_at BETWEEN ? AND ?"
                + " AND event_type = ANY (?::text[]) AND correlation_id = ANY (?::uuid[])",
            ActivityFeedService::stored,
            householdId,
            // One action's events are written moments apart.
            times.getFirst().minusMinutes(5),
            times.getLast().plusMinutes(5),
            array(CAUSE_NAMES),
            array(
                automatic.stream()
                    .map(event -> event.correlationId().toString())
                    .distinct()
                    .toList()))
        .stream()
        .collect(Collectors.groupingBy(StoredActivity::correlationId))
        .entrySet()
        .stream()
        .filter(action -> action.getValue().size() == 1)
        .collect(Collectors.toMap(Map.Entry::getKey, action -> action.getValue().getFirst()));
  }
}
