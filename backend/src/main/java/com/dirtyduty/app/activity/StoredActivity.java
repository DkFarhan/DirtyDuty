package com.dirtyduty.app.activity;

import com.dirtyduty.app.dto.activity.ActivityPageResponse.Cause;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.Change;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.Event;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.Person;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.MissingNode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.StreamSupport;

/**
 * A stored event, read back as {@link ActivityDetails} wrote it. Rows from before the recorder have
 * other facts, or none, and a newer version may have written types and fields this one doesn't
 * know: anything missing or of another kind reads as not recorded, never as an error.
 */
record StoredActivity(
    UUID id,
    UUID actorId,
    String type,
    String entityType,
    UUID entityId,
    UUID correlationId,
    JsonNode details,
    OffsetDateTime occurredAt) {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final Set<String> PEOPLE_FIELDS =
      Set.of("people", "notifiedPeople", "handler", "claimedBy", "owner");
  private static final List<String> PEOPLE_FACTS =
      List.of("userId", "assignees", "creditedTo", "coveredFor", "requestedBy", "asked");

  static JsonNode parse(String metadata) {
    try {
      return metadata == null ? MissingNode.getInstance() : JSON.readTree(metadata);
    } catch (JsonProcessingException exception) {
      return MissingNode.getInstance();
    }
  }

  /** As the cause of what DirtyDuty did in the same action. */
  Cause asCause(Map<UUID, Person> people) {
    JsonNode changes = details.path("changes");
    // "Until I'm back" also stores the longest it can last, which isn't a day they chose.
    boolean openEnded =
        Boolean.TRUE.equals(untilBack()) || changes.path("untilBack").path("to").asBoolean(false);
    return new Cause(
        type,
        person(subjectId(), people),
        openEnded ? null : day(changes.path("endsOn").path("to")),
        untilBack());
  }

  /** Null when the event doesn't say: it isn't about new away dates, or is from before it did. */
  private Boolean untilBack() {
    JsonNode stated = details.path("untilBack");
    return stated.isBoolean() ? stated.asBoolean() : null;
  }

  void collectPeople(Set<UUID> ids) {
    if (actorId != null) {
      ids.add(actorId);
    }
    if (subjectId() != null) {
      ids.add(subjectId());
    }
    PEOPLE_FACTS.forEach(fact -> ids.addAll(ids(details.path(fact))));
    for (String field : PEOPLE_FIELDS) {
      JsonNode change = details.path("changes").path(field);
      ids.addAll(ids(change.path("from")));
      ids.addAll(ids(change.path("to")));
    }
  }

  Event response(Map<UUID, Person> people, Cause cause) {
    return new Event(
        id,
        type,
        category(),
        occurredAt,
        person(actorId, people),
        ActivityEntity.CHORE.name().equals(entityType) ? entityId : null,
        text(details.path("title")),
        person(subjectId(), people),
        day(details.path("day")),
        at(details.path("dueAt")),
        people(details.path("assignees"), people),
        people(details.path("creditedTo"), people),
        one(details.path("coveredFor"), people),
        number(details.path("turns")),
        day(details.path("lastDay")),
        text(details.path("reason")),
        cause,
        text(details.path("requestType")),
        one(details.path("requestedBy"), people),
        one(details.path("asked"), people),
        text(details.path("swapTitle")),
        day(details.path("swapDay")),
        text(details.path("listTitle")),
        text(details.path("postType")),
        details.path("allFuture").asBoolean(false),
        details.path("awayNotice").asBoolean(false),
        details.path("backfilled").asBoolean(false),
        untilBack(),
        changes(people));
  }

  /** Null for a type this version doesn't know. */
  private String category() {
    for (ActivityType known : ActivityType.values()) {
      if (known.name().equals(type)) {
        return known.category().name();
      }
    }
    return null;
  }

  /** The member it is about; a membership's own id is its member's. */
  private UUID subjectId() {
    UUID stated = id(details.path("userId"));
    return stated == null && ActivityEntity.HOUSEHOLD_MEMBERSHIP.name().equals(entityType)
        ? entityId
        : stated;
  }

  private List<Change> changes(Map<UUID, Person> people) {
    List<Change> changes = new ArrayList<>();
    details
        .path("changes")
        .properties()
        .forEach(
            entry -> {
              String field = entry.getKey();
              JsonNode from = entry.getValue().path("from");
              JsonNode to = entry.getValue().path("to");
              changes.add(
                  PEOPLE_FIELDS.contains(field)
                      ? new Change(
                          field, null, null, true, people(from, people), people(to, people), false)
                      : new Change(
                          field, text(from), text(to), false, List.of(), List.of(), false));
            });
    for (JsonNode field : details.path("changed")) {
      if (field.isTextual()) {
        changes.add(new Change(field.textValue(), null, null, false, List.of(), List.of(), true));
      }
    }
    return changes;
  }

  private static Person person(UUID id, Map<UUID, Person> people) {
    return id == null ? null : people.get(id);
  }

  private static Person one(JsonNode value, Map<UUID, Person> people) {
    return person(id(value), people);
  }

  private static List<Person> people(JsonNode value, Map<UUID, Person> people) {
    return ids(value).stream().map(id -> person(id, people)).toList();
  }

  /** One id, or a list of them. */
  private static List<UUID> ids(JsonNode value) {
    if (value.isArray()) {
      return StreamSupport.stream(value.spliterator(), false)
          .map(StoredActivity::id)
          .filter(java.util.Objects::nonNull)
          .toList();
    }
    UUID id = id(value);
    return id == null ? List.of() : List.of(id);
  }

  private static UUID id(JsonNode value) {
    try {
      return value.isTextual() ? UUID.fromString(value.textValue()) : null;
    } catch (IllegalArgumentException exception) {
      return null;
    }
  }

  private static String text(JsonNode value) {
    return value.isValueNode() && !value.isNull() ? value.asText() : null;
  }

  private static Integer number(JsonNode value) {
    return value.canConvertToInt() ? value.intValue() : null;
  }

  private static LocalDate day(JsonNode value) {
    try {
      return value.isTextual() ? LocalDate.parse(value.textValue()) : null;
    } catch (DateTimeParseException exception) {
      return null;
    }
  }

  private static OffsetDateTime at(JsonNode value) {
    try {
      return value.isTextual() ? OffsetDateTime.parse(value.textValue()) : null;
    } catch (DateTimeParseException exception) {
      return null;
    }
  }
}
