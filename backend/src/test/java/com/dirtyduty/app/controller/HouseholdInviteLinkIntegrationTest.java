package com.dirtyduty.app.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.service.AuthService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

@SpringBootTest
@AutoConfigureMockMvc
class HouseholdInviteLinkIntegrationTest {

  private static final String EMAIL_PREFIX = "linktest-";
  private static final String GENERIC_MESSAGE = "This invite link doesn't work.";

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private UserRepository userRepository;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private javax.sql.DataSource dataSource;
  @Autowired private com.dirtyduty.app.notification.NotificationEngine notificationEngine;

  @MockitoBean private WebPushClient webPushClient;

  private final ObjectMapper objectMapper = new ObjectMapper();

  /** Each test calls from its own address, so per-IP limits never leak between tests. */
  private String sourceIp;

  @BeforeEach
  void setUp() {
    ThreadLocalRandom random = ThreadLocalRandom.current();
    sourceIp = "10." + random.nextInt(256) + "." + random.nextInt(256) + "." + random.nextInt(256);
    clearData();
  }

  @AfterEach
  void tearDown() {
    clearData();
  }

  @Test
  void anyActiveMemberGetsTheSameLinkAndOnlyItsHashIsStored() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Link Home");
    Session member = login("member");
    String token = getLink(owner, householdId);
    joinByLink(member, token).andExpect(status().isOk());

    assertThat(getLink(member, householdId)).isEqualTo(token);
    assertThat(token).matches("[A-Za-z0-9_-]{43}");
    String stored =
        jdbc.queryForObject(
            "SELECT invite_link_hash FROM households WHERE id=?", String.class, householdId);
    assertThat(stored).isEqualTo(sha256(token)).isNotEqualTo(token);
    mockMvc
        .perform(get(linkPath(householdId)).cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.url").value(org.hamcrest.Matchers.endsWith("/join/" + token)));
  }

  @Test
  void nonMembersAndFormerMembersCannotGetTheLink() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Private Home");
    Session stranger = login("stranger");

    mockMvc
        .perform(get(linkPath(householdId)).cookie(stranger.cookie()))
        .andExpect(status().isForbidden());
    mockMvc.perform(get(linkPath(householdId))).andExpect(status().isUnauthorized());
  }

  @Test
  void aMemberRemovedWhileAskingForTheLinkGetsNoToken() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Locked Home");
    Session member = login("member");
    joinByLink(member, getLink(owner, householdId)).andExpect(status().isOk());

    // Another transaction removes the member and resets the link while holding the household
    // lock, as removeMember and resetLink do. Asking for the link meanwhile must wait for it.
    var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
    try (java.sql.Connection remover = dataSource.getConnection()) {
      remover.setAutoCommit(false);
      int removerPid;
      try (var pid = remover.prepareStatement("SELECT pg_backend_pid()");
          var rows = pid.executeQuery()) {
        rows.next();
        removerPid = rows.getInt(1);
      }
      try (var lock = remover.prepareStatement("SELECT id FROM households WHERE id=? FOR UPDATE");
          var remove =
              remover.prepareStatement(
                  "UPDATE household_memberships SET status='REMOVED', left_at=NOW(),"
                      + " removed_at_link_version=1 WHERE household_id=? AND user_id=?");
          var resetLink =
              remover.prepareStatement(
                  "UPDATE households SET invite_link_version=invite_link_version+1,"
                      + " invite_link_hash=NULL WHERE id=?")) {
        lock.setObject(1, householdId);
        lock.executeQuery().close();
        remove.setObject(1, householdId);
        remove.setObject(2, member.userId());
        remove.executeUpdate();
        resetLink.setObject(1, householdId);
        resetLink.executeUpdate();
      }

      var asked =
          executor.submit(
              () ->
                  mockMvc
                      .perform(get(linkPath(householdId)).cookie(member.cookie()))
                      .andReturn()
                      .getResponse()
                      .getStatus());
      awaitBlockedBy(removerPid, asked);
      remover.commit();
      assertThat(asked.get(10, TimeUnit.SECONDS)).isEqualTo(403);
    } finally {
      executor.shutdownNow();
    }
  }

  @Test
  void onlyOwnerAndAdminCanResetAndTheOldLinkStopsWorking() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Reset Home");
    Session admin = login("admin");
    Session member = login("member");
    Session newcomer = login("newcomer");
    String first = getLink(owner, householdId);
    joinByLink(admin, first).andExpect(status().isOk());
    joinByLink(member, first).andExpect(status().isOk());
    jdbc.update(
        "UPDATE household_memberships SET role='ADMIN' WHERE household_id=? AND user_id=?",
        householdId,
        admin.userId());

    reset(member, householdId).andExpect(status().isForbidden());
    assertThat(getLink(member, householdId)).isEqualTo(first);

    String second = resetToken(admin, householdId);
    String third = resetToken(owner, householdId);
    assertThat(List.of(first, second, third)).doesNotHaveDuplicates();
    assertThat(getLink(member, householdId)).isEqualTo(third);
    assertThat(activeMembers(householdId)).isEqualTo(3);

    for (String stale : List.of(first, second)) {
      assertGeneric(preview(stale));
      assertGeneric(joinByLink(newcomer, stale));
    }
    joinByLink(newcomer, third).andExpect(status().isOk());
  }

  @Test
  void joiningByLinkAlwaysMakesAMemberAndIsIdempotent() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Member Home");
    Session joiner = login("joiner");
    String token = getLink(owner, householdId);

    mockMvc
        .perform(
            withSource(post("/api/household-links/join"))
                .cookie(joiner.cookie())
                .header(joiner.csrfHeader(), joiner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    "{\"token\":\"%s\",\"role\":\"OWNER\",\"householdId\":\"%s\"}"
                        .formatted(token, UUID.randomUUID())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.alreadyMember").value(false))
        .andExpect(jsonPath("$.household.id").value(householdId.toString()))
        .andExpect(jsonPath("$.household.currentUserRole").value("MEMBER"));
    assertThat(role(joiner, householdId)).isEqualTo("MEMBER");

    joinByLink(joiner, token)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.alreadyMember").value(true));
    joinByLink(owner, token)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.alreadyMember").value(true))
        .andExpect(jsonPath("$.household.currentUserRole").value("OWNER"));
    assertThat(role(owner, householdId)).isEqualTo("OWNER");
    assertThat(membershipRows(joiner, householdId)).isEqualTo(1);
  }

  @Test
  void removedPersonIsBlockedUntilTheLinkIsReset() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Removal Home");
    Session removed = login("removed");
    String token = getLink(owner, householdId);
    joinByLink(removed, token).andExpect(status().isOk());

    mockMvc
        .perform(
            delete("/api/households/" + householdId + "/members/" + removed.userId())
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isOk());

    assertGeneric(joinByLink(removed, token));
    assertThat(membershipStatus(removed, householdId)).isEqualTo("REMOVED");

    String fresh = resetToken(owner, householdId);
    joinByLink(removed, fresh)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.household.currentUserRole").value("MEMBER"));
    assertThat(membershipStatus(removed, householdId)).isEqualTo("ACTIVE");
    assertThat(membershipRows(removed, householdId)).isEqualTo(1);
  }

  @Test
  void personWhoLeftCanRejoinWithTheSameLink() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Leave Home");
    Session leaver = login("leaver");
    String token = getLink(owner, householdId);
    joinByLink(leaver, token).andExpect(status().isOk());

    mockMvc
        .perform(
            post("/api/households/" + householdId + "/leave")
                .cookie(leaver.cookie())
                .header(leaver.csrfHeader(), leaver.csrfToken()))
        .andExpect(status().is2xxSuccessful());
    assertThat(membershipStatus(leaver, householdId)).isEqualTo("LEFT");

    joinByLink(leaver, token).andExpect(status().isOk());
    assertThat(membershipStatus(leaver, householdId)).isEqualTo("ACTIVE");
    assertThat(role(leaver, householdId)).isEqualTo("MEMBER");
  }

  @Test
  void previewRevealsOnlyTheNameAndActiveMemberCount() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Preview Home");
    Session member = login("member");
    Session gone = login("gone");
    String token = getLink(owner, householdId);
    joinByLink(member, token).andExpect(status().isOk());
    joinByLink(gone, token).andExpect(status().isOk());
    jdbc.update(
        "UPDATE household_memberships SET status='LEFT', left_at=NOW() WHERE user_id=?",
        gone.userId());

    MvcResult result = preview(token).andExpect(status().isOk()).andReturn();
    JsonNode body = objectMapper.readTree(result.getResponse().getContentAsString());
    List<String> fields = new java.util.ArrayList<>();
    Iterator<String> names = body.fieldNames();
    names.forEachRemaining(fields::add);
    assertThat(fields).containsExactlyInAnyOrder("householdName", "activeMemberCount");
    assertThat(body.get("householdName").asText()).isEqualTo("Preview Home");
    assertThat(body.get("activeMemberCount").asLong()).isEqualTo(2);
    String raw = result.getResponse().getContentAsString();
    assertThat(raw)
        .doesNotContain(householdId.toString())
        .doesNotContain(owner.userId().toString())
        .doesNotContain("Test User");
  }

  @Test
  void signedInPreviewSaysWhetherTheCallerIsAlreadyAMember() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Member Home");
    Session member = login("member");
    Session outsider = login("outsider");
    String token = getLink(owner, householdId);
    joinByLink(member, token).andExpect(status().isOk());

    // Signed out: unchanged, nothing about membership.
    JsonNode anonymous =
        objectMapper.readTree(
            preview(token)
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString());
    assertThat(anonymous.has("alreadyMember")).isFalse();
    assertThat(anonymous.has("householdId")).isFalse();

    previewAs(member, token)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.householdName").value("Member Home"))
        .andExpect(jsonPath("$.alreadyMember").value(true))
        .andExpect(jsonPath("$.householdId").value(householdId.toString()));
    previewAs(owner, token).andExpect(jsonPath("$.alreadyMember").value(true));
    previewAs(outsider, token)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.alreadyMember").value(false))
        .andExpect(jsonPath("$.householdId").doesNotExist());

    // Someone who left is not "already in".
    jdbc.update(
        "UPDATE household_memberships SET status='LEFT', left_at=NOW() WHERE user_id=?",
        member.userId());
    previewAs(member, token)
        .andExpect(jsonPath("$.alreadyMember").value(false))
        .andExpect(jsonPath("$.householdId").doesNotExist());
  }

  @Test
  void unknownMalformedAndResetTokensGetTheSameGenericAnswer() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Generic Home");
    Session joiner = login("joiner");
    String stale = getLink(owner, householdId);
    resetToken(owner, householdId);
    String unknown = randomToken();

    for (String token : List.of(stale, unknown, "short", "", "../../etc")) {
      assertGeneric(preview(token));
      assertGeneric(joinByLink(joiner, token));
    }
    MvcResult csrfResult = mockMvc.perform(get("/api/auth/csrf")).andReturn();
    CsrfResponse csrf = readCsrf(csrfResult);
    assertGeneric(
        mockMvc.perform(
            withSource(post("/api/household-links/preview"))
                .cookie(csrfResult.getResponse().getCookie("SESSION"))
                .header(csrf.headerName(), csrf.token())
                .contentType(APPLICATION_JSON)
                .content("{}")));
  }

  @Test
  void previewIsRateLimitedPerAddress() throws Exception {
    String token = randomToken();
    // The limiter uses fixed 10-minute windows, so the calls may straddle one boundary: within 61
    // calls the 31st in a single window is refused whatever the clock says.
    int refusedAt = -1;
    for (int attempt = 1; attempt <= 61 && refusedAt < 0; attempt++) {
      int code = preview(token).andReturn().getResponse().getStatus();
      if (code == 429) {
        refusedAt = attempt;
      } else {
        assertThat(code).isEqualTo(404);
      }
    }
    assertThat(refusedAt).isBetween(31, 61);

    sourceIp = "10.255.255." + ThreadLocalRandom.current().nextInt(1, 255);
    preview(token).andExpect(status().isNotFound());
  }

  @Test
  void linkJoinSendsHouseholdJoinedButNoInviteAccepted() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Notify Home");
    Session joiner = login("joiner");
    joinByLink(joiner, getLink(owner, householdId)).andExpect(status().isOk());

    assertThat(eventCount(householdId, "HOUSEHOLD_JOINED")).isEqualTo(1);
    assertThat(eventCount(householdId, "INVITE_ACCEPTED")).isZero();
    assertThat(
            jdbc.queryForObject(
                """
                SELECT COUNT(*) FROM notifications n
                JOIN notification_events e ON e.id = n.event_id
                WHERE e.household_id=? AND e.event_type='HOUSEHOLD_JOINED' AND n.recipient_user_id=?
                """,
                Integer.class,
                householdId,
                owner.userId()))
        .isEqualTo(1);
    // A new member is named in full; the household doesn't know them yet.
    assertThat(
            jdbc.queryForObject(
                """
                SELECT n.message FROM notifications n
                JOIN notification_events e ON e.id = n.event_id
                WHERE e.household_id=? AND e.event_type='HOUSEHOLD_JOINED' AND n.recipient_user_id=?
                """,
                String.class,
                householdId,
                owner.userId()))
        .contains("Test User");

    // An already-active member opening the link again sends nothing.
    joinByLink(joiner, getLink(owner, householdId)).andExpect(status().isOk());
    assertThat(eventCount(householdId, "HOUSEHOLD_JOINED")).isEqualTo(1);

    // A second person joining is a second notification for the owner, still pointing at the
    // household; the first joiner hears about it too.
    Session second = login("second");
    joinByLink(second, getLink(owner, householdId)).andExpect(status().isOk());
    assertThat(householdJoinedNotifications(householdId, owner.userId())).isEqualTo(2);
    assertThat(householdJoinedNotifications(householdId, joiner.userId())).isEqualTo(1);
    // An active member opening the link again publishes nothing.
    joinByLink(second, getLink(owner, householdId)).andExpect(status().isOk());
    assertThat(eventCount(householdId, "HOUSEHOLD_JOINED")).isEqualTo(2);
    assertThat(householdJoinedNotifications(householdId, owner.userId())).isEqualTo(2);

    // Delivering the second join's stored event again adds nothing for anyone.
    UUID secondEventId =
        jdbc.queryForObject(
            """
            SELECT id FROM notification_events
            WHERE household_id=? AND event_type='HOUSEHOLD_JOINED' AND actor_user_id=?
            """,
            UUID.class,
            householdId,
            second.userId());
    notificationEngine.process(
        new com.dirtyduty.app.notification.NotificationEvent(
            "HOUSEHOLD_JOINED",
            second.userId(),
            householdId,
            "HOUSEHOLD",
            householdId,
            "HOUSEHOLD_UPDATE",
            Map.of(),
            List.of(owner.userId(), joiner.userId())),
        secondEventId);
    assertThat(householdJoinedNotifications(householdId, owner.userId())).isEqualTo(2);
    assertThat(householdJoinedNotifications(householdId, joiner.userId())).isEqualTo(1);
  }

  /** HOUSEHOLD_JOINED notifications for one recipient that point at the household. */
  private int householdJoinedNotifications(UUID householdId, UUID recipientId) {
    return jdbc.queryForObject(
        """
        SELECT COUNT(*) FROM notifications
        WHERE type='HOUSEHOLD_JOINED' AND reference_type='HOUSEHOLD' AND reference_id=?
          AND recipient_user_id=?
        """,
        Integer.class,
        householdId,
        recipientId);
  }

  @Test
  void inviteCodeRoutesAreGone() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Code Home");
    String invitations = "/api/households/" + householdId + "/invitations";

    mockMvc
        .perform(
            post("/api/households/join")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"inviteCode\":\"anything\"}"))
        .andExpect(result -> assertRouteGone(result.getResponse().getStatus()));
    mockMvc
        .perform(
            post(invitations).cookie(owner.cookie()).header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(result -> assertRouteGone(result.getResponse().getStatus()));
    mockMvc
        .perform(get(invitations).cookie(owner.cookie()))
        .andExpect(result -> assertRouteGone(result.getResponse().getStatus()));
    mockMvc
        .perform(
            delete(invitations + "/" + UUID.randomUUID())
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(result -> assertRouteGone(result.getResponse().getStatus()));
  }

  private static void assertRouteGone(int status) {
    assertThat(status).isIn(404, 405);
  }

  @Test
  void twoPeopleJoiningAtOnceCreateOneMembershipEach() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Race Home");
    Session first = login("first");
    Session second = login("second");
    String token = getLink(owner, householdId);

    List<Integer> statuses =
        concurrently(
            () -> joinStatus(first, token),
            () -> joinStatus(second, token),
            () -> joinStatus(first, token));

    assertThat(statuses).containsOnly(200);
    assertThat(membershipRows(first, householdId)).isEqualTo(1);
    assertThat(membershipRows(second, householdId)).isEqualTo(1);
    assertThat(activeMembers(householdId)).isEqualTo(3);
    assertThat(eventCount(householdId, "HOUSEHOLD_JOINED")).isEqualTo(2);
  }

  @Test
  void joinRacingAResetNeverJoinsOnTheStaleLink() throws Exception {
    Session owner = login("owner");
    UUID householdId = createHousehold(owner, "Reset Race Home");
    for (int round = 0; round < 5; round++) {
      Session joiner = login("racer" + round);
      String token = getLink(owner, householdId);

      List<Integer> statuses =
          concurrently(() -> joinStatus(joiner, token), () -> resetStatus(owner, householdId));

      int joinStatus = statuses.get(0);
      assertThat(statuses.get(1)).isEqualTo(200);
      assertThat(joinStatus).isIn(200, 404);
      boolean joined = "ACTIVE".equals(statusOrNull(joiner, householdId));
      assertThat(joined).isEqualTo(joinStatus == 200);
      // Whatever the order, the link that was current before the reset is now retired.
      assertGeneric(preview(token));
    }
  }

  // ---------------------------------------------------------------------------------------------

  private String getLink(Session session, UUID householdId) throws Exception {
    MvcResult result =
        mockMvc
            .perform(get(linkPath(householdId)).cookie(session.cookie()))
            .andExpect(status().isOk())
            .andReturn();
    return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
  }

  private ResultActions reset(Session session, UUID householdId) throws Exception {
    return mockMvc.perform(
        post(linkPath(householdId) + "/reset")
            .cookie(session.cookie())
            .header(session.csrfHeader(), session.csrfToken()));
  }

  private String resetToken(Session session, UUID householdId) throws Exception {
    MvcResult result = reset(session, householdId).andExpect(status().isOk()).andReturn();
    return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
  }

  /**
   * Signed out, with no session and no CSRF token: the preview is read-only, so it needs neither (a
   * signed-out browser may not have a settled session when it opens the link).
   */
  private ResultActions preview(String token) throws Exception {
    return mockMvc.perform(
        withSource(post("/api/household-links/preview"))
            .contentType(APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(java.util.Map.of("token", token))));
  }

  /** Signed in, still without a CSRF token: the exemption covers the preview either way. */
  private ResultActions previewAs(Session session, String token) throws Exception {
    return mockMvc.perform(
        withSource(post("/api/household-links/preview"))
            .cookie(session.cookie())
            .contentType(APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(java.util.Map.of("token", token))));
  }

  private ResultActions joinByLink(Session session, String token) throws Exception {
    return mockMvc.perform(
        withSource(post("/api/household-links/join"))
            .cookie(session.cookie())
            .header(session.csrfHeader(), session.csrfToken())
            .contentType(APPLICATION_JSON)
            .content(objectMapper.writeValueAsString(java.util.Map.of("token", token))));
  }

  private int joinStatus(Session session, String token) {
    try {
      return joinByLink(session, token).andReturn().getResponse().getStatus();
    } catch (Exception exception) {
      throw new IllegalStateException(exception);
    }
  }

  private int resetStatus(Session session, UUID householdId) {
    try {
      return reset(session, householdId).andReturn().getResponse().getStatus();
    } catch (Exception exception) {
      throw new IllegalStateException(exception);
    }
  }

  @SafeVarargs
  private List<Integer> concurrently(java.util.function.Supplier<Integer>... calls)
      throws Exception {
    CountDownLatch ready = new CountDownLatch(calls.length);
    CountDownLatch start = new CountDownLatch(1);
    // A pool of its own: every task blocks on the latch, which the common pool may not cover.
    java.util.concurrent.ExecutorService pool =
        java.util.concurrent.Executors.newFixedThreadPool(calls.length);
    try {
      return runConcurrently(calls, ready, start, pool);
    } finally {
      pool.shutdownNow();
    }
  }

  private List<Integer> runConcurrently(
      java.util.function.Supplier<Integer>[] calls,
      CountDownLatch ready,
      CountDownLatch start,
      java.util.concurrent.ExecutorService pool)
      throws Exception {
    List<CompletableFuture<Integer>> futures = new java.util.ArrayList<>();
    for (java.util.function.Supplier<Integer> call : calls) {
      futures.add(
          CompletableFuture.supplyAsync(
              () -> {
                ready.countDown();
                try {
                  if (!start.await(10, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Concurrent calls were not started.");
                  }
                } catch (InterruptedException exception) {
                  Thread.currentThread().interrupt();
                  throw new IllegalStateException(exception);
                }
                return call.get();
              },
              pool));
    }
    assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
    start.countDown();
    List<Integer> results = new java.util.ArrayList<>();
    for (CompletableFuture<Integer> future : futures) {
      results.add(future.get(30, TimeUnit.SECONDS));
    }
    return results;
  }

  /** Waits until Postgres reports a session blocked by the given one (the request waiting). */
  private void awaitBlockedBy(int blockerPid, java.util.concurrent.Future<?> request)
      throws Exception {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      assertThat(request.isDone())
          .as("asking for the link must wait for the household lock, not answer at once")
          .isFalse();
      Integer blocked =
          jdbc.queryForObject(
              "SELECT count(*) FROM pg_stat_activity WHERE ? = ANY(pg_blocking_pids(pid))",
              Integer.class,
              blockerPid);
      if (blocked != null && blocked > 0) {
        return;
      }
      java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(10));
    }
    throw new AssertionError("The link request never waited on the household lock.");
  }

  private MockHttpServletRequestBuilder withSource(MockHttpServletRequestBuilder builder) {
    String address = sourceIp;
    return builder.with(
        request -> {
          request.setRemoteAddr(address);
          return request;
        });
  }

  private void assertGeneric(ResultActions actions) throws Exception {
    actions
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.message").value(GENERIC_MESSAGE));
  }

  private UUID createHousehold(Session session, String name) throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/api/households")
                    .cookie(session.cookie())
                    .header(session.csrfHeader(), session.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content("{\"name\":\"" + name + "\",\"timezone\":\"UTC\"}"))
            .andExpect(status().isCreated())
            .andReturn();
    return UUID.fromString(
        objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
  }

  private Session login(String prefix) throws Exception {
    String email =
        EMAIL_PREFIX + prefix.toLowerCase(Locale.ROOT) + "-" + UUID.randomUUID() + "@example.com";
    // Generated per run: no credential-like literals in the source.
    String secret = "Pw-" + UUID.randomUUID();
    authService.register(new RegisterRequest("Test User", email, secret));
    User user = userRepository.findByEmailIgnoreCase(email).orElseThrow();

    MvcResult initialCsrfResult = mockMvc.perform(get("/api/auth/csrf")).andReturn();
    CsrfResponse initialCsrf = readCsrf(initialCsrfResult);
    MvcResult loginResult =
        mockMvc
            .perform(
                post("/api/auth/login")
                    .cookie(initialCsrfResult.getResponse().getCookie("SESSION"))
                    .header(initialCsrf.headerName(), initialCsrf.token())
                    .contentType(APPLICATION_JSON)
                    .content(
                        objectMapper.writeValueAsString(
                            java.util.Map.of("email", email, "password", secret))))
            .andReturn();
    assertThat(loginResult.getResponse().getStatus()).isEqualTo(200);
    Cookie cookie = loginResult.getResponse().getCookie("SESSION");
    CsrfResponse csrf = readCsrf(mockMvc.perform(get("/api/auth/csrf").cookie(cookie)).andReturn());
    return new Session(cookie, csrf.headerName(), csrf.token(), user.getId());
  }

  private CsrfResponse readCsrf(MvcResult result) throws Exception {
    return objectMapper.readValue(result.getResponse().getContentAsString(), CsrfResponse.class);
  }

  private String role(Session session, UUID householdId) {
    return jdbc.queryForObject(
        "SELECT role FROM household_memberships WHERE household_id=? AND user_id=?",
        String.class,
        householdId,
        session.userId());
  }

  private String membershipStatus(Session session, UUID householdId) {
    return jdbc.queryForObject(
        "SELECT status FROM household_memberships WHERE household_id=? AND user_id=?",
        String.class,
        householdId,
        session.userId());
  }

  private String statusOrNull(Session session, UUID householdId) {
    return jdbc
        .queryForList(
            "SELECT status FROM household_memberships WHERE household_id=? AND user_id=?",
            String.class,
            householdId,
            session.userId())
        .stream()
        .findFirst()
        .orElse(null);
  }

  private int membershipRows(Session session, UUID householdId) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM household_memberships WHERE household_id=? AND user_id=?",
        Integer.class,
        householdId,
        session.userId());
  }

  private int activeMembers(UUID householdId) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
        Integer.class,
        householdId);
  }

  private int eventCount(UUID householdId, String type) {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM notification_events WHERE household_id=? AND event_type=?",
        Integer.class,
        householdId,
        type);
  }

  private static String linkPath(UUID householdId) {
    return "/api/households/" + householdId + "/invite-link";
  }

  private static String randomToken() {
    byte[] bytes = new byte[32];
    ThreadLocalRandom.current().nextBytes(bytes);
    return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }

  private static String sha256(String value) throws Exception {
    return HexFormat.of()
        .formatHex(
            MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
  }

  private void clearData() {
    String users = "SELECT id FROM users WHERE email LIKE '" + EMAIL_PREFIX + "%@example.com'";
    String households = "SELECT id FROM households WHERE created_by_user_id IN (" + users + ")";
    jdbc.update(
        "DELETE FROM auth_rate_limit_bucket WHERE scope LIKE 'HOUSEHOLD_LINK_%'"
            + " OR scope LIKE 'REGISTER_%'");
    jdbc.update(
        "DELETE FROM notifications WHERE recipient_user_id IN ("
            + users
            + ") OR event_id IN (SELECT id FROM notification_events WHERE household_id IN ("
            + households
            + ") OR actor_user_id IN ("
            + users
            + "))");
    jdbc.update(
        "DELETE FROM notification_events WHERE household_id IN ("
            + households
            + ") OR actor_user_id IN ("
            + users
            + ")");
    jdbc.update("DELETE FROM notification_preferences WHERE user_id IN (" + users + ")");
    jdbc.update("DELETE FROM activity_events WHERE household_id IN (" + households + ")");
    for (String table :
        List.of(
            "board_posts",
            "board_lists",
            "board_list_item_names",
            "progress_events",
            "weekly_results",
            "member_progress",
            "household_weeks",
            "household_progress",
            "chore_completions",
            "chore_assignment_assignees",
            "chore_assignments",
            "chore_schedules",
            "chores",
            "chore_categories")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id IN (" + households + ")");
    }
    jdbc.update(
        "DELETE FROM household_memberships WHERE household_id IN ("
            + households
            + ") OR user_id IN ("
            + users
            + ")");
    jdbc.update("DELETE FROM households WHERE id IN (" + households + ")");
    jdbc.update("DELETE FROM users WHERE email LIKE '" + EMAIL_PREFIX + "%@example.com'");
  }

  private record Session(Cookie cookie, String csrfHeader, String csrfToken, UUID userId) {}
}
