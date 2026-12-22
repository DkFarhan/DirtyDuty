package com.dirtyduty.app.service;

import com.dirtyduty.app.entity.ChoreSchedule;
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
  /** A turn of a chore: its schedule, title and day, and the occurrence it is. */
  public record Turn(UUID scheduleId, String title, LocalDate day, UUID occurrenceId) {}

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
      publish(
          NEW_OWNER, householdId, "HOUSEHOLD_UPDATE", Map.of(), List.of(newOwnerId), newOwnerId);
    }
    // About the new owner (not an actor): stored so the name goes if they later leave.
    publish(
        OWNER_CHANGED,
        householdId,
        "HOUSEHOLD_UPDATE",
        Map.of("member_name", newOwnerName),
        activeMembersExcept(householdId, actorId, newOwnerId),
        newOwnerId);
  }

  /**
   * Owners and admins (but the actor) hear once which chores have nobody left to do them: "Take out
   * the bins needs someone now that Ben has left."
   */
  public void needsSomeone(
      UUID householdId, List<ChoreSchedule> schedules, String memberName, UUID actorId) {
    if (schedules.isEmpty()) {
      return;
    }
    List<String> choreTitles =
        schedules.stream().map(schedule -> schedule.getChore().getTitle()).toList();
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
        managers,
        null,
        choreRefs(schedules.stream().map(ChoreSchedule::getId).toList()));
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
              List.of(userId),
              null,
              turnRefs(moved, Turn::day, null));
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
               aa.user_id, a.schedule_id, a.title_snapshot, a.scheduled_for, a.id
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
                      rs.getObject("scheduled_for", LocalDate.class),
                      rs.getObject("id", UUID.class)));
        },
        householdId,
        today(householdId));
    return turns;
  }

  // ---- Away mode
  // ---------------------------------------------------------------------------------

  /** An occurrence covered for an away member, and who covers it. */
  public record Cover(UUID occurrenceId, UUID userId) {}

  /**
   * Who covers which upcoming turn, for every member a turn is covered for right now, keyed by the
   * away member. A re-plan for one member's away time can also change (or bring back) turns covered
   * for someone else who is still away.
   */
  public Map<UUID, List<Cover>> allCovers(UUID householdId) {
    Map<UUID, List<Cover>> covers = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT a.away_from_user_id, a.id, aa.user_id FROM chore_assignments a
        JOIN chore_assignment_assignees aa ON aa.assignment_id=a.id
        WHERE a.household_id=? AND a.away_from_user_id IS NOT NULL AND a.status='PENDING'
          AND (a.scheduled_for>=? OR a.kind_snapshot<>'CALENDAR')
          AND aa.user_id<>a.away_from_user_id
        ORDER BY a.away_from_user_id, a.scheduled_for, a.id, aa.user_id
        """,
        rs -> {
          covers
              .computeIfAbsent(
                  rs.getObject("away_from_user_id", UUID.class), id -> new ArrayList<>())
              .add(new Cover(rs.getObject("id", UUID.class), rs.getObject("user_id", UUID.class)));
        },
        householdId,
        today(householdId));
    return covers;
  }

  /**
   * {@link #covering} for every away member whose covers changed between {@code before} and {@code
   * after} (both from {@link #allCovers}).
   */
  public void coveringAll(
      UUID householdId, Map<UUID, List<Cover>> before, Map<UUID, List<Cover>> after, UUID actorId) {
    after.forEach(
        (awayUserId, covers) -> {
          List<Cover> previous = before.getOrDefault(awayUserId, List.of());
          if (previous.containsAll(covers)) {
            return;
          }
          String awayName =
              jdbc.query(
                  "SELECT display_name FROM users WHERE id=?",
                  rs ->
                      rs.next()
                          ? com.dirtyduty.app.notification.PersonNames.firstName(rs.getString(1))
                          : MemberNames.FORMER_MEMBER,
                  awayUserId);
          covering(householdId, awayUserId, awayName, previous, covers, actorId);
        });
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
          // Each calendar turn's real day, for the held push's check (an open copy's "today" in
          // the message is only how it reads, not a day to hold it to).
          Map<UUID, LocalDate> calendarDays = new java.util.HashMap<>();
          List<Turn> turns =
              occurrenceIds.stream()
                  .map(
                      id ->
                          jdbc.queryForObject(
                              """
                              SELECT schedule_id, title_snapshot, kind_snapshot, scheduled_for,
                                     -- An open copy whose day passed is due now: today.
                                     CASE WHEN kind_snapshot<>'CALENDAR' AND scheduled_for<?
                                          THEN CAST(? AS date) ELSE scheduled_for END turn_day
                              FROM chore_assignments WHERE id=?
                              """,
                              (rs, row) -> {
                                if ("CALENDAR".equals(rs.getString("kind_snapshot"))) {
                                  calendarDays.put(
                                      id, rs.getObject("scheduled_for", LocalDate.class));
                                }
                                return new Turn(
                                    rs.getObject("schedule_id", UUID.class),
                                    rs.getString("title_snapshot"),
                                    rs.getObject("turn_day", LocalDate.class),
                                    id);
                              },
                              today,
                              today,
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
              List.of(userId),
              null,
              turnRefs(turns, turn -> calendarDays.get(turn.occurrenceId()), awayUserId));
        });
  }

  static String coveringMessage(List<Turn> turns, String awayName, LocalDate today) {
    String what =
        turns.size() == 1
            ? turns.getFirst().title() + " " + onDay(turns.getFirst().day(), today)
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

  /** "today", "tomorrow", else "on Thursday" (or "on Thursday, Dec 24"). */
  static String onDay(LocalDate day, LocalDate today) {
    String when = longDay(day, today);
    return "today".equals(when) || "tomorrow".equals(when) ? when : "on " + when;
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
    publish(type, householdId, category, variables, recipients, null, null);
  }

  private void publish(
      String type,
      UUID householdId,
      String category,
      Map<String, String> variables,
      List<UUID> recipients,
      UUID subjectUserId) {
    publish(type, householdId, category, variables, recipients, subjectUserId, null);
  }

  /**
   * The household stays the reference (the scheduler finds the household from it); {@code
   * subjectUserId} is who the notice is about and {@code choreRefs} the chores it names.
   */
  private void publish(
      String type,
      UUID householdId,
      String category,
      Map<String, String> variables,
      List<UUID> recipients,
      UUID subjectUserId,
      String choreRefs) {
    if (recipients.isEmpty()) {
      return;
    }
    events.publish(
        new NotificationEvent(
            type, null, householdId, "HOUSEHOLD", householdId, category, variables, recipients),
        subjectUserId,
        choreRefs);
  }

  /**
   * As {@link #choreRefs}, one entry per turn with its occurrence, the day it must still be on
   * ({@code dayOf}, null for none) and, for coverage, who is away ({@code awayFrom}): a held push
   * is also dropped once that turn isn't the recipient's any more (given back, reassigned, moved,
   * done or cancelled) or is covered for someone else.
   */
  private String turnRefs(
      List<Turn> turns, java.util.function.Function<Turn, LocalDate> dayOf, UUID awayFrom) {
    if (turns.isEmpty()) {
      return null;
    }
    Map<UUID, Object[]> chores = new java.util.HashMap<>();
    jdbc.query(
        """
        SELECT s.id schedule_id, c.id chore_id, c.version FROM chore_schedules s
        JOIN chores c ON c.id=s.chore_id
        WHERE s.id IN (SELECT unnest(CAST(? AS uuid[])))
        """,
        rs -> {
          chores.put(
              rs.getObject("schedule_id", UUID.class),
              new Object[] {rs.getObject("chore_id", UUID.class), rs.getLong("version")});
        },
        turns.stream()
            .map(Turn::scheduleId)
            .filter(java.util.Objects::nonNull)
            .map(UUID::toString)
            .distinct()
            .collect(java.util.stream.Collectors.joining(",", "{", "}")));
    List<String> refs = new ArrayList<>();
    for (Turn turn : turns) {
      Object[] chore = chores.get(turn.scheduleId());
      if (chore == null || turn.occurrenceId() == null) {
        continue;
      }
      LocalDate day = dayOf.apply(turn);
      refs.add(
          "{\"choreId\": \""
              + chore[0]
              + "\", \"version\": "
              + chore[1]
              + ", \"occurrenceId\": \""
              + turn.occurrenceId()
              + "\""
              + (day == null ? "" : ", \"day\": \"" + day + "\"")
              + (awayFrom == null ? "" : ", \"awayFrom\": \"" + awayFrom + "\"")
              + "}");
    }
    return refs.isEmpty() ? null : "[" + String.join(", ", refs) + "]";
  }

  /**
   * The chores of these schedules at their current edit version, as stored on the event: {@code
   * [{"choreId": "...", "version": n}]}. A push held for quiet hours is dropped if any of them was
   * paused, archived or edited before it goes (QuietHoursRelease).
   */
  private String choreRefs(Collection<UUID> scheduleIds) {
    List<UUID> ids = scheduleIds.stream().filter(java.util.Objects::nonNull).distinct().toList();
    if (ids.isEmpty()) {
      return null;
    }
    return jdbc.queryForObject(
        """
        SELECT jsonb_agg(jsonb_build_object('choreId', c.id, 'version', c.version) ORDER BY c.id)
               ::text
        FROM chores c
        WHERE c.id IN (
            SELECT s.chore_id FROM chore_schedules s
            WHERE s.id IN (SELECT unnest(CAST(? AS uuid[]))))
        """,
        String.class,
        ids.stream()
            .map(UUID::toString)
            .collect(java.util.stream.Collectors.joining(",", "{", "}")));
  }
}
