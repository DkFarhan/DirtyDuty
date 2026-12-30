package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.dto.chore.AssignmentResponse;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreRequestCreate;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.dto.chore.DashboardResponse;
import com.dirtyduty.app.dto.household.AwayPeriodRequest;
import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.IntervalUnit;
import com.dirtyduty.app.entity.enums.ScheduleKind;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.progress.MonthCloseService;
import com.dirtyduty.app.progress.ProgressService;
import com.dirtyduty.app.progress.WeekCloseService;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Small homes living through a month, across a clock change and a month end, from a fixed seed:
 * people do their chores on time, late or early, undo, move, skip, hand off, tap Needs doing and go
 * away. The expected points, weeks and streaks are kept separately here, from the written rules,
 * and compared after every day.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.chores.generation.enabled=false",
      "app.progress.reconcile.enabled=false"
    })
@DirtiesContext
class SimulatedHomesIntegrationTest {
  private static final AtomicReference<Instant> NOW = new AtomicReference<>(Instant.EPOCH);
  private static final int DAYS = 30;

  /** One moving clock for every service. */
  private static final Clock CLOCK = new MovingClock(ZoneOffset.UTC);

  private static final class MovingClock extends Clock {
    private final ZoneId zone;

    private MovingClock(ZoneId zone) {
      this.zone = zone;
    }

    @Override
    public ZoneId getZone() {
      return zone;
    }

    @Override
    public Clock withZone(ZoneId other) {
      return new MovingClock(other);
    }

    @Override
    public Instant instant() {
      return NOW.get();
    }
  }

  @TestConfiguration
  static class SettableClock {
    @Bean
    @Primary
    Clock settableClock() {
      return CLOCK;
    }
  }

  @Autowired private JdbcTemplate jdbc;
  @Autowired private ChoreService choreService;
  @Autowired private OccurrenceService occurrences;
  @Autowired private AwayModeService awayMode;
  @Autowired private ChoreRequestService requests;
  @Autowired private ProgressService progress;
  @Autowired private WeekCloseService weeks;
  @Autowired private MonthCloseService months;
  @MockitoBean private WebPushClient webPushClient;

  private final List<UUID> people = new ArrayList<>();
  private UUID household;
  private ZoneId zone;
  private Random random;

  /** What this test expects, kept from the actions alone. */
  private final Map<UUID, Done> done = new HashMap<>();

  /** The deadline a moved late chore had missed. */
  private final Map<UUID, Instant> missed = new HashMap<>();

  private final List<Away> away = new ArrayList<>();
  private final Map<UUID, Integer> streaks = new HashMap<>();
  private final Map<UUID, int[]> shields = new HashMap<>();
  private final Map<UUID, Integer> cleanWeeks = new HashMap<>();
  private final Map<String, Integer> actions = new TreeMap<>();

  private record Done(
      Instant at, LocalDate week, Map<UUID, Integer> points, List<UUID> assignees) {}

  private record Away(UUID person, LocalDate from, LocalDate until) {}

  private record Turn(
      UUID id,
      String chore,
      String kind,
      String status,
      LocalDate day,
      LocalDate planned,
      Instant dueAt,
      int effort,
      List<UUID> people) {}

  @ParameterizedTest
  @CsvSource({
    "1, America/Halifax, 2027-02-15",
    "2, Australia/Sydney, 2027-03-08",
    "3, Asia/Kolkata, 2027-12-06"
  })
  void everyDayTheAppAgreesWithTheRules(long seed, String zoneId, LocalDate start) {
    random = new Random(seed);
    zone = ZoneId.of(zoneId);
    NOW.set(start.atTime(0, 30).atZone(zone).toInstant());
    occurrences.useClock(CLOCK);
    awayMode.useClock(CLOCK);
    requests.useClock(CLOCK);
    createHome(start);

    for (LocalDate day = start; day.isBefore(start.plusDays(DAYS)); day = day.plusDays(1)) {
      for (int hour : new int[] {8, 13, 20}) {
        NOW.set(day.atTime(hour, random.nextInt(50)).atZone(zone).toInstant());
        if (hour == 13) {
          closeWeek(day, start);
          months.closeDueMonths(household, 2);
        }
        for (UUID person : List.copyOf(people)) {
          act(person, day, hour);
        }
      }
      check(day);
    }
    assertThat(actions).containsKeys("done", "late", "undo", "move", "skip", "away", "hand-off");
    assertThat(streaks.values()).as("weeks were closed").isNotEmpty();
  }

  // ---- What people do --------------------------------------------------------------------------

  private void act(UUID person, LocalDate day, int hour) {
    DashboardResponse home = occurrences.dashboard(household, auth(person));
    assertThat(home.memberCount()).isEqualTo(people.size());
    boolean isAway = isAway(person, day);
    int habit = people.indexOf(person); // 0 is always on time, the others less and less so.
    for (Turn turn : turns("a.status='PENDING'")) {
      boolean mine = turn.people().contains(person);
      LocalDate due = turn.dueAt() == null ? turn.day() : dayOf(turn.dueAt());
      boolean dueByToday = !due.isAfter(day);
      if (!mine || isAway) {
        continue;
      }
      if (dueByToday && hour >= 19 && chance(95 - 30 * habit) || chance(1)) {
        complete(turn, person);
      } else if (!"AS_NEEDED".equals(turn.kind()) && dueByToday && chance(10)) {
        move(turn, person, day.plusDays(1 + random.nextInt(4)));
      } else if (due.isAfter(day) && "CALENDAR".equals(turn.kind()) && chance(1)) {
        handOff(turn, person);
      }
    }
    if (person.equals(people.getFirst()) && hour == 13) {
      admin(day);
    }
  }

  private void admin(LocalDate day) {
    List<Turn> open = turns("a.status='PENDING'");
    Turn turn = open.get(random.nextInt(open.size()));
    if ("AS_NEEDED".equals(turn.kind()) && !turn.people().contains(people.getFirst())) {
      AssignmentResponse asked = occurrences.flag(household, turn.id(), auth(people.getFirst()));
      Instant twelveHours = NOW.get().plus(12, ChronoUnit.HOURS);
      Instant expected =
          turn.dueAt() != null
                  && (turn.dueAt().isBefore(twelveHours) || turn.dueAt().isBefore(NOW.get()))
              ? turn.dueAt()
              : twelveHours;
      assertThat(asked.dueAt().toInstant()).isCloseTo(expected, within());
      count("needs doing");
    } else if ("CALENDAR".equals(turn.kind()) && !turn.day().isBefore(day) && chance(15)) {
      occurrences.skip(household, turn.id(), auth(people.getFirst()));
      count("skip");
    }
    UUID person = people.get(1 + random.nextInt(people.size() - 1));
    if (chance(12) && away.stream().noneMatch(a -> !a.until().isBefore(day))) {
      LocalDate until = day.plusDays(1 + random.nextInt(5));
      awayMode.set(
          household, person, new AwayPeriodRequest(day, until, false, false), auth(person));
      away.add(new Away(person, day, until));
      count("away");
    }
  }

  private void complete(Turn turn, UUID person) {
    Map<String, String> before = chance(8) ? state(turn.chore()) : null;
    occurrences.complete(household, turn.id(), auth(person));
    Instant at = NOW.get();
    Instant due = missed.getOrDefault(turn.id(), turn.dueAt());
    LocalDate doneWeek = monday(dayOf(at));
    LocalDate choreWeek = monday(due == null ? turn.day() : dayOf(due));
    boolean jobWhenNeeded = "AS_NEEDED".equals(turn.kind());
    LocalDate week = jobWhenNeeded || !at.isBefore(closes(choreWeek)) ? doneWeek : choreWeek;
    boolean late =
        due == null ? !jobWhenNeeded && !at.isBefore(closes(choreWeek)) : at.isAfter(due);
    done.put(
        turn.id(),
        new Done(at, week, Map.of(person, turn.effort() * (late ? 5 : 10)), turn.people()));
    count(late ? "late" : "done");
    if (before != null) {
      occurrences.uncomplete(household, turn.id(), auth(person));
      done.remove(turn.id());
      assertThat(state(turn.chore())).as("undo of %s", turn.chore()).isEqualTo(before);
      count("undo");
    }
  }

  private void move(Turn turn, UUID person, LocalDate to) {
    boolean taken =
        turns("a.status<>'CANCELLED'").stream()
            .anyMatch(
                other ->
                    other.chore().equals(turn.chore())
                        && (other.day().equals(to) || other.planned().equals(to)));
    if (taken) {
      return;
    }
    occurrences.move(household, turn.id(), to, null, auth(person));
    if (turn.dueAt() != null && turn.dueAt().isBefore(NOW.get())) {
      missed.putIfAbsent(turn.id(), turn.dueAt());
    } else if (turn.dueAt() == null && !NOW.get().isBefore(closes(monday(turn.day())))) {
      missed.putIfAbsent(
          turn.id(), turn.day().plusDays(1).atStartOfDay(zone).toInstant().minusSeconds(1));
    }
    count("move");
  }

  private void handOff(Turn turn, UUID person) {
    UUID other = people.stream().filter(p -> !p.equals(person)).findFirst().orElseThrow();
    LocalDate day = turn.dueAt() == null ? turn.day() : dayOf(turn.dueAt());
    if (turn.people().contains(other) || isAway(other, day)) {
      return;
    }
    UUID request =
        requests
            .create(
                household, new ChoreRequestCreate("HANDOFF", turn.id(), other, null), auth(person))
            .id();
    requests.accept(household, request, auth(other));
    assertThat(turns("a.id='" + turn.id() + "'").getFirst().people()).containsExactly(other);
    count("hand-off");
  }

  // ---- What must be true -----------------------------------------------------------------------

  private void check(LocalDate day) {
    List<Turn> all = turns("TRUE");
    for (Turn turn : all) {
      assertThat("COMPLETED".equals(turn.status()))
          .as("%s on %s", turn.chore(), turn.day())
          .isEqualTo(done.containsKey(turn.id()));
      if ("PENDING".equals(turn.status())) {
        assertThat(turn.people()).as("%s on %s", turn.chore(), turn.day()).isNotEmpty();
      }
    }
    // The daily chore has one turn on every day; the one every Sunday one on every Sunday.
    for (int i = 1; i < 28; i++) {
      LocalDate date = day.plusDays(i);
      assertThat(planned(all, "Dishes", date)).as("dishes on %s", date).isEqualTo(1);
      assertThat(planned(all, "Floors", date))
          .as("floors on %s", date)
          .isEqualTo(date.getDayOfWeek() == DayOfWeek.SUNDAY ? 1 : 0);
    }
    assertThat(all.stream().filter(t -> open(t, "Bins")).count()).as("one open copy").isEqualTo(1);
    assertThat(all.stream().filter(t -> open(t, "Plants")).count()).isEqualTo(1);

    LocalDate week = openWeek();
    for (UUID person : people) {
      Map<LocalDate, Integer> expected = new TreeMap<>();
      for (Done finish : done.values()) {
        if (finish.points().containsKey(person)) {
          expected.merge(finish.week(), finish.points().get(person), Integer::sum);
        }
      }
      Map<LocalDate, Integer> stored = new TreeMap<>();
      jdbc.query(
          "SELECT week_start, SUM(points)::int n FROM progress_events WHERE household_id=?"
              + " AND user_id=? AND event_type='CHORE_COMPLETED' GROUP BY 1",
          rs -> {
            stored.put(rs.getObject(1, LocalDate.class), rs.getInt(2));
          },
          household,
          person);
      assertThat(stored).as("points by week on %s", day).isEqualTo(expected);
      ProgressMeResponse me = progress.me(household, auth(person));
      int[] counted = counted(all, week, person, NOW.get());
      assertThat(List.of(me.thisWeek().counted(), me.thisWeek().done()))
          .as("this week's chores on %s", day)
          .containsExactly(counted[0], counted[1]);
      assertThat(me.streak().current()).isEqualTo(streaks.getOrDefault(person, 0));
    }
  }

  private void closeWeek(LocalDate day, LocalDate start) {
    weeks.closeDueWeeks(household, 3);
    if (day.getDayOfWeek() != DayOfWeek.MONDAY || day.equals(start)) {
      return;
    }
    LocalDate week = day.minusWeeks(1);
    List<Turn> all = turns("TRUE");
    for (UUID person : people) {
      int[] counted = counted(all, week, person, closes(week));
      int[] kept = shields.computeIfAbsent(person, p -> new int[1]);
      if (counted[0] > 0 && counted[0] == counted[1]) {
        streaks.merge(person, 1, Integer::sum);
        if (cleanWeeks.merge(person, 1, Integer::sum) == 4) {
          kept[0]++;
          cleanWeeks.put(person, 0);
        }
      } else if (counted[0] > 0) {
        cleanWeeks.put(person, 0);
        if (kept[0] > 0) {
          kept[0]--;
        } else {
          streaks.put(person, 0);
        }
      }
      assertThat(
              jdbc.queryForMap(
                  "SELECT counted, done, streak_after, shields_after FROM weekly_results"
                      + " WHERE household_id=? AND user_id=? AND week_start=?",
                  household,
                  person,
                  week))
          .as("week of %s", week)
          .containsEntry("counted", counted[0])
          .containsEntry("done", counted[1])
          .containsEntry("streak_after", streaks.getOrDefault(person, 0))
          .containsEntry("shields_after", kept[0]);
    }
  }

  /** A person's chores of a week: how many count, and how many they did. */
  private int[] counted(List<Turn> all, LocalDate week, UUID person, Instant before) {
    int[] result = new int[2];
    for (Turn turn : all) {
      Done finish = done.get(turn.id());
      if (finish != null && !finish.at().isBefore(before) && !finish.at().equals(NOW.get())) {
        finish = null;
      }
      boolean whenNeeded = "AS_NEEDED".equals(turn.kind());
      Instant due = missed.getOrDefault(turn.id(), turn.dueAt());
      if (List.of("SKIPPED", "CANCELLED").contains(turn.status())
          || whenNeeded && finish == null && due == null) {
        continue;
      }
      LocalDate dueDay = due == null ? turn.day() : dayOf(due);
      LocalDate counts = whenNeeded && finish != null ? dayOf(finish.at()) : dueDay;
      if (!monday(counts).equals(week)) {
        continue;
      }
      if (finish != null && finish.points().containsKey(person)) {
        result[0]++;
        result[1]++;
      } else if (turn.people().contains(person)
          && !isAway(person, dueDay)
          && (finish == null || due != null && finish.at().isAfter(due))) {
        result[0]++;
      }
    }
    return result;
  }

  // ---- Helpers ---------------------------------------------------------------------------------

  private void createHome(LocalDate start) {
    household = new UUID(random.nextLong(), random.nextLong());
    for (int i = 0; i < 3; i++) {
      UUID id = new UUID(random.nextLong(), random.nextLong());
      jdbc.update(
          "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, 'x', ?)",
          id,
          "home-" + id + "@example.test",
          "Person " + i);
      people.add(id);
    }
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id, progress_enabled)"
            + " VALUES (?, 'Simulated', ?, ?, TRUE)",
        household,
        zone.getId(),
        people.getFirst());
    for (UUID person : people) {
      jdbc.update(
          "INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)"
              + " VALUES (?, ?, ?, 'ACTIVE', ?)",
          household,
          person,
          person.equals(people.getFirst()) ? "OWNER" : "MEMBER",
          NOW.get().atOffset(ZoneOffset.UTC));
    }
    chore("Dishes", "FREQ=DAILY", start, LocalTime.of(20, 0), 2);
    chore("Floors", "FREQ=WEEKLY;BYDAY=SU", start, null, 3);
    chore("Trash", "FREQ=WEEKLY;BYDAY=MO,TH", start, LocalTime.of(9, 0), 1);
    chore("Bills", "FREQ=MONTHLY;BYMONTHDAY=31", start, LocalTime.of(18, 0), 4);
    open("Bins", ScheduleKind.AS_NEEDED, start, 1);
    open("Plants", ScheduleKind.AFTER_COMPLETION, start, 2);
  }

  private void chore(String title, String rule, LocalDate start, LocalTime due, int effort) {
    create(title, effort, rule, start, due, ScheduleKind.CALENDAR, null, null, null);
  }

  private void open(String title, ScheduleKind kind, LocalDate start, int effort) {
    boolean after = kind == ScheduleKind.AFTER_COMPLETION;
    LocalTime due = after ? LocalTime.of(18, 0) : null;
    create(
        title,
        effort,
        null,
        start,
        due,
        kind,
        after ? 3 : null,
        after ? IntervalUnit.DAY : null,
        after ? null : true);
  }

  private void create(
      String title,
      int effort,
      String rule,
      LocalDate start,
      LocalTime due,
      ScheduleKind kind,
      Integer every,
      IntervalUnit unit,
      Boolean backstop) {
    choreService.createChore(
        household,
        new ChoreRequest(
            title,
            null,
            null,
            null,
            effort,
            null,
            false,
            new ChoreScheduleRequest(
                rule,
                null,
                start,
                null,
                due,
                AssignmentStrategy.ROUND_ROBIN,
                null,
                people,
                1,
                kind,
                every,
                unit,
                backstop,
                Boolean.TRUE.equals(backstop) ? 4 : null,
                false,
                null)),
        auth(people.getFirst()));
  }

  private List<Turn> turns(String where) {
    return jdbc.query(
        "SELECT a.*, c.difficulty, ARRAY(SELECT user_id FROM chore_assignment_assignees x"
            + " WHERE x.assignment_id=a.id ORDER BY user_id) people FROM chore_assignments a"
            + " JOIN chores c ON c.id=a.chore_id WHERE a.household_id=? AND "
            + where
            + " ORDER BY a.planned_for, a.title_snapshot, a.created_at",
        (rs, row) -> {
          OffsetDateTime due = rs.getObject("due_at", OffsetDateTime.class);
          return new Turn(
              rs.getObject("id", UUID.class),
              rs.getString("title_snapshot"),
              rs.getString("kind_snapshot"),
              rs.getString("status"),
              rs.getObject("scheduled_for", LocalDate.class),
              rs.getObject("planned_for", LocalDate.class),
              due == null ? null : due.toInstant(),
              rs.getInt("difficulty"),
              List.of((UUID[]) rs.getArray("people").getArray()));
        },
        household);
  }

  /** Everything finishing a chore may change: its turns and everyone's chore points. */
  private Map<String, String> state(String chore) {
    Map<String, String> state = new TreeMap<>();
    turns("a.status<>'CANCELLED' AND a.title_snapshot='" + chore + "'")
        .forEach(turn -> state.put(turn.id().toString(), turn.toString()));
    jdbc.query(
        "SELECT user_id, event_type, SUM(points) n FROM progress_events WHERE household_id=?"
            + " AND event_type<>'QUEST_COMPLETED' GROUP BY 1, 2",
        rs -> {
          state.put(rs.getString(1) + rs.getString(2), rs.getString(3));
        },
        household);
    return state;
  }

  private static long planned(List<Turn> all, String chore, LocalDate day) {
    return all.stream()
        .filter(t -> t.chore().equals(chore) && t.planned().equals(day))
        .filter(t -> !"CANCELLED".equals(t.status()))
        .count();
  }

  private static boolean open(Turn turn, String chore) {
    return turn.chore().equals(chore) && "PENDING".equals(turn.status());
  }

  private static org.assertj.core.data.TemporalUnitOffset within() {
    return new org.assertj.core.data.TemporalUnitWithinOffset(1, ChronoUnit.SECONDS);
  }

  private boolean isAway(UUID person, LocalDate day) {
    return away.stream()
        .anyMatch(
            a -> a.person().equals(person) && !day.isBefore(a.from()) && !day.isAfter(a.until()));
  }

  private LocalDate openWeek() {
    LocalDate monday = monday(dayOf(NOW.get()));
    return NOW.get().isBefore(closes(monday.minusWeeks(1))) ? monday.minusWeeks(1) : monday;
  }

  private Instant closes(LocalDate week) {
    return week.plusWeeks(1).atTime(12, 0).atZone(zone).toInstant();
  }

  private LocalDate dayOf(Instant at) {
    return at.atZone(zone).toLocalDate();
  }

  private static LocalDate monday(LocalDate day) {
    return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
  }

  private boolean chance(int percent) {
    return random.nextInt(100) < percent;
  }

  private void count(String action) {
    actions.merge(action, 1, Integer::sum);
  }

  private Authentication auth(UUID person) {
    return new UsernamePasswordAuthenticationToken("home-" + person + "@example.test", null);
  }

  @AfterEach
  void cleanUp() {
    occurrences.useClock(null);
    awayMode.useClock(null);
    requests.useClock(null);
    NOW.set(Instant.EPOCH);
    jdbc.update(
        "DELETE FROM notifications WHERE recipient_user_id IN"
            + " (SELECT user_id FROM household_memberships WHERE household_id=?)",
        household);
    for (String table :
        List.of(
            "notification_events",
            "activity_events",
            "member_away_periods",
            "chore_requests",
            "board_posts",
            "chore_completions",
            "chore_assignment_assignees",
            "chore_assignments")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id=?", household);
    }
    jdbc.update(
        "DELETE FROM recurring_chore_assignment_announcements WHERE schedule_id IN"
            + " (SELECT id FROM chore_schedules WHERE household_id=?)",
        household);
    for (String table : List.of("chore_schedules", "chores", "household_memberships")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id=?", household);
    }
    jdbc.update("DELETE FROM households WHERE id=?", household);
    for (UUID person : people) {
      jdbc.update("DELETE FROM badge_awards WHERE user_id=?", person);
      jdbc.update("DELETE FROM users WHERE id=?", person);
    }
  }
}
