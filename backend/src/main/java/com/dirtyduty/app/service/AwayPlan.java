package com.dirtyduty.app.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What away days did to one turn, kept in its metadata ({@value #KEY}) while it matters.
 *
 * @param before who had the turn before someone's away days changed it, one entry per person away,
 *     in the order their dates were set
 * @param usual who would do it with nobody away; null when that can't be told (a draw) or nobody's
 *     away days matter to it
 * @param slot the person the planner has somebody stand in for, kept only when that isn't who the
 *     turn is shown as covered for: while someone is away a rotation keeps coming back to them, but
 *     only the turns that would have been theirs anyway are covers
 * @param credit everyone who was back early but left the turn with whoever covered it: it counts as
 *     had, so they get no extra turn for it
 * @param putBack the turn is with the people it had before away days that ended early; it stays
 *     there when somebody else's away days end
 */
record AwayPlan(
    List<Before> before, List<UUID> usual, Slot slot, List<UUID> credit, boolean putBack) {
  static final String KEY = "awayPlan";
  static final AwayPlan NONE = new AwayPlan(List.of(), null, null, List.of(), false);

  /** For an UPDATE that sets away_from_user_id: from then on the planner reads that one. */
  static final String NO_SLOT = "metadata=metadata #- '{awayPlan,slot}'";

  private static final ObjectMapper JSON = new ObjectMapper();

  /**
   * The turn before {@code away}'s dates were set. {@code people} is null when it had none: it was
   * planned only while they were away.
   */
  record Before(UUID away, List<UUID> people, UUID awayFrom) {}

  /** {@code person} is null when the planner has nobody stand in for anyone. */
  record Slot(UUID person) {}

  boolean isEmpty() {
    return equals(NONE);
  }

  /** The turn before this person's away days, or null when those didn't touch it. */
  Before before(UUID away) {
    return before.stream().filter(entry -> entry.away().equals(away)).findFirst().orElse(null);
  }

  /** Remembers how the turn was before {@code away}'s dates; what is remembered already stays. */
  AwayPlan remember(UUID away, List<UUID> people, UUID awayFrom) {
    if (before(away) != null) {
      return this;
    }
    List<Before> entries = new ArrayList<>(before);
    entries.add(new Before(away, people == null ? null : List.copyOf(people), awayFrom));
    return new AwayPlan(List.copyOf(entries), usual, slot, credit, putBack);
  }

  /** Fills in who had the turn when it is only known that {@code away} was away already. */
  AwayPlan rememberFirst(UUID away, List<UUID> people, UUID awayFrom) {
    return new AwayPlan(
        before.stream()
            .map(
                entry ->
                    entry.away().equals(away) && entry.people() == null
                        ? new Before(away, List.copyOf(people), awayFrom)
                        : entry)
            .toList(),
        usual,
        slot,
        credit,
        putBack);
  }

  /**
   * As if {@code away}'s dates had never been set: whoever's dates came next then found the turn as
   * it was before them.
   */
  AwayPlan undo(UUID away) {
    List<Before> entries = new ArrayList<>();
    Before undone = null;
    for (Before entry : before) {
      if (entry.away().equals(away)) {
        undone = entry;
      } else if (undone != null) {
        entries.add(new Before(entry.away(), undone.people(), undone.awayFrom()));
        undone = null;
      } else {
        entries.add(entry);
      }
    }
    return without(entries);
  }

  /** Without what it remembers for {@code away}: those days ended as planned. */
  AwayPlan drop(UUID away) {
    return without(before.stream().filter(entry -> !entry.away().equals(away)).toList());
  }

  private AwayPlan without(List<Before> left) {
    return new AwayPlan(List.copyOf(left), left.isEmpty() ? null : usual, slot, credit, putBack);
  }

  /**
   * Whose turn this is, done by {@code people} while they are {@code away}: theirs before their
   * dates were set or, planned only since then, theirs in the plan with nobody away. Of several,
   * whoever's dates came first. Null when it is an ordinary turn.
   */
  UUID coveredFor(List<UUID> people, Set<UUID> away) {
    List<UUID> theirs = usual == null ? List.of() : usual;
    for (Before entry : before) {
      UUID person = entry.away();
      boolean theirTurn =
          entry.people() == null
              ? theirs.contains(person)
              : entry.people().contains(person) || person.equals(entry.awayFrom());
      if (theirTurn && away.contains(person) && !people.contains(person)) {
        return person;
      }
    }
    return null;
  }

  /**
   * Whose work this turn is in the plan with nobody away. Nobody's when that can't be told (a draw
   * made while someone was away): counting it for the others would make the one away look idle.
   */
  List<UUID> peopleWithNobodyAway(List<UUID> people) {
    if (before.isEmpty()) {
      return people;
    }
    return usual == null ? List.of() : usual;
  }

  AwayPlan withUsual(List<UUID> people) {
    return new AwayPlan(before, people == null ? null : List.copyOf(people), slot, credit, putBack);
  }

  AwayPlan withSlot(Slot value) {
    return new AwayPlan(before, usual, value, credit, putBack);
  }

  /** Also for {@code person}; whoever has it already keeps it. */
  AwayPlan addCredit(UUID person) {
    if (credit.contains(person)) {
      return this;
    }
    List<UUID> people = new ArrayList<>(credit);
    people.add(person);
    return new AwayPlan(before, usual, slot, List.copyOf(people), putBack);
  }

  AwayPlan withoutCredit() {
    return new AwayPlan(before, usual, slot, List.of(), putBack);
  }

  AwayPlan withPutBack(boolean value) {
    return new AwayPlan(before, usual, slot, credit, value);
  }

  static AwayPlan parse(String json) {
    if (json == null) {
      return NONE;
    }
    try {
      JsonNode node = JSON.readTree(json);
      List<Before> before = new ArrayList<>();
      for (JsonNode entry : node.path("before")) {
        List<UUID> people = people(entry.path("people"));
        before.add(new Before(uuid(entry.path("away")), people, uuid(entry.path("awayFrom"))));
      }
      return new AwayPlan(
          List.copyOf(before),
          people(node.path("usual")),
          node.has("slot") ? new Slot(uuid(node.path("slot"))) : null,
          credit(node.path("credit")),
          node.path("putBack").asBoolean(false));
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException("A turn's away plan can't be read.", exception);
    }
  }

  /** Null when there is nothing to keep. */
  String json() {
    if (isEmpty()) {
      return null;
    }
    ObjectNode node = JSON.createObjectNode();
    if (!before.isEmpty()) {
      ArrayNode entries = node.putArray("before");
      for (Before entry : before) {
        ObjectNode item = entries.addObject().put("away", entry.away().toString());
        if (entry.people() != null) {
          ArrayNode people = item.putArray("people");
          entry.people().forEach(person -> people.add(person.toString()));
        }
        if (entry.awayFrom() != null) {
          item.put("awayFrom", entry.awayFrom().toString());
        }
      }
    }
    if (usual != null) {
      ArrayNode people = node.putArray("usual");
      usual.forEach(person -> people.add(person.toString()));
    }
    if (slot != null) {
      node.put("slot", slot.person() == null ? "" : slot.person().toString());
    }
    if (credit.size() == 1) {
      node.put("credit", credit.getFirst().toString());
    } else if (!credit.isEmpty()) {
      ArrayNode people = node.putArray("credit");
      credit.forEach(person -> people.add(person.toString()));
    }
    if (putBack) {
      node.put("putBack", true);
    }
    return node.toString();
  }

  private static List<UUID> people(JsonNode node) {
    if (!node.isArray()) {
      return null;
    }
    List<UUID> people = new ArrayList<>();
    node.forEach(person -> people.add(UUID.fromString(person.asText())));
    return List.copyOf(people);
  }

  /** Kept as one person until several could have it. */
  private static List<UUID> credit(JsonNode node) {
    if (node.isArray()) {
      return people(node);
    }
    UUID person = uuid(node);
    return person == null ? List.of() : List.of(person);
  }

  private static UUID uuid(JsonNode node) {
    return node.isTextual() && !node.asText().isEmpty() ? UUID.fromString(node.asText()) : null;
  }
}
