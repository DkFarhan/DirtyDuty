package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.activity.ActivityCategory;
import com.dirtyduty.app.activity.ActivityFeedService;
import com.dirtyduty.app.activity.ActivityFeedService.Filters;
import com.dirtyduty.app.dto.activity.ActivityPageResponse;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.Cause;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.Event;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.Person;
import com.dirtyduty.app.dto.activity.ActivityPageResponse.Row;
import com.dirtyduty.app.dto.activity.ActivityPeopleResponse;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreRequestCreate;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.household.CreateHouseholdRequest;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.notification.WebPushClient;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.support.TransactionTemplate;

/** Reading the household's activity and a chore's history, on real PostgreSQL. */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class ActivityFeedIntegrationTest {
  private static final Filters NO_FILTERS = new Filters(null, null, null, null, null);

  @Autowired private JdbcTemplate jdbc;
  @Autowired private TransactionTemplate transactions;
  @Autowired private HouseholdService households;
  @Autowired private ChoreService chores;
  @Autowired private ChoreRequestService requests;
  @Autowired private ActivityFeedService feed;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> userIds = new ArrayList<>();
  private final OffsetDateTime start =
      OffsetDateTime.now(ZoneOffset.UTC).minusDays(3).truncatedTo(ChronoUnit.HOURS);
  private UUID household;
  private UUID owner;
  private UUID ana;
  private UUID ben;

  @BeforeEach
  void setUp() {
    owner = user("Olive");
    ana = user("Anabel");
    ben = user("Benedict");
    household =
        households
            .createHousehold(new CreateHouseholdRequest("Birch Lane", "UTC", null), auth(owner))
            .id();
    member(ana);
    member(ben);
    jdbc.update("DELETE FROM activity_events WHERE household_id=?", household);
  }

  @AfterEach
  void cleanUp() {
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

  // ---- Who may read -----------------------------------------------------------------------------

  @Test
  void onlyOwnersAndAdminsReadActivityButEveryMemberReadsAChoresHistory() {
    UUID chore = daily("Bins", ana);
    assertThat(page(null).rows()).hasSize(1);
    denied(ana);
    assertThat(feed.choreHistory(household, chore, null, auth(ana)).rows()).hasSize(1);

    chores.archiveChore(household, chore, auth(owner));
    ActivityPageResponse archived = feed.choreHistory(household, chore, null, auth(ana));
    assertThat(archived.rows())
        .extracting(row -> row.events().getFirst().type())
        .containsExactly("CHORE_ARCHIVED", "CHORE_CREATED");
    assertThat(archived.chore().archived()).isTrue();
    assertThat(archived.chore().title()).isEqualTo("Bins");
    assertThatThrownBy(() -> feed.choreHistory(household, UUID.randomUUID(), null, auth(ana)))
        .isInstanceOf(ResourceNotFoundException.class);

    UUID outsider = user("Zed");
    denied(outsider);
    assertThatThrownBy(() -> feed.choreHistory(household, chore, null, auth(outsider)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    jdbc.update(
        "UPDATE household_memberships SET status='REMOVED', left_at=NOW() WHERE user_id=?", ana);
    assertThatThrownBy(() -> feed.choreHistory(household, chore, null, auth(ana)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
  }

  @Test
  void aDemotedAdminIsStoppedAtTheNextPage() {
    jdbc.update("UPDATE household_memberships SET role='ADMIN' WHERE user_id=?", ana);
    for (int i = 0; i < 31; i++) event(owner, "ITEM_ADDED", null, start.plusMinutes(i), "{}");
    String next = feed.household(household, NO_FILTERS, null, auth(ana)).nextCursor();
    assertThat(next).isNotNull();
    jdbc.update("UPDATE household_memberships SET role='MEMBER' WHERE user_id=?", ana);
    assertThatThrownBy(() -> feed.household(household, NO_FILTERS, next, auth(ana)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
  }

  @Test
  void anotherHouseholdsEventsNeverShow() {
    event(owner, "ITEM_ADDED", null, start, titled("Ours"));
    UUID other = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) VALUES (?, ?, 'UTC', ?)",
        other,
        "Elm Road",
        ben);
    jdbc.update(
        "INSERT INTO activity_events (household_id, event_type, event_key, metadata)"
            + " VALUES (?, 'ITEM_ADDED', ?, ?::jsonb)",
        other,
        UUID.randomUUID().toString(),
        titled("Theirs"));
    try {
      assertThat(titles(page(null))).containsExactly("Ours");
      assertThat(titles(find("theirs"))).isEmpty();
    } finally {
      jdbc.update("DELETE FROM activity_events WHERE household_id=?", other);
      jdbc.update("DELETE FROM households WHERE id=?", other);
    }
  }

  // ---- Pages and groups -------------------------------------------------------------------------

  @Test
  void groupsAreNeverSplitOrRepeatedAcrossPagesEvenAtEqualTimes() {
    UUID action = UUID.randomUUID();
    // The group's oldest event is far down the list; its newest is the last row of page one.
    event(owner, "CHORE_CREATED", action, start, titled("First"));
    for (int i = 0; i < 40; i++) event(ana, "ITEM_ADDED", null, start.plusHours(1), "{}");
    event(owner, "CHORE_CREATED", action, start.plusHours(2), titled("Second"));
    for (int i = 0; i < 29; i++) event(ana, "ITEM_ADDED", null, start.plusHours(3), "{}");

    ActivityPageResponse first = page(null);
    assertThat(first.rows()).hasSize(30);
    assertThat(first.rows().getLast().events())
        .extracting(Event::title)
        .containsExactly("Second", "First");
    // Something new on top moves nothing further down.
    event(owner, "ITEM_ADDED", null, start.plusHours(4), "{}");
    ActivityPageResponse second = page(first.nextCursor());
    ActivityPageResponse third = page(second.nextCursor());
    assertThat(second.rows()).hasSize(30);
    assertThat(third.rows()).hasSize(10);
    assertThat(third.nextCursor()).isNull();
    List<UUID> seen = new ArrayList<>();
    for (ActivityPageResponse page : List.of(first, second, third)) {
      page.rows().forEach(row -> row.events().forEach(event -> seen.add(event.id())));
    }
    assertThat(seen).hasSize(71).doesNotHaveDuplicates();
    for (String nowhere :
        List.of(
            "nowhere",
            "+1000000000-01-01T00:00:00Z_" + household,
            "+999999-01-01T00:00:00Z_" + household)) {
      assertThatThrownBy(() -> page(nowhere)).isInstanceOf(InvalidHouseholdException.class);
    }
  }

  @Test
  void oneActionIsSplitByPersonAndTypeAndFiltersApplyBeforeGrouping() {
    UUID action = UUID.randomUUID();
    event(owner, "CHORE_CREATED", action, start, titled("Bins"));
    event(owner, "CHORE_CREATED", action, start.plusSeconds(1), titled("Dishes"));
    event(owner, "CHORE_EDITED", action, start.plusSeconds(2), titled("Dishes"));
    event(null, "CHORE_CREATED", action, start.plusSeconds(3), titled("Dishes"));

    assertThat(page(null).rows()).extracting(row -> row.events().size()).containsExactly(1, 1, 2);
    ActivityPageResponse found = find("bins");
    assertThat(found.rows()).singleElement().satisfies(row -> assertThat(row.events()).hasSize(1));
    ActivityPageResponse latest = feed.latest(household, auth(owner));
    assertThat(latest.rows())
        .singleElement()
        .satisfies(row -> assertThat(row.events().getFirst().actor()).isNull());
  }

  @Test
  void acceptingASwapHidesItsHandOverOnThatChoreOnly() {
    UUID bins = daily("Bins", ana);
    UUID dishes = daily("Dishes", ben);
    LocalDate day = LocalDate.now(ZoneOffset.UTC).plusDays(2);
    UUID swap =
        requests
            .create(
                household,
                new ChoreRequestCreate("SWAP", turnOn(bins, day), ben, turnOn(dishes, day)),
                auth(ana))
            .id();
    requests.accept(household, swap, auth(ben));

    assertThat(page(null).rows())
        .extracting(row -> row.events().getFirst())
        .filteredOn(event -> "WHO".equals(event.category()))
        .extracting(event -> event.type() + " " + event.title())
        .containsExactlyInAnyOrder(
            "TURN_REASSIGNED Dishes", "REQUEST_ACCEPTED Bins", "REQUEST_SENT Bins");
    Event accepted =
        feed.choreHistory(household, bins, null, auth(ana)).rows().getFirst().events().getFirst();
    assertThat(accepted.type()).isEqualTo("REQUEST_ACCEPTED");
    assertThat(accepted.requestedBy()).isEqualTo(new Person(ana, "Anabel"));
    assertThat(accepted.swapTitle()).isEqualTo("Dishes");
    Event given =
        feed.choreHistory(household, dishes, null, auth(ana)).rows().getFirst().events().getFirst();
    assertThat(given.type()).isEqualTo("TURN_REASSIGNED");
    assertThat(given.changes())
        .singleElement()
        .satisfies(
            change -> {
              assertThat(change.people()).isTrue();
              assertThat(change.fromPeople()).containsExactly(new Person(ben, "Benedict"));
              assertThat(change.toPeople()).containsExactly(new Person(ana, "Anabel"));
            });
  }

  // ---- Search and filters -----------------------------------------------------------------------

  @Test
  void searchTakesItsTextLiterally() {
    event(owner, "ITEM_ADDED", null, start, titled("100% juice"));
    event(owner, "ITEM_ADDED", null, start.plusMinutes(1), titled("100 plates"));
    event(owner, "ITEM_ADDED", null, start.plusMinutes(2), titled("salt_water"));
    event(owner, "ITEM_ADDED", null, start.plusMinutes(3), titled("salt water"));
    event(owner, "ITEM_ADDED", null, start.plusMinutes(4), titled("back\\\\slash"));

    assertThat(titles(find("100%"))).containsExactly("100% juice");
    assertThat(titles(find("T_W"))).containsExactly("salt_water");
    assertThat(titles(find("K\\S"))).containsExactly("back\\slash");
    assertThat(titles(find("  SALT "))).hasSize(2);
    assertThat(titles(find("%"))).containsExactly("100% juice");
    assertThatThrownBy(() -> find("x".repeat(101))).isInstanceOf(InvalidHouseholdException.class);
  }

  @Test
  void searchFindsBothTitlesOfARenameListsSwapsAndEveryoneInvolved() {
    event(
        owner,
        "CHORE_EDITED",
        null,
        start,
        """
        {"v":1,"title":"Trash","changes":{"title":{"from":"Bins","to":"Trash"}}}""");
    event(
        owner,
        "ITEM_ADDED",
        null,
        start.plusMinutes(1),
        """
        {"v":1,"title":"Milk","listTitle":"Shopping"}""");
    event(
        owner,
        "REQUEST_SENT",
        null,
        start.plusMinutes(2),
        """
        {"v":1,"title":"Dishes","swapTitle":"Mopping","asked":"%s"}"""
            .formatted(ben));
    event(
        null,
        "TURN_REASSIGNED",
        null,
        start.plusMinutes(3),
        """
        {"v":1,"title":"Plants","changes":{"people":{"from":["%s"],"to":["%s"]}}}"""
            .formatted(ana, ben));

    assertThat(titles(find("bins"))).containsExactly("Trash");
    assertThat(titles(find("shop"))).containsExactly("Milk");
    assertThat(titles(find("mopp"))).containsExactly("Dishes");
    assertThat(titles(find("benedict"))).containsExactly("Plants", "Dishes");
    assertThat(titles(find("anab"))).containsExactly("Plants");
    assertThat(titles(find("dirtyduty"))).containsExactly("Plants");
    // Only values are searched, never the names of stored facts.
    assertThat(titles(find("changes"))).isEmpty();
  }

  @Test
  void datesAreWholeDaysWhereTheHouseholdLives() {
    jdbc.update("UPDATE households SET timezone='America/Halifax' WHERE id=?", household);
    LocalDate day = LocalDate.now(ZoneOffset.UTC).minusDays(20);
    OffsetDateTime midnight = day.atStartOfDay(ZoneId.of("America/Halifax")).toOffsetDateTime();
    OffsetDateTime next =
        day.plusDays(1).atStartOfDay(ZoneId.of("America/Halifax")).toOffsetDateTime();
    event(owner, "ITEM_ADDED", null, midnight.minusSeconds(1), titled("Before"));
    event(owner, "ITEM_ADDED", null, midnight, titled("First"));
    event(owner, "ITEM_ADDED", null, next.minusSeconds(1), titled("Last"));
    event(owner, "ITEM_ADDED", null, next, titled("After"));
    event(owner, "ITEM_ADDED", null, OffsetDateTime.now().minusMonths(13), titled("Too old"));

    assertThat(titles(filtered(new Filters(null, null, null, day, day))))
        .containsExactly("Last", "First");
    assertThat(titles(filtered(new Filters(null, null, null, day.minusYears(3), null))))
        .containsExactly("After", "Last", "First", "Before");
    assertThatThrownBy(() -> filtered(new Filters(null, null, null, day, day.minusDays(1))))
        .isInstanceOf(InvalidHouseholdException.class);
  }

  @Test
  void peopleAreWhoeverDidItAndKeepTheirNameUntilTheirAccountIsDeleted() {
    event(ana, "ITEM_ADDED", null, start, titled("Milk"));
    event(ben, "ITEM_ADDED", null, start.plusMinutes(1), titled("Bread"));
    event(null, "TURN_SKIPPED", null, start.plusMinutes(2), titled("Bins"));
    jdbc.update(
        "UPDATE household_memberships SET status='LEFT', left_at=NOW() WHERE user_id IN (?, ?)",
        ana,
        ben);
    jdbc.update("UPDATE users SET display_name='Ana Maria' WHERE id=?", ana);
    jdbc.update(
        "UPDATE users SET display_name='Deleted User', account_status='DELETED' WHERE id=?", ben);

    assertThat(page(null).rows())
        .extracting(row -> row.events().getFirst().actor())
        .containsExactly(
            null, new Person(null, "Former member", "former-1"), new Person(ana, "Ana Maria"));
    ActivityPeopleResponse people = feed.people(household, auth(owner));
    assertThat(people.people())
        .extracting(ActivityPeopleResponse.Choice::name)
        .containsExactly("Olive", "Ana Maria", "Former member", "DirtyDuty");
    List<String> keys = people.people().stream().map(ActivityPeopleResponse.Choice::key).toList();
    assertThat(titles(by(keys.get(1)))).containsExactly("Milk");
    assertThat(titles(by(keys.get(2)))).containsExactly("Bread");
    assertThat(titles(by(keys.get(1), keys.get(3)))).containsExactly("Bins", "Milk");
    assertThat(titles(find("former"))).containsExactly("Bread");
    assertThat(
            titles(filtered(new Filters(null, null, List.of(ActivityCategory.BOARD), null, null))))
        .containsExactly("Bread", "Milk");
    assertThatThrownBy(() -> by("someone")).isInstanceOf(InvalidHouseholdException.class);
  }

  // ---- Old and unknown rows ---------------------------------------------------------------------

  @Test
  void oldUnknownAndMalformedRowsAreStillReturned() {
    jdbc.update(
        """
        INSERT INTO activity_events
            (household_id, actor_user_id, event_type, entity_type, entity_id, event_key, occurred_at)
        VALUES (?, ?, 'MEMBER_PROMOTED', 'HOUSEHOLD_MEMBERSHIP', ?, ?, ?)
        """,
        household,
        owner,
        ana,
        UUID.randomUUID().toString(),
        start);
    event(owner, "FROM_THE_FUTURE", null, start.plusMinutes(1), "{\"v\":9,\"title\":{\"a\":1}}");
    event(
        owner,
        "CHORE_EDITED",
        null,
        start.plusMinutes(2),
        """
        {"v":1,"title":7,"day":"soon","dueAt":3,"assignees":"x","turns":"many",
         "changes":["title"],"changed":{"a":1}}""");
    event(owner, "ITEM_ADDED", null, start.plusMinutes(3), "[]");

    List<Row> rows = page(null).rows();
    assertThat(rows).hasSize(4);
    Event unknown = rows.get(2).events().getFirst();
    assertThat(unknown.type()).isEqualTo("FROM_THE_FUTURE");
    assertThat(unknown.category()).isNull();
    assertThat(unknown.title()).isNull();
    Event promoted = rows.get(3).events().getFirst();
    assertThat(promoted.subject()).isEqualTo(new Person(ana, "Anabel"));
    assertThat(promoted.changes()).isEmpty();
  }

  @Test
  void anAutomaticChangeSaysWhoCausedItWhenItsOwnActionKnows() {
    UUID action = UUID.randomUUID();
    String skipped = "{\"v\":1,\"title\":\"Bins\",\"reason\":\"AWAY\"}";
    event(
        owner,
        "AWAY_SET",
        action,
        start,
        """
        {"v":1,"userId":"%s","changes":{"endsOn":{"from":null,"to":"2026-12-28"}}}"""
            .formatted(ana));
    event(null, "TURN_SKIPPED", action, start.plusSeconds(1), skipped);
    event(null, "TURN_SKIPPED", null, start.plusDays(1), skipped);

    assertThat(page(null).rows())
        .extracting(row -> row.events().getFirst().cause())
        .containsExactly(
            null,
            new Cause("AWAY_SET", new Person(ana, "Anabel"), LocalDate.of(2026, 12, 28), null),
            null);
  }

  @Test
  void namesNobodyWhenOneActionHadSeveralCauses() {
    UUID action = UUID.randomUUID();
    String back = "{\"v\":1,\"userId\":\"%s\"}";
    event(null, "AWAY_ENDED", action, start, back.formatted(ana));
    event(null, "AWAY_ENDED", action, start.plusSeconds(1), back.formatted(owner));
    event(null, "TURN_REASSIGNED", action, start.plusSeconds(2), titled("Bins"));

    assertThat(page(null).rows())
        .flatExtracting(Row::events)
        .hasSize(3)
        .extracting(Event::cause)
        .containsOnlyNulls();
  }

  @Test
  void deletedAccountsAreToldApartWithoutTheirIds() {
    event(
        ana,
        "CHORE_COMPLETED",
        null,
        start,
        """
        {"v":1,"title":"Bins","creditedTo":["%s"],"assignees":["%s"]}"""
            .formatted(ana, ben));
    jdbc.update("UPDATE users SET account_status='DELETED' WHERE id IN (?, ?)", ana, ben);

    Event done = page(null).rows().getFirst().events().getFirst();
    assertThat(done.actor().userId()).isNull();
    assertThat(done.creditedTo()).containsExactly(done.actor());
    assertThat(done.assignees().getFirst().name()).isEqualTo("Former member");
    assertThat(done.assignees()).doesNotContain(done.actor());
  }

  @Test
  void anOpenEndedAbsenceHasNoReturnDay() {
    UUID action = UUID.randomUUID();
    event(
        ana,
        "AWAY_SET",
        action,
        start,
        """
        {"v":1,"userId":"%s","changes":{"untilBack":{"from":null,"to":true},
         "endsOn":{"from":null,"to":"2027-03-24"}}}"""
            .formatted(ana));
    event(null, "TURN_SKIPPED", action, start.plusSeconds(1), titled("Bins"));

    assertThat(page(null).rows().getFirst().events().getFirst().cause())
        .isEqualTo(new Cause("AWAY_SET", new Person(ana, "Anabel"), null, null));
  }

  /** "Until I'm back" stayed on (or off) while the dates changed: the entry says which. */
  @Test
  void changedAwayDatesSayWhetherTheyAreOpenEnded() {
    for (boolean untilBack : List.of(true, false)) {
      UUID action = UUID.randomUUID();
      OffsetDateTime at = start.plusMinutes(untilBack ? 0 : 1);
      event(
          ana,
          "AWAY_CHANGED",
          action,
          at,
          """
          {"v":1,"userId":"%s","untilBack":%s,
           "changes":{"endsOn":{"from":"2027-03-20","to":"2027-03-24"}}}"""
              .formatted(ana, untilBack));
      event(null, "TURN_SKIPPED", action, at.plusSeconds(1), titled("Bins"));

      var events = page(null).rows().stream().flatMap(row -> row.events().stream()).toList();
      assertThat(events.getFirst().cause())
          .isEqualTo(
              new Cause(
                  "AWAY_CHANGED",
                  new Person(ana, "Anabel"),
                  untilBack ? null : LocalDate.of(2027, 3, 24),
                  untilBack));
      var changed = events.stream().filter(each -> each.type().equals("AWAY_CHANGED")).findFirst();
      assertThat(changed.orElseThrow().untilBack()).isEqualTo(untilBack);
      assertThat(changed.orElseThrow().changes()).hasSize(1);
    }
  }

  // ---- Helpers ----------------------------------------------------------------------------------

  private ActivityPageResponse page(String cursor) {
    return feed.household(household, NO_FILTERS, cursor, auth(owner));
  }

  private ActivityPageResponse filtered(Filters filters) {
    return feed.household(household, filters, null, auth(owner));
  }

  private ActivityPageResponse find(String search) {
    return filtered(new Filters(search, null, null, null, null));
  }

  private ActivityPageResponse by(String... people) {
    return filtered(new Filters(null, List.of(people), null, null, null));
  }

  private void denied(UUID user) {
    assertThatThrownBy(() -> feed.household(household, NO_FILTERS, null, auth(user)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    assertThatThrownBy(() -> feed.latest(household, auth(user)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    assertThatThrownBy(() -> feed.people(household, auth(user)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
  }

  private static List<String> titles(ActivityPageResponse page) {
    return page.rows().stream().flatMap(row -> row.events().stream()).map(Event::title).toList();
  }

  private static String titled(String title) {
    return "{\"v\":1,\"title\":\"" + title + "\"}";
  }

  private void event(UUID actor, String type, UUID action, OffsetDateTime at, String metadata) {
    jdbc.update(
        """
        INSERT INTO activity_events
            (household_id, actor_user_id, event_type, event_key, correlation_id, metadata,
             occurred_at)
        VALUES (?, ?, ?, ?, ?, ?::jsonb, ?)
        """,
        household,
        actor,
        type,
        UUID.randomUUID().toString(),
        action,
        metadata,
        at);
  }

  private UUID daily(String title, UUID person) {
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
                    LocalDate.now(ZoneOffset.UTC),
                    null,
                    LocalTime.of(20, 0),
                    AssignmentStrategy.FIXED,
                    person,
                    List.of(person),
                    1)),
            auth(owner))
        .id();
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
        "activityfeed-" + id + "@example.test",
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
