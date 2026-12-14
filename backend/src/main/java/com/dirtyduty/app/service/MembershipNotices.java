package com.dirtyduty.app.service;

import com.dirtyduty.app.notification.NotificationEvent;
import com.dirtyduty.app.notification.NotificationEventService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * What people are told when the household's people change: someone left, a chore has nobody left to
 * do it, the owner changed, someone's next turn moved, someone covers an away member's turn.
 * Everything goes through the notification pipeline, so preferences and quiet hours apply; the
 * person who did the action is never told about it. Callers publish after their schedule and
 * assignment work, so notification rows are locked last (the household lock order).
 */
@Component
public class MembershipNotices {
  public static final String MEMBER_LEFT = "HOUSEHOLD_MEMBER_LEFT";
  public static final String NEW_OWNER = "HOUSEHOLD_NEW_OWNER";
  public static final String OWNER_CHANGED = "HOUSEHOLD_OWNER_CHANGED";
  public static final String NEEDS_SOMEONE = "CHORE_NEEDS_SOMEONE";
  public static final String TURN_MOVED = "CHORE_TURN_MOVED";
  public static final String COVERING = "CHORE_COVERING";

  /** How many chore names a grouped message lists before "and N more". */
  static final int NAMES_SHOWN = 2;

  private static final DateTimeFormatter WEEKDAY = DateTimeFormatter.ofPattern("EEEE", Locale.US);
  private static final DateTimeFormatter SHORT_WEEKDAY =
      DateTimeFormatter.ofPattern("EEE", Locale.US);
  private static final DateTimeFormatter MONTH_DAY =
      DateTimeFormatter.ofPattern("MMM d", Locale.US);

  private final JdbcTemplate jdbc;
  private final NotificationEventService events;
  private final ObjectProvider<OccurrenceService> occurrences;

  public MembershipNotices(
      JdbcTemplate jdbc,
      NotificationEventService events,
      ObjectProvider<OccurrenceService> occurrences) {
    this.jdbc = jdbc;
    this.events = events;
    this.occurrences = occurrences;
  }

  /** One chore turn: the chore's name and its day. */
  public record Turn(UUID scheduleId, String title, LocalDate day) {}

  // ---- Membership
  // --------------------------------------------------------------------------------

  /** "Ben is no longer in Maple Street." to everyone still in it but the actor. */
  public void memberLeft(UUID householdId, String memberName, UUID actorId) {
    publish(
        MEMBER_LEFT,
        householdId,
        "HOUSEHOLD_UPDATE",
        Map.of("member_name", memberName),
        activeMembersExcept(householdId, actorId, null));
  }

  /** The new owner hears they own it; everyone else but the actor gets the household update. */
  public void ownerChanged(UUID householdId, UUID newOwnerId, String newOwnerName, UUID actorId) {
    if (!newOwnerId.equals(actorId)) {
      publish(NEW_OWNER, householdId, "HOUSEHOLD_UPDATE", Map.of(), List.of(newOwnerId));
    }
    publish(
        OWNER_CHANGED,
        householdId,
        "HOUSEHOLD_UPDATE",
        Map.of("member_name", newOwnerName),
        activeMembersExcept(householdId, actorId, newOwnerId));
  }

  /**
   * Owners and admins (but the actor) hear once which chores have nobody left to do them: "Take out
   * the bins needs someone now that Ben has left."
   */
  public void needsSomeone(
      UUID householdId, List<String> choreTitles, String memberName, UUID actorId) {
    if (choreTitles.isEmpty()) {
      return;
    }
    List<UUID> managers =
        jdbc.queryForList(
            """
            SELECT user_id FROM household_memberships
            WHERE household_id=? AND status='ACTIVE' AND role IN ('OWNER', 'ADMIN')
            ORDER BY user_id
            """,
            UUID.class,
            householdId);
    managers = managers.stream().filter(userId -> !userId.equals(actorId)).toList();
    publish(
        NEEDS_SOMEONE,
        householdId,
        "HOUSEHOLD_UPDATE",
        Map.of(
            "notification_title",
            "Needs someone",
            "notification_message",
            needsSomeoneMessage(choreTitles, memberName)),
        managers);
  }

  static String needsSomeoneMessage(List<String> titles, String memberName) {
    String chores;
    if (titles.size() == 1) {
      chores = titles.getFirst() + " needs";
    } else if (titles.size() == NAMES_SHOWN) {
      chores = titles.get(0) + " and " + titles.get(1) + " need";
    } else {
      chores =
          titles.get(0)
              + ", "
              + titles.get(1)
              + " and "
              + (titles.size() - NAMES_SHOWN)
              + " more need";
    }
    return chores + " someone now that " + memberName + " has left.";
  }

  // ---- Moved turns
  // -------------------------------------------------------------------------------

  /**
   * Compares each member's next turn of each chore before and after a re-plan (a join or someone
   * leaving) and tells everyone whose next turn moved, once: "Your next Dishes turn moved to
   * Thursday." People in {@code skip} (who did it, who joined or left) aren't told.
   */
  public void turnsMoved(
      UUID householdId,
      Map<UUID, Map<UUID, Turn>> before,
      Map<UUID, Map<UUID, Turn>> after,
      Collection<UUID> skip) {
    LocalDate today = today(householdId);
    after.forEach(
        (userId, turns) -> {
          if (skip.contains(userId)) {
            return;
          }
          Map<UUID, Turn> earlier = before.getOrDefault(userId, Map.of());
          List<Turn> moved =
              turns.values().stream()
                  .filter(
                      turn -> {
                        // Only a turn they already had: a chore newly theirs is announced
                        // as assigned (once), not as moved.
                        Turn was = earlier.get(turn.scheduleId());
                        return was != null && !was.day().equals(turn.day());
                      })
                  .sorted(Comparator.comparing(Turn::day).thenComparing(Turn::title))
                  .toList();
          if (moved.isEmpty()) {
            return;
          }
          publish(
              TURN_MOVED,
              householdId,
              "CHORE_REMINDER",
              Map.of(
                  "notification_title",
                  moved.size() == 1 ? "Your turn moved" : "Your turns moved",
                  "notification_message",
                  turnsMovedMessage(moved, today)),
              List.of(userId));
        });
  }

  static String turnsMovedMessage(List<Turn> moved, LocalDate today) {
    if (moved.size() == 1) {
      Turn turn = moved.getFirst();
      return "Your next " + turn.title() + " turn moved to " + longDay(turn.day(), today) + ".";
    }
    return "Your next turns moved: " + list(moved, today);
  }

  /**
   * Each member's next pending turn of each chore, from today in the household's zone: member to
   * chore schedule to turn. Read before and after a re-plan for {@link #turnsMoved}.
   */
  public Map<UUID, Map<UUID, Turn>> nextTurns(UUID householdId) {
    Map<UUID, Map<UUID, Turn>> turns = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT DISTINCT ON (aa.user_id, a.schedule_id)
               aa.user_id, a.schedule_id, a.title_snapshot, a.scheduled_for
        FROM chore_assignments a
        JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id
        JOIN household_memberships m
          ON m.household_id=a.household_id AND m.user_id=aa.user_id AND m.status='ACTIVE'
        WHERE a.household_id=? AND a.schedule_id IS NOT NULL AND a.status='PENDING'
          AND a.scheduled_for>=?
        ORDER BY aa.user_id, a.schedule_id, a.scheduled_for, a.id
        """,
        rs -> {
          UUID scheduleId = rs.getObject("schedule_id", UUID.class);
          turns
              .computeIfAbsent(rs.getObject("user_id", UUID.class), id -> new LinkedHashMap<>())
              .put(
                  scheduleId,
                  new Turn(
                      scheduleId,
                      rs.getString("title_snapshot"),
                      rs.getObject("scheduled_for", LocalDate.class)));
        },
        householdId,
        today(householdId));
    return turns;
  }

  // ---- Away mode
  // ---------------------------------------------------------------------------------

  /** An occurrence covered for an away member, and who covers it. */
  public record Cover(UUID occurrenceId, UUID userId) {}

  /** Who covers which upcoming turn for {@code awayUserId} right now. */
  public List<Cover> covers(UUID householdId, UUID awayUserId) {
    return jdbc.query(
        """
        SELECT a.id, aa.user_id FROM chore_assignments a
        JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id
        WHERE a.household_id=? AND a.away_from_user_id=? AND a.status='PENDING'
          AND a.scheduled_for>=? AND aa.user_id<>?
        ORDER BY a.scheduled_for, a.id, aa.user_id
        """,
        (rs, row) -> new Cover(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class)),
        householdId,
        awayUserId,
        today(householdId),
        awayUserId);
  }

  /**
   * Everyone who now covers a turn they didn't cover before hears it once: "You're covering Dishes
   * on Thursday while Sam is away."
   */
  public void covering(
      UUID householdId,
      UUID awayUserId,
      String awayName,
      List<Cover> before,
      List<Cover> after,
      UUID actorId) {
    LocalDate today = today(householdId);
    Map<UUID, List<UUID>> added = new LinkedHashMap<>();
    for (Cover cover : after) {
      if (!before.contains(cover)
          && !cover.userId().equals(actorId)
          && !cover.userId().equals(awayUserId)) {
        added.computeIfAbsent(cover.userId(), id -> new ArrayList<>()).add(cover.occurrenceId());
      }
    }
    added.forEach(
        (userId, occurrenceIds) -> {
          List<Turn> turns =
              occurrenceIds.stream()
                  .map(
                      id ->
                          jdbc.queryForObject(
                              """
                              SELECT schedule_id, title_snapshot, scheduled_for
                              FROM chore_assignments WHERE id=?
                              """,
                              (rs, row) ->
                                  new Turn(
                                      rs.getObject("schedule_id", UUID.class),
                                      rs.getString("title_snapshot"),
                                      rs.getObject("scheduled_for", LocalDate.class)),
                              id))
                  .sorted(Comparator.comparing(Turn::day).thenComparing(Turn::title))
                  .toList();
          publish(
              COVERING,
              householdId,
              "CHORE_REMINDER",
              Map.of(
                  "notification_title",
                  "You're covering",
                  "notification_message",
                  coveringMessage(turns, awayName, today)),
              List.of(userId));
        });
  }

  static String coveringMessage(List<Turn> turns, String awayName, LocalDate today) {
    String what =
        turns.size() == 1
            ? turns.getFirst().title() + " on " + longDay(turns.getFirst().day(), today)
            : list(turns, today);
    return "You're covering " + what + " while " + awayName + " is away.";
  }

  // ---- Wording
  // -----------------------------------------------------------------------------------

  /** "Dishes (Thu), Bins (Sat)" then " and N more". */
  private static String list(List<Turn> turns, LocalDate today) {
    List<String> shown =
        turns.stream()
            .limit(NAMES_SHOWN)
            .map(turn -> turn.title() + " (" + shortDay(turn.day(), today) + ")")
            .toList();
    String text = String.join(", ", shown);
    return turns.size() > NAMES_SHOWN
        ? text + " and " + (turns.size() - NAMES_SHOWN) + " more"
        : text;
  }

  /** "today", "tomorrow", "Thursday" within the week ahead, else "Thursday, Dec 24". */
  static String longDay(LocalDate day, LocalDate today) {
    long days = ChronoUnit.DAYS.between(today, day);
    if (days == 0) return "today";
    if (days == 1) return "tomorrow";
    if (days > 1 && days < 7) return WEEKDAY.format(day);
    return WEEKDAY.format(day) + ", " + MONTH_DAY.format(day);
  }

  /** "today", "tomorrow", "Thu" within the week ahead, else "Dec 24". */
  static String shortDay(LocalDate day, LocalDate today) {
    long days = ChronoUnit.DAYS.between(today, day);
    if (days == 0) return "today";
    if (days == 1) return "tomorrow";
    if (days > 1 && days < 7) return SHORT_WEEKDAY.format(day);
    return MONTH_DAY.format(day);
  }

  // ---- Helpers
  // -----------------------------------------------------------------------------------

  private List<UUID> activeMembersExcept(UUID householdId, UUID actorId, UUID alsoExcept) {
    return jdbc
        .queryForList(
            """
            SELECT user_id FROM household_memberships
            WHERE household_id=? AND status='ACTIVE' ORDER BY user_id
            """,
            UUID.class,
            householdId)
        .stream()
        .filter(userId -> !userId.equals(actorId) && !userId.equals(alsoExcept))
        .toList();
  }

  /** Today in the household's zone, on the scheduling clock (the day a re-plan uses). */
  LocalDate today(UUID householdId) {
    String zone =
        jdbc.queryForObject(
            "SELECT timezone FROM households WHERE id=?", String.class, householdId);
    // The scheduling clock, so "today" here is the day the re-plan used (tests pin it).
    return LocalDate.now(occurrences.getObject().clock().withZone(ZoneId.of(zone)));
  }

  private void publish(
      String type,
      UUID householdId,
      String category,
      Map<String, String> variables,
      List<UUID> recipients) {
    if (recipients.isEmpty()) {
      return;
    }
    events.publish(
        new NotificationEvent(
            type, null, householdId, "HOUSEHOLD", householdId, category, variables, recipients));
  }
}
