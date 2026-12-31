package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.board.BoardPostRequest;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreResponse;
import com.dirtyduty.app.dto.household.CreateHouseholdRequest;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.repository.UserRepository;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;

@SpringBootTest
@AutoConfigureMockMvc // the context most integration tests share
class HouseholdAndChoreCapsIntegrationTest {
  @Autowired private HouseholdService households;
  @Autowired private ChoreService chores;
  @Autowired private BoardPostService board;
  @Autowired private UserRepository users;
  @Autowired private JdbcTemplate jdbc;

  private final List<UUID> userIds = new ArrayList<>();

  @AfterEach
  void cleanUp() {
    for (UUID id : userIds) {
      String owned = " IN (SELECT id FROM households WHERE created_by_user_id=?)";
      for (String table :
          List.of(
              "activity_events",
              "chores",
              "chore_categories",
              "household_memberships",
              "board_posts",
              "board_lists")) {
        jdbc.update("DELETE FROM " + table + " WHERE household_id" + owned, id);
      }
      jdbc.update("DELETE FROM households WHERE created_by_user_id=?", id);
    }
    for (UUID id : userIds) jdbc.update("DELETE FROM users WHERE id=?", id);
  }

  @Test
  void concurrentCreatesStopAtTenOwnedHouseholds() throws Exception {
    User owner = createUser();
    for (int i = 0; i < 8; i++) insertHousehold(owner);

    int workers = 5;
    var executor = Executors.newFixedThreadPool(workers);
    int refused = 0;
    try {
      List<Future<?>> creates = new ArrayList<>();
      for (int i = 0; i < workers; i++) {
        creates.add(
            executor.submit(
                () ->
                    households.createHousehold(
                        new CreateHouseholdRequest("New home", "UTC", null), signedIn(owner))));
      }
      for (Future<?> create : creates) {
        try {
          create.get(20, TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException exception) {
          assertThat(exception.getCause())
              .isInstanceOf(InvalidHouseholdException.class)
              .hasMessage("You can own at most 10 households. Transfer or delete one first.");
          refused++;
        }
      }
    } finally {
      executor.shutdownNow();
    }
    assertThat(refused).isEqualTo(3);
    assertThat(ownedBy(owner)).isEqualTo(10);
  }

  @Test
  void aHouseholdCantBeHandedToSomeoneWhoOwnsTenAlready() {
    User owner = createUser();
    User target = createUser();
    UUID household = insertHousehold(owner);
    addMember(household, target, "MEMBER");
    for (int i = 0; i < 9; i++) insertHousehold(target);

    households.transferOwnership(household, target.getId(), signedIn(owner));
    assertThat(ownedBy(target)).isEqualTo(10);

    UUID another = insertHousehold(owner);
    addMember(another, target, "MEMBER");
    assertThatThrownBy(() -> households.transferOwnership(another, target.getId(), signedIn(owner)))
        .isInstanceOf(InvalidHouseholdException.class);
    assertThat(ownedBy(owner)).isEqualTo(1);
  }

  @Test
  void aHouseholdHoldsThreeHundredChoresNotCountingArchivedOnes() {
    User owner = createUser();
    UUID household = insertHousehold(owner);
    insertChores(household, owner, 299, false);
    insertChores(household, owner, 5, true);

    chores.createChore(household, chore("Chore 300", null), signedIn(owner));
    assertThatThrownBy(
            () -> chores.createChore(household, chore("Chore 301", null), signedIn(owner)))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage("A household can have at most 300 chores. Archive one to make room.");
    assertThatThrownBy(
            () -> chores.createChores(household, List.of(chore("Batch", null)), signedIn(owner)))
        .isInstanceOf(InvalidHouseholdException.class);
  }

  @Test
  void longNotesAreRefusedUnlessTheyWereAlreadyThere() {
    User owner = createUser();
    UUID household = insertHousehold(owner);
    Authentication auth = signedIn(owner);
    String tooLong = "a".repeat(2001);

    assertThatThrownBy(() -> chores.createChore(household, chore("Bins", tooLong), auth))
        .isInstanceOf(InvalidHouseholdException.class)
        .hasMessage("Notes can be at most 2000 characters.");
    ChoreResponse saved = chores.createChore(household, chore("Bins", "a".repeat(2000)), auth);

    // Notes saved before the limit: another edit keeps them, but they can't be replaced by others.
    jdbc.update("UPDATE chores SET description=? WHERE id=?", tooLong, saved.id());
    ChoreResponse renamed =
        chores.updateChore(household, saved.id(), chore("Bins out", tooLong), auth);
    assertThat(renamed.title()).isEqualTo("Bins out");
    assertThat(renamed.description()).isEqualTo(tooLong);
    assertThatThrownBy(
            () ->
                chores.updateChore(
                    household, saved.id(), chore("Bins out", "b".repeat(2001)), auth))
        .isInstanceOf(InvalidHouseholdException.class);
  }

  @Test
  void sentAgainAfterALostAnswerNothingIsSavedTwice() {
    User owner = createUser();
    Authentication auth = signedIn(owner);
    CreateHouseholdRequest home = new CreateHouseholdRequest(" Our home ", "UTC", null);

    // Not saved the first time: "again" saves it. Saved: "again" answers with what is there.
    UUID household = households.createHousehold(home, auth, 5).id();
    assertThat(households.createHousehold(home, auth, 5).id()).isEqualTo(household);
    UUID bins = chores.createChore(household, chore("Bins", null), auth, 5).id();
    assertThat(chores.createChore(household, chore(" Bins ", null), auth, 5).id()).isEqualTo(bins);
    BoardPostRequest tap =
        new BoardPostRequest(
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
    UUID post = board.create(household, tap, auth, 5).id();
    assertThat(board.create(household, tap, auth, 5).id()).isEqualTo(post);

    // Several at once: all of them, or none of them were saved.
    List<ChoreRequest> basics = List.of(chore("Dishes", null), chore("Dishes", null));
    List<UUID> dishes = ids(chores.createChores(household, basics, auth, 5));
    assertThat(dishes).doesNotHaveDuplicates();
    assertThat(ids(chores.createChores(household, basics, auth, 5)))
        .containsExactlyInAnyOrderElementsOf(dishes);

    // Saved before this one was first sent: another chore or post that has the same name.
    jdbc.update("UPDATE chores SET created_at=created_at - interval '1 minute' WHERE id=?", bins);
    jdbc.update(
        "UPDATE board_posts SET created_at=created_at - interval '1 minute' WHERE id=?", post);
    UUID secondBins = chores.createChore(household, chore("Bins", null), auth, 5).id();
    UUID secondPost = board.create(household, tap, auth, 5).id();
    assertThat(secondBins).isNotEqualTo(bins);
    assertThat(secondPost).isNotEqualTo(post);

    // The same words sent as something new are something new.
    assertThat(chores.createChore(household, chore("Bins", null), auth).id())
        .isNotIn(bins, secondBins);
    assertThat(board.create(household, tap, auth).id()).isNotIn(post, secondPost);
    assertThat(households.createHousehold(home, auth).id()).isNotEqualTo(household);
  }

  private static List<UUID> ids(List<ChoreResponse> chores) {
    return chores.stream().map(ChoreResponse::id).toList();
  }

  private static ChoreRequest chore(String title, String description) {
    return new ChoreRequest(title, description, null, null, null, null, null, null);
  }

  private static Authentication signedIn(User user) {
    return UsernamePasswordAuthenticationToken.authenticated(user.getEmail(), null, List.of());
  }

  private User createUser() {
    User user = new User();
    user.setEmail("caps-" + UUID.randomUUID() + "@example.com");
    user.setDisplayName("Test User");
    user.setTimezone("UTC");
    user.setAccountStatus(AccountStatus.ACTIVE);
    user.setEmailVerifiedAt(OffsetDateTime.now(ZoneOffset.UTC));
    User saved = users.saveAndFlush(user);
    userIds.add(saved.getId());
    return saved;
  }

  private UUID insertHousehold(User owner) {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id) VALUES (?, 'Home', 'UTC', ?)",
        id,
        owner.getId());
    addMember(id, owner, "OWNER");
    return id;
  }

  private void addMember(UUID household, User user, String role) {
    jdbc.update(
        """
        INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
        VALUES (?, ?, ?, 'ACTIVE', NOW())
        """,
        household,
        user.getId(),
        role);
  }

  private void insertChores(UUID household, User creator, int count, boolean archived) {
    jdbc.update(
        """
        INSERT INTO chores (id, household_id, title, created_by_user_id, archived_at)
        SELECT gen_random_uuid(), ?, 'Chore ' || n, ?, CASE WHEN ? THEN NOW() END
        FROM generate_series(1, ?) n
        """,
        household,
        creator.getId(),
        archived,
        count);
  }

  private int ownedBy(User user) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM household_memberships WHERE user_id=? AND role='OWNER' AND status='ACTIVE'",
        Integer.class,
        user.getId());
  }
}
