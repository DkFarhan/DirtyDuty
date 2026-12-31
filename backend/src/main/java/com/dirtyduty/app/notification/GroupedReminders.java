package com.dirtyduty.app.notification;

import com.dirtyduty.app.notification.GroupedReminderTexts.Kind;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Words the one push for several chores whose reminders of the same kind go out together: "Dishes,
 * trash and 2 more are due now." The names come first and are shortened, so the number and what it
 * is about are never cut off on a lock screen.
 */
@Component
class GroupedReminders {
  /** A longer chore name ends in "…" when several are named. */
  static final int NAME_LENGTH = 24;

  /** Words that keep their capital inside a sentence. */
  private static final Set<String> CAPITALIZED =
      Set.of(
          "monday",
          "tuesday",
          "wednesday",
          "thursday",
          "friday",
          "saturday",
          "sunday",
          "january",
          "february",
          "march",
          "april",
          "june",
          "july",
          "august",
          "september",
          "october",
          "november",
          "december",
          "christmas",
          "easter",
          "halloween",
          "ramadan",
          "i");

  record Chore(
      UUID id,
      UUID householdId,
      String title,
      OffsetDateTime dueAt,
      String timezone,
      String kind) {}

  record Wording(String title, String message) {}

  private final JdbcTemplate jdbc;
  private final NotificationTemplateResolver templates;

  GroupedReminders(JdbcTemplate jdbc, NotificationTemplateResolver templates) {
    this.jdbc = jdbc;
    this.templates = templates;
  }

  /** What the push about these chores says now, in the person's own style (else the home's). */
  Wording wording(String type, UUID recipient, Collection<UUID> assignmentIds, OffsetDateTime now) {
    List<Chore> chores = chores(assignmentIds);
    UUID household = chores.getFirst().householdId();
    Kind kind = Kind.of(type);
    return new Wording(
        kind.title,
        message(
            GroupedReminderTexts.pick(kind, templates.style(recipient, household), chores.size()),
            chores,
            memberNames(household),
            now));
  }

  /** The chores, the earliest deadline first. */
  private List<Chore> chores(Collection<UUID> ids) {
    return jdbc.query(
        """
            SELECT a.id, a.household_id, a.title_snapshot, a.due_at, h.timezone, a.kind_snapshot
            FROM chore_assignments a JOIN households h ON h.id=a.household_id
            WHERE a.id = ANY(CAST(? AS uuid[]))
            ORDER BY a.due_at NULLS LAST, a.title_snapshot, a.id
            """,
        (rs, row) ->
            new Chore(
                rs.getObject("id", UUID.class),
                rs.getObject("household_id", UUID.class),
                rs.getString("title_snapshot"),
                rs.getObject("due_at", OffsetDateTime.class),
                rs.getString("timezone"),
                rs.getString("kind_snapshot")),
        ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}")));
  }

  private Set<String> memberNames(UUID household) {
    return jdbc
        .queryForList(
            """
                SELECT u.display_name FROM household_memberships m JOIN users u ON u.id=m.user_id
                WHERE m.household_id=?
                """,
            String.class,
            household)
        .stream()
        .map(name -> firstWord(name == null ? "" : name))
        .collect(Collectors.toCollection(HashSet::new));
  }

  static String message(
      GroupedReminderTexts.Text text, List<Chore> chores, Set<String> names, OffsetDateTime now) {
    Chore first = chores.getFirst();
    boolean sameTime =
        first.dueAt() == null
            || chores.stream()
                .allMatch(
                    chore ->
                        chore.dueAt() != null
                            && chore.dueAt().toInstant().equals(first.dueAt().toInstant()));
    String time =
        first.dueAt() == null
            ? ""
            : NotificationScheduler.dueWords(first.dueAt(), first.timezone(), first.kind(), now);
    if (text.apart() == null || sameTime) {
      return text.together().replace("{time}", time).replace("{chores}", list(chores, names));
    }
    return text.apart()
        .replace("{time}", time)
        .replace("{more}", (chores.size() - 1) + " more " + when(chores, now))
        .replace("{first}", shorten(first.title()));
  }

  /** When the others are due: "today", "that day" (the first one's), or "after that". */
  private static String when(List<Chore> chores, OffsetDateTime now) {
    ZoneId zone = ZoneId.of(chores.getFirst().timezone());
    LocalDate day = chores.getFirst().dueAt().atZoneSameInstant(zone).toLocalDate();
    boolean sameDay =
        chores.stream()
            .allMatch(
                chore ->
                    chore.dueAt() != null
                        && chore.dueAt().atZoneSameInstant(zone).toLocalDate().equals(day));
    return !sameDay
        ? "after that"
        : day.equals(now.atZoneSameInstant(zone).toLocalDate()) ? "today" : "that day";
  }

  /**
   * "Dishes and trash", "Dishes, trash and floors", "Dishes, trash and 2 more". Several turns of
   * one chore are named once: "Dishes (2 turns)".
   */
  static String list(List<Chore> chores, Set<String> names) {
    Map<String, Integer> turns = new LinkedHashMap<>();
    chores.forEach(chore -> turns.merge(chore.title(), 1, Integer::sum));
    int named = turns.size() <= 3 ? turns.size() : 2;
    List<String> parts = new ArrayList<>();
    int counted = 0;
    for (Map.Entry<String, Integer> turn : turns.entrySet()) {
      if (parts.size() == named) {
        break;
      }
      String name = shorten(turn.getKey());
      counted += turn.getValue();
      parts.add(
          (parts.isEmpty() ? name : inSentence(name, names))
              + (turn.getValue() > 1 ? " (" + turn.getValue() + " turns)" : ""));
    }
    if (counted < chores.size()) {
      parts.add((chores.size() - counted) + " more");
    }
    if (parts.size() == 1) {
      return parts.getFirst();
    }
    return String.join(", ", parts.subList(0, parts.size() - 1)) + " and " + parts.getLast();
  }

  static String shorten(String title) {
    return shorten(title, NAME_LENGTH);
  }

  static String shorten(String title, int length) {
    String name = title.strip().replaceAll("\\s+", " ");
    if (name.codePointCount(0, name.length()) <= length) {
      return name;
    }
    return name.substring(0, name.offsetByCodePoints(0, length - 1)).stripTrailing() + "…";
  }

  /** "Trash" is "trash" inside a sentence; "TV stand", "Maya's room" and "Monday bins" stay. */
  static String inSentence(String title, Set<String> names) {
    String word = firstWord(title);
    boolean ordinary =
        !word.isEmpty()
            && word.equals(
                word.substring(0, 1).toUpperCase(Locale.ROOT)
                    + word.substring(1).toLowerCase(Locale.ROOT))
            && !CAPITALIZED.contains(word.toLowerCase(Locale.ROOT))
            && !names.contains(word);
    return ordinary ? title.substring(0, 1).toLowerCase(Locale.ROOT) + title.substring(1) : title;
  }

  /** The leading letters: "Maya" of "Maya's room". */
  private static String firstWord(String text) {
    int end = 0;
    while (end < text.length() && Character.isLetter(text.charAt(end))) {
      end++;
    }
    return text.substring(0, end);
  }
}
