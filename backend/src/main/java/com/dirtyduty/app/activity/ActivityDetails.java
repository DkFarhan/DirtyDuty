package com.dirtyduty.app.activity;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * An event's metadata: {@code "v"} and a fixed set of small, typed facts. Callers can only add the
 * facts below, never free-form keys, and a fact without a value is left out.
 *
 * <p>People are user ids only, so a deleted account leaves no name behind. A {@link Field} that
 * holds someone's writing is only named as changed, never stored.
 */
public final class ActivityDetails {
  static final int VERSION = 1;
  private static final ObjectMapper JSON = new ObjectMapper();

  /** What an edit can change. */
  public enum Field {
    TITLE("title"),
    NOTES("notes", true),
    STEPS("steps", true),
    CATEGORY("category"),
    ICON("icon"),
    PRIORITY("priority"),
    DIFFICULTY("difficulty"),
    MINUTES("minutes"),
    VERIFICATION("verification"),
    REMINDERS("reminders"),
    KIND("kind"),
    REPEAT("repeat"),
    INTERVAL("interval"),
    BACKSTOP_DAYS("backstopDays"),
    STARTS_ON("startsOn"),
    ENDS_ON("endsOn"),
    DUE_TIME("dueTime"),
    STRATEGY("strategy"),
    PEOPLE("people"),
    PEOPLE_NEEDED("peopleNeeded"),
    EVERYONE("everyone"),
    ROTATION_WEEKS("rotationWeeks"),
    DAY("day"),
    DUE_AT("dueAt"),
    UNTIL_BACK("untilBack"),
    TYPE("type"),
    START_TIME("startTime"),
    END_TIME("endTime"),
    PINNED("pinned"),
    NOTIFY("notify"),
    NOTIFIED_PEOPLE("notifiedPeople"),
    HANDLER("handler"),
    CLAIMED_BY("claimedBy"),
    NEEDED_TODAY("neededToday"),
    ROLE("role"),
    OWNER("owner"),
    NAME("name"),
    DESCRIPTION("description", true),
    WALL_OF_SHAME("wallOfShame");

    private final String key;
    private final boolean writing;

    Field(String key) {
      this(key, false);
    }

    Field(String key, boolean writing) {
      this.key = key;
      this.writing = writing;
    }
  }

  /** Why an automatic change happened. */
  public enum Reason {
    AWAY,
    MEMBER_JOINED,
    MEMBER_LEFT,
    /** An overdue turn was closed for good because the person who had it left. */
    CLOSED_AT_EXIT,
    /** A request's time ran out. */
    EXPIRED,
    /** A request's turn changed, was done or went to someone else. */
    TURN_CHANGED
  }

  private final Map<String, Object> facts = new LinkedHashMap<>();
  private final Map<String, Object> changes = new LinkedHashMap<>();
  private final List<String> changedWriting = new ArrayList<>();

  private ActivityDetails() {}

  public static ActivityDetails none() {
    return new ActivityDetails();
  }

  /** The name of the chore, post, list, item or category as it is now. */
  public static ActivityDetails titled(String title) {
    return new ActivityDetails().put("title", title);
  }

  /** The member it is about, when that isn't (only) who did it. */
  public static ActivityDetails about(UUID userId) {
    return new ActivityDetails().put("userId", userId);
  }

  /** The turn it is about. {@code dueAt} is null for a turn without a deadline. */
  public ActivityDetails turn(UUID occurrenceId, LocalDate day, OffsetDateTime dueAt) {
    return put("occurrenceId", occurrenceId).put("day", day).put("dueAt", dueAt);
  }

  /** Whose turn it was. */
  public ActivityDetails assignees(Collection<UUID> people) {
    return put("assignees", sorted(people));
  }

  public ActivityDetails creditedTo(Collection<UUID> people) {
    return put("creditedTo", sorted(people));
  }

  /** The away member whose turn this really is. */
  public ActivityDetails coveredFor(UUID userId) {
    return put("coveredFor", userId);
  }

  public ActivityDetails onTime(boolean onTime) {
    return put("onTime", onTime);
  }

  /** An automatic change that several turns of the chore share: how many, and the last one. */
  public ActivityDetails turns(int count, LocalDate lastDay) {
    return put("turns", count).put("lastDay", lastDay);
  }

  public ActivityDetails because(Reason reason) {
    return put("reason", reason);
  }

  /** {@code askedUserId} is null when anyone could take it. */
  public ActivityDetails request(UUID requestId, String type, UUID requesterId, UUID askedUserId) {
    return put("requestId", requestId)
        .put("requestType", type)
        .put("requestedBy", requesterId)
        .put("asked", askedUserId);
  }

  /** The other turn of a swap. */
  public ActivityDetails swapFor(UUID choreId, String title, UUID occurrenceId, LocalDate day) {
    return put("swapChoreId", choreId)
        .put("swapTitle", title)
        .put("swapOccurrenceId", occurrenceId)
        .put("swapDay", day);
  }

  public ActivityDetails list(UUID listId, String title) {
    return put("listId", listId).put("listTitle", title);
  }

  public ActivityDetails postType(String type) {
    return put("postType", type);
  }

  /** It applied to a repeating event's future dates too. */
  public ActivityDetails allFuture(boolean allFuture) {
    return allFuture ? put("allFuture", true) : this;
  }

  /**
   * Whether "Until I'm back" is on now. Said even when an edit left it as it was: its last day is
   * then only the longest it can last, not a day someone chose.
   */
  public ActivityDetails untilBack(boolean on) {
    return put("untilBack", on);
  }

  /** The Board's heads-up about someone's away dates: its title names them, so it isn't kept. */
  public static ActivityDetails awayNotice() {
    return new ActivityDetails().put("awayNotice", true);
  }

  /** A field's old and new value; nothing when they are the same. */
  public ActivityDetails change(Field field, Object from, Object to) {
    // Compared as stored, so the same moment in two offsets is no change.
    if (Objects.equals(value(from), value(to))) {
      return this;
    }
    if (field.writing) {
      changedWriting.add(field.key);
      return this;
    }
    Map<String, Object> change = new LinkedHashMap<>();
    change.put("from", value(from));
    change.put("to", value(to));
    changes.put(field.key, change);
    return this;
  }

  /** A field that changed without its values being kept. */
  public ActivityDetails changedWithoutValues(Field field, Object from, Object to) {
    if (!Objects.equals(from, to)) {
      changedWriting.add(field.key);
    }
    return this;
  }

  public ActivityDetails changePeople(Field field, Collection<UUID> from, Collection<UUID> to) {
    return change(field, sorted(from), sorted(to));
  }

  /** Whether an edit changed anything. */
  public boolean changed() {
    return !changes.isEmpty() || !changedWriting.isEmpty();
  }

  String json() {
    Map<String, Object> all = new LinkedHashMap<>();
    all.put("v", VERSION);
    all.putAll(facts);
    if (!changes.isEmpty()) {
      all.put("changes", changes);
    }
    if (!changedWriting.isEmpty()) {
      all.put("changed", changedWriting);
    }
    try {
      return JSON.writeValueAsString(all);
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException("Activity details could not be written.", exception);
    }
  }

  private ActivityDetails put(String key, Object value) {
    if (value != null) {
      facts.put(key, value(value));
    }
    return this;
  }

  private static List<UUID> sorted(Collection<UUID> people) {
    return people == null
        ? List.of()
        : people.stream()
            .distinct()
            .sorted(java.util.Comparator.comparing(UUID::toString))
            .toList();
  }

  private static Object value(Object value) {
    return switch (value) {
      case null -> null;
      case String text -> text;
      case Number number -> number;
      case Boolean flag -> flag;
      case Enum<?> constant -> constant.name();
      case UUID id -> id.toString();
      case LocalDate day -> day.toString();
      case LocalTime time -> time.toString();
      // As the V56 backfill writes it: UTC, whole seconds.
      case OffsetDateTime at -> at.toInstant().truncatedTo(ChronoUnit.SECONDS).toString();
      case Collection<?> values -> values.stream().map(ActivityDetails::value).toList();
      default -> throw new IllegalArgumentException("Not an activity value: " + value.getClass());
    };
  }
}
