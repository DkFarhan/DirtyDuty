package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.board.BoardPostRequest;
import com.dirtyduty.app.dto.board.BoardPostResponse;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.notification.WebPushClient;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Repeating Board events (C1) on real PostgreSQL: only the next date exists as a post; it is made
 * when the current one goes Past (on read and in the hourly series job), when one is deleted with
 * "Just this one", and never twice. Later dates send only reminders. Editing and deleting by scope,
 * COUNT when a series restarts, pinning, permissions and people leaving.
 *
 * <p>The board's clock is pinned to Wednesday 2030-03-13 12:00 UTC (the household's zone).
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.chores.generation.enabled=false"
    })
class BoardPostSeriesIntegrationTest {
  private static final LocalDate TODAY = LocalDate.of(2030, 3, 13);
  private static final LocalDate NEXT_WED = LocalDate.of(2030, 3, 20);
  private static final String WEEKLY_WED = "FREQ=WEEKLY;BYDAY=WE";

  @Autowired private JdbcTemplate jdbc;
  @Autowired private BoardPostService board;
  @Autowired private HouseholdService householdService;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> householdIds = new ArrayList<>();
  private final List<UUID> userIds = new ArrayList<>();
  private UUID householdId;
  private UUID owner;
  private UUID ana;
  private UUID ben;
  private int joinOrder;

  @BeforeEach
  void setUp() {
    at(TODAY, 12);
    owner = createUser("Owen");
    ana = createUser("Ana");
    ben = createUser("Ben");
    householdId = createHousehold(owner);
    addMember(householdId, ana, "MEMBER");
    addMember(householdId, ben, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    board.useClock(null);
    for (UUID id : householdIds) {
      String scoped =
          "SELECT n.id FROM notifications n WHERE n.event_id IN"
              + " (SELECT id FROM notification_events WHERE household_id=?)";
      jdbc.update(
          "DELETE FROM notification_push_delivery_targets WHERE notification_id IN ("
              + scoped
              + ")",
          id);
      jdbc.update(
          "DELETE FROM notification_deliveries WHERE notification_id IN (" + scoped + ")", id);
      jdbc.update("DELETE FROM notifications WHERE id IN (" + scoped + ")", id);
      jdbc.update("DELETE FROM notification_events WHERE household_id=?", id);
      jdbc.update("DELETE FROM activity_events WHERE household_id=?", id);
      jdbc.update("DELETE FROM board_posts WHERE household_id=?", id);
      jdbc.update("DELETE FROM board_post_series WHERE household_id=?", id);
      jdbc.update("DELETE FROM household_memberships WHERE household_id=?", id);
      jdbc.update("DELETE FROM households WHERE id=?", id);
    }
    for (UUID id : userIds) {
      jdbc.update("DELETE FROM notifications WHERE recipient_user_id=?", id);
      jdbc.update("DELETE FROM notification_preferences WHERE user_id=?", id);
      jdbc.update("DELETE FROM users WHERE id=?", id);
    }
  }

  // ---- Creating and the next date --------------------------------------------------------------

  @Test
  void creatingASeriesMakesOnePostAndOneNewPostPushAndGoingPastMakesTheNextWeek() {
    BoardPostResponse first =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(owner));
    assertThat(first.eventDate()).isEqualTo(NEXT_WED);
    assertThat(first.series()).isNotNull();
    assertThat(first.series().rule()).isEqualTo(WEEKLY_WED);
    assertThat(first.series().canEdit()).isTrue();
    assertThat(newPostPushes()).isEqualTo(2);
    assertThat(upcoming()).containsExactly(NEXT_WED);

    // Its date ends: the next Wednesday appears, with reminders and no "new post" push.
    at(NEXT_WED.plusDays(1), 9);
    BoardPostResponse next = board.board(householdId, auth(ana)).posts().getFirst();
    assertThat(next.eventDate()).isEqualTo(NEXT_WED.plusWeeks(1));
    assertThat(next.series().id()).isEqualTo(first.series().id());
    assertThat(next.authorDisplayName()).isEqualTo("Owen");
    assertThat(newPostPushes()).isEqualTo(2);
    assertThat(pendingReminders(next.id())).isEqualTo(4);

    // The hourly series job does the same without anyone reading the board. (It works one
    // household at a time; only this test's household is advanced, to keep other tests' data.)
    at(NEXT_WED.plusWeeks(1).plusDays(1), 3);
    assertThat(board.seriesHouseholdsDue(10_000)).contains(householdId);
    assertThat(board.advanceHousehold(householdId)).isTrue();
    assertThat(board.seriesHouseholdsDue(10_000)).doesNotContain(householdId);
    assertThat(upcoming()).containsExactly(NEXT_WED.plusWeeks(2));
  }

  @Test
  void monthlyOnThe31stFallsOnTheLastDayOfShorterMonths() {
    board.create(
        householdId,
        repeating("Rent due", LocalDate.of(2032, 1, 31), "FREQ=MONTHLY;BYMONTHDAY=31"),
        auth(owner));
    at(LocalDate.of(2032, 2, 1), 9);
    assertThat(readUpcoming()).containsExactly(LocalDate.of(2032, 2, 29));
    at(LocalDate.of(2032, 3, 1), 9);
    assertThat(readUpcoming()).containsExactly(LocalDate.of(2032, 3, 31));

    // Not a leap year: February 28.
    at(TODAY, 12);
    UUID other = createHousehold(owner);
    board.create(
        other,
        repeating("Rent due", LocalDate.of(2031, 1, 31), "FREQ=MONTHLY;BYMONTHDAY=31"),
        auth(owner));
    at(LocalDate.of(2031, 2, 1), 9);
    assertThat(board.board(other, auth(owner)).posts())
        .extracting(BoardPostResponse::eventDate)
        .containsExactly(LocalDate.of(2031, 2, 28));
  }

  @Test
  void yearlyComesBackTheNextYear() {
    board.create(
        householdId,
        repeating("Anniversary", NEXT_WED, "FREQ=YEARLY;BYMONTH=3;BYMONTHDAY=20"),
        auth(owner));
    at(NEXT_WED.plusDays(1), 9);
    assertThat(readUpcoming()).containsExactly(LocalDate.of(2031, 3, 20));
  }

  @Test
  void aCountAndAnEndDateStopTheSeries() {
    UUID series =
        board
            .create(
                householdId,
                repeating("Plants", TODAY.plusDays(1), "FREQ=DAILY;INTERVAL=2;COUNT=3"),
                auth(owner))
            .series()
            .id();
    assertThat(board.board(householdId, auth(owner)).posts().getFirst().series().remainingCount())
        .isEqualTo(2);
    at(TODAY.plusDays(2), 9);
    assertThat(readUpcoming()).containsExactly(TODAY.plusDays(3));
    at(TODAY.plusDays(4), 9);
    assertThat(readUpcoming()).containsExactly(TODAY.plusDays(5));
    at(TODAY.plusDays(6), 9);
    assertThat(readUpcoming()).isEmpty();
    assertThat(stopped(series)).isTrue();

    // Ends on a date: the last post is on or before it.
    BoardPostRequest untilNextWeek =
        repeating("Cleaner", NEXT_WED, WEEKLY_WED, NEXT_WED.plusWeeks(1));
    UUID cleaner = board.create(householdId, untilNextWeek, auth(owner)).series().id();
    assertThat(board.board(householdId, auth(owner)).posts().getFirst().series().endsOn())
        .isEqualTo(NEXT_WED.plusWeeks(1));
    at(NEXT_WED.plusDays(1), 9);
    assertThat(readUpcoming()).containsExactly(NEXT_WED.plusWeeks(1));
    at(NEXT_WED.plusWeeks(1).plusDays(1), 9);
    assertThat(readUpcoming()).isEmpty();
    assertThat(stopped(cleaner)).isTrue();
  }

  @Test
  void aStartBehindTodayStartsOnTheFirstDateThatIsntAndCountsTheMissedOnes() {
    // "Rent due on the 1st", added on the 13th: the first post is next month's.
    BoardPostResponse rent =
        board.create(
            householdId,
            repeating("Rent due", LocalDate.of(2030, 3, 1), "FREQ=MONTHLY;BYMONTHDAY=1;COUNT=3"),
            auth(owner));
    assertThat(rent.eventDate()).isEqualTo(LocalDate.of(2030, 4, 1));
    assertThat(rent.series().remainingCount()).isEqualTo(1);
    assertThat(newPostPushes()).isEqualTo(2);
  }

  @Test
  void laterDatesSkipRemindersWhoseTimeHasPassed() {
    BoardPostResponse daily =
        board.create(householdId, repeating("Feed the cat", TODAY, "FREQ=DAILY"), auth(owner));
    // Created at noon on its day: last night's 7 PM and this morning's 8 AM are both behind.
    assertThat(pendingReminders(daily.id())).isZero();

    // Read at 7 AM the next day: yesterday 7 PM has passed, 8 AM hasn't.
    at(TODAY.plusDays(1), 7);
    BoardPostResponse tomorrow = board.board(householdId, auth(owner)).posts().getFirst();
    assertThat(tomorrow.eventDate()).isEqualTo(TODAY.plusDays(1));
    assertThat(pendingReminders(tomorrow.id())).isEqualTo(2);
    assertThat(newPostPushes()).isEqualTo(2);
  }

  @Test
  void theNextPostIsMadeOnceHoweverOftenAndHoweverConcurrentlyTheBoardIsRead() throws Exception {
    board.create(householdId, repeating("Bins", NEXT_WED, WEEKLY_WED), auth(owner));
    at(NEXT_WED.plusDays(1), 9);
    ExecutorService pool = Executors.newFixedThreadPool(2);
    CountDownLatch start = new CountDownLatch(1);
    try {
      List<Future<?>> reads = new ArrayList<>();
      for (UUID reader : List.of(ana, ben)) {
        reads.add(
            pool.submit(
                () -> {
                  start.await();
                  return board.board(householdId, auth(reader));
                }));
      }
      start.countDown();
      for (Future<?> read : reads) {
        read.get(30, TimeUnit.SECONDS);
      }
    } finally {
      pool.shutdownNow();
    }
    board.board(householdId, auth(owner));
    assertThat(board.advanceHousehold(householdId)).isTrue();
    assertThat(upcoming()).containsExactly(NEXT_WED.plusWeeks(1));
    assertThat(
            count(
                "SELECT COUNT(*) FROM board_posts WHERE household_id=? AND event_date=?",
                householdId,
                NEXT_WED.plusWeeks(1)))
        .isEqualTo(1);
  }

  // ---- Editing ---------------------------------------------------------------------------------

  @Test
  void justThisOneChangesOnlyThisDateAndAllFutureChangesTheSeries() {
    BoardPostResponse post =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(owner));
    board.update(householdId, post.id(), edit(post, "Book club at Ana's", "THIS"), auth(owner));
    at(NEXT_WED.plusDays(1), 9);
    BoardPostResponse next = board.board(householdId, auth(owner)).posts().getFirst();
    assertThat(next.title()).isEqualTo("Book club");

    BoardPostResponse renamed =
        board.update(
            householdId,
            next.id(),
            edit(next, "Book club (bring a snack)", "ALL_FUTURE"),
            auth(owner));
    assertThat(renamed.eventDate()).isEqualTo(next.eventDate());
    at(next.eventDate().plusDays(1), 9);
    assertThat(board.board(householdId, auth(owner)).posts().getFirst().title())
        .isEqualTo("Book club (bring a snack)");
  }

  @Test
  void aChangeToOnlyTheSeriesIsRecordedOnceAndSoIsStoppingIt() {
    BoardPostResponse post =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(owner));
    board.update(householdId, post.id(), edit(post, "Reading club", "THIS"), auth(owner));
    // The post already has the name; only later dates change.
    for (int repeat = 0; repeat < 2; repeat++) {
      board.update(householdId, post.id(), edit(post, "Reading club", "ALL_FUTURE"), auth(owner));
    }
    assertThat(editsRecorded("'changes'->'title'->>'from'"))
        .containsExactly("Book club", "Book club");

    at(NEXT_WED.plusDays(1), 9);
    board.board(householdId, auth(owner));
    for (int repeat = 0; repeat < 2; repeat++) {
      board.delete(householdId, post.id(), "STOP", auth(owner));
    }
    assertThat(editsRecorded("'changes'->'repeat'->>'from'"))
        .filteredOn(java.util.Objects::nonNull)
        .containsExactly(WEEKLY_WED);
  }

  /** One fact of each recorded post edit, oldest first. */
  private List<String> editsRecorded(String fact) {
    return jdbc.queryForList(
        "SELECT metadata->"
            + fact
            + " FROM activity_events WHERE household_id=? AND event_type='POST_EDITED'"
            + " ORDER BY occurred_at",
        String.class,
        householdId);
  }

  @Test
  void allFutureWithANewDayRestartsTheSeriesFromTheChosenDate() {
    BoardPostResponse post =
        board.create(householdId, repeating("Cleaner", NEXT_WED, WEEKLY_WED), auth(owner));
    LocalDate thursday = NEXT_WED.plusDays(1);
    BoardPostResponse moved =
        board.update(
            householdId,
            post.id(),
            repeating("Cleaner", thursday, "FREQ=WEEKLY;INTERVAL=2;BYDAY=TH", null, "ALL_FUTURE"),
            auth(owner));
    assertThat(moved.id()).isEqualTo(post.id());
    assertThat(moved.eventDate()).isEqualTo(thursday);
    assertThat(moved.series().startsOn()).isEqualTo(thursday);
    assertThat(moved.series().rule()).isEqualTo("FREQ=WEEKLY;INTERVAL=2;BYDAY=TH");
    at(thursday.plusDays(1), 9);
    assertThat(readUpcoming()).containsExactly(thursday.plusWeeks(2));
  }

  @Test
  void anUnchangedCountCarriesOverWhenAllFutureRestartsAndAChangedOneCountsFromTheNewStart() {
    String fourTimes = WEEKLY_WED + ";COUNT=4";
    board.create(householdId, repeating("Course", NEXT_WED, fourTimes), auth(owner));
    at(NEXT_WED.plusDays(1), 9);
    BoardPostResponse second = board.board(householdId, auth(owner)).posts().getFirst();
    assertThat(second.series().remainingCount()).isEqualTo(2);

    // 2 of 4 moves to Thursdays with the count untouched: this one and 2 more, as before.
    LocalDate thursday = second.eventDate().plusDays(1);
    BoardPostResponse carried =
        board.update(
            householdId,
            second.id(),
            repeating("Course", thursday, "FREQ=WEEKLY;BYDAY=TH;COUNT=4", null, "ALL_FUTURE"),
            auth(owner));
    assertThat(carried.series().rule()).isEqualTo("FREQ=WEEKLY;BYDAY=TH;COUNT=3");
    // The activity has the rule as it was stored.
    assertThat(editsRecorded("'changes'->'repeat'->>'to'"))
        .containsExactly("FREQ=WEEKLY;BYDAY=TH;COUNT=3");
    assertThat(carried.series().remainingCount()).isEqualTo(2);

    // A new count is the number of times from the new start.
    BoardPostResponse recounted =
        board.update(
            householdId,
            second.id(),
            repeating("Course", thursday, "FREQ=WEEKLY;BYDAY=TH;COUNT=5", null, "ALL_FUTURE"),
            auth(owner));
    assertThat(recounted.series().rule()).isEqualTo("FREQ=WEEKLY;BYDAY=TH;COUNT=5");
    assertThat(recounted.series().remainingCount()).isEqualTo(4);
  }

  @Test
  void movingOneDateWithJustThisOneNeverMakesASecondUpcomingPost() {
    BoardPostResponse post =
        board.create(
            householdId,
            repeating("Rent due", NEXT_WED, "FREQ=MONTHLY;BYMONTHDAY=20"),
            auth(owner));
    // The 20th moves to the 21st, this month only.
    BoardPostResponse moved =
        board.update(
            householdId,
            post.id(),
            new BoardPostRequest(
                "EVENT",
                "Rent due",
                null,
                NEXT_WED.plusDays(1),
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                null,
                "THIS"),
            auth(owner));
    assertThat(moved.series()).isNotNull();

    // The rule date has passed; the moved post hasn't: still one upcoming post.
    at(NEXT_WED.plusDays(1), 9);
    board.board(householdId, auth(owner));
    assertThat(board.advanceHousehold(householdId)).isTrue();
    assertThat(upcoming()).containsExactly(NEXT_WED.plusDays(1));

    // Once the moved post is Past, the next rule date appears (not the 20th again).
    at(NEXT_WED.plusDays(2), 9);
    assertThat(readUpcoming()).containsExactly(LocalDate.of(2030, 4, 20));
    assertThat(board.advanceHousehold(householdId)).isTrue();
    assertThat(upcoming()).containsExactly(LocalDate.of(2030, 4, 20));
  }

  @Test
  void doesntRepeatForAllFutureStopsTheSeriesAndKeepsThisPost() {
    BoardPostResponse post =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(owner));
    BoardPostResponse alone =
        board.update(
            householdId,
            post.id(),
            repeating("Book club", NEXT_WED, null, null, "ALL_FUTURE"),
            auth(owner));
    assertThat(alone.series()).isNull();
    assertThat(stopped(post.series().id())).isTrue();
    at(NEXT_WED.plusDays(1), 9);
    assertThat(readUpcoming()).isEmpty();
  }

  // ---- Deleting --------------------------------------------------------------------------------

  @Test
  void deletingJustThisOneMakesTheNextDateAtOnce() {
    BoardPostResponse post =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(owner));
    board.delete(householdId, post.id(), "THIS", auth(owner));
    assertThat(upcoming()).containsExactly(NEXT_WED.plusWeeks(1));
    assertThat(newPostPushes()).isEqualTo(2);
  }

  @Test
  void deletingThisAndAllFutureEndsTheSeriesAndKeepsPastPosts() {
    BoardPostResponse post =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(owner));
    at(NEXT_WED.plusDays(1), 9);
    BoardPostResponse next = board.board(householdId, auth(owner)).posts().getFirst();
    board.delete(householdId, next.id(), "ALL_FUTURE", auth(owner));
    assertThat(readUpcoming()).isEmpty();
    assertThat(stopped(post.series().id())).isTrue();
    assertThat(board.past(householdId, auth(owner)))
        .extracting(BoardPostResponse::id)
        .containsExactly(post.id());
    at(NEXT_WED.plusWeeks(2), 9);
    assertThat(readUpcoming()).isEmpty();
  }

  @Test
  void stopRepeatingKeepsThisPostAndMakesNoMoreDates() {
    BoardPostResponse post =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(owner));
    board.delete(householdId, post.id(), "STOP", auth(owner));
    BoardPostResponse kept = board.get(householdId, post.id(), auth(owner));
    assertThat(kept.series()).isNull();
    at(NEXT_WED.plusDays(1), 9);
    assertThat(readUpcoming()).isEmpty();
    assertThat(
            count(
                "SELECT COUNT(*) FROM board_posts WHERE household_id=? AND past_at IS NOT NULL",
                householdId))
        .isEqualTo(1);
  }

  @Test
  void seriesDeletesActOnlyOnTheSeriesThatWasConfirmed() {
    BoardPostResponse post =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(owner));
    UUID confirmed = post.series().id();
    board.delete(householdId, post.id(), "STOP", confirmed, auth(owner));
    // A retried Stop (its answer was lost) keeps the post.
    board.delete(householdId, post.id(), "STOP", confirmed, auth(owner));
    assertThat(board.get(householdId, post.id(), auth(owner)).series()).isNull();
    // "Delete this and all future" from a screen opened before the Stop doesn't delete it.
    assertThatThrownBy(
            () -> board.delete(householdId, post.id(), "ALL_FUTURE", confirmed, auth(owner)))
        .isInstanceOf(DuplicateResourceException.class);
    assertThat(board.get(householdId, post.id(), auth(owner))).isNotNull();

    // Repeat turned on again: a new series, which that old confirmation doesn't end.
    BoardPostResponse again =
        board.update(
            householdId,
            post.id(),
            repeating("Book club", NEXT_WED, WEEKLY_WED, null, "ALL_FUTURE"),
            auth(owner));
    assertThat(again.series().id()).isNotEqualTo(confirmed);
    assertThatThrownBy(
            () -> board.delete(householdId, post.id(), "ALL_FUTURE", confirmed, auth(owner)))
        .isInstanceOf(DuplicateResourceException.class);
    assertThat(board.get(householdId, post.id(), auth(owner)).series()).isNotNull();
    board.delete(householdId, post.id(), "ALL_FUTURE", again.series().id(), auth(owner));
    assertThat(upcoming()).isEmpty();
  }

  // ---- Pinning, permissions, people ------------------------------------------------------------

  @Test
  void aRepeatingEventCantBePinned() {
    BoardPostRequest pinnedRepeat =
        new BoardPostRequest(
            "EVENT",
            "Book club",
            null,
            NEXT_WED,
            null,
            null,
            true,
            null,
            null,
            null,
            WEEKLY_WED,
            null,
            null);
    assertThatThrownBy(() -> board.create(householdId, pinnedRepeat, auth(owner)))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage("A repeating event can't be pinned.");
    BoardPostResponse post =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(owner));
    BoardPostRequest pinThisOne =
        new BoardPostRequest(
            "EVENT",
            "Book club",
            null,
            NEXT_WED,
            null,
            null,
            true,
            null,
            null,
            null,
            null,
            null,
            "THIS");
    assertThatThrownBy(() -> board.update(householdId, post.id(), pinThisOne, auth(owner)))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage("A repeating event can't be pinned.");
    // Only events repeat.
    BoardPostRequest headsUp =
        new BoardPostRequest(
            "HEADS_UP",
            "Quiet",
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            null,
            WEEKLY_WED,
            null,
            null);
    assertThatThrownBy(() -> board.create(householdId, headsUp, auth(owner)))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage("Only events can repeat.");
  }

  @Test
  void onlyTheAuthorOrAnOwnerOrAdminChangesOrEndsTheSeries() {
    BoardPostResponse post =
        board.create(householdId, repeating("Book club", NEXT_WED, WEEKLY_WED), auth(ana));
    assertThat(board.get(householdId, post.id(), auth(ben)).series().canEdit()).isFalse();
    assertThatThrownBy(
            () ->
                board.update(
                    householdId, post.id(), edit(post, "Ben's club", "ALL_FUTURE"), auth(ben)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    assertThatThrownBy(() -> board.delete(householdId, post.id(), "ALL_FUTURE", auth(ben)))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    assertThat(
            board
                .update(
                    householdId, post.id(), edit(post, "Owner's club", "ALL_FUTURE"), auth(owner))
                .title())
        .isEqualTo("Owner's club");
  }

  @Test
  void theSeriesGoesOnWhenItsAuthorLeavesAndPickedPeopleWhoLeaveAreDropped() {
    BoardPostRequest picked =
        new BoardPostRequest(
            "EVENT",
            "Cleaner",
            null,
            NEXT_WED,
            null,
            null,
            null,
            "PICKED",
            List.of(owner, ben),
            null,
            WEEKLY_WED,
            null,
            null);
    BoardPostResponse post = board.create(householdId, picked, auth(ana));
    householdService.removeMember(householdId, ana, auth(owner));
    householdService.removeMember(householdId, ben, auth(owner));

    at(NEXT_WED.plusDays(1), 9);
    BoardPostResponse next = board.board(householdId, auth(owner)).posts().getFirst();
    assertThat(next.eventDate()).isEqualTo(NEXT_WED.plusWeeks(1));
    assertThat(next.series().id()).isEqualTo(post.series().id());
    assertThat(next.authorDisplayName()).isEqualTo("Former member");
    assertThat(next.notifyMode()).isEqualTo("PICKED");
    assertThat(next.recipientUserIds()).containsExactly(owner);
    // Reminders go to the picked people still here: the owner, evening and morning.
    assertThat(
            jdbc.queryForList(
                """
                    SELECT DISTINCT recipient_user_id FROM notifications
                    WHERE reference_id=? AND type='BOARD_EVENT_REMINDER' AND status='PENDING'
                    """,
                UUID.class,
                next.id()))
        .containsExactly(owner);
    assertThat(pendingReminders(next.id())).isEqualTo(2);
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private void at(LocalDate day, int hour) {
    Instant instant = day.atTime(LocalTime.of(hour, 0)).toInstant(ZoneOffset.UTC);
    board.useClock(Clock.fixed(instant, ZoneOffset.UTC));
  }

  /** Upcoming (not Past) post dates, as stored. */
  private List<LocalDate> upcoming() {
    return jdbc.queryForList(
        "SELECT event_date FROM board_posts WHERE household_id=? AND past_at IS NULL"
            + " ORDER BY event_date",
        LocalDate.class,
        householdId);
  }

  /** Reads the board (which makes any next date), then the upcoming dates. */
  private List<LocalDate> readUpcoming() {
    return board.board(householdId, auth(owner)).posts().stream()
        .map(BoardPostResponse::eventDate)
        .toList();
  }

  private boolean stopped(UUID seriesId) {
    return Boolean.TRUE.equals(
        jdbc.queryForObject(
            "SELECT stopped_at IS NOT NULL FROM board_post_series WHERE id=?",
            Boolean.class,
            seriesId));
  }

  private int newPostPushes() {
    return count(
        "SELECT COUNT(*) FROM notifications n JOIN notification_events e ON e.id=n.event_id"
            + " WHERE e.household_id=? AND n.type='BOARD_POST_NEW'",
        householdId);
  }

  private int pendingReminders(UUID postId) {
    return count(
        "SELECT COUNT(*) FROM notifications WHERE reference_id=? AND type='BOARD_EVENT_REMINDER'"
            + " AND status='PENDING'",
        postId);
  }

  private int count(String query, Object... args) {
    Integer value = jdbc.queryForObject(query, Integer.class, args);
    return value == null ? 0 : value;
  }

  private static BoardPostRequest repeating(String title, LocalDate date, String rule) {
    return repeating(title, date, rule, null);
  }

  private static BoardPostRequest repeating(
      String title, LocalDate date, String rule, LocalDate endsOn) {
    return repeating(title, date, rule, endsOn, null);
  }

  private static BoardPostRequest repeating(
      String title, LocalDate date, String rule, LocalDate endsOn, String scope) {
    return new BoardPostRequest(
        "EVENT", title, null, date, null, null, null, null, null, null, rule, endsOn, scope);
  }

  /** The same post with a new title, keeping its date and its series' repeat. */
  private static BoardPostRequest edit(BoardPostResponse post, String title, String scope) {
    return new BoardPostRequest(
        "EVENT",
        title,
        null,
        post.eventDate(),
        null,
        null,
        null,
        null,
        null,
        null,
        post.series() == null ? null : post.series().rule(),
        post.series() == null ? null : post.series().endsOn(),
        scope);
  }

  private UUID createUser(String name) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, 'test-hash', ?)",
        id,
        "series-" + name.toLowerCase() + "-" + id + "@example.test",
        name);
    return id;
  }

  private UUID createHousehold(UUID ownerId) {
    UUID id = UUID.randomUUID();
    householdIds.add(id);
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) VALUES (?, 'Series', 'UTC', ?)",
        id,
        ownerId);
    addMember(id, ownerId, "OWNER");
    return id;
  }

  private void addMember(UUID household, UUID userId, String role) {
    jdbc.update(
        """
            INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
            VALUES (?, ?, ?, 'ACTIVE', NOW() + make_interval(secs => ?))
            """,
        household,
        userId,
        role,
        joinOrder++);
  }

  private Authentication auth(UUID userId) {
    String email = jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, userId);
    return new UsernamePasswordAuthenticationToken(email, null);
  }
}
