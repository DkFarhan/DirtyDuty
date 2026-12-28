package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.activity.ActivityDetails;
import com.dirtyduty.app.activity.ActivityEntity;
import com.dirtyduty.app.activity.ActivityRecorder;
import com.dirtyduty.app.activity.ActivityRetention;
import com.dirtyduty.app.activity.ActivityType;
import com.dirtyduty.app.dto.board.BoardListItemRequest;
import com.dirtyduty.app.dto.board.BoardListRequest;
import com.dirtyduty.app.dto.board.BoardPostRequest;
import com.dirtyduty.app.dto.chore.ChoreCategoryRequest;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreRequestCreate;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.household.AwayPeriodRequest;
import com.dirtyduty.app.dto.household.CreateHouseholdRequest;
import com.dirtyduty.app.dto.household.HouseholdSettingsRequest;
import com.dirtyduty.app.dto.household.LeaveHouseholdRequest;
import com.dirtyduty.app.dto.household.WallOfShameRequest;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.HouseholdRole;
import com.dirtyduty.app.entity.enums.ScheduleKind;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.notification.WebPushClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** What the household's activity records, through the real services on real PostgreSQL. */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class ActivityIntegrationTest {
  private static final ObjectMapper JSON = new ObjectMapper();
  private static final String ICON = "kitchen";

  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transactions;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private HouseholdService households;
  @Autowired private HouseholdSettingsService settings;
  @Autowired private HouseholdInviteLinkService links;
  @Autowired private ChoreService chores;
  @Autowired private OccurrenceService occurrences;
  @Autowired private ChoreRequestService requests;
  @Autowired private AwayModeService awayMode;
  @Autowired private BoardPostService posts;
  @Autowired private BoardListService lists;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private final LocalDate today = LocalDate.now(ZoneOffset.UTC);
  private UUID household;
  private UUID owner;
  private UUID ana;
  private UUID ben;

  private record Event(
      String type,
      UUID actor,
      String entityType,
      UUID entityId,
      UUID correlation,
      OffsetDateTime at,
      JsonNode details) {
    JsonNode change(String field) {
      return details.path("changes").path(field);
    }
  }

  @BeforeEach
  void setUp() {
    // Noon, so a run that crosses midnight keeps one "today".
    useClock(Clock.fixed(today.atTime(12, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    owner = user("Olive");
    ana = user("Anabel");
    ben = user("Benedict");
    household =
        households
            .createHousehold(new CreateHouseholdRequest("Birch Lane", "UTC", null), auth(owner))
            .id();
    member(ana);
    member(ben);
  }

  @AfterEach
  void cleanUp() {
    useClock(null);
    transactions.executeWithoutResult(
        status -> {
          for (String table :
              List.of(
                  "activity_events",
                  "chore_requests",
                  "member_away_periods",
                  "board_list_items",
                  "board_lists",
                  "board_posts",
                  "board_post_series",
                  "chore_completions",
                  "chore_assignment_assignees",
                  "chore_assignments")) {
            jdbc.update("DELETE FROM " + table + " WHERE household_id=?", household);
          }
          String users = "(SELECT user_id FROM household_memberships WHERE household_id=?)";
          for (String table :
              List.of("notification_push_delivery_targets", "notification_deliveries")) {
            jdbc.update(
                "DELETE FROM "
                    + table
                    + " WHERE notification_id IN (SELECT id FROM notifications"
                    + " WHERE recipient_user_id IN "
                    + users
                    + ")",
                household);
          }
          jdbc.update("DELETE FROM notifications WHERE recipient_user_id IN " + users, household);
          jdbc.update("DELETE FROM notification_events WHERE household_id=?", household);
          jdbc.update(
              "DELETE FROM recurring_chore_assignment_announcements WHERE schedule_id IN"
                  + " (SELECT id FROM chore_schedules WHERE household_id=?)",
              household);
          for (String table :
              List.of("chore_schedules", "chores", "chore_categories", "household_memberships")) {
            jdbc.update("DELETE FROM " + table + " WHERE household_id=?", household);
          }
          jdbc.update("DELETE FROM households WHERE id=?", household);
          for (UUID id : userIds) {
            jdbc.update("DELETE FROM notification_preferences WHERE user_id=?", id);
            jdbc.update("DELETE FROM users WHERE id=?", id);
          }
        });
  }

  // ---- One per category -------------------------------------------------------------------------

  @Test
  void done() {
    UUID chore = daily("Bins", ana);
    UUID turn = turnOn(chore, today.plusDays(1));

    occurrences.complete(household, turn, auth(ana));
    occurrences.complete(household, turn, auth(ana));

    Event done = only(ActivityType.CHORE_COMPLETED);
    assertThat(done.actor()).isEqualTo(ana);
    assertThat(done.entityType()).isEqualTo("CHORE");
    assertThat(done.entityId()).isEqualTo(chore);
    assertThat(done.details().path("v").asInt()).isEqualTo(1);
    assertThat(done.details().path("title").asText()).isEqualTo("Bins");
    assertThat(done.details().path("occurrenceId").asText()).isEqualTo(turn.toString());
    assertThat(ids(done.details().path("assignees"))).containsExactly(ana);
    assertThat(ids(done.details().path("creditedTo"))).containsExactly(ana);
    assertThat(done.details().path("onTime").asBoolean()).isTrue();
    assertThat(done.details().path("dueAt").asText()).isEqualTo(today.plusDays(1) + "T20:00:00Z");
    assertThat(
            jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM activity_events e JOIN chore_completions c
                  ON e.event_key='CHORE_COMPLETED:' || c.id AND e.occurred_at=c.completed_at
                WHERE c.assignment_id=?
                """,
                Integer.class,
                turn))
        .isEqualTo(1);

    occurrences.uncomplete(household, turn, auth(ana));
    occurrences.uncomplete(household, turn, auth(ana));
    assertThat(only(ActivityType.CHORE_UNDONE).actor()).isEqualTo(ana);
  }

  @Test
  void aHelperIsNeverLateButTheDeadlineIsKept() {
    OffsetDateTime due = today.minusDays(2).atTime(20, 0).atOffset(ZoneOffset.UTC);
    UUID helped = openTurn(whenNeeded("Descale kettle", ana, ben));
    UUID onTurn = people(helped).getFirst();
    UUID helper = onTurn.equals(ana) ? ben : ana;
    UUID bins = daily("Bins", ana);
    UUID late = turnOn(bins, today);
    jdbc.update("UPDATE chore_assignments SET due_at=? WHERE id IN (?, ?)", due, helped, late);

    occurrences.complete(household, helped, auth(helper));
    Event done = only(ActivityType.CHORE_COMPLETED);
    assertThat(done.actor()).isEqualTo(helper);
    assertThat(ids(done.details().path("assignees"))).containsExactly(onTurn);
    assertThat(done.details().path("onTime").asBoolean()).isTrue();
    assertThat(done.details().path("dueAt").asText()).isEqualTo(today.minusDays(2) + "T20:00:00Z");

    occurrences.complete(household, late, auth(ana));
    assertThat(events(ActivityType.CHORE_COMPLETED))
        .filteredOn(event -> event.entityId().equals(bins))
        .singleElement()
        .satisfies(event -> assertThat(event.details().path("onTime").asBoolean()).isFalse());
  }

  @Test
  void schedule() {
    UUID chore = chore("Bins", weekly(), today.plusDays(1), ana);
    UUID turn = turnOn(chore, today.plusDays(1));
    LocalDate later = today.plusDays(3);

    occurrences.move(household, turn, later, LocalTime.of(9, 0), auth(owner));
    occurrences.move(household, turn, later, LocalTime.of(9, 0), auth(owner));
    Event moved = only(ActivityType.TURN_MOVED);
    assertThat(moved.actor()).isEqualTo(owner);
    assertChange(moved, "day", today.plusDays(1).toString(), later.toString());
    assertChange(moved, "dueAt", today.plusDays(1) + "T20:00:00Z", later + "T09:00:00Z");

    occurrences.skip(household, turn, auth(owner));
    occurrences.unskip(household, turn, auth(owner));
    assertThat(only(ActivityType.TURN_SKIPPED).entityId()).isEqualTo(chore);
    assertThat(only(ActivityType.TURN_UNSKIPPED).entityId()).isEqualTo(chore);

    UUID open = openTurn(whenNeeded("Descale kettle", ana));
    LocalDate backstop = today.plusDays(2);
    jdbc.update(
        "UPDATE chore_assignments SET scheduled_for=?, due_at=? WHERE id=?",
        backstop,
        backstop.atTime(20, 0).atOffset(ZoneOffset.UTC),
        open);
    occurrences.flag(household, open, auth(ben));
    Event needed = only(ActivityType.CHORE_NEEDS_DOING);
    assertThat(needed.actor()).isEqualTo(ben);
    assertChange(needed, "day", backstop.toString(), today.toString());
    assertChange(needed, "dueAt", backstop + "T20:00:00Z", today.plusDays(1) + "T12:00:00Z");

    away(ben, today.plusDays(5), today.plusDays(6));
    awayMode.update(
        household,
        ben,
        new AwayPeriodRequest(today.plusDays(5), today.plusDays(8), false, null),
        auth(ben));
    Event changed = only(ActivityType.AWAY_CHANGED);
    assertThat(changed.details().path("userId").asText()).isEqualTo(ben.toString());
    assertChange(changed, "endsOn", today.plusDays(6).toString(), today.plusDays(8).toString());
    assertThat(changed.change("startsOn").isMissingNode()).isTrue();
    // Said even though it stayed off, but not as a change.
    assertThat(changed.details().path("untilBack").isBoolean()).isTrue();
    assertThat(changed.details().path("untilBack").asBoolean()).isFalse();
    assertThat(changed.change("untilBack").isMissingNode()).isTrue();
    awayMode.endNow(household, ben, auth(ben));
    assertThat(events(ActivityType.AWAY_SET)).hasSize(1);
    assertThat(events(ActivityType.AWAY_CANCELLED).size() + events(ActivityType.AWAY_ENDED).size())
        .isEqualTo(1);
  }

  @Test
  void who() {
    UUID chore = daily("Bins", ana);
    UUID turn = turnOn(chore, today.plusDays(1));

    occurrences.reassign(household, turn, List.of(ben), auth(owner));
    occurrences.reassign(household, turn, List.of(ben), auth(owner));
    Event reassigned = only(ActivityType.TURN_REASSIGNED);
    assertThat(reassigned.actor()).isEqualTo(owner);
    assertThat(ids(reassigned.change("people").path("from"))).containsExactly(ana);
    assertThat(ids(reassigned.change("people").path("to"))).containsExactly(ben);

    UUID accepted = handOff(ben, turn, ana);
    requests.accept(household, accepted, auth(ana));
    Event sent = only(ActivityType.REQUEST_SENT);
    assertThat(sent.actor()).isEqualTo(ben);
    assertThat(sent.details().path("asked").asText()).isEqualTo(ana.toString());
    // The hand-over it caused is part of the same action.
    Event handedOver = events(ActivityType.TURN_REASSIGNED).getLast();
    assertThat(ids(handedOver.change("people").path("to"))).containsExactly(ana);
    assertThat(handedOver.correlation())
        .isEqualTo(only(ActivityType.REQUEST_ACCEPTED).correlation());

    UUID next = turnOn(chore, today.plusDays(2));
    requests.decline(household, handOff(ana, next, ben), auth(ben));
    assertThat(only(ActivityType.REQUEST_DECLINED).actor()).isEqualTo(ben);
    UUID another = turnOn(chore, today.plusDays(3));
    requests.cancel(household, handOff(ana, another, ben), auth(ana));
    assertThat(only(ActivityType.REQUEST_CANCELLED).actor()).isEqualTo(ana);
  }

  @Test
  void aRequestThatRunsOutIsRecordedOnceHoweverOftenMaintenanceRuns() {
    LocalDate day = today.plusDays(1);
    UUID chore = daily("Bins", ana);
    UUID request = handOff(ana, turnOn(chore, day), ben);
    requests.maintain();
    assertThat(events(ActivityType.REQUEST_CLOSED)).isEmpty();

    requests.useClock(Clock.fixed(day.atTime(20, 1).toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    requests.maintain();
    assertClosed(only(ActivityType.REQUEST_CLOSED), chore, request, "EXPIRED");
    requests.maintain();
    only(ActivityType.REQUEST_CLOSED);
  }

  @Test
  void aRequestWhoseTurnChangedIsRecordedWithTheActionThatChangedIt() {
    UUID chore = daily("Bins", ana);
    UUID turn = turnOn(chore, today.plusDays(1));
    UUID request = handOff(ana, turn, ben);

    occurrences.complete(household, turn, auth(ana));

    Event closed = only(ActivityType.REQUEST_CLOSED);
    assertClosed(closed, chore, request, "TURN_CHANGED");
    assertThat(closed.correlation()).isEqualTo(only(ActivityType.CHORE_COMPLETED).correlation());
  }

  @Test
  void acceptingARequestWhoseTurnChangedFailsButKeepsTheCloseAndItsEvent() {
    UUID chore = daily("Bins", ana);
    UUID turn = turnOn(chore, today.plusDays(1));
    UUID request = handOff(ana, turn, ben);
    // Changed without the usual close, so accept is what finds out.
    jdbc.update("UPDATE chore_assignments SET due_at=due_at + INTERVAL '1 hour' WHERE id=?", turn);

    for (int repeat = 0; repeat < 2; repeat++) {
      assertThatThrownBy(() -> requests.accept(household, request, auth(ben)))
          .isInstanceOf(DuplicateResourceException.class);
    }

    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM chore_requests WHERE id=?", String.class, request))
        .isEqualTo("EXPIRED");
    assertClosed(only(ActivityType.REQUEST_CLOSED), chore, request, "TURN_CHANGED");
    assertThat(events(ActivityType.REQUEST_ACCEPTED)).isEmpty();
  }

  @Test
  void choreSetup() {
    UUID chore = daily("Bins", ana);
    Event created = only(ActivityType.CHORE_CREATED);
    assertThat(created.actor()).isEqualTo(owner);
    assertThat(created.change("repeat").path("to").asText()).isEqualTo("FREQ=DAILY");
    assertThat(created.change("startsOn").path("to").asText()).isEqualTo(today.toString());

    chores.updateChore(household, chore, choreRequest("Bins", "Same", ana), auth(owner));
    Event notes = only(ActivityType.CHORE_EDITED);
    // Only that the notes changed, never what they say.
    assertThat(notes.details().path("changed").toString()).isEqualTo("[\"notes\"]");
    assertThat(notes.details().toString()).doesNotContain("Same");
    chores.updateChore(household, chore, choreRequest("Bins", "Same", ana), auth(owner));
    assertThat(events(ActivityType.CHORE_EDITED)).hasSize(1);

    chores.updateChore(household, chore, choreRequest("Recycling", "Same", ben), auth(owner));
    Event edited = events(ActivityType.CHORE_EDITED).getLast();
    assertThat(edited.details().path("changes").size()).isEqualTo(2);
    assertChange(edited, "title", "Bins", "Recycling");
    assertThat(ids(edited.change("people").path("from"))).containsExactly(ana);
    assertThat(ids(edited.change("people").path("to"))).containsExactly(ben);

    chores.pauseChore(household, chore, auth(owner));
    chores.pauseChore(household, chore, auth(owner));
    only(ActivityType.CHORE_PAUSED);
    chores.activateChore(household, chore, auth(owner));
    chores.activateChore(household, chore, auth(owner));
    only(ActivityType.CHORE_ACTIVATED);
    chores.archiveChore(household, chore, auth(owner));
    chores.archiveChore(household, chore, auth(owner));
    only(ActivityType.CHORE_ARCHIVED);

    UUID category =
        chores
            .createCategory(household, new ChoreCategoryRequest("Garden", ICON), auth(owner))
            .id();
    chores.updateCategory(
        household, category, new ChoreCategoryRequest("Outside", ICON), auth(owner));
    chores.deleteCategory(household, category, auth(owner));
    only(ActivityType.CATEGORY_CREATED);
    assertChange(only(ActivityType.CATEGORY_EDITED), "title", "Garden", "Outside");
    assertThat(only(ActivityType.CATEGORY_DELETED).details().path("title").asText())
        .isEqualTo("Outside");
  }

  @Test
  void board() {
    UUID problem = posts.create(household, post("PROBLEM", "Tap drips"), auth(ana)).id();
    posts.update(household, problem, post("PROBLEM", "Tap leaks"), auth(ana));
    posts.update(household, problem, post("PROBLEM", "Tap leaks"), auth(ana));
    assertChange(only(ActivityType.POST_EDITED), "title", "Tap drips", "Tap leaks");
    posts.release(household, problem, auth(ben));
    posts.handle(household, problem, auth(ben));
    posts.handle(household, problem, auth(ben));
    assertThat(only(ActivityType.POST_HANDLED).change("handler").path("to").asText())
        .isEqualTo(ben.toString());
    posts.release(household, problem, auth(ben));
    only(ActivityType.POST_RELEASED);
    posts.fix(household, problem, auth(ben));
    only(ActivityType.POST_FIXED);
    posts.delete(household, problem, null, auth(ana));
    assertThat(only(ActivityType.POST_DELETED).details().path("title").asText())
        .isEqualTo("Tap leaks");

    UUID event = posts.create(household, repeating(null), auth(ana)).id();
    posts.update(household, event, repeating(today.plusDays(60)), auth(ana));
    Event untilThen = events(ActivityType.POST_EDITED).getLast();
    assertThat(untilThen.details().path("changes").size()).isEqualTo(1);
    assertThat(untilThen.change("endsOn").path("to").asText())
        .isEqualTo(today.plusDays(60).toString());

    UUID list = lists.createList(household, new BoardListRequest("Party"), auth(ana)).id();
    lists.renameList(household, list, new BoardListRequest("Picnic"), auth(ana));
    assertChange(only(ActivityType.LIST_RENAMED), "title", "Party", "Picnic");
    UUID item =
        lists
            .addItem(household, list, new BoardListItemRequest("Milk", null), auth(ana))
            .item()
            .id();
    lists.addItem(household, list, new BoardListItemRequest("Milk", null), auth(ana));
    assertThat(only(ActivityType.ITEM_ADDED).details().path("listTitle").asText())
        .isEqualTo("Picnic");
    lists.updateItem(household, item, new BoardListItemRequest("Oat milk", null), auth(ana));
    assertChange(only(ActivityType.ITEM_EDITED), "title", "Milk", "Oat milk");
    for (int repeat = 0; repeat < 2; repeat++) {
      lists.claim(household, item, auth(ben));
    }
    for (int repeat = 0; repeat < 2; repeat++) {
      lists.release(household, item, auth(ben));
    }
    lists.neededToday(household, item, true, auth(ana));
    lists.neededToday(household, item, true, auth(ana));
    assertThat(only(ActivityType.ITEM_NEEDED_TODAY).change("neededToday").path("to").asBoolean())
        .isTrue();
    for (int repeat = 0; repeat < 2; repeat++) {
      lists.buy(household, item, auth(ben));
    }
    for (int repeat = 0; repeat < 2; repeat++) {
      lists.unbuy(household, item, auth(ben));
    }
    lists.deleteItem(household, item, auth(ana));
    lists.archiveList(household, list, auth(ana));
    for (ActivityType once :
        List.of(
            ActivityType.LIST_CREATED,
            ActivityType.ITEM_CLAIMED,
            ActivityType.ITEM_RELEASED,
            ActivityType.ITEM_BOUGHT,
            ActivityType.ITEM_UNBOUGHT,
            ActivityType.ITEM_REMOVED,
            ActivityType.LIST_ARCHIVED)) {
      only(once);
    }
  }

  @Test
  void household() {
    assertThat(only(ActivityType.HOUSEHOLD_CREATED).actor()).isEqualTo(owner);

    settings.update(
        household, new HouseholdSettingsRequest("Cedar Court", "Ours", "UTC"), auth(owner));
    settings.update(
        household, new HouseholdSettingsRequest("Cedar Court", "Ours", "UTC"), auth(owner));
    Event renamed = only(ActivityType.HOUSEHOLD_SETTINGS_CHANGED);
    assertChange(renamed, "name", "Birch Lane", "Cedar Court");
    assertThat(renamed.details().path("changed").toString()).isEqualTo("[\"description\"]");
    boolean shame =
        jdbc.queryForObject(
            "SELECT wall_of_shame_enabled FROM households WHERE id=?", Boolean.class, household);
    settings.updateWallOfShame(household, new WallOfShameRequest(!shame), auth(owner));
    assertThat(
            events(ActivityType.HOUSEHOLD_SETTINGS_CHANGED)
                .getLast()
                .change("wallOfShame")
                .path("from")
                .asBoolean())
        .isEqualTo(shame);

    households.updateMemberRole(household, ana, HouseholdRole.ADMIN, auth(owner));
    households.updateMemberRole(household, ana, HouseholdRole.ADMIN, auth(owner));
    assertChange(only(ActivityType.MEMBER_PROMOTED), "role", "MEMBER", "ADMIN");

    UUID cleo = user("Cleo");
    String token = links.resetLink(household, auth(owner)).token();
    assertThat(only(ActivityType.INVITE_LINK_RESET).details().toString()).isEqualTo("{\"v\":1}");
    links.join(token, auth(cleo));
    links.join(token, auth(cleo));
    assertThat(only(ActivityType.MEMBER_JOINED).actor()).isEqualTo(cleo);
    settings.leave(household, new LeaveHouseholdRequest(null), auth(cleo));
    assertThat(only(ActivityType.MEMBER_LEFT).actor()).isEqualTo(cleo);
    links.join(token, auth(cleo));
    only(ActivityType.MEMBER_REJOINED);

    households.removeMember(household, ben, auth(owner));
    assertThat(only(ActivityType.MEMBER_REMOVED).details().path("userId").asText())
        .isEqualTo(ben.toString());
    // An owner leaving hands it over and leaves: two events, one action.
    settings.leave(household, new LeaveHouseholdRequest(ana), auth(owner));
    Event transferred = only(ActivityType.OWNERSHIP_TRANSFERRED);
    assertChange(transferred, "owner", owner.toString(), ana.toString());
    assertThat(events(ActivityType.MEMBER_LEFT).getLast().correlation())
        .isEqualTo(transferred.correlation());
  }

  // ---- The rules for every event ----------------------------------------------------------------

  @Test
  void aRolledBackActionLeavesNoEvent() {
    UUID turn = turnOn(daily("Bins", ana), today.plusDays(1));
    transactions.executeWithoutResult(
        status -> {
          occurrences.complete(household, turn, auth(ana));
          assertThat(events(ActivityType.CHORE_COMPLETED)).hasSize(1);
          status.setRollbackOnly();
        });
    assertThat(events(ActivityType.CHORE_COMPLETED)).isEmpty();
  }

  @Test
  void aBulkActionSharesOneCorrelationIdAndSeparateActionsDont() {
    chores.createChores(
        household,
        List.of(choreRequest("Bins", null, ana), choreRequest("Dishes", null, ben)),
        auth(owner));
    daily("Plants", ana);

    List<Event> created = events(ActivityType.CHORE_CREATED);
    assertThat(created).hasSize(3);
    assertThat(created.get(0).correlation())
        .isNotNull()
        .isEqualTo(created.get(1).correlation())
        .isNotEqualTo(created.get(2).correlation());
  }

  @Test
  void whatAPersonsActionCausedIsAutomaticAndSharesItsCorrelationId() {
    UUID rota = rota("Dishes", ana, ben);
    daily("Plants", ana);

    away(ana, today, today.plusDays(3));

    Event set = only(ActivityType.AWAY_SET);
    assertThat(set.actor()).isEqualTo(ana);
    Event covered = only(ActivityType.TURN_REASSIGNED);
    assertThat(covered.actor()).isNull();
    assertThat(covered.correlation()).isEqualTo(set.correlation());
    assertThat(covered.entityId()).isEqualTo(rota);
    assertThat(covered.details().path("reason").asText()).isEqualTo("AWAY");
    assertThat(covered.details().path("coveredFor").asText()).isEqualTo(ana.toString());
    assertThat(ids(covered.change("people").path("to"))).containsExactly(ben);
    // Ana's own chore waits: four days, one event.
    Event paused = only(ActivityType.TURN_SKIPPED);
    assertThat(paused.actor()).isNull();
    assertThat(paused.details().path("turns").asInt()).isEqualTo(4);
  }

  @Test
  void anAwayPeriodThatRunsOutAndAnExitAreRecordedAsAutomatic() {
    away(ana, today, today.plusDays(1));
    awayMode.useClock(
        Clock.fixed(today.plusDays(2).atTime(10, 0).toInstant(ZoneOffset.UTC), ZoneOffset.UTC));
    awayMode.maintain(household);
    awayMode.maintain(household);
    assertThat(only(ActivityType.AWAY_ENDED).actor()).isNull();
    awayMode.useClock(null);

    UUID chore = daily("Plants", ben);
    households.removeMember(household, ben, auth(owner));
    Event paused = only(ActivityType.CHORE_PAUSED);
    assertThat(paused.actor()).isNull();
    assertThat(paused.entityId()).isEqualTo(chore);
    assertThat(paused.details().path("reason").asText()).isEqualTo("MEMBER_LEFT");
    assertThat(paused.correlation()).isEqualTo(only(ActivityType.MEMBER_REMOVED).correlation());
  }

  @Test
  void routineGenerationRecordsNothing() {
    rota("Dishes", ana, ben);
    int before = all().size();
    jdbc.update(
        "DELETE FROM chore_assignments WHERE household_id=? AND scheduled_for>?",
        household,
        today.plusDays(2));
    occurrences.generateHousehold(household);
    assertThat(all()).hasSize(before);
  }

  @Test
  void detailsHoldNoNamesEmailsWritingOrInviteTokens() {
    String writing = "private-" + UUID.randomUUID();
    String token = links.resetLink(household, auth(owner)).token();
    UUID cleo = user("Cleo");
    links.join(token, auth(cleo));
    UUID turn = turnOn(daily("Bins", ana), today.plusDays(1));
    requests.accept(household, handOff(ana, turn, ben), auth(ben));
    occurrences.complete(household, turn, auth(ben));
    chores.createChore(household, choreRequest("Dishes", writing, ana), auth(owner));
    UUID post = posts.create(household, post("PROBLEM", "Tap drips"), auth(ana)).id();
    posts.update(
        household,
        post,
        new BoardPostRequest(
            "PROBLEM", "Tap drips", writing, null, null, null, false, "NONE", null),
        auth(ana));
    UUID list = lists.createList(household, new BoardListRequest("Party"), auth(ana)).id();
    lists.addItem(household, list, new BoardListItemRequest("Milk", writing), auth(ana));
    // The Board's away notice has the person's name in its title.
    awayMode.set(
        household,
        ana,
        new AwayPeriodRequest(today.plusDays(1), today.plusDays(2), false, true),
        auth(ana));
    UUID notice =
        jdbc.queryForObject(
            "SELECT board_post_id FROM member_away_periods WHERE user_id=?", UUID.class, ana);
    posts.delete(household, notice, null, auth(owner));
    households.removeMember(household, cleo, auth(owner));

    assertThat(only(ActivityType.POST_DELETED).details().path("awayNotice").asBoolean()).isTrue();
    String everything =
        jdbc
            .queryForList(
                "SELECT metadata::text || ' ' || event_key FROM activity_events WHERE household_id=?",
                String.class,
                household)
            .stream()
            .collect(Collectors.joining("\n"));
    assertThat(everything)
        .doesNotContain("Olive", "Anabel", "Benedict", "Cleo", "@", writing, token);
  }

  @Test
  void retentionDeletesOnlyEventsOlderThanTwelveMonths() {
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    UUID kept = eventAt(now.minusMonths(11));
    UUID deleted = eventAt(now.minusMonths(13));

    new ActivityRetention(jdbc, transactionManager, Clock.systemUTC(), true).run();

    Set<UUID> left =
        Set.copyOf(
            jdbc.queryForList(
                "SELECT id FROM activity_events WHERE household_id=?", UUID.class, household));
    assertThat(left).contains(kept).doesNotContain(deleted);
  }

  @Test
  void theRecorderNeedsTheActionsTransaction(@Autowired ActivityRecorder recorder) {
    assertThatThrownBy(
            () ->
                recorder.record(
                    household,
                    owner,
                    ActivityType.INVITE_LINK_RESET,
                    ActivityEntity.HOUSEHOLD,
                    household,
                    ActivityDetails.none()))
        .isInstanceOf(org.springframework.transaction.IllegalTransactionStateException.class);
  }

  // ---- Helpers ----------------------------------------------------------------------------------

  private void useClock(Clock clock) {
    occurrences.useClock(clock);
    awayMode.useClock(clock);
    requests.useClock(clock);
    posts.useClock(clock);
    lists.useClock(clock);
  }

  private Event only(ActivityType type) {
    List<Event> found = events(type);
    assertThat(found).as(type.name()).hasSize(1);
    return found.getFirst();
  }

  private List<Event> events(ActivityType type) {
    return all().stream().filter(event -> event.type().equals(type.name())).toList();
  }

  private List<Event> all() {
    return jdbc.query(
        """
        SELECT event_type, actor_user_id, entity_type, entity_id, correlation_id, occurred_at,
               metadata::text
        FROM activity_events WHERE household_id=? ORDER BY occurred_at, id
        """,
        (rs, row) ->
            new Event(
                rs.getString(1),
                rs.getObject(2, UUID.class),
                rs.getString(3),
                rs.getObject(4, UUID.class),
                rs.getObject(5, UUID.class),
                rs.getObject(6, OffsetDateTime.class),
                read(rs.getString(7))),
        household);
  }

  private static JsonNode read(String json) {
    try {
      return JSON.readTree(json);
    } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
      throw new IllegalStateException(exception);
    }
  }

  private void assertClosed(Event event, UUID chore, UUID request, String reason) {
    assertThat(event.actor()).isNull();
    assertThat(event.entityId()).isEqualTo(chore);
    assertThat(event.details().path("requestId").asText()).isEqualTo(request.toString());
    assertThat(event.details().path("requestedBy").asText()).isEqualTo(ana.toString());
    assertThat(event.details().path("asked").asText()).isEqualTo(ben.toString());
    assertThat(event.details().path("reason").asText()).isEqualTo(reason);
  }

  private static void assertChange(Event event, String field, String from, String to) {
    assertThat(event.change(field).path("from").asText()).isEqualTo(from);
    assertThat(event.change(field).path("to").asText()).isEqualTo(to);
  }

  private static List<UUID> ids(JsonNode array) {
    List<UUID> ids = new ArrayList<>();
    array.forEach(node -> ids.add(UUID.fromString(node.asText())));
    return ids;
  }

  private UUID eventAt(OffsetDateTime at) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO activity_events
            (id, household_id, event_type, entity_type, entity_id, event_key, occurred_at)
        VALUES (?, ?, 'MEMBER_LEFT', 'HOUSEHOLD_MEMBERSHIP', ?, ?, ?)
        """,
        id,
        household,
        owner,
        "MEMBER_LEFT:" + id,
        at);
    return id;
  }

  private UUID handOff(UUID from, UUID turn, UUID to) {
    return requests
        .create(household, new ChoreRequestCreate("HANDOFF", turn, to, null), auth(from))
        .id();
  }

  private void away(UUID person, LocalDate from, LocalDate until) {
    awayMode.set(household, person, new AwayPeriodRequest(from, until, false, false), auth(person));
  }

  private static BoardPostRequest post(String type, String title) {
    return new BoardPostRequest(type, title, null, null, null, null, false, "NONE", null);
  }

  private BoardPostRequest repeating(LocalDate endsOn) {
    return new BoardPostRequest(
        "EVENT",
        "Film night",
        null,
        today.plusDays(1),
        null,
        null,
        false,
        "NONE",
        null,
        false,
        weekly(),
        endsOn,
        "ALL_FUTURE");
  }

  private UUID daily(String title, UUID person) {
    return chores.createChore(household, choreRequest(title, null, person), auth(owner)).id();
  }

  private ChoreRequest choreRequest(String title, String notes, UUID person) {
    return new ChoreRequest(
        title,
        notes,
        null,
        null,
        null,
        null,
        false,
        new ChoreScheduleRequest(
            "FREQ=DAILY",
            null,
            today,
            null,
            LocalTime.of(20, 0),
            AssignmentStrategy.FIXED,
            person,
            List.of(person),
            1));
  }

  private UUID rota(String title, UUID... people) {
    return chores
        .createChore(
            household,
            new ChoreRequest(
                title,
                null,
                null,
                null,
                null,
                null,
                false,
                new ChoreScheduleRequest(
                    "FREQ=DAILY",
                    null,
                    today,
                    null,
                    LocalTime.of(20, 0),
                    AssignmentStrategy.ROUND_ROBIN,
                    null,
                    List.of(people),
                    1)),
            auth(owner))
        .id();
  }

  private UUID whenNeeded(String title, UUID... people) {
    return chores
        .createChore(
            household,
            new ChoreRequest(
                title,
                null,
                null,
                null,
                null,
                null,
                false,
                new ChoreScheduleRequest(
                    null,
                    null,
                    null,
                    null,
                    null,
                    AssignmentStrategy.ROUND_ROBIN,
                    null,
                    List.of(people),
                    1,
                    ScheduleKind.AS_NEEDED,
                    null,
                    null,
                    true,
                    2)),
            auth(owner))
        .id();
  }

  /** Every week on tomorrow's weekday. */
  private String weekly() {
    return "FREQ=WEEKLY;BYDAY=" + today.plusDays(1).getDayOfWeek().name().substring(0, 2);
  }

  private UUID chore(String title, String rule, LocalDate from, UUID person) {
    ChoreScheduleRequest schedule =
        new ChoreScheduleRequest(
            rule,
            null,
            from,
            null,
            LocalTime.of(20, 0),
            AssignmentStrategy.FIXED,
            person,
            List.of(person),
            1);
    return chores
        .createChore(
            household,
            new ChoreRequest(title, null, null, null, null, null, false, schedule),
            auth(owner))
        .id();
  }

  private UUID openTurn(UUID chore) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=? AND status='PENDING'",
        UUID.class,
        chore);
  }

  private List<UUID> people(UUID turn) {
    return jdbc.queryForList(
        "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=?", UUID.class, turn);
  }

  private UUID turnOn(UUID chore, LocalDate day) {
    return jdbc.queryForObject(
        "SELECT id FROM chore_assignments WHERE chore_id=? AND planned_for=?",
        UUID.class,
        chore,
        day);
  }

  private UUID user(String name) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        """
        INSERT INTO users (id, email, password_hash, display_name, email_verified_at)
        VALUES (?, ?, 'test-hash', ?, NOW())
        """,
        id,
        "activity-" + id + "@example.test",
        name);
    return id;
  }

  private void member(UUID user) {
    jdbc.update(
        """
        INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
        VALUES (?, ?, 'MEMBER', 'ACTIVE', NOW())
        """,
        household,
        user);
  }

  private Authentication auth(UUID user) {
    return new UsernamePasswordAuthenticationToken(
        jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, user), null);
  }
}
