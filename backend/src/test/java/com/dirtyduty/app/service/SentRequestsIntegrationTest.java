package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.board.BoardPostRequest;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreResponse;
import com.dirtyduty.app.dto.household.CreateHouseholdRequest;
import com.dirtyduty.app.dto.household.DeleteHouseholdRequest;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.entity.enums.HouseholdRole;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.RemovedSinceException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import com.dirtyduty.app.repository.UserRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Clock;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

/** A key for each save: the same key never saves twice ({@link SentRequests}). */
@SpringBootTest
@AutoConfigureMockMvc
class SentRequestsIntegrationTest {
  private static final CreateHouseholdRequest HOME =
      new CreateHouseholdRequest("Our home", "UTC", null);

  @Autowired private HouseholdService households;
  @Autowired private ChoreService chores;
  @Autowired private BoardPostService board;
  @Autowired private LegalAcceptanceService legalAcceptance;
  @Autowired private UserRepository users;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private MockMvc mvc;

  private final List<UUID> userIds = new ArrayList<>();
  private User owner;
  private Authentication auth;
  private UUID household;

  /** One of the four kinds of save: what it makes, as ids. */
  private record Save(String name, java.util.function.Function<UUID, List<UUID>> withKey) {}

  @BeforeEach
  void setUp() {
    owner = createUser();
    auth = signedIn(owner);
    household = households.createHousehold(HOME, auth).id();
  }

  @AfterEach
  void cleanUp() {
    for (UUID id : userIds) {
      for (UUID home :
          jdbc.queryForList(
              "SELECT id FROM households WHERE created_by_user_id=?", UUID.class, id)) {
        delete(home);
      }
    }
    for (UUID id : userIds) jdbc.update("DELETE FROM users WHERE id=?", id);
  }

  private List<Save> saves() {
    return List.of(
        new Save("chore", key -> List.of(chores.createChore(household, chore(), auth, key).id())),
        new Save(
            "chores",
            key ->
                chores.createChores(household, List.of(chore(), chore()), auth, key).stream()
                    .map(ChoreResponse::id)
                    .toList()),
        new Save("post", key -> List.of(board.create(household, tap(), auth, key).id())),
        new Save("household", key -> List.of(households.createHousehold(HOME, auth, key).id())));
  }

  @Test
  void theSameKeySavesOnceAndAnotherKeyOrNoneSavesAnew() {
    for (Save save : saves()) {
      UUID key = UUID.randomUUID();
      List<UUID> first = save.withKey().apply(key);
      // However long the second try was on its way.
      jdbc.update(
          "UPDATE sent_requests SET created_at=created_at - interval '30 hours' WHERE user_id=?",
          owner.getId());
      assertThat(save.withKey().apply(key)).as(save.name()).isEqualTo(first);
      assertThat(save.withKey().apply(UUID.randomUUID()))
          .as(save.name())
          .doesNotContainAnyElementsOf(first);
      assertThat(save.withKey().apply(null)).as(save.name()).doesNotContainAnyElementsOf(first);
      // Someone else's key never answers for this person.
      assertThat(
              jdbc.queryForList(
                  "SELECT user_id FROM sent_requests WHERE request_key=?", UUID.class, key))
          .containsExactly(owner.getId());
    }
  }

  @Test
  void twoRequestsWithTheSameKeyAtTheSameMomentGetTheSameAnswer() throws Exception {
    for (Save save : saves()) {
      for (int round = 0; round < 5; round++) {
        UUID key = UUID.randomUUID();
        List<Object> answers = atOnce(() -> save.withKey().apply(key), 4);
        assertThat(answers.stream().distinct()).as(save.name()).hasSize(1);
        assertThat(answers.getFirst()).isInstanceOf(List.class);
      }
    }
    assertThat(count("chores")).isEqualTo(5 + 10);
    assertThat(count("board_posts")).isEqualTo(5);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM households WHERE created_by_user_id=?",
                Integer.class,
                owner.getId()))
        .isEqualTo(1 + 5);
  }

  @Test
  void aKeyThatSavedSomethingElseOrInAnotherHouseholdIsRefused() throws Exception {
    UUID other = households.createHousehold(HOME, auth).id();
    List<Save> saves = saves();
    for (Save save : saves) {
      UUID key = UUID.randomUUID();
      save.withKey().apply(key);
      for (Save another : saves) {
        if (another != save) {
          assertThatThrownBy(() -> another.withKey().apply(key))
              .as(save.name() + ", then " + another.name())
              .isInstanceOf(DuplicateResourceException.class);
        }
      }
    }
    UUID key = UUID.randomUUID();
    chores.createChore(household, chore(), auth, key);
    assertThatThrownBy(() -> chores.createChore(other, chore(), auth, key))
        .isInstanceOf(DuplicateResourceException.class);

    // Also at the same moment, where the two households don't wait for each other.
    for (int round = 0; round < 5; round++) {
      UUID shared = UUID.randomUUID();
      int before = count("chores") + countIn(other);
      var homes = List.of(household, other).iterator();
      List<Object> answers =
          atOnce(
              () -> {
                UUID home;
                synchronized (homes) {
                  home = homes.next();
                }
                return chores.createChore(home, chore(), auth, shared).id();
              },
              2);
      assertThat(answers).filteredOn(UUID.class::isInstance).hasSize(1);
      assertThat(answers).filteredOn(DuplicateResourceException.class::isInstance).hasSize(1);
      assertThat(count("chores") + countIn(other)).isEqualTo(before + 1);
    }
  }

  @Test
  void whatWasRemovedSinceIsNotMadeAgain() {
    UUID choreKey = UUID.randomUUID();
    UUID choresKey = UUID.randomUUID();
    UUID postKey = UUID.randomUUID();
    UUID homeKey = UUID.randomUUID();
    UUID bins = chores.createChore(household, chore(), auth, choreKey).id();
    List<ChoreResponse> two =
        chores.createChores(household, List.of(chore(), chore()), auth, choresKey);
    UUID post = board.create(household, tap(), auth, postKey).id();
    UUID home = households.createHousehold(HOME, auth, homeKey).id();

    chores.archiveChore(household, bins, auth);
    chores.archiveChore(household, two.getFirst().id(), auth);
    board.delete(household, post, null, auth);
    households.deleteHousehold(
        home, new DeleteHouseholdRequest("Our home", null), auth, true, "test");

    // One of the two is still there.
    assertThat(chores.createChores(household, List.of(chore(), chore()), auth, choresKey))
        .extracting(ChoreResponse::id)
        .containsExactly(two.getLast().id());
    chores.archiveChore(household, two.getLast().id(), auth);

    assertThatThrownBy(() -> chores.createChore(household, chore(), auth, choreKey))
        .isInstanceOf(RemovedSinceException.class)
        .hasMessage("This was saved, and has been removed since.");
    assertThatThrownBy(
            () -> chores.createChores(household, List.of(chore(), chore()), auth, choresKey))
        .isInstanceOf(RemovedSinceException.class);
    assertThatThrownBy(() -> board.create(household, tap(), auth, postKey))
        .isInstanceOf(RemovedSinceException.class);
    assertThatThrownBy(() -> households.createHousehold(HOME, auth, homeKey))
        .isInstanceOf(RemovedSinceException.class);
    assertThat(count("board_posts")).isZero();
  }

  @Test
  void someoneWhoLeftTheHomeGetsNothingBack() {
    UUID homeKey = UUID.randomUUID();
    UUID home = households.createHousehold(HOME, auth, homeKey).id();
    UUID choreKey = UUID.randomUUID();
    UUID postKey = UUID.randomUUID();
    chores.createChore(home, chore(), auth, choreKey);
    board.create(home, tap(), auth, postKey);
    User next = createUser();
    addMember(home, next);
    households.transferOwnership(home, next.getId(), auth);

    // Still there, but no longer the owner: the answer says so.
    assertThat(households.createHousehold(HOME, auth, homeKey).currentUserRole())
        .isNotEqualTo(HouseholdRole.OWNER);

    households.removeMember(home, owner.getId(), signedIn(next));
    assertThatThrownBy(() -> households.createHousehold(HOME, auth, homeKey))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    assertThatThrownBy(() -> chores.createChore(home, chore(), auth, choreKey))
        .isInstanceOf(HouseholdAccessDeniedException.class);
    assertThatThrownBy(() -> board.create(home, tap(), auth, postKey))
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessage("Household was not found.");
  }

  @Test
  void aRefusedSaveLeavesNoKeyBehind() {
    UUID key = UUID.randomUUID();
    ChoreRequest tooLong =
        new ChoreRequest("Bins", "a".repeat(2001), null, null, null, null, null, null);
    assertThatThrownBy(() -> chores.createChore(household, tooLong, auth, key))
        .isInstanceOf(RuntimeException.class);
    assertThat(chores.createChore(household, chore(), auth, key).title()).isEqualTo("Bins");
  }

  @Test
  void theHeaderIsOptionalAndNeverStopsASave() throws Exception {
    String path = "/api/households/" + household + "/board/posts";
    String body = "{\"type\":\"PROBLEM\",\"title\":\"Tap drips\",\"notify\":\"NONE\"}";
    // None (and the old "again", ignored), and three that aren't keys.
    mvc.perform(json(path + "?again=5", body)).andExpect(status().isCreated());
    for (String malformed : List.of("", "not a key", "1-1-1-1-1")) {
      mvc.perform(json(path, body).header(SentRequests.HEADER, malformed))
          .andExpect(status().isCreated());
    }
    assertThat(count("board_posts")).isEqualTo(4);

    String key = UUID.randomUUID().toString();
    for (int i = 0; i < 2; i++) {
      mvc.perform(json(path, body).header(SentRequests.HEADER, key))
          .andExpect(status().isCreated());
    }
    assertThat(count("board_posts")).isEqualTo(5);
    jdbc.update("DELETE FROM board_posts WHERE household_id=?", household);
    mvc.perform(json(path, body).header(SentRequests.HEADER, key))
        .andExpect(status().isGone())
        .andExpect(jsonPath("$.message").value(RemovedSinceException.MESSAGE));
  }

  @Test
  void theAppOnAnotherLocalAddressMaySendTheHeader() throws Exception {
    mvc.perform(
            options("/api/households")
                .header("Origin", "http://localhost:3000")
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", SentRequests.HEADER))
        .andExpect(status().isOk())
        .andExpect(header().string("Access-Control-Allow-Headers", SentRequests.HEADER));
  }

  @Test
  void keysAreDeletedAfterTwoDays() {
    UUID old = UUID.randomUUID();
    UUID recent = UUID.randomUUID();
    chores.createChore(household, chore(), auth, old);
    chores.createChore(household, chore(), auth, recent);
    jdbc.update(
        "UPDATE sent_requests SET created_at=now() - interval '49 hours' WHERE request_key=?", old);
    jdbc.update(
        "UPDATE sent_requests SET created_at=now() - interval '47 hours' WHERE request_key=?",
        recent);

    new SentRequestRetention(jdbc, transactionManager, Clock.systemUTC(), true).run();

    assertThat(
            jdbc.queryForList(
                "SELECT request_key FROM sent_requests WHERE user_id=?", UUID.class, owner.getId()))
        .containsExactly(recent);
  }

  // ---- Helpers ----------------------------------------------------------------------------------

  /** Each answer, or what it threw. */
  private static List<Object> atOnce(Callable<?> call, int times) throws Exception {
    CyclicBarrier start = new CyclicBarrier(times);
    var executor = Executors.newFixedThreadPool(times);
    try {
      List<Future<Object>> calls = new ArrayList<>();
      for (int i = 0; i < times; i++) {
        calls.add(
            executor.submit(
                () -> {
                  start.await(10, TimeUnit.SECONDS);
                  try {
                    return call.call();
                  } catch (RuntimeException refused) {
                    return refused;
                  }
                }));
      }
      List<Object> answers = new ArrayList<>();
      for (Future<Object> each : calls) answers.add(each.get(20, TimeUnit.SECONDS));
      return answers;
    } finally {
      executor.shutdownNow();
    }
  }

  private org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder json(
      String path, String body) throws Exception {
    MockHttpServletResponse answer =
        mvc.perform(get("/api/auth/csrf")).andExpect(status().isOk()).andReturn().getResponse();
    CsrfResponse csrf =
        new ObjectMapper().readValue(answer.getContentAsString(), CsrfResponse.class);
    return post(path)
        .with(user(owner.getEmail()))
        .cookie(answer.getCookie("SESSION"))
        .header(csrf.headerName(), csrf.token())
        .contentType(MediaType.APPLICATION_JSON)
        .content(body);
  }

  private int count(String table) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM " + table + " WHERE household_id=?", Integer.class, household);
  }

  private int countIn(UUID home) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM chores WHERE household_id=?", Integer.class, home);
  }

  private static ChoreRequest chore() {
    return new ChoreRequest("Bins", null, null, null, null, null, null, null);
  }

  private static BoardPostRequest tap() {
    return new BoardPostRequest(
        "PROBLEM",
        "Tap drips",
        null,
        null,
        null,
        null,
        false,
        "NONE",
        null,
        false,
        null,
        null,
        null);
  }

  private static Authentication signedIn(User user) {
    return UsernamePasswordAuthenticationToken.authenticated(user.getEmail(), null, List.of());
  }

  private void addMember(UUID home, User user) {
    jdbc.update(
        """
        INSERT INTO household_memberships (id, household_id, user_id, role, status, joined_at)
        VALUES (gen_random_uuid(), ?, ?, 'MEMBER', 'ACTIVE', now())
        """,
        home,
        user.getId());
  }

  private void delete(UUID home) {
    for (String table :
        List.of(
            "activity_events",
            "chores",
            "chore_categories",
            "household_memberships",
            "board_posts",
            "board_lists")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id=?", home);
    }
    jdbc.update("DELETE FROM households WHERE id=?", home);
  }

  private User createUser() {
    User user = new User();
    user.setEmail("sent-" + UUID.randomUUID() + "@example.com");
    user.setDisplayName("Test User");
    user.setTimezone("UTC");
    user.setAccountStatus(AccountStatus.ACTIVE);
    user.setEmailVerifiedAt(OffsetDateTime.now(ZoneOffset.UTC));
    legalAcceptance.acceptForRegistration(user);
    User saved = users.saveAndFlush(user);
    userIds.add(saved.getId());
    return saved;
  }
}
