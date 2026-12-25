package com.dirtyduty.app.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.notification.NotificationNames;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Past notifications stop naming someone who left or deleted their account, by full or first name,
 * and only them: here a housemate has the same first name.
 */
@SpringBootTest
class FormerMemberNamesIntegrationTest {
  private final AtomicInteger blocker = new AtomicInteger();
  @Autowired private PlatformTransactionManager transactionManager;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private AuthService authService;
  @Autowired private HouseholdSettingsService settingsService;
  @Autowired private ProfileService profiles;
  @Autowired private com.dirtyduty.app.progress.ThanksPushService thanksPush;

  private final List<UUID> userIds = new ArrayList<>();
  private UUID household;
  private UUID owner;
  private UUID samLee;
  private UUID samRoy;

  @BeforeEach
  void setUp() {
    owner = user("Olive Oak");
    samLee = user("Sam Lee");
    samRoy = user("Sam Roy");
    household = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO households (id, name, timezone, created_by_user_id)"
            + " VALUES (?, 'Elm', 'UTC', ?)",
        household,
        owner);
    member(owner, "OWNER");
    member(samLee, "MEMBER");
    member(samRoy, "MEMBER");
  }

  @AfterEach
  void cleanUp() {
    jdbc.update(
        "DELETE FROM notifications WHERE event_id IN "
            + "(SELECT id FROM notification_events WHERE household_id=?)",
        household);
    jdbc.update("DELETE FROM notification_events WHERE household_id=?", household);
    jdbc.update("DELETE FROM activity_events WHERE household_id=?", household);
    jdbc.update("DELETE FROM thanks_push_days WHERE household_id=?", household);
    jdbc.update("DELETE FROM thanks WHERE household_id=?", household);
    jdbc.update("DELETE FROM household_memberships WHERE household_id=?", household);
    jdbc.update("DELETE FROM households WHERE id=?", household);
    for (UUID user : userIds) jdbc.update("DELETE FROM users WHERE id=?", user);
  }

  @Test
  void theirOwnNoticesLoseBothNamesAndAnotherSamKeepsTheirs() {
    UUID first = notice("CHORE_COMPLETED", samLee, null, "Chore completed", "Sam completed Bins");
    UUID full =
        notice(
            "HOUSEHOLD_JOINED", samLee, null, "Household update", "Sam Lee joined your household");
    UUID swap =
        notice(
            "REQUEST_SWAP_ASK",
            samLee,
            null,
            "Sam wants to swap",
            "You do Dishes (Thu), Sam does your Bins (Fri).");
    // The post's own words stay as Sam typed them.
    UUID post = notice("BOARD_POST_NEW", samLee, null, "Sam posted", "Sam completed the quiz");
    UUID otherSam =
        notice("CHORE_COMPLETED", samRoy, null, "Chore completed", "Sam completed Dishes");
    UUID thanks = thanksFrom(samLee, "Sam Lee, Sam Roy and 2 more. See who on Home.");

    settingsService.leave(household, null, auth(samLee));

    assertThat(words(first)).isEqualTo("Chore completed|Former member completed Bins");
    assertThat(words(full)).isEqualTo("Household update|Former member joined your household");
    assertThat(words(swap))
        .isEqualTo(
            "Former member wants to swap|You do Dishes (Thu), Former member does your Bins (Fri).");
    assertThat(words(post)).isEqualTo("Former member posted|Sam completed the quiz");
    assertThat(words(otherSam)).isEqualTo("Chore completed|Sam completed Dishes");
    assertThat(words(thanks))
        .isEqualTo(
            "4 people thanked you today|Former member, Sam Roy and 2 more. See who on Home.");
  }

  @Test
  void deletingTheAccountLaterAlsoClearsTheNoticeThatTheyLeft() {
    settingsService.leave(household, null, auth(samLee));
    assertThat(leftNotices()).containsOnly("Sam Lee is no longer in Elm.");

    String email = email(samLee);
    authService.deleteAccount(email, null, email, true);

    assertThat(leftNotices()).isNotEmpty().containsOnly("Former member is no longer in Elm.");
  }

  /** The notice that they left still has the old name when they rename themselves afterwards. */
  @Test
  void aNameChangedAfterLeavingIsClearedToo() {
    UUID done = notice("CHORE_COMPLETED", samLee, null, "Chore completed", "Sam completed Bins");
    UUID otherSam =
        notice("CHORE_COMPLETED", samRoy, null, "Chore completed", "Sam completed Dishes");
    UUID thanks = thanksFrom(samLee, "Sam Lee and Sam Roy. See who on Home.");
    var renamed = new com.dirtyduty.app.dto.profile.UpdateProfileRequest("Kim Lee");
    profiles.update(renamed, auth(samLee));
    assertThat(words(done)).isEqualTo("Chore completed|Kim completed Bins");
    assertThat(words(otherSam)).isEqualTo("Chore completed|Sam completed Dishes");
    assertThat(words(thanks)).endsWith("|Kim Lee and Sam Roy. See who on Home.");

    settingsService.leave(household, null, auth(samLee));
    profiles.update(
        new com.dirtyduty.app.dto.profile.UpdateProfileRequest("Max Lee"), auth(samLee));
    assertThat(words(done)).isEqualTo("Chore completed|Former member completed Bins");
    String email = email(samLee);
    authService.deleteAccount(email, null, email, true);

    assertThat(leftNotices()).isNotEmpty().containsOnly("Former member is no longer in Elm.");
  }

  /** "... and 2 more" doesn't name a later sender, who may share a name with one it does. */
  @Test
  void leavingDoesNotRenameAnotherSenderWithTheSameFullName() {
    UUID namesake = user("Sam Lee");
    member(namesake, "MEMBER");
    thanksFrom(samLee, "earlier");
    thanksFrom(samRoy, "earlier");
    UUID thanks = thanksFrom(namesake, "Sam Lee, Sam Roy and 2 more. See who on Home.");

    settingsService.leave(household, null, auth(namesake));
    assertThat(words(thanks)).endsWith("|Sam Lee, Sam Roy and 2 more. See who on Home.");

    settingsService.leave(household, null, auth(samLee));
    assertThat(words(thanks)).endsWith("|Former member, Sam Roy and 2 more. See who on Home.");
  }

  /** Three senders are all named; the chore's own words don't make it "... and 2 more". */
  @Test
  void aThirdSenderIsClearedWhateverTheChoreIsCalled() {
    thanksFrom(samRoy, "earlier");
    UUID kim = user("Kim Moss");
    member(kim, "MEMBER");
    thanksFrom(kim, "earlier");
    UUID thanks =
        thanksFrom(samLee, "Sam Roy, Kim Moss and Sam Lee, for Apples and 2 more, for tea");
    jdbc.update("UPDATE notifications SET title='3 people thanked you today' WHERE id=?", thanks);

    settingsService.leave(household, null, auth(samLee));

    assertThat(words(thanks))
        .endsWith("|Sam Roy, Kim Moss and Former member, for Apples and 2 more, for tea");
  }

  /** A push that is sent again is worded again, from the thanks as they are then. */
  @Test
  void aRetriedThanksPushDoesNotNameSomeoneWhoLeft() {
    thanksFrom(samLee, "earlier");
    thanksFrom(samRoy, "earlier");
    UUID day =
        jdbc.queryForObject(
            """
            INSERT INTO thanks_push_days (user_id, local_date, household_id, send_at)
            VALUES (?, (NOW() AT TIME ZONE 'UTC')::date, ?, NOW()) RETURNING id
            """,
            UUID.class,
            owner,
            household);
    assertThat(thanksPush.compose(day).orElseThrow().message()).startsWith("Sam Lee and Sam Roy");

    settingsService.leave(household, null, auth(samLee));

    assertThat(thanksPush.compose(day).orElseThrow().message())
        .startsWith("Former member and Sam Roy");
  }

  @Test
  void aChoreTitleThatReadsLikeANameStays() {
    UUID reminder =
        notice(
            "CHORE_OVERDUE",
            samLee,
            null,
            "Sam completed the quiz still needs doing",
            "Sam asked for this to be done.");
    settingsService.leave(household, null, auth(samLee));
    assertThat(words(reminder))
        .isEqualTo(
            "Sam completed the quiz still needs doing|Former member asked for this to be done.");
  }

  /**
   * The old notices in a household they already left are changed under that household's lock, so
   * two former housemates deleting their accounts at once can't wait for each other.
   */
  @Test
  void deletingTheAccountWaitsForAHouseholdTheyAlreadyLeft() throws Exception {
    settingsService.leave(household, null, auth(samLee));
    String email = email(samLee);
    CountDownLatch locked = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    try (var executor = Executors.newFixedThreadPool(2)) {
      var holder =
          executor.submit(
              () ->
                  new TransactionTemplate(transactionManager)
                      .execute(
                          status -> {
                            Integer pid =
                                jdbc.queryForObject("SELECT pg_backend_pid()", Integer.class);
                            jdbc.queryForList(
                                "SELECT id FROM households WHERE id=? FOR UPDATE", household);
                            blocker.set(pid);
                            locked.countDown();
                            await(release);
                            return pid;
                          }));
      try {
        assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();
        var deletion = executor.submit(() -> authService.deleteAccount(email, null, email, true));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (waitingFor(blocker.get()) == 0 && System.nanoTime() < deadline) Thread.sleep(20);
        assertThat(waitingFor(blocker.get())).isEqualTo(1);
        // It holds nothing of its own yet: the user row is still free.
        assertThat(
                jdbc.queryForList(
                    "SELECT id FROM users WHERE id=? FOR UPDATE NOWAIT", UUID.class, samLee))
            .hasSize(1);
        release.countDown();
        deletion.get(20, TimeUnit.SECONDS);
      } finally {
        release.countDown();
      }
      holder.get(10, TimeUnit.SECONDS);
    }
    assertThat(leftNotices()).isNotEmpty().containsOnly("Former member is no longer in Elm.");
  }

  private int waitingFor(int pid) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))",
        Integer.class,
        pid);
  }

  private static void await(CountDownLatch latch) {
    try {
      if (!latch.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("Not released.");
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(exception);
    }
  }

  /** Every stored template that names a person has its words in NotificationNames. */
  @Test
  void everyTemplateThatNamesSomeoneIsCovered() {
    List<String> missed = new ArrayList<>();
    int checked = 0;
    for (Map<String, Object> template :
        jdbc.queryForList(
            "SELECT event_type, title_template, message_template FROM notification_templates")) {
      for (String column : List.of("title_template", "message_template")) {
        String text = (String) template.get(column);
        if (!text.matches("(?s).*\\{(user_name|member_name|flagged_by)}.*")) continue;
        checked++;
        String filled =
            text.replaceAll("\\{(user_name|member_name|flagged_by)}", "Zoë")
                .replaceAll("\\{(request|other)_when}", "Thu")
                .replaceAll("\\{[a-z_]+}", "Bins");
        String type = (String) template.get("event_type");
        String cleared =
            column.equals("title_template")
                ? NotificationNames.replaceInTitle(type, filled, "Zoë Quill", "Former member")
                : NotificationNames.replaceInMessage(type, filled, "Zoë Quill", "Former member");
        if (cleared.contains("Zoë")) missed.add(type + ": " + filled);
      }
    }
    assertThat(missed).isEmpty();
    assertThat(checked).isGreaterThan(15);
  }

  private List<String> leftNotices() {
    return jdbc.queryForList(
        """
        SELECT n.message FROM notifications n JOIN notification_events e ON e.id=n.event_id
        WHERE e.household_id=? AND n.type='HOUSEHOLD_MEMBER_LEFT'
        """,
        String.class,
        household);
  }

  private String words(UUID notification) {
    return jdbc.queryForObject(
        "SELECT title || '|' || message FROM notifications WHERE id=?", String.class, notification);
  }

  private UUID thanksFrom(UUID sender, String message) {
    jdbc.update(
        """
        INSERT INTO thanks (household_id, sender_user_id, recipient_user_id, source_type,
                            source_id, sticker_key)
        VALUES (?, ?, ?, 'COMPLETION', ?, 'chefs_kiss')
        """,
        household,
        sender,
        owner,
        UUID.randomUUID());
    return notice("THANKS_RECEIVED", null, null, "4 people thanked you today", message);
  }

  private UUID notice(String type, UUID actor, UUID subject, String title, String message) {
    UUID event = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO notification_events (id, event_type, actor_user_id, subject_user_id,
                                         household_id, title, message, category)
        VALUES (?, ?, ?, ?, ?, ?, ?, 'HOUSEHOLD')
        """,
        event,
        type,
        actor,
        subject,
        household,
        title,
        message);
    UUID id = UUID.randomUUID();
    jdbc.update(
        """
        INSERT INTO notifications (id, event_id, recipient_user_id, type, category, title, message,
                                   deduplication_key, sent_at, status)
        VALUES (?, ?, ?, ?, 'HOUSEHOLD', ?, ?, ?, NOW(), 'SENT')
        """,
        id,
        event,
        owner,
        type,
        title,
        message,
        "former-" + id);
    return id;
  }

  private UUID user(String name) {
    UUID id = UUID.randomUUID();
    userIds.add(id);
    jdbc.update(
        "INSERT INTO users (id, email, password_hash, display_name) VALUES (?, ?, NULL, ?)",
        id,
        "former-" + id + "@example.test",
        name);
    return id;
  }

  private void member(UUID user, String role) {
    jdbc.update(
        """
        INSERT INTO household_memberships (household_id, user_id, role, status, joined_at)
        VALUES (?, ?, ?, 'ACTIVE', NOW())
        """,
        household,
        user,
        role);
  }

  private String email(UUID user) {
    return jdbc.queryForObject("SELECT email FROM users WHERE id=?", String.class, user);
  }

  private org.springframework.security.core.Authentication auth(UUID user) {
    return org.springframework.security.authentication.UsernamePasswordAuthenticationToken
        .authenticated(email(user), null, List.of());
  }
}
