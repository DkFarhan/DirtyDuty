package com.dirtyduty.app.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.dto.household.DeleteHouseholdRequest;
import com.dirtyduty.app.entity.HouseholdMembership;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.HouseholdRole;
import com.dirtyduty.app.notification.NotificationCooldownService;
import com.dirtyduty.app.notification.NotificationEvent;
import com.dirtyduty.app.notification.NotificationEventService;
import com.dirtyduty.app.notification.NotificationMessage;
import com.dirtyduty.app.notification.NotificationScheduler;
import com.dirtyduty.app.notification.NotificationTemplateResolver;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.notification.WebPushNotificationProvider;
import com.dirtyduty.app.repository.HouseholdMembershipRepository;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.service.AuthService;
import com.dirtyduty.app.service.HouseholdService;
import com.dirtyduty.app.service.MembershipExitCleanupService;
import com.dirtyduty.app.service.TestCompletionCredits;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationVersion;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@SpringBootTest
@AutoConfigureMockMvc
class HouseholdControllerIntegrationTest {

  private static final String PASSWORD = "StrongPassword123!";

  @Autowired private MockMvc mockMvc;

  @Autowired private AuthService authService;

  @Autowired private HouseholdService householdService;

  @Autowired private UserRepository userRepository;

  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private com.dirtyduty.app.SchemaOwnerDatabase schemaOwner;
  @Autowired private com.dirtyduty.app.progress.WeekSnapshotReader weekSnapshots;

  @Autowired private MembershipExitCleanupService membershipExitCleanupService;

  @Autowired private PlatformTransactionManager transactionManager;

  @Autowired private NotificationCooldownService notificationCooldownService;

  @Autowired private NotificationScheduler notificationScheduler;

  @Autowired private NotificationEventService notificationEventService;

  @Autowired private NotificationTemplateResolver notificationTemplateResolver;

  private final ObjectMapper objectMapper = new ObjectMapper();

  @MockitoSpyBean private HouseholdMembershipRepository householdMembershipRepository;

  @MockitoBean private WebPushClient webPushClient;

  @MockitoSpyBean private WebPushNotificationProvider webPushProvider;

  private final AtomicBoolean failOwnerMembershipSave = new AtomicBoolean();

  @BeforeEach
  void cleanBefore() {
    failOwnerMembershipSave.set(false);
    clearHouseholdData();
  }

  private void addPushSubscription(UUID userId, String endpoint) {
    jdbcTemplate.update(
        """
                INSERT INTO push_subscriptions (user_id, endpoint, public_key, auth_secret)
                VALUES (?, ?, ?, ?)
                """,
        userId,
        endpoint,
        Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[65]),
        Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]));
  }

  private NotificationMessage insertPushNotification(UUID userId, String type) {
    UUID notificationId = UUID.randomUUID();
    String key = "push-test-" + UUID.randomUUID();
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    jdbcTemplate.update(
        """
                INSERT INTO notifications
                    (id, recipient_user_id, type, category, title, message, status,
                     scheduled_at, sent_at, expires_at, deduplication_key)
                VALUES (?, ?, ?, 'GENERAL', 'Title', 'Body', 'SENT', ?, ?, ?, ?)
                """,
        notificationId,
        userId,
        type,
        now.minusMinutes(1),
        now,
        now.plusHours(1),
        key);
    jdbcTemplate.update(
        """
                INSERT INTO notification_deliveries (notification_id, channel, status, sent_at)
                VALUES (?, 'IN_APP', 'SENT', ?), (?, 'WEB_PUSH', 'PENDING', NULL)
                """,
        notificationId,
        now,
        notificationId);
    return new NotificationMessage(
        userId,
        type,
        "GENERAL",
        "NORMAL",
        "Title",
        "Body",
        null,
        null,
        now.minusMinutes(1),
        now.plusHours(1),
        key);
  }

  private UUID insertPreV19PushWork(
      String schema,
      UUID userId,
      String notificationStatus,
      OffsetDateTime scheduledAt,
      OffsetDateTime expiresAt,
      String deliveryStatus,
      int attempts,
      OffsetDateTime nextAttemptAt) {
    UUID notificationId = UUID.randomUUID();
    jdbcTemplate.update(
        """
                INSERT INTO %s.notifications
                    (id, recipient_user_id, type, category, title, message, status,
                     scheduled_at, expires_at, deduplication_key)
                VALUES (?, ?, 'HOUSEHOLD_JOINED', 'HOUSEHOLD', 'Title', 'Body', ?, ?, ?, ?)
                """
            .formatted(schema),
        notificationId,
        userId,
        notificationStatus,
        scheduledAt,
        expiresAt,
        "v18-push-upgrade-" + UUID.randomUUID());
    jdbcTemplate.update(
        """
                INSERT INTO %s.notification_deliveries
                    (notification_id, channel, status, attempts, next_attempt_at, sent_at)
                VALUES (?, 'WEB_PUSH', ?, ?, ?, CASE WHEN ?='SENT' THEN NOW() ELSE NULL END)
                """
            .formatted(schema),
        notificationId,
        deliveryStatus,
        attempts,
        nextAttemptAt,
        deliveryStatus);
    return notificationId;
  }

  private String deliveryStatus(String deduplicationKey, String channel) {
    return jdbcTemplate.queryForObject(
        """
                SELECT d.status FROM notification_deliveries d
                JOIN notifications n ON n.id=d.notification_id
                WHERE n.deduplication_key=? AND d.channel=?
                """,
        String.class,
        deduplicationKey,
        channel);
  }

  private int deliveryAttempts(String deduplicationKey, String channel) {
    return jdbcTemplate.queryForObject(
        """
                SELECT d.attempts FROM notification_deliveries d
                JOIN notifications n ON n.id=d.notification_id
                WHERE n.deduplication_key=? AND d.channel=?
                """,
        Integer.class,
        deduplicationKey,
        channel);
  }

  private String targetStatus(UUID notificationId, String endpoint) {
    return jdbcTemplate.queryForObject(
        """
                SELECT t.status FROM notification_push_delivery_targets t
                JOIN push_subscriptions s ON s.id=t.subscription_id
                WHERE t.notification_id=? AND s.endpoint=?
                """,
        String.class,
        notificationId,
        endpoint);
  }

  private int targetAttempts(UUID notificationId, String endpoint) {
    return jdbcTemplate.queryForObject(
        """
                SELECT t.attempts FROM notification_push_delivery_targets t
                JOIN push_subscriptions s ON s.id=t.subscription_id
                WHERE t.notification_id=? AND s.endpoint=?
                """,
        Integer.class,
        notificationId,
        endpoint);
  }

  private boolean subscriptionActive(String endpoint) {
    return jdbcTemplate.queryForObject(
        "SELECT active FROM push_subscriptions WHERE endpoint=?", Boolean.class, endpoint);
  }

  @AfterEach
  void cleanAfter() {
    failOwnerMembershipSave.set(false);
    clearHouseholdData();
  }

  @Test
  void authenticatedUserCanCreateHouseholdAndReceivesOnlySafeData() throws Exception {
    WebSession owner = login("creator");
    WebSession spoofedUser = login("spoofed");
    String json =
        """
                {
                  "name": "  Our Apartment  ",
                  "timezone": " America/Halifax ",
                  "createdByUserId": "%s",
                  "ownerId": "%s",
                  "role": "ADMIN",
                  "status": "REMOVED"
                }
                """
            .formatted(spoofedUser.userId(), spoofedUser.userId());

    MvcResult result =
        mockMvc
            .perform(
                post("/api/households")
                    .cookie(owner.cookie())
                    .header(owner.csrfHeader(), owner.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(json))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.name").value("Our Apartment"))
            .andExpect(jsonPath("$.timezone").value("America/Halifax"))
            .andExpect(jsonPath("$.currentUserRole").value("OWNER"))
            .andExpect(jsonPath("$.createdByUserId").doesNotExist())
            .andExpect(jsonPath("$.passwordHash").doesNotExist())
            .andExpect(jsonPath("$.inviteCode").doesNotExist())
            .andReturn();

    UUID householdId =
        UUID.fromString(
            objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT name FROM chore_categories WHERE household_id = ? ORDER BY sort_order",
                String.class,
                householdId))
        .containsExactly("Kitchen", "Bathroom", "Laundry", "Trash", "Cleaning", "General");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT created_by_user_id FROM households WHERE id = ?", UUID.class, householdId))
        .isEqualTo(UUID.fromString(owner.userId()));
    assertThat(
            jdbcTemplate.queryForMap(
                """
                SELECT role, status, joined_at
                FROM household_memberships
                WHERE household_id = ? AND user_id = ?
                """,
                householdId,
                UUID.fromString(owner.userId())))
        .containsEntry("role", "OWNER")
        .containsEntry("status", "ACTIVE")
        .containsKey("joined_at");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM household_memberships WHERE household_id = ? AND user_id = ?",
                Integer.class,
                householdId,
                UUID.fromString(spoofedUser.userId())))
        .isZero();
  }

  @Test
  void householdDescriptionIsNormalizedPersistedAndReadableThroughSettings() throws Exception {
    WebSession owner = login("descriptionowner");
    String request =
        objectMapper.writeValueAsString(
            Map.of(
                "name",
                "Description Home",
                "timezone",
                "UTC",
                "description",
                "  A welcoming home  "));
    MvcResult result =
        mockMvc
            .perform(
                post("/api/households")
                    .cookie(owner.cookie())
                    .header(owner.csrfHeader(), owner.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(request))
            .andExpect(status().isCreated())
            .andReturn();
    UUID householdId =
        UUID.fromString(
            objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT description FROM households WHERE id = ?", String.class, householdId))
        .isEqualTo("A welcoming home");
    mockMvc
        .perform(get("/api/households/" + householdId + "/settings").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.description").value("A welcoming home"));
  }

  @Test
  void householdDescriptionAcceptsTheLimitNormalizesBlankValuesAndRejectsOversizedValues()
      throws Exception {
    WebSession owner = login("descriptionlimits");

    UUID emptyDescriptionHousehold = createHouseholdWithDescription(owner, "Empty Description", "");
    UUID blankDescriptionHousehold =
        createHouseholdWithDescription(owner, "Blank Description", "   \t  ");
    UUID maxDescriptionHousehold =
        createHouseholdWithDescription(owner, "Maximum Description", "x".repeat(2000));

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT description FROM households WHERE id = ?",
                String.class,
                emptyDescriptionHousehold))
        .isNull();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT description FROM households WHERE id = ?",
                String.class,
                blankDescriptionHousehold))
        .isNull();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT description FROM households WHERE id = ?",
                String.class,
                maxDescriptionHousehold))
        .hasSize(2000);

    mockMvc
        .perform(
            post("/api/households")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    objectMapper.writeValueAsString(
                        Map.of(
                            "name",
                            "Oversized Description",
                            "timezone",
                            "UTC",
                            "description",
                            "x".repeat(2001)))))
        .andExpect(status().isBadRequest());
  }

  @Test
  void householdSettingsAreOwnerEditableAndMemberReadable() throws Exception {
    WebSession owner = login("settingsowner");
    WebSession member = login("settingsmember");
    UUID householdId = createHousehold(owner, "Settings Home", "America/Halifax");
    join(member, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    String settingsPath = "/api/households/" + householdId + "/settings";

    mockMvc
        .perform(
            put(settingsPath)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"name":"Updated Home","description":"A cozy place","timezone":" America/Halifax "}
                        """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Updated Home"))
        .andExpect(jsonPath("$.description").value("A cozy place"))
        .andExpect(jsonPath("$.timezone").value("America/Halifax"))
        .andExpect(jsonPath("$.currentUserRole").value("OWNER"))
        .andExpect(jsonPath("$.createdAt").isString());

    mockMvc
        .perform(get(settingsPath).cookie(member.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Updated Home"))
        .andExpect(jsonPath("$.currentUserRole").value("MEMBER"));

    mockMvc
        .perform(
            put(settingsPath)
                .cookie(member.cookie())
                .header(member.csrfHeader(), member.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"name":"Unauthorized Change","description":null,"timezone":"UTC"}
                        """))
        .andExpect(status().isForbidden());
  }

  @Test
  void newHouseholdsHaveProgressOn() throws Exception {
    WebSession owner = login("progressowner");
    UUID householdId = createHousehold(owner, "Progress Home", "UTC");

    mockMvc
        .perform(get("/api/households/" + householdId + "/settings").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.progressEnabled").value(true));
  }

  @Test
  void householdTimezoneCannotChangeAfterCreationAndRejectionIsAtomic() throws Exception {
    WebSession owner = login("tzlockowner");
    WebSession member = login("tzlockmember");
    UUID householdId = createHousehold(owner, "Halifax Home", "America/Halifax");
    join(member, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    String base = "/api/households/" + householdId;
    String settingsPath = base + "/settings";
    UUID categoryId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM chore_categories WHERE household_id=? ORDER BY sort_order LIMIT 1",
            UUID.class,
            householdId);

    LocalDate scheduledFor = LocalDate.now(java.time.ZoneId.of("America/Halifax")).plusDays(2);
    MvcResult created =
        mockMvc
            .perform(
                post(base + "/chores")
                    .cookie(owner.cookie())
                    .header(owner.csrfHeader(), owner.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(
                        """
                            {
                              "title": "Take out recycling",
                              "categoryId": "%s",
                              "difficulty": 1,
                              "schedule": {
                                "recurrenceRule": "FREQ=ONCE",
                                "startsOn": "%s",
                                "dueTime": "12:00",
                                "assignmentStrategy": "FIXED",
                                "fixedAssigneeUserId": "%s"
                              }
                            }
                            """
                            .formatted(categoryId, scheduledFor, owner.userId())))
            .andExpect(status().isCreated())
            .andReturn();
    UUID choreId =
        UUID.fromString(
            objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText());
    mockMvc.perform(get(base + "/dashboard").cookie(owner.cookie())).andExpect(status().isOk());
    notificationScheduler.run();

    String scheduleTimezone =
        jdbcTemplate.queryForObject(
            "SELECT timezone FROM chore_schedules WHERE chore_id=?", String.class, choreId);
    UUID assignmentId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=?", UUID.class, choreId);
    OffsetDateTime dueAt =
        jdbcTemplate.queryForObject(
            "SELECT due_at FROM chore_assignments WHERE id=?", OffsetDateTime.class, assignmentId);
    String reminderQuery =
        """
            SELECT id, type, status, scheduled_at FROM notifications
            WHERE reference_type='CHORE_ASSIGNMENT' AND reference_id=?
            ORDER BY scheduled_at, id
            """;
    List<Map<String, Object>> remindersBefore =
        jdbcTemplate.queryForList(reminderQuery, assignmentId);
    assertThat(scheduleTimezone).isEqualTo("America/Halifax");
    assertThat(dueAt.toInstant())
        .isEqualTo(
            scheduledFor.atTime(12, 0).atZone(java.time.ZoneId.of("America/Halifax")).toInstant());
    assertThat(remindersBefore).isNotEmpty();

    // A different valid timezone is rejected, and the name/description edits in the same
    // request are not saved.
    mockMvc
        .perform(
            put(settingsPath)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"name":"Vancouver Home","description":"Moved west","timezone":"America/Vancouver"}
                        """))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.status").value(400))
        .andExpect(jsonPath("$.error").value("Bad Request"))
        .andExpect(
            jsonPath("$.message").value("Household timezone cannot be changed after creation."))
        .andExpect(jsonPath("$.path").value(settingsPath));

    mockMvc
        .perform(get(settingsPath).cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Halifax Home"))
        .andExpect(jsonPath("$.description").doesNotExist())
        .andExpect(jsonPath("$.timezone").value("America/Halifax"));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT timezone FROM chore_schedules WHERE chore_id=?", String.class, choreId))
        .isEqualTo("America/Halifax");
    assertThat(
            jdbcTemplate
                .queryForObject(
                    "SELECT due_at FROM chore_assignments WHERE id=?",
                    OffsetDateTime.class,
                    assignmentId)
                .toInstant())
        .isEqualTo(dueAt.toInstant());
    assertThat(jdbcTemplate.queryForList(reminderQuery, assignmentId))
        .containsExactlyElementsOf(remindersBefore);

    // The owner can still edit name and description while echoing the current timezone.
    mockMvc
        .perform(
            put(settingsPath)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"name":"Renamed Home","description":"Still in Halifax","timezone":"America/Halifax"}
                        """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Renamed Home"))
        .andExpect(jsonPath("$.description").value("Still in Halifax"))
        .andExpect(jsonPath("$.timezone").value("America/Halifax"));

    // A non-owner is still denied, whatever timezone they send.
    for (String timezone : List.of("America/Halifax", "America/Vancouver")) {
      mockMvc
          .perform(
              put(settingsPath)
                  .cookie(member.cookie())
                  .header(member.csrfHeader(), member.csrfToken())
                  .contentType(APPLICATION_JSON)
                  .content(
                      """
                          {"name":"Member Change","description":null,"timezone":"%s"}
                          """
                          .formatted(timezone)))
          .andExpect(status().isForbidden());
    }
    mockMvc
        .perform(get(settingsPath).cookie(member.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.name").value("Renamed Home"))
        .andExpect(jsonPath("$.timezone").value("America/Halifax"));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT timezone FROM chore_schedules WHERE chore_id=?", String.class, choreId))
        .isEqualTo("America/Halifax");
  }

  @Test
  void notificationsAreIsolatedAndCanBeMarkedRead() throws Exception {
    WebSession owner = login("notifyowner");
    WebSession member = login("notifymember");
    UUID householdId = createHousehold(owner, "Notification Home", "UTC");
    join(member, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification_events WHERE household_id=?",
                Integer.class,
                householdId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE recipient_user_id=?",
                Integer.class,
                UUID.fromString(owner.userId())))
        .isEqualTo(1);

    MvcResult ownerNotifications =
        mockMvc
            .perform(get("/api/notifications").cookie(owner.cookie()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(1))
            .andReturn();
    assertThat(
            mockMvc
                .perform(get("/api/notifications").cookie(member.cookie()))
                .andExpect(status().isOk())
                .andReturn()
                .getResponse()
                .getContentAsString())
        .isEqualTo("[]");
    mockMvc
        .perform(get("/api/notifications/unread-count").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.count").value(1));

    UUID notificationId =
        UUID.fromString(
            objectMapper
                .readTree(ownerNotifications.getResponse().getContentAsString())
                .get(0)
                .get("id")
                .asText());
    mockMvc
        .perform(
            patch("/api/notifications/" + notificationId + "/read")
                .cookie(member.cookie())
                .header(member.csrfHeader(), member.csrfToken()))
        .andExpect(status().isNotFound());
    mockMvc
        .perform(
            patch("/api/notifications/" + notificationId + "/read")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            patch("/api/notifications/read-all")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(get("/api/notifications/unread-count").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.count").value(0));
  }

  @Test
  void pushSubscriptionsArePrivateToTheAuthenticatedUserAndSupportMultipleDevices()
      throws Exception {
    WebSession owner = login("pushowner");
    WebSession other = login("pushother");
    String firstEndpoint = "https://fcm.googleapis.com/fcm/send/device-one";
    String secondEndpoint = "https://fcm.googleapis.com/fcm/send/device-two";
    String key = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[65]);
    String auth = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);

    mockMvc
        .perform(
            put("/api/notifications/push-subscriptions")
                .cookie(owner.cookie())
                .contentType(APPLICATION_JSON)
                .content(pushSubscriptionJson(firstEndpoint, key, auth)))
        .andExpect(status().isForbidden());

    mockMvc
        .perform(
            put("/api/notifications/push-subscriptions")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(pushSubscriptionJson(firstEndpoint, key, auth)))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            put("/api/notifications/push-subscriptions")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(pushSubscriptionJson(secondEndpoint, key, auth)))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            put("/api/notifications/push-subscriptions")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(pushSubscriptionJson(firstEndpoint, key, auth)))
        .andExpect(status().isNoContent());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_subscriptions WHERE user_id=? AND active=TRUE",
                Integer.class,
                UUID.fromString(owner.userId())))
        .isEqualTo(2);

    mockMvc
        .perform(
            put("/api/notifications/push-subscriptions")
                .cookie(other.cookie())
                .header(other.csrfHeader(), other.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(pushSubscriptionJson(firstEndpoint, key, auth)))
        .andExpect(status().isConflict());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM push_subscriptions WHERE user_id=?",
                Integer.class,
                UUID.fromString(other.userId())))
        .isZero();

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/unsubscribe")
                .cookie(other.cookie())
                .header(other.csrfHeader(), other.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"endpoint\":\"" + firstEndpoint + "\"}"))
        .andExpect(status().isNoContent());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT active FROM push_subscriptions WHERE endpoint=?",
                Boolean.class,
                firstEndpoint))
        .isTrue();

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/unsubscribe")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"endpoint\":\"" + firstEndpoint + "\"}"))
        .andExpect(status().isNoContent());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT active FROM push_subscriptions WHERE endpoint=?",
                Boolean.class,
                firstEndpoint))
        .isFalse();

    mockMvc
        .perform(
            put("/api/notifications/push-subscriptions")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(pushSubscriptionJson("http://localhost/private", key, auth)))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(
            put("/api/notifications/push-subscriptions")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    pushSubscriptionJson(
                        "https://fcm.googleapis.com/fcm/send/invalid-key", "short", auth)))
        .andExpect(status().isBadRequest());
  }

  @Test
  void pushHealthConfirmationRequiresAnActiveMatchingSubscriptionAndEnabledPreference()
      throws Exception {
    WebSession owner = login("pushhealthowner");
    WebSession other = login("pushhealthother");
    String ownerEndpoint = "https://fcm.googleapis.com/fcm/send/health-owner";
    String otherEndpoint = "https://fcm.googleapis.com/fcm/send/health-other";
    String key = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[65]);
    String auth = Base64.getUrlEncoder().withoutPadding().encodeToString(new byte[16]);
    String ownerHealth = pushSubscriptionHealthJson(ownerEndpoint, key, auth);

    mockMvc
        .perform(
            put("/api/notifications/push-subscriptions")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(pushSubscriptionJson(ownerEndpoint, key, auth)))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            put("/api/notifications/push-subscriptions")
                .cookie(other.cookie())
                .header(other.csrfHeader(), other.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(pushSubscriptionJson(otherEndpoint, key, auth)))
        .andExpect(status().isNoContent());

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/confirm")
                .cookie(owner.cookie())
                .contentType(APPLICATION_JSON)
                .content(ownerHealth))
        .andExpect(status().isForbidden());

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/confirm")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(ownerHealth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("CONFIRMED"))
        .andExpect(jsonPath("$.lastClientConfirmedAt").isNotEmpty());
    OffsetDateTime firstConfirmation =
        jdbcTemplate.queryForObject(
            "SELECT last_client_confirmed_at FROM push_subscriptions WHERE endpoint=?",
            OffsetDateTime.class,
            ownerEndpoint);

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/confirm")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(ownerHealth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("CONFIRMED"))
        .andExpect(jsonPath("$.lastClientConfirmedAt").isNotEmpty());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT last_client_confirmed_at FROM push_subscriptions WHERE endpoint=?",
                OffsetDateTime.class,
                ownerEndpoint))
        .isEqualTo(firstConfirmation);

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/confirm")
                .cookie(other.cookie())
                .header(other.csrfHeader(), other.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(ownerHealth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("SYNC_REQUIRED"))
        .andExpect(jsonPath("$.lastClientConfirmedAt").doesNotExist());

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/confirm")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    pushSubscriptionHealthJson(
                        "https://fcm.googleapis.com/fcm/send/unknown", key, auth)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("SYNC_REQUIRED"));

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/unsubscribe")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"endpoint\":\"" + ownerEndpoint + "\"}"))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/confirm")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(ownerHealth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("SYNC_REQUIRED"));

    jdbcTemplate.update(
        "UPDATE notification_preferences SET push_enabled=FALSE WHERE user_id=?",
        UUID.fromString(owner.userId()));
    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/confirm")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(ownerHealth))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("DISABLED"));
  }

  @Test
  void pushTestIsAuthenticatedOwnerScopedAndRateLimited() throws Exception {
    WebSession owner = login("pushtestowner");
    WebSession other = login("pushtestother");
    UUID ownerId = UUID.fromString(owner.userId());
    String endpoint = "https://fcm.googleapis.com/fcm/send/test-device-" + UUID.randomUUID();
    addPushSubscription(ownerId, endpoint);
    jdbcTemplate.update(
        """
            INSERT INTO notification_preferences (user_id, push_enabled)
            VALUES (?, TRUE)
            ON CONFLICT (user_id) DO UPDATE SET push_enabled=TRUE
            """,
        ownerId);
    doReturn(true).when(webPushProvider).isConfigured();
    when(webPushClient.send(
            anyString(),
            anyString(),
            anyString(),
            eq(endpoint),
            anyString(),
            anyString(),
            any(byte[].class)))
        .thenReturn(201);
    String fingerprint =
        HexFormat.of()
            .formatHex(
                MessageDigest.getInstance("SHA-256")
                    .digest(endpoint.getBytes(StandardCharsets.UTF_8)));
    String body = "{\"endpointFingerprint\":\"" + fingerprint + "\"}";

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/test")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(body))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("ACCEPTED"))
        .andExpect(jsonPath("$.category").value("PUSH_SERVICE_ACCEPTED"))
        .andExpect(jsonPath("$.endpoint").doesNotExist());
    verify(webPushClient, times(1))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(endpoint),
            anyString(),
            anyString(),
            any(byte[].class));

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/test")
                .cookie(other.cookie())
                .header(other.csrfHeader(), other.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(body))
        .andExpect(status().isNotFound());

    mockMvc
        .perform(
            post("/api/notifications/push-subscriptions/test")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(body))
        .andExpect(status().isTooManyRequests());
    verify(webPushClient, times(1))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(endpoint),
            anyString(),
            anyString(),
            any(byte[].class));
  }

  @Test
  void notificationPreferencesPreserveOverridesAndHouseholdDefaults() throws Exception {
    WebSession owner = login("preferenceowner");
    UUID householdId = createHousehold(owner, "Preference Home", "UTC");
    UUID userId = UUID.fromString(owner.userId());

    mockMvc
        .perform(get("/api/notifications/preferences").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.notificationStyleOverride").value(org.hamcrest.Matchers.nullValue()))
        .andExpect(jsonPath("$.householdNotificationStyle").value("NORMAL"));

    mockMvc
        .perform(
            put("/api/notifications/households/" + householdId + "/style")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"style\":\"MOTIVATIONAL\"}"))
        .andExpect(status().isNoContent());
    mockMvc
        .perform(
            put("/api/notifications/preferences")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {
                          "choreAssignedEnabled": true,
                          "choreRemindersEnabled": false,
                          "overdueEnabled": false,
                          "choreCompletionEnabled": true,
                          "householdUpdatesEnabled": false,
                          "quietHoursStart": null,
                          "quietHoursEnd": null,
                          "notificationStyleOverride": "FUNNY",
                          "funnyNotificationsEnabled": false,
                          "competitiveNotificationsEnabled": false,
                          "pushEnabled": false
                        }
                        """))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.choreRemindersEnabled").value(false))
        .andExpect(jsonPath("$.overdueEnabled").value(false))
        .andExpect(jsonPath("$.householdUpdatesEnabled").value(false))
        .andExpect(jsonPath("$.competitiveNotificationsEnabled").value(false))
        .andExpect(jsonPath("$.pushEnabled").value(false))
        .andExpect(jsonPath("$.notificationStyleOverride").value("FUNNY"))
        .andExpect(jsonPath("$.householdNotificationStyle").value("MOTIVATIONAL"));

    String styleEventType = "STYLE_TEST_" + UUID.randomUUID().toString().replace("-", "");
    jdbcTemplate.update(
        """
                INSERT INTO notification_templates (event_type, style, title_template, message_template)
                VALUES (?, 'FUNNY', 'funny-style', '{chore_name}'),
                       (?, 'MOTIVATIONAL', 'motivational-style', '{chore_name}')
                """,
        styleEventType,
        styleEventType);
    NotificationEvent styleEvent =
        new NotificationEvent(
            styleEventType,
            null,
            householdId,
            "CHORE_ASSIGNMENT",
            UUID.randomUUID(),
            "CHORE_REMINDER",
            Map.of("chore_name", "Test chore"),
            List.of(userId));
    try {
      assertThat(notificationTemplateResolver.resolve(styleEvent, userId).title())
          .isEqualTo("funny-style");
      mockMvc
          .perform(
              put("/api/notifications/preferences")
                  .cookie(owner.cookie())
                  .header(owner.csrfHeader(), owner.csrfToken())
                  .contentType(APPLICATION_JSON)
                  .content(
                      """
                            {
                              "choreAssignedEnabled": true,
                              "choreRemindersEnabled": true,
                              "overdueEnabled": true,
                              "choreCompletionEnabled": true,
                              "householdUpdatesEnabled": true,
                              "quietHoursStart": null,
                              "quietHoursEnd": null,
                              "notificationStyleOverride": null,
                              "funnyNotificationsEnabled": false,
                              "competitiveNotificationsEnabled": true,
                              "pushEnabled": false
                            }
                            """))
          .andExpect(status().isOk())
          .andExpect(
              jsonPath("$.notificationStyleOverride").value(org.hamcrest.Matchers.nullValue()))
          .andExpect(jsonPath("$.householdNotificationStyle").value("MOTIVATIONAL"));
      assertThat(notificationTemplateResolver.resolve(styleEvent, userId).title())
          .isEqualTo("motivational-style");
    } finally {
      jdbcTemplate.update("DELETE FROM notification_templates WHERE event_type=?", styleEventType);
    }
  }

  @Test
  void notificationPreferencesSuppressTheirEventsWithoutCouplingPushAndInApp() throws Exception {
    WebSession owner = login("preferencefilter");
    UUID householdId = createHousehold(owner, "Preference Filter Home", "UTC");
    UUID userId = UUID.fromString(owner.userId());

    setNotificationPreferences(userId, false, true, true, false, false);
    UUID dueSoonId = UUID.randomUUID();
    notificationEventService.publish(
        new NotificationEvent(
            "CHORE_DUE_SOON",
            null,
            householdId,
            "CHORE_ASSIGNMENT",
            dueSoonId,
            "CHORE_REMINDER",
            Map.of("chore_name", "Kitchen", "due_time", "18:00"),
            List.of(userId)));
    assertThat(notificationCountByReference(dueSoonId)).isZero();

    setNotificationPreferences(userId, true, false, true, false, false);
    UUID overdueId = UUID.randomUUID();
    notificationEventService.publish(
        new NotificationEvent(
            "CHORE_OVERDUE",
            null,
            householdId,
            "CHORE_ASSIGNMENT",
            overdueId,
            "CHORE_REMINDER",
            Map.of("chore_name", "Kitchen", "hours_late", "1"),
            List.of(userId)));
    assertThat(notificationCountByReference(overdueId)).isZero();

    setNotificationPreferences(userId, true, true, true, false, false);
    UUID householdUpdateId = UUID.randomUUID();
    notificationEventService.publish(
        new NotificationEvent(
            "HOUSEHOLD_JOINED",
            null,
            householdId,
            "HOUSEHOLD",
            householdUpdateId,
            "HOUSEHOLD_UPDATE",
            Map.of(),
            List.of(userId)));
    assertThat(notificationCountByReference(householdUpdateId)).isZero();

    setNotificationPreferences(userId, true, true, false, true, false);
    UUID competitiveId = UUID.randomUUID();
    notificationEventService.publish(
        new NotificationEvent(
            "CHORE_OVERDUE",
            null,
            householdId,
            "CHORE_ASSIGNMENT",
            competitiveId,
            "COMPETITIVE",
            Map.of("chore_name", "Kitchen", "hours_late", "1"),
            List.of(userId)));
    assertThat(notificationCountByReference(competitiveId)).isZero();

    setNotificationPreferences(userId, true, true, true, true, false);
    doReturn(true).when(webPushProvider).isConfigured();
    UUID completionId = UUID.randomUUID();
    NotificationEvent completionEvent =
        new NotificationEvent(
            "CHORE_COMPLETED",
            null,
            householdId,
            "CHORE_ASSIGNMENT",
            completionId,
            "CHORE_COMPLETION",
            Map.of("chore_name", "Kitchen"),
            List.of(userId));
    notificationEventService.publish(completionEvent);
    notificationEventService.publish(completionEvent);
    assertThat(notificationCountByReference(completionId)).isEqualTo(1);
    assertThat(notificationStatus(completionId)).isEqualTo("SENT");
    assertThat(notificationDeliveryStatus(completionId, "IN_APP")).isEqualTo("SENT");
    assertThat(notificationDeliveryStatus(completionId, "WEB_PUSH")).isEqualTo("CANCELLED");
  }

  @Test
  void webPushFailureAndSuccessRemainIndependentFromInAppAndDoNotDuplicateDevices()
      throws Exception {
    WebSession owner = login("channelowner");
    UUID userId = UUID.fromString(owner.userId());
    doReturn(true).when(webPushProvider).isConfigured();
    jdbcTemplate.update(
        """
                INSERT INTO notification_preferences (user_id, push_enabled)
                VALUES (?, TRUE) ON CONFLICT (user_id) DO UPDATE SET push_enabled=TRUE
                """,
        userId);
    String staleEndpoint = "https://fcm.googleapis.com/fcm/send/stale-" + UUID.randomUUID();
    String liveEndpoint = "https://fcm.googleapis.com/fcm/send/live-" + UUID.randomUUID();
    addPushSubscription(userId, staleEndpoint);
    addPushSubscription(userId, liveEndpoint);
    NotificationMessage successfulMessage = insertPushNotification(userId, "CHORE_OVERDUE");
    when(webPushClient.send(
            anyString(),
            anyString(),
            anyString(),
            eq(staleEndpoint),
            anyString(),
            anyString(),
            any(byte[].class)))
        .thenReturn(410);
    when(webPushClient.send(
            anyString(),
            anyString(),
            anyString(),
            eq(liveEndpoint),
            anyString(),
            anyString(),
            any(byte[].class)))
        .thenReturn(201);

    webPushProvider.deliver(successfulMessage, null);

    assertThat(deliveryStatus(successfulMessage.deduplicationKey(), "IN_APP")).isEqualTo("SENT");
    assertThat(deliveryStatus(successfulMessage.deduplicationKey(), "WEB_PUSH")).isEqualTo("SENT");
    assertThat(subscriptionActive(staleEndpoint)).isFalse();
    assertThat(subscriptionActive(liveEndpoint)).isTrue();
    assertThat(
            jdbcTemplate.queryForObject(
                """
                    SELECT t.status FROM notification_push_delivery_targets t
                    JOIN push_subscriptions s ON s.id=t.subscription_id
                    JOIN notifications n ON n.id=t.notification_id
                    WHERE n.deduplication_key=? AND s.endpoint=?
                    """,
                String.class,
                successfulMessage.deduplicationKey(),
                staleEndpoint))
        .isEqualTo("CANCELLED");
    webPushProvider.deliver(successfulMessage, null);
    verify(webPushClient, times(1))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(staleEndpoint),
            anyString(),
            anyString(),
            any(byte[].class));
    verify(webPushClient, times(1))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(liveEndpoint),
            anyString(),
            anyString(),
            any(byte[].class));

    jdbcTemplate.update("UPDATE push_subscriptions SET active=FALSE WHERE user_id=?", userId);
    String transientEndpoint = "https://fcm.googleapis.com/fcm/send/transient-" + UUID.randomUUID();
    addPushSubscription(userId, transientEndpoint);
    NotificationMessage retryMessage = insertPushNotification(userId, "HOUSEHOLD_JOINED");
    when(webPushClient.send(
            anyString(),
            anyString(),
            anyString(),
            eq(transientEndpoint),
            anyString(),
            anyString(),
            any(byte[].class)))
        .thenThrow(new java.io.IOException("temporary push outage"))
        .thenReturn(201);

    webPushProvider.deliver(retryMessage, null);
    assertThat(deliveryStatus(retryMessage.deduplicationKey(), "IN_APP")).isEqualTo("SENT");
    assertThat(deliveryStatus(retryMessage.deduplicationKey(), "WEB_PUSH")).isEqualTo("FAILED");
    assertThat(deliveryAttempts(retryMessage.deduplicationKey(), "WEB_PUSH")).isEqualTo(1);
    jdbcTemplate.update(
        """
                UPDATE notification_deliveries SET next_attempt_at=NOW() - INTERVAL '1 second'
                WHERE notification_id=(SELECT id FROM notifications WHERE deduplication_key=?)
                  AND channel='WEB_PUSH'
                """,
        retryMessage.deduplicationKey());
    jdbcTemplate.update(
        """
                UPDATE notification_push_delivery_targets
                SET next_attempt_at=NOW() - INTERVAL '1 second'
                WHERE notification_id=(SELECT id FROM notifications WHERE deduplication_key=?)
                """,
        retryMessage.deduplicationKey());

    webPushProvider.deliver(retryMessage, null);

    assertThat(deliveryStatus(retryMessage.deduplicationKey(), "IN_APP")).isEqualTo("SENT");
    assertThat(deliveryStatus(retryMessage.deduplicationKey(), "WEB_PUSH")).isEqualTo("SENT");
    assertThat(deliveryAttempts(retryMessage.deduplicationKey(), "WEB_PUSH")).isEqualTo(2);
    jdbcTemplate.update(
        """
                UPDATE notification_deliveries SET status='FAILED', attempts=3, next_attempt_at=NOW()
                WHERE notification_id=(SELECT id FROM notifications WHERE deduplication_key=?)
                  AND channel='WEB_PUSH'
                """,
        retryMessage.deduplicationKey());
    webPushProvider.deliver(retryMessage, null);
    assertThat(deliveryStatus(retryMessage.deduplicationKey(), "WEB_PUSH")).isEqualTo("SENT");
    assertThat(deliveryAttempts(retryMessage.deduplicationKey(), "WEB_PUSH")).isEqualTo(4);
    verify(webPushClient, times(2))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(transientEndpoint),
            anyString(),
            anyString(),
            any(byte[].class));
  }

  @Test
  void v19UpgradePreservesEligiblePushWorkWithoutReplayingHistoricalDeliveries() {
    String schema = "push_upgrade_" + UUID.randomUUID().toString().replace("-", "");
    UUID userId = UUID.randomUUID();
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    OffsetDateTime retryAt = now.plusMinutes(2).truncatedTo(java.time.temporal.ChronoUnit.MICROS);
    jdbcTemplate = schemaOwner.jdbc();
    jdbcTemplate.execute("CREATE SCHEMA " + schema);
    try {
      var dataSource = Objects.requireNonNull(jdbcTemplate.getDataSource());
      Flyway.configure()
          .dataSource(dataSource)
          .schemas(schema)
          .defaultSchema(schema)
          .locations("classpath:db/migration")
          .target(MigrationVersion.fromVersion("18"))
          .load()
          .migrate();
      jdbcTemplate.update(
          "INSERT INTO "
              + schema
              + ".users (id, email, password_hash, display_name) VALUES (?, ?, 'hash', 'Upgrade test')",
          userId,
          "upgrade-" + UUID.randomUUID() + "@example.test");
      String endpoint = "https://push.example.test/upgrade-" + UUID.randomUUID();
      jdbcTemplate.update(
          """
              INSERT INTO %s.push_subscriptions (user_id, endpoint, public_key, auth_secret)
              VALUES (?, ?, 'public-key', 'auth-secret')
              """
              .formatted(schema),
          userId,
          endpoint);
      UUID queuedId =
          insertPreV19PushWork(
              schema, userId, "PENDING", now.plusHours(1), now.plusHours(2), "PENDING", 0, null);
      UUID retryId =
          insertPreV19PushWork(
              schema, userId, "SENT", now.minusMinutes(5), now.plusHours(1), "FAILED", 1, retryAt);
      UUID acceptedId =
          insertPreV19PushWork(
              schema, userId, "SENT", now.minusMinutes(5), now.plusHours(1), "SENT", 1, null);
      UUID cancelledId =
          insertPreV19PushWork(
              schema,
              userId,
              "CANCELLED",
              now.minusMinutes(5),
              now.plusHours(1),
              "CANCELLED",
              1,
              null);
      UUID expiredId =
          insertPreV19PushWork(
              schema, userId, "SENT", now.minusHours(2), now.minusMinutes(1), "FAILED", 1, null);
      UUID exhaustedId =
          insertPreV19PushWork(
              schema, userId, "SENT", now.minusMinutes(5), now.plusHours(1), "FAILED", 3, null);

      Flyway.configure()
          .dataSource(dataSource)
          .schemas(schema)
          .defaultSchema(schema)
          .locations("classpath:db/migration")
          .target(MigrationVersion.fromVersion("20"))
          .load()
          .migrate();

      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT push_target_tracking_enabled FROM "
                      + schema
                      + ".notifications WHERE id=?",
                  Boolean.class,
                  queuedId))
          .isTrue();
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT push_targets_snapshotted_at FROM "
                      + schema
                      + ".notification_deliveries WHERE notification_id=? AND channel='WEB_PUSH'",
                  OffsetDateTime.class,
                  queuedId))
          .isNull();
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT COUNT(*) FROM "
                      + schema
                      + ".notification_push_delivery_targets WHERE notification_id=?",
                  Integer.class,
                  queuedId))
          .isZero();

      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT push_target_tracking_enabled FROM "
                      + schema
                      + ".notifications WHERE id=?",
                  Boolean.class,
                  retryId))
          .isTrue();
      assertThat(
              jdbcTemplate.queryForObject(
                  """
                      SELECT t.status='FAILED' AND t.attempts=1 AND t.next_attempt_at=?
                      FROM %s.notification_push_delivery_targets t
                      JOIN %s.push_subscriptions s ON s.id=t.subscription_id
                      WHERE t.notification_id=? AND s.endpoint=?
                      """
                      .formatted(schema, schema),
                  Boolean.class,
                  retryAt,
                  retryId,
                  endpoint))
          .isTrue();
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT push_targets_snapshotted_at IS NOT NULL FROM "
                      + schema
                      + ".notification_deliveries WHERE notification_id=? AND channel='WEB_PUSH'",
                  Boolean.class,
                  retryId))
          .isTrue();

      for (UUID historicalId : List.of(acceptedId, cancelledId, expiredId, exhaustedId)) {
        assertThat(
                jdbcTemplate.queryForObject(
                    "SELECT push_target_tracking_enabled FROM "
                        + schema
                        + ".notifications WHERE id=?",
                    Boolean.class,
                    historicalId))
            .isFalse();
        assertThat(
                jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM "
                        + schema
                        + ".notification_push_delivery_targets WHERE notification_id=?",
                    Integer.class,
                    historicalId))
            .isZero();
      }
    } finally {
      jdbcTemplate.execute("DROP SCHEMA " + schema + " CASCADE");
    }
  }

  @Test
  void webPushRetryTargetsOnlyTheDeviceWhoseFirstAttemptFailed() throws Exception {
    WebSession owner = login("pushpartialowner");
    UUID userId = UUID.fromString(owner.userId());
    doReturn(true).when(webPushProvider).isConfigured();
    jdbcTemplate.update(
        """
                INSERT INTO notification_preferences (user_id, push_enabled)
                VALUES (?, TRUE) ON CONFLICT (user_id) DO UPDATE SET push_enabled=TRUE
                """,
        userId);
    String iphoneEndpoint = "https://fcm.googleapis.com/fcm/send/iphone-" + UUID.randomUUID();
    String androidEndpoint = "https://fcm.googleapis.com/fcm/send/android-" + UUID.randomUUID();
    addPushSubscription(userId, iphoneEndpoint);
    addPushSubscription(userId, androidEndpoint);
    NotificationMessage notification = insertPushNotification(userId, "HOUSEHOLD_JOINED");
    when(webPushClient.send(
            anyString(),
            anyString(),
            anyString(),
            eq(iphoneEndpoint),
            anyString(),
            anyString(),
            any(byte[].class)))
        .thenReturn(201);
    when(webPushClient.send(
            anyString(),
            anyString(),
            anyString(),
            eq(androidEndpoint),
            anyString(),
            anyString(),
            any(byte[].class)))
        .thenThrow(new java.io.IOException("temporary push outage"))
        .thenReturn(201);

    webPushProvider.deliver(notification, null);

    assertThat(deliveryStatus(notification.deduplicationKey(), "WEB_PUSH")).isEqualTo("FAILED");
    assertThat(
            jdbcTemplate.queryForObject(
                """
                    SELECT COUNT(*) FROM notification_push_delivery_targets t
                    JOIN push_subscriptions s ON s.id=t.subscription_id
                    JOIN notifications n ON n.id=t.notification_id
                    WHERE n.deduplication_key=? AND s.endpoint=? AND t.status='SENT'
                    """,
                Integer.class,
                notification.deduplicationKey(),
                iphoneEndpoint))
        .isEqualTo(1);
    jdbcTemplate.update(
        """
            UPDATE notification_push_delivery_targets
            SET next_attempt_at=NOW() - INTERVAL '1 second'
            WHERE notification_id=(SELECT id FROM notifications WHERE deduplication_key=?)
              AND subscription_id=(SELECT id FROM push_subscriptions WHERE endpoint=?)
            """,
        notification.deduplicationKey(),
        androidEndpoint);
    jdbcTemplate.update(
        """
            UPDATE notification_deliveries SET next_attempt_at=NOW() - INTERVAL '1 second'
            WHERE notification_id=(SELECT id FROM notifications WHERE deduplication_key=?)
              AND channel='WEB_PUSH'
            """,
        notification.deduplicationKey());

    webPushProvider.deliver(notification, null);

    assertThat(deliveryStatus(notification.deduplicationKey(), "WEB_PUSH")).isEqualTo("SENT");
    verify(webPushClient, times(1))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(iphoneEndpoint),
            anyString(),
            anyString(),
            any(byte[].class));
    verify(webPushClient, times(2))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(androidEndpoint),
            anyString(),
            anyString(),
            any(byte[].class));
  }

  @Test
  void schedulerRetriesTargetsByTheirOwnBudgetsWhenAggregateAttemptsAreExhausted()
      throws Exception {
    WebSession owner = login("pushunevenretry");
    UUID userId = UUID.fromString(owner.userId());
    doReturn(true).when(webPushProvider).isConfigured();
    jdbcTemplate.update(
        """
                INSERT INTO notification_preferences (user_id, push_enabled)
                VALUES (?, TRUE) ON CONFLICT (user_id) DO UPDATE SET push_enabled=TRUE
                """,
        userId);
    String acceptedEndpoint = "https://fcm.googleapis.com/fcm/send/accepted-" + UUID.randomUUID();
    String eligibleEndpoint = "https://fcm.googleapis.com/fcm/send/eligible-" + UUID.randomUUID();
    String exhaustedEndpoint = "https://fcm.googleapis.com/fcm/send/exhausted-" + UUID.randomUUID();
    addPushSubscription(userId, acceptedEndpoint);
    addPushSubscription(userId, eligibleEndpoint);
    addPushSubscription(userId, exhaustedEndpoint);
    NotificationMessage notification = insertPushNotification(userId, "HOUSEHOLD_JOINED");
    UUID notificationId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM notifications WHERE deduplication_key=?",
            UUID.class,
            notification.deduplicationKey());
    jdbcTemplate.update(
        """
            UPDATE notification_deliveries
            SET status='FAILED', attempts=3, next_attempt_at=NOW() - INTERVAL '1 second',
                push_targets_snapshotted_at=NOW()
            WHERE notification_id=? AND channel='WEB_PUSH'
            """,
        notificationId);
    jdbcTemplate.update(
        """
            INSERT INTO notification_push_delivery_targets
                (notification_id, subscription_id, status, attempts, next_attempt_at)
            SELECT ?, id, CASE endpoint
                    WHEN ? THEN 'SENT'
                    ELSE 'FAILED'
                END,
                CASE endpoint
                    WHEN ? THEN 1
                    WHEN ? THEN 2
                    ELSE 3
                END,
                NOW() - INTERVAL '1 second'
            FROM push_subscriptions
            WHERE endpoint IN (?, ?, ?)
            """,
        notificationId,
        acceptedEndpoint,
        acceptedEndpoint,
        eligibleEndpoint,
        acceptedEndpoint,
        eligibleEndpoint,
        exhaustedEndpoint);
    when(webPushClient.send(
            anyString(),
            anyString(),
            anyString(),
            eq(eligibleEndpoint),
            anyString(),
            anyString(),
            any(byte[].class)))
        .thenReturn(201);

    notificationScheduler.run();
    notificationScheduler.run();

    assertThat(deliveryStatus(notification.deduplicationKey(), "WEB_PUSH")).isEqualTo("SENT");
    assertThat(deliveryAttempts(notification.deduplicationKey(), "WEB_PUSH")).isEqualTo(4);
    assertThat(targetStatus(notificationId, acceptedEndpoint)).isEqualTo("SENT");
    assertThat(targetAttempts(notificationId, acceptedEndpoint)).isEqualTo(1);
    assertThat(targetStatus(notificationId, eligibleEndpoint)).isEqualTo("SENT");
    assertThat(targetAttempts(notificationId, eligibleEndpoint)).isEqualTo(3);
    assertThat(targetStatus(notificationId, exhaustedEndpoint)).isEqualTo("FAILED");
    assertThat(targetAttempts(notificationId, exhaustedEndpoint)).isEqualTo(3);
    verify(webPushClient, times(1))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(eligibleEndpoint),
            anyString(),
            anyString(),
            any(byte[].class));
    verify(webPushClient, times(0))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(acceptedEndpoint),
            anyString(),
            anyString(),
            any(byte[].class));
    verify(webPushClient, times(0))
        .send(
            anyString(),
            anyString(),
            anyString(),
            eq(exhaustedEndpoint),
            anyString(),
            anyString(),
            any(byte[].class));
  }

  @Test
  void expiredNotificationCancelsItsOutstandingPushTargets() throws Exception {
    WebSession owner = login("pushexpiryowner");
    UUID userId = UUID.fromString(owner.userId());
    doReturn(true).when(webPushProvider).isConfigured();
    jdbcTemplate.update(
        """
                INSERT INTO notification_preferences (user_id, push_enabled)
                VALUES (?, TRUE) ON CONFLICT (user_id) DO UPDATE SET push_enabled=TRUE
                """,
        userId);
    String endpoint = "https://fcm.googleapis.com/fcm/send/expiry-" + UUID.randomUUID();
    addPushSubscription(userId, endpoint);
    NotificationMessage notification = insertPushNotification(userId, "CHORE_DUE_SOON");
    when(webPushClient.send(
            anyString(),
            anyString(),
            anyString(),
            eq(endpoint),
            anyString(),
            anyString(),
            any(byte[].class)))
        .thenThrow(new java.io.IOException("temporary push outage"));

    webPushProvider.deliver(notification, null);
    assertThat(deliveryStatus(notification.deduplicationKey(), "WEB_PUSH")).isEqualTo("FAILED");
    jdbcTemplate.update(
        "UPDATE notifications SET expires_at=NOW() - INTERVAL '1 second' WHERE deduplication_key=?",
        notification.deduplicationKey());

    notificationScheduler.run();

    assertThat(
            jdbcTemplate.queryForObject(
                """
                    SELECT status FROM notification_push_delivery_targets
                    WHERE notification_id=(SELECT id FROM notifications WHERE deduplication_key=?)
                    """,
                String.class,
                notification.deduplicationKey()))
        .isEqualTo("CANCELLED");
  }

  @Test
  void memberExitCleanupCancelsOutstandingPerSubscriptionPushTargets() throws Exception {
    WebSession owner = login("pushmembercleanup");
    UUID userId = UUID.fromString(owner.userId());
    UUID householdId = createHousehold(owner, "Push Cleanup Home", "UTC");
    String endpoint = "https://fcm.googleapis.com/fcm/send/member-cleanup-" + UUID.randomUUID();
    addPushSubscription(userId, endpoint);
    UUID notificationId = UUID.randomUUID();
    String deduplicationKey = "push-member-cleanup-" + UUID.randomUUID();
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    jdbcTemplate.update(
        """
            INSERT INTO notifications
                (id, recipient_user_id, type, category, title, message, status, reference_type,
                 reference_id, scheduled_at, expires_at, deduplication_key)
            VALUES (?, ?, 'HOUSEHOLD_JOINED', 'HOUSEHOLD', 'Title', 'Body', 'PENDING',
                    'HOUSEHOLD', ?, ?, ?, ?)
            """,
        notificationId,
        userId,
        householdId,
        now.minusMinutes(1),
        now.plusHours(1),
        deduplicationKey);
    UUID subscriptionId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM push_subscriptions WHERE endpoint=?", UUID.class, endpoint);
    jdbcTemplate.update(
        """
            INSERT INTO notification_deliveries (notification_id, channel, status, attempts)
            VALUES (?, 'WEB_PUSH', 'FAILED', 1)
            """,
        notificationId);
    jdbcTemplate.update(
        """
            INSERT INTO notification_push_delivery_targets
                (notification_id, subscription_id, status, attempts, next_attempt_at)
            VALUES (?, ?, 'FAILED', 1, NOW() + INTERVAL '1 minute')
            """,
        notificationId,
        subscriptionId);

    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> membershipExitCleanupService.cleanupMembershipExit(householdId, userId));

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notifications WHERE id=?", String.class, notificationId))
        .isEqualTo("CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notification_deliveries WHERE notification_id=? AND channel='WEB_PUSH'",
                String.class,
                notificationId))
        .isEqualTo("CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notification_push_delivery_targets WHERE notification_id=? AND subscription_id=?",
                String.class,
                notificationId,
                subscriptionId))
        .isEqualTo("CANCELLED");
  }

  @Test
  void cooldownLimitsFiveOverdueRemindersAndCancelsThoseWhoseWindowsExpire() throws Exception {
    WebSession owner = login("cooldownowner");
    UUID userId = UUID.fromString(owner.userId());
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    List<NotificationMessage> messages = new java.util.ArrayList<>();

    for (int index = 0; index < 5; index++) {
      String key = "cooldown-test-" + UUID.randomUUID();
      UUID notificationId = UUID.randomUUID();
      jdbcTemplate.update(
          """
                    INSERT INTO notifications
                        (id, recipient_user_id, type, category, title, message, status,
                         scheduled_at, expires_at, deduplication_key)
                    VALUES (?, ?, 'CHORE_OVERDUE', 'CHORE_REMINDER', 'Overdue', 'Reminder',
                            'PENDING', ?, ?, ?)
                    """,
          notificationId,
          userId,
          now,
          now.plusMinutes(30),
          key);
      jdbcTemplate.update(
          """
                    INSERT INTO notification_deliveries (notification_id, channel, status)
                    VALUES (?, 'IN_APP', 'PENDING')
                    """,
          notificationId);
      messages.add(
          new NotificationMessage(
              userId,
              "CHORE_OVERDUE",
              "CHORE_REMINDER",
              "NORMAL",
              "Overdue",
              "Reminder",
              null,
              null,
              now,
              now.plusMinutes(30),
              key));
    }

    List<Boolean> eligibility = new java.util.ArrayList<>();
    for (NotificationMessage message : messages) {
      boolean available =
          notificationCooldownService.isAvailable(message, now, message.deduplicationKey());
      eligibility.add(available);
      if (available) {
        jdbcTemplate.update(
            """
                        UPDATE notifications SET status='SENT', sent_at=? WHERE deduplication_key=?
                        """,
            now,
            message.deduplicationKey());
        jdbcTemplate.update(
            """
                        UPDATE notification_deliveries SET status='SENT', sent_at=?
                        WHERE notification_id=(SELECT id FROM notifications WHERE deduplication_key=?)
                          AND channel='IN_APP'
                        """,
            now,
            message.deduplicationKey());
      }
    }
    assertThat(eligibility).containsExactly(true, false, false, false, false);
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM notifications WHERE recipient_user_id=?
                  AND deduplication_key LIKE 'cooldown-test-%' AND status='PENDING'
                """,
                Integer.class, userId))
        .isEqualTo(4);

    jdbcTemplate.update(
        """
                UPDATE notifications SET expires_at=NOW() - INTERVAL '1 second'
                WHERE recipient_user_id=? AND deduplication_key LIKE 'cooldown-test-%' AND status='PENDING'
                """,
        userId);
    notificationScheduler.run();
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM notifications WHERE recipient_user_id=?
                  AND deduplication_key LIKE 'cooldown-test-%' AND status='CANCELLED'
                """,
                Integer.class, userId))
        .isEqualTo(4);
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM notification_deliveries d
                JOIN notifications n ON n.id=d.notification_id
                WHERE n.recipient_user_id=? AND n.deduplication_key LIKE 'cooldown-test-%'
                  AND d.status='CANCELLED'
                """,
                Integer.class, userId))
        .isEqualTo(4);
  }

  @Test
  void retentionDeletesOnlyReadNotificationsOlderThanNinetyDays() throws Exception {
    WebSession owner = login("retentionowner");
    UUID householdId = createHousehold(owner, "Retention Home", "UTC");
    UUID userId = UUID.fromString(owner.userId());
    int eventsBefore =
        jdbcTemplate.queryForObject(
            "SELECT COUNT(*) FROM notification_events WHERE household_id=?",
            Integer.class,
            householdId);
    UUID categoryId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM chore_categories WHERE household_id=? ORDER BY sort_order LIMIT 1",
            UUID.class,
            householdId);
    UUID choreId = UUID.randomUUID();
    UUID assignmentId = UUID.randomUUID();
    jdbcTemplate.update(
        """
                INSERT INTO chores (id, household_id, category_id, title, created_by_user_id)
                VALUES (?, ?, ?, 'Historical chore', ?)
                """,
        choreId,
        householdId,
        categoryId,
        userId);
    jdbcTemplate.update(
        """
                INSERT INTO chore_assignments
                    (id, household_id, chore_id, scheduled_for, status, title_snapshot,
                     priority_snapshot, difficulty_snapshot)
                VALUES (?, ?, ?, CURRENT_DATE, 'COMPLETED', 'Historical chore', 'NORMAL', 1)
                """,
        assignmentId,
        householdId,
        choreId);
    jdbcTemplate.update(
        """
                INSERT INTO chore_completions (household_id, assignment_id, completed_by_user_id,
                    effort_points)
                VALUES (?, ?, ?, 1)
                """,
        householdId,
        assignmentId,
        userId);
    TestCompletionCredits.creditCompleters(jdbcTemplate, householdId);
    String oldReadKey = "retention-old-read-" + UUID.randomUUID();
    String recentReadKey = "retention-recent-read-" + UUID.randomUUID();
    String oldUnreadKey = "retention-old-unread-" + UUID.randomUUID();

    insertRetentionNotification(userId, oldReadKey, "NOW() - INTERVAL '31 days'");
    insertRetentionNotification(userId, recentReadKey, "NOW() - INTERVAL '29 days'");
    insertRetentionNotification(userId, oldUnreadKey, null);
    // Deleted 30 days after delivery, read or not.
    jdbcTemplate.update(
        "UPDATE notifications SET sent_at=NOW() - INTERVAL '31 days',"
            + " created_at=NOW() - INTERVAL '31 days' WHERE deduplication_key IN (?, ?)",
        oldReadKey,
        oldUnreadKey);

    notificationScheduler.cleanupOldNotifications();

    assertThat(notificationCount(oldReadKey)).isZero();
    assertThat(notificationCount(recentReadKey)).isEqualTo(1);
    assertThat(notificationCount(oldUnreadKey)).isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM households WHERE id=?", Integer.class, householdId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification_events WHERE household_id=?",
                Integer.class,
                householdId))
        .isEqualTo(eventsBefore);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chores WHERE id=?", Integer.class, choreId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_assignments WHERE id=?", Integer.class, assignmentId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_completions WHERE assignment_id=?",
                Integer.class,
                assignmentId))
        .isEqualTo(1);
  }

  @Test
  void profileUpdatesOnlyAuthenticatedUsersDisplayName() throws Exception {
    WebSession user = login("profileuser");
    WebSession other = login("profileother");

    mockMvc
        .perform(get("/api/profile").cookie(user.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.displayName").value("Test User"))
        .andExpect(jsonPath("$.email").isString())
        .andExpect(jsonPath("$.assigned").value(0))
        .andExpect(jsonPath("$.completed").value(0));
    mockMvc
        .perform(
            put("/api/profile")
                .cookie(user.cookie())
                .header(user.csrfHeader(), user.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"displayName\":\"Updated Name\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.displayName").value("Updated Name"));
    mockMvc
        .perform(get("/api/profile").cookie(other.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.displayName").value("Test User"));
  }

  @Test
  void choreManagementSupportsScopedLifecycleAndKeepsArchivedHistory() throws Exception {
    WebSession owner = login("choreowner");
    UUID householdId = createHousehold(owner, "Chore Home", "UTC");
    UUID categoryId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM chore_categories WHERE household_id = ? AND name = ?",
            UUID.class,
            householdId,
            "Cleaning");
    String base = "/api/households/" + householdId;

    mockMvc
        .perform(get(base + "/chore-categories").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[4].id").value(categoryId.toString()))
        .andExpect(jsonPath("$[4].name").value("Cleaning"));

    WebSession activeMember = login("optionsmember");
    join(activeMember, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    mockMvc
        .perform(get(base + "/chore-management-options").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.activeMembers.length()").value(2))
        .andExpect(
            jsonPath("$.activeMembers[?(@.userId == '%s')].displayName", activeMember.userId())
                .value("Test User"));
    jdbcTemplate.update(
        "UPDATE household_memberships SET status = 'LEFT', left_at = NOW() WHERE household_id = ? AND user_id = ?",
        householdId,
        UUID.fromString(activeMember.userId()));
    mockMvc
        .perform(get(base + "/chore-management-options").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.categories[4].id").value(categoryId.toString()))
        .andExpect(jsonPath("$.activeMembers.length()").value(1))
        .andExpect(jsonPath("$.activeMembers[0].userId").value(owner.userId()))
        .andExpect(jsonPath("$.activeMembers[0].displayName").value("Test User"));

    String request =
        """
                {
                  "title": "  Sweep kitchen  ",
                  "description": "After dinner",
                  "categoryId": "%s",
                  "defaultPriority": "HIGH",
                  "difficulty": 3,
                  "estimatedMinutes": 15,
                  "requiresVerification": true,
                  "schedule": {
                    "recurrenceRule": "FREQ=WEEKLY;BYDAY=MO",
                    "timezone": "UTC",
                    "startsOn": "2026-09-28",
                    "assignmentStrategy": "FIXED",
                    "fixedAssigneeUserId": "%s"
                  }
                }
                """
            .formatted(categoryId, owner.userId());
    MvcResult created =
        mockMvc
            .perform(
                post(base + "/chores")
                    .cookie(owner.cookie())
                    .header(owner.csrfHeader(), owner.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(request))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.title").value("Sweep kitchen"))
            .andExpect(jsonPath("$.categoryId").value(categoryId.toString()))
            .andExpect(jsonPath("$.schedule.assignmentStrategy").value("FIXED"))
            .andReturn();
    UUID choreId =
        UUID.fromString(
            objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText());

    mockMvc
        .perform(get(base + "/chores").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].id").value(choreId.toString()));
    mockMvc
        .perform(get(base + "/chores/" + choreId).cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Sweep kitchen"))
        .andExpect(jsonPath("$.version").value(choreVersion(choreId)));
    long opened = choreVersion(choreId);
    mockMvc
        .perform(
            put(base + "/chores/" + choreId)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {
                          "version":%d,
                          "title": "Mop kitchen",
                          "categoryId": "%s",
                          "defaultPriority": "URGENT",
                          "difficulty": 4,
                          "estimatedMinutes": 20
                        }
                        """
                        .formatted(opened, categoryId)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Mop kitchen"))
        .andExpect(jsonPath("$.defaultPriority").value("URGENT"))
        .andExpect(jsonPath("$.categoryId").value(categoryId.toString()))
        .andExpect(jsonPath("$.version").value(opened + 1));

    // A form opened before that save is out of date: refused, nothing overwritten.
    mockMvc
        .perform(
            put(base + "/chores/" + choreId)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"version\":%d,\"title\":\"Sweep again\"}".formatted(opened)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error").value("CHORE_EDIT_CONFLICT"))
        .andExpect(
            jsonPath("$.message")
                .value("Someone else changed this chore. Reload to see their changes."));
    // An edit without a version (an old client) is refused too.
    mockMvc
        .perform(
            put(base + "/chores/" + choreId)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"title\":\"Sweep again\"}"))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(get(base + "/chores/" + choreId).cookie(owner.cookie()))
        .andExpect(jsonPath("$.title").value("Mop kitchen"));

    mockMvc
        .perform(
            post(base + "/chores/" + choreId + "/pause")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.active").value(false))
        .andExpect(jsonPath("$.schedule.active").value(false));
    mockMvc
        .perform(
            post(base + "/chores/" + choreId + "/activate")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.active").value(true))
        .andExpect(jsonPath("$.schedule.active").value(true));
    mockMvc
        .perform(
            post(base + "/chores/" + choreId + "/archive")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.active").value(false))
        .andExpect(jsonPath("$.archivedAt").isString());

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chores WHERE id = ? AND household_id = ? AND archived_at IS NOT NULL",
                Integer.class,
                choreId,
                householdId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_schedules WHERE chore_id = ? AND is_active = FALSE",
                Integer.class,
                choreId))
        .isEqualTo(1);
    mockMvc
        .perform(get(base + "/chores").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$").isEmpty());
  }

  @Test
  void choreManagementRejectsCrossHouseholdCategoriesAndParticipantsAndNonAdmins()
      throws Exception {
    WebSession owner = login("choreguard");
    WebSession otherOwner = login("otherchore");
    UUID householdId = createHousehold(owner, "Managed Home", "UTC");
    UUID otherHouseholdId = createHousehold(otherOwner, "Other Home", "UTC");
    jdbcTemplate.update(
        "INSERT INTO chore_categories (household_id, name) VALUES (?, ?)",
        otherHouseholdId,
        "Private category");
    UUID otherCategoryId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM chore_categories WHERE household_id = ? AND name = ?",
            UUID.class,
            otherHouseholdId,
            "Private category");
    String path = "/api/households/" + householdId + "/chores";

    mockMvc
        .perform(
            post(path)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"title":"Wrong category","categoryId":"%s"}
                        """
                        .formatted(otherCategoryId)))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(
            post(path)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {
                          "title":"Wrong participant",
                          "schedule":{
                            "recurrenceRule":"FREQ=DAILY",
                            "timezone":"UTC",
                            "startsOn":"2026-09-28",
                            "assignmentStrategy":"RANDOM",
                            "participantUserIds":["%s"]
                          }
                        }
                        """
                        .formatted(otherOwner.userId())))
        .andExpect(status().isBadRequest());

    String inviteLink = inviteLinkToken(owner, householdId);
    WebSession member = login("choremember");
    join(member, inviteLink).andExpect(status().isOk());
    mockMvc.perform(get(path).cookie(member.cookie())).andExpect(status().isForbidden());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chores WHERE household_id = ?", Integer.class, householdId))
        .isZero();
  }

  @Test
  void choreCreationHidesNonexistentAndInaccessibleHouseholds() throws Exception {
    WebSession caller = login("missinghouse");
    WebSession otherOwner = login("hiddenhome");
    UUID inaccessibleHouseholdId = createHousehold(otherOwner, "Hidden Home", "UTC");
    UUID nonexistentHouseholdId = UUID.randomUUID();

    for (UUID householdId : List.of(nonexistentHouseholdId, inaccessibleHouseholdId)) {
      String path = "/api/households/" + householdId + "/chores";
      mockMvc
          .perform(
              post(path)
                  .cookie(caller.cookie())
                  .header(caller.csrfHeader(), caller.csrfToken())
                  .contentType(APPLICATION_JSON)
                  .content("{\"title\":\"Must not be created\"}"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.status").value(403))
          .andExpect(jsonPath("$.error").value("Forbidden"))
          .andExpect(jsonPath("$.message").value("You are not authorized to manage chores."))
          .andExpect(jsonPath("$.path").value(path))
          .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chores WHERE title = ?",
                Integer.class,
                "Must not be created"))
        .isZero();
  }

  @Test
  void memberRemovalHidesNonexistentAndInaccessibleHouseholds() throws Exception {
    WebSession caller = login("memberremove");
    WebSession otherOwner = login("hiddenmember");
    UUID inaccessibleHouseholdId = createHousehold(otherOwner, "Hidden Member Home", "UTC");
    UUID nonexistentHouseholdId = UUID.randomUUID();

    for (UUID householdId : List.of(nonexistentHouseholdId, inaccessibleHouseholdId)) {
      String path = "/api/households/" + householdId + "/members/" + otherOwner.userId();
      mockMvc
          .perform(
              delete(path).cookie(caller.cookie()).header(caller.csrfHeader(), caller.csrfToken()))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.status").value(403))
          .andExpect(jsonPath("$.error").value("Forbidden"))
          .andExpect(jsonPath("$.message").value("You are not an active member of this household."))
          .andExpect(jsonPath("$.path").value(path))
          .andExpect(jsonPath("$.timestamp").isNotEmpty());
    }

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM household_memberships WHERE household_id = ?",
                Integer.class,
                inaccessibleHouseholdId))
        .isEqualTo(1);
  }

  @Test
  void choreCreationWaitingForDeletedHouseholdReturnsForbiddenWithoutWriting() throws Exception {
    WebSession owner = login("deletewhilewaiting");
    UUID householdId = createHousehold(owner, "Delete While Waiting", "UTC");
    String path = "/api/households/" + householdId + "/chores";
    MvcResult response =
        requestWhileHouseholdDeletionCommits(
            owner,
            householdId,
            "Delete While Waiting",
            () ->
                mockMvc
                    .perform(
                        post(path)
                            .cookie(owner.cookie())
                            .header(owner.csrfHeader(), owner.csrfToken())
                            .contentType(APPLICATION_JSON)
                            .content("{\"title\":\"Must not survive deletion\"}"))
                    .andReturn());
    assertHouseholdForbiddenResponse(response, path);
    assertThat(
            objectMapper
                .readTree(response.getResponse().getContentAsString())
                .path("message")
                .asText())
        .isEqualTo("You are not authorized to manage chores.");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM households WHERE id = ?", Integer.class, householdId))
        .isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chores WHERE title = ?",
                Integer.class,
                "Must not survive deletion"))
        .isZero();
  }

  /** A2 item 5 (F67): a removed member is told which household; leaving or rejoining isn't. */
  @Test
  void aRemovedMemberWithNoHouseholdIsToldWhichHouseholdRemovedThem() throws Exception {
    WebSession owner = login("removalowner");
    WebSession removed = login("removalmember");
    UUID householdId = createHousehold(owner, "Maple Street", "UTC");
    join(removed, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    mockMvc
        .perform(get("/api/households/removal").cookie(removed.cookie()))
        .andExpect(status().isNoContent());

    mockMvc
        .perform(
            post("/api/households/" + householdId + "/members/" + removed.userId() + "/remove")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isOk());

    mockMvc
        .perform(get("/api/households/removal").cookie(removed.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.householdName").value("Maple Street"));
    // Nobody removed the owner.
    mockMvc
        .perform(get("/api/households/removal").cookie(owner.cookie()))
        .andExpect(status().isNoContent());

    // In a household again: nothing to explain.
    UUID other = createHousehold(removed, "Elm Road", "UTC");
    mockMvc
        .perform(get("/api/households/removal").cookie(removed.cookie()))
        .andExpect(status().isNoContent());
    assertThat(other).isNotNull();
  }

  /**
   * A2.2 (F67): the last exit is kept on the user, so a later household that was left and deleted
   * can't bring an older removal back, and joining or leaving says nothing.
   */
  @Test
  void aRemovalIsShownOnlyWhileItIsTheLastExit() throws Exception {
    WebSession owner = login("exitowner");
    WebSession removed = login("exitremoved");
    WebSession successor = login("exitsuccessor");
    UUID first = createHousehold(owner, "Birch Lane", "UTC");
    join(removed, inviteLinkToken(owner, first)).andExpect(status().isOk());
    remove(owner, first, removed);
    // The household that removed them is deleted: the copied name still says which it was.
    deleteHousehold(owner, first, "Birch Lane");
    expectRemoval(removed, "Birch Lane");

    // They create a household, hand it on, leave it, and it is deleted: no removal screen.
    UUID second = createHousehold(removed, "Cedar Court", "UTC");
    expectNoRemoval(removed);
    join(successor, inviteLinkToken(removed, second)).andExpect(status().isOk());
    mockMvc
        .perform(
            post("/api/households/" + second + "/leave")
                .cookie(removed.cookie())
                .header(removed.csrfHeader(), removed.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"newOwnerUserId\":\"" + successor.userId() + "\"}"))
        .andExpect(status().isNoContent());
    deleteHousehold(successor, second, "Cedar Court");
    expectNoRemoval(removed);
    // Everyone in a deleted household left it; nobody removed them.
    expectNoRemoval(successor);
  }

  @Test
  void aRemovedMemberWhoJoinsAnotherHouseholdOrLeavesOneSeesNoRemoval() throws Exception {
    WebSession owner = login("exitjoinowner");
    WebSession member = login("exitjoinmember");
    UUID first = createHousehold(owner, "Aspen Way", "UTC");
    UUID second = createHousehold(owner, "Willow Row", "UTC");
    join(member, inviteLinkToken(owner, first)).andExpect(status().isOk());
    remove(owner, first, member);
    expectRemoval(member, "Aspen Way");

    join(member, inviteLinkToken(owner, second)).andExpect(status().isOk());
    expectNoRemoval(member);

    // Leaving of their own accord says nothing either.
    mockMvc
        .perform(
            post("/api/households/" + second + "/leave")
                .cookie(member.cookie())
                .header(member.csrfHeader(), member.csrfToken()))
        .andExpect(status().isNoContent());
    expectNoRemoval(member);
  }

  private void remove(WebSession actor, UUID householdId, WebSession target) throws Exception {
    mockMvc
        .perform(
            post("/api/households/" + householdId + "/members/" + target.userId() + "/remove")
                .cookie(actor.cookie())
                .header(actor.csrfHeader(), actor.csrfToken()))
        .andExpect(status().isOk());
  }

  private void deleteHousehold(WebSession owner, UUID householdId, String name) {
    householdService.deleteHousehold(
        householdId,
        new DeleteHouseholdRequest(name, PASSWORD),
        new UsernamePasswordAuthenticationToken(
            userRepository.findById(UUID.fromString(owner.userId())).orElseThrow().getEmail(),
            null));
  }

  private void expectRemoval(WebSession session, String householdName) throws Exception {
    mockMvc
        .perform(get("/api/households/removal").cookie(session.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.householdName").value(householdName));
  }

  private void expectNoRemoval(WebSession session) throws Exception {
    mockMvc
        .perform(get("/api/households/removal").cookie(session.cookie()))
        .andExpect(status().isNoContent());
  }

  @Test
  void memberRemovalWaitingForDeletedHouseholdReturnsForbidden() throws Exception {
    WebSession owner = login("removedelete");
    WebSession target = login("removedeletetarget");
    UUID householdId = createHousehold(owner, "Remove During Delete", "UTC");
    String path = "/api/households/" + householdId + "/members/" + target.userId();
    MvcResult response =
        requestWhileHouseholdDeletionCommits(
            owner,
            householdId,
            "Remove During Delete",
            () ->
                mockMvc
                    .perform(
                        delete(path)
                            .cookie(owner.cookie())
                            .header(owner.csrfHeader(), owner.csrfToken()))
                    .andReturn());

    assertHouseholdForbiddenResponse(response, path);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM households WHERE id = ?", Integer.class, householdId))
        .isZero();
  }

  @Test
  void dashboardGenerationWaitingForDeletedHouseholdReturnsForbidden() throws Exception {
    WebSession owner = login("dashboarddelete");
    UUID householdId = createHousehold(owner, "Dashboard Delete", "UTC");
    String path = "/api/households/" + householdId + "/dashboard";
    MvcResult response =
        requestWhileHouseholdDeletionCommits(
            owner,
            householdId,
            "Dashboard Delete",
            () -> mockMvc.perform(get(path).cookie(owner.cookie())).andReturn());

    assertHouseholdForbiddenResponse(response, path);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM households WHERE id = ?", Integer.class, householdId))
        .isZero();
  }

  @Test
  void choreManagementAllowsAdminsAndPersistsRotateAndRandomParticipants() throws Exception {
    WebSession owner = login("strategyowner");
    UUID householdId = createHousehold(owner, "Strategy Home", "UTC");
    WebSession admin = login("strategyadmin");
    join(admin, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    jdbcTemplate.update(
        "UPDATE household_memberships SET role = 'ADMIN' WHERE household_id = ? AND user_id = ?",
        householdId,
        UUID.fromString(admin.userId()));
    WebSession member = login("strategymember");
    join(member, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    String path = "/api/households/" + householdId + "/chores";

    mockMvc.perform(get(path)).andExpect(status().isUnauthorized());

    String rotateRequest =
        """
                {
                  "title":"Rotate dishes",
                  "schedule":{
                    "recurrenceRule":"FREQ=WEEKLY;BYDAY=MO,FR",
                    "timezone":"Pacific/Kiritimati",
                    "startsOn":"2026-09-28",
                    "assignmentStrategy":"ROUND_ROBIN",
                    "participantUserIds":["%s","%s"]
                  }
                }
                """
            .formatted(owner.userId(), admin.userId());
    MvcResult rotateCreated =
        mockMvc
            .perform(
                post(path)
                    .cookie(admin.cookie())
                    .header(admin.csrfHeader(), admin.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(rotateRequest))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.schedule.assignmentStrategy").value("ROUND_ROBIN"))
            .andExpect(jsonPath("$.schedule.timezone").value("UTC"))
            .andExpect(jsonPath("$.schedule.participantUserIds.length()").value(2))
            .andReturn();
    UUID rotateId =
        UUID.fromString(
            objectMapper
                .readTree(rotateCreated.getResponse().getContentAsString())
                .get("id")
                .asText());

    mockMvc
        .perform(
            put(path + "/" + rotateId)
                .cookie(member.cookie())
                .header(member.csrfHeader(), member.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"title\":\"Member mutation\"}"))
        .andExpect(status().isForbidden());

    mockMvc
        .perform(
            post(path)
                .cookie(admin.cookie())
                .header(admin.csrfHeader(), admin.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {
                          "title":"Random towels",
                          "schedule":{
                            "recurrenceRule":"FREQ=DAILY",
                            "timezone":"UTC",
                            "startsOn":"2026-09-28",
                            "assignmentStrategy":"RANDOM",
                            "participantUserIds":["%s"]
                          }
                        }
                        """
                        .formatted(admin.userId())))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.schedule.assignmentStrategy").value("RANDOM"))
        .andExpect(jsonPath("$.schedule.participantUserIds[0]").value(admin.userId()));

    mockMvc
        .perform(
            post(path)
                .cookie(admin.cookie())
                .header(admin.csrfHeader(), admin.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"title":"Invalid effort","difficulty":6}
                        """))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(
            post(path)
                .cookie(admin.cookie())
                .header(admin.csrfHeader(), admin.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"title":"Invalid duration","estimatedMinutes":1441}
                        """))
        .andExpect(status().isBadRequest());
    mockMvc
        .perform(
            post(path)
                .cookie(admin.cookie())
                .header(admin.csrfHeader(), admin.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {
                          "title":"Invalid weekday",
                          "schedule":{
                            "recurrenceRule":"FREQ=WEEKLY;BYDAY=XX",
                            "startsOn":"2026-09-28",
                            "assignmentStrategy":"FIXED",
                            "fixedAssigneeUserId":"%s"
                          }
                        }
                        """
                        .formatted(admin.userId())))
        .andExpect(status().isBadRequest());
  }

  @Test
  void theShoppingListCantBeDeletedAndAnUnsupportedMethodIs405NotAServerError() throws Exception {
    WebSession owner = login("listdelete");
    UUID householdId = createHousehold(owner, "List Delete Home", "UTC");
    String base = "/api/households/" + householdId + "/board/lists";
    MvcResult lists =
        mockMvc.perform(get(base).cookie(owner.cookie())).andExpect(status().isOk()).andReturn();
    String shoppingId =
        objectMapper
            .readTree(lists.getResponse().getContentAsString())
            .get("lists")
            .get(0)
            .get("id")
            .asText();
    mockMvc
        .perform(
            delete(base + "/" + shoppingId)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isMethodNotAllowed())
        .andExpect(jsonPath("$.message").value("This action isn't available."));
    mockMvc
        .perform(get(base).cookie(owner.cookie()))
        .andExpect(jsonPath("$.lists[0].name").value("Shopping"));
  }

  /**
   * Versions are compared by value, not as boxed Longs (which only matched by chance up to 127).
   */
  @Test
  void editVersionsAboveOneHundredTwentySevenStillMatchAndAStaleOneIsRefused() throws Exception {
    WebSession owner = login("versionabove127");
    UUID householdId = createHousehold(owner, "Version Home", "UTC");
    String base = "/api/households/" + householdId;
    MvcResult created =
        mockMvc
            .perform(
                post(base + "/chores")
                    .cookie(owner.cookie())
                    .header(owner.csrfHeader(), owner.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(
                        """
                        {
                          "title": "Dishes",
                          "schedule": {
                            "recurrenceRule": "FREQ=DAILY",
                            "timezone": "UTC",
                            "startsOn": "%s",
                            "assignmentStrategy": "FIXED",
                            "fixedAssigneeUserId": "%s"
                          }
                        }
                        """
                            .formatted(LocalDate.now(ZoneOffset.UTC), owner.userId())))
            .andExpect(status().isCreated())
            .andReturn();
    UUID choreId =
        UUID.fromString(
            objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText());
    jdbcTemplate.update("UPDATE chores SET version=200 WHERE id=?", choreId);

    mockMvc
        .perform(
            put(base + "/chores/" + choreId)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"version\":200,\"title\":\"Wash the dishes\"}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.title").value("Wash the dishes"))
        .andExpect(jsonPath("$.version").value(201));
    assertThat(choreVersion(choreId)).isEqualTo(201);

    mockMvc
        .perform(
            put(base + "/chores/" + choreId)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"version\":199,\"title\":\"Do the dishes\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error").value("CHORE_EDIT_CONFLICT"));
    assertThat(choreVersion(choreId)).isEqualTo(201);
    mockMvc
        .perform(get(base + "/chores/" + choreId).cookie(owner.cookie()))
        .andExpect(jsonPath("$.title").value("Wash the dishes"));
  }

  @Test
  void dashboardIncludesPersonalOverdueCarryoverOutsideCurrentWeek() throws Exception {
    WebSession owner = login("overduecarryover");
    UUID householdId = createHousehold(owner, "Overdue Carryover Home", "UTC");
    UUID userId = UUID.fromString(owner.userId());
    UUID categoryId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM chore_categories WHERE household_id=? ORDER BY sort_order LIMIT 1",
            UUID.class,
            householdId);
    UUID choreId = UUID.randomUUID();
    UUID assignmentId = UUID.randomUUID();
    // The day before the open Progress week starts (the same source the dashboard uses), so it
    // is last week's chore at any time, including Monday morning before the noon close.
    LocalDate openWeek =
        com.dirtyduty.app.progress.ProgressWeeks.openWeek(java.time.Instant.now(), ZoneOffset.UTC);
    LocalDate priorSunday = openWeek.minusDays(1);
    OffsetDateTime dueAt = priorSunday.atTime(23, 0).atOffset(ZoneOffset.UTC);
    jdbcTemplate.update(
        """
                INSERT INTO chores (id, household_id, category_id, title, created_by_user_id)
                VALUES (?, ?, ?, 'Laundry', ?)
                """,
        choreId,
        householdId,
        categoryId,
        userId);
    jdbcTemplate.update(
        """
                INSERT INTO chore_assignments
                    (id, household_id, chore_id, scheduled_for, due_at, status, title_snapshot,
                     priority_snapshot, difficulty_snapshot)
                VALUES (?, ?, ?, ?, ?, 'PENDING', 'Laundry', 'NORMAL', 1)
                """,
        assignmentId,
        householdId,
        choreId,
        priorSunday,
        dueAt);
    jdbcTemplate.update(
        """
                INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)
                VALUES (?, ?, ?)
                """,
        householdId,
        assignmentId,
        userId);

    String base = "/api/households/" + householdId;
    mockMvc
        .perform(get(base + "/dashboard").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.weekSummary.totalCount").value(0))
        .andExpect(jsonPath("$.weekSummary.completedCount").value(0))
        .andExpect(jsonPath("$.thisWeek.length()").value(0))
        .andExpect(jsonPath("$.today.length()").value(0))
        .andExpect(jsonPath("$.overdue.length()").value(1))
        .andExpect(jsonPath("$.overdue[0].id").value(assignmentId.toString()))
        .andExpect(jsonPath("$.overdue[0].title").value("Laundry"))
        .andExpect(jsonPath("$.overdue[0].status").value("PENDING"))
        .andExpect(jsonPath("$.overdue[0].overdue").value(true))
        .andExpect(jsonPath("$.overdue[0].canComplete").value(true))
        .andExpect(jsonPath("$.overdue[0].scheduledFor").value(priorSunday.toString()));

    mockMvc
        .perform(
            post(base + "/assignments/" + assignmentId + "/complete")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isOk());
    mockMvc
        .perform(get(base + "/dashboard").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.overdue.length()").value(0))
        // The house card is the Progress house figure: last week's chore belongs to last week,
        // even done this week (the completer's personal credit still lands this week).
        .andExpect(jsonPath("$.weekSummary.totalCount").value(0))
        .andExpect(jsonPath("$.weekSummary.completedCount").value(0));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT scheduled_for FROM chore_assignments WHERE id=?",
                LocalDate.class,
                assignmentId))
        .isEqualTo(priorSunday);
  }

  @Test
  void multiPersonOccurrencesAreGeneratedSharedAndCompletableOnlyByAssignees() throws Exception {
    WebSession owner = login("multichoreowner");
    WebSession member = login("multichoremember");
    WebSession nonAssignee = login("multichoreother");
    UUID householdId = createHousehold(owner, "Shared Chore Home", "UTC");
    join(member, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    join(nonAssignee, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    LocalDate startsOn = today.plusDays(1);
    String base = "/api/households/" + householdId;
    String request =
        """
                {
                  "title":"Clean together",
                  "defaultPriority":"HIGH",
                  "difficulty":3,
                  "schedule":{
                    "recurrenceRule":"FREQ=DAILY",
                    "timezone":"UTC",
                    "startsOn":"%s",
                    "endsOn":"%s",
                    "dueTime":"20:00",
                    "assignmentStrategy":"FIXED",
                    "participantUserIds":["%s","%s"],
                    "peopleNeeded":2
                  }
                }
                """
            .formatted(startsOn, startsOn.plusDays(1), owner.userId(), member.userId());
    MvcResult created =
        mockMvc
            .perform(
                post(base + "/chores")
                    .cookie(owner.cookie())
                    .header(owner.csrfHeader(), owner.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(request))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.schedule.peopleNeeded").value(2))
            .andExpect(jsonPath("$.schedule.participantUserIds.length()").value(2))
            .andReturn();
    UUID choreId =
        UUID.fromString(
            objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText());
    List<UUID> assignmentIds =
        jdbcTemplate.query(
            "SELECT id FROM chore_assignments WHERE chore_id=? ORDER BY scheduled_for",
            (rs, row) -> rs.getObject("id", UUID.class),
            choreId);
    assertThat(assignmentIds).hasSize(2);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_assignment_assignees WHERE assignment_id=?",
                Integer.class,
                assignmentIds.getFirst()))
        .isEqualTo(2);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT user_id) FROM chore_assignment_assignees WHERE assignment_id=?",
                Integer.class,
                assignmentIds.getFirst()))
        .isEqualTo(2);
    List<UUID> sharedRecipients =
        jdbcTemplate.query(
            "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=?",
            (rs, row) -> rs.getObject("user_id", UUID.class),
            assignmentIds.getFirst());
    for (UUID recipientId : sharedRecipients) {
      String key = "shared-reminder-" + UUID.randomUUID();
      UUID reminderId = UUID.randomUUID();
      jdbcTemplate.update(
          """
                    INSERT INTO notifications
                        (id, recipient_user_id, type, category, title, message, reference_type,
                         reference_id, status, scheduled_at, expires_at, deduplication_key)
                    VALUES (?, ?, 'CHORE_OVERDUE', 'CHORE_REMINDER', 'Overdue', 'Reminder',
                            'CHORE_ASSIGNMENT', ?, 'PENDING', NOW() + INTERVAL '2 hours',
                            NOW() + INTERVAL '3 hours', ?)
                    """,
          reminderId,
          recipientId,
          assignmentIds.getFirst(),
          key);
      jdbcTemplate.update(
          """
                    INSERT INTO notification_deliveries (notification_id, channel, status)
                    VALUES (?, 'IN_APP', 'PENDING'), (?, 'WEB_PUSH', 'PENDING')
                    """,
          reminderId,
          reminderId);
    }

    mockMvc
        .perform(get(base + "/my-chores").param("status", "UPCOMING").cookie(member.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(2))
        .andExpect(jsonPath("$[0].assignees.length()").value(2))
        .andExpect(jsonPath("$[0].canComplete").value(true))
        .andExpect(jsonPath("$[0].overdue").value(false));

    mockMvc
        .perform(
            post(base + "/assignments/" + assignmentIds.getFirst() + "/complete")
                .cookie(nonAssignee.cookie())
                .header(nonAssignee.csrfHeader(), nonAssignee.csrfToken()))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(
            post(base + "/assignments/" + assignmentIds.getFirst() + "/complete")
                .cookie(member.cookie())
                .header(member.csrfHeader(), member.csrfToken()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("COMPLETED"))
        .andExpect(jsonPath("$.assignees.length()").value(2));
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM notifications WHERE reference_id=? AND type='CHORE_OVERDUE'
                  AND status='CANCELLED'
                """,
                Integer.class,
                assignmentIds.getFirst()))
        .isEqualTo(2);
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM notification_deliveries d
                JOIN notifications n ON n.id=d.notification_id
                WHERE n.reference_id=? AND n.type='CHORE_OVERDUE' AND d.status='CANCELLED'
                """,
                Integer.class,
                assignmentIds.getFirst()))
        .isEqualTo(4);
    notificationScheduler.run();
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM notifications WHERE reference_id=? AND type='CHORE_OVERDUE'
                  AND status='PENDING'
                """,
                Integer.class,
                assignmentIds.getFirst()))
        .isZero();
    // Done lists it for the member who completed it, and for the co-assignee it was done for
    // ("Test User did it for you", to thank them).
    mockMvc
        .perform(get(base + "/my-chores").param("status", "COMPLETED").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].completedByDisplayName").value("Test User"));
    mockMvc
        .perform(get(base + "/my-chores").param("status", "COMPLETED").cookie(member.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].completedByDisplayName").value("Test User"));
    mockMvc
        .perform(
            post(base + "/assignments/" + assignmentIds.getFirst() + "/complete")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isOk());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_completions WHERE assignment_id=?",
                Integer.class,
                assignmentIds.getFirst()))
        .isEqualTo(1);
    LocalDate priorWeekDate = today.with(java.time.DayOfWeek.MONDAY).minusWeeks(1);
    UUID priorWeekAssignmentId = UUID.randomUUID();
    jdbcTemplate.update(
        """
                INSERT INTO chore_assignments
                    (id, household_id, chore_id, scheduled_for, status, title_snapshot,
                     priority_snapshot, difficulty_snapshot)
                VALUES (?, ?, ?, ?, 'COMPLETED', 'Prior week chore', 'NORMAL', 1)
                """,
        priorWeekAssignmentId,
        householdId,
        choreId,
        priorWeekDate);
    jdbcTemplate.update(
        """
                INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)
                VALUES (?, ?, ?)
                """,
        householdId,
        priorWeekAssignmentId,
        UUID.fromString(owner.userId()));
    jdbcTemplate.update(
        """
                INSERT INTO chore_completions (household_id, assignment_id, completed_by_user_id, completed_at,
                    effort_points)
                VALUES (?, ?, ?, NOW(), 1)
                """,
        householdId,
        priorWeekAssignmentId,
        UUID.fromString(owner.userId()));
    TestCompletionCredits.creditCompleters(jdbcTemplate, householdId);
    mockMvc
        .perform(
            put(base + "/chores/" + choreId)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {
                          "version":%d,
                          "title":"Clean together",
                          "schedule":{
                            "recurrenceRule":"FREQ=DAILY",
                            "timezone":"UTC",
                            "startsOn":"%s",
                            "endsOn":"%s",
                            "dueTime":"20:00",
                            "assignmentStrategy":"FIXED",
                            "participantUserIds":["%s","%s"],
                            "peopleNeeded":2
                          }
                        }
                        """
                        .formatted(
                            choreVersion(choreId),
                            startsOn,
                            startsOn.plusDays(1),
                            owner.userId(),
                            nonAssignee.userId())))
        .andExpect(status().isOk());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                assignmentIds.getFirst()))
        .isEqualTo("COMPLETED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                assignmentIds.getLast()))
        .isEqualTo("PENDING");
    assertThat(
            jdbcTemplate.query(
                "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=? ORDER BY user_id",
                (rs, row) -> rs.getObject("user_id", UUID.class),
                assignmentIds.getFirst()))
        .containsExactlyInAnyOrder(
            UUID.fromString(owner.userId()), UUID.fromString(member.userId()));
    assertThat(
            jdbcTemplate.query(
                "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=? ORDER BY user_id",
                (rs, row) -> rs.getObject("user_id", UUID.class),
                assignmentIds.getLast()))
        .containsExactlyInAnyOrder(
            UUID.fromString(owner.userId()), UUID.fromString(nonAssignee.userId()));
    mockMvc
        .perform(
            put(base + "/chores/" + choreId)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {
                          "version":%d,
                          "title":"Clean together",
                          "schedule":{
                            "recurrenceRule":"FREQ=ONCE",
                            "startsOn":"%s",
                            "assignmentStrategy":"FIXED",
                            "participantUserIds":["%s","%s"],
                            "peopleNeeded":2
                          }
                        }
                        """
                        .formatted(
                            choreVersion(choreId), today, owner.userId(), nonAssignee.userId())))
        .andExpect(status().isBadRequest());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT recurrence_rule FROM chore_schedules WHERE chore_id=?",
                String.class,
                choreId))
        .isEqualTo("FREQ=DAILY");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT ends_on FROM chore_schedules WHERE chore_id=?", LocalDate.class, choreId))
        .isEqualTo(startsOn.plusDays(1));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                assignmentIds.getFirst()))
        .isEqualTo("COMPLETED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                assignmentIds.getLast()))
        .isEqualTo("PENDING");

    mockMvc
        .perform(
            put(base + "/chores/" + choreId)
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {
                          "version":%d,
                          "title":"Clean together",
                          "schedule":{
                            "recurrenceRule":"FREQ=DAILY",
                            "timezone":"UTC",
                            "startsOn":"%s",
                            "endsOn":"%s",
                            "dueTime":"20:00",
                            "assignmentStrategy":"FIXED",
                            "participantUserIds":["%s","%s"],
                            "peopleNeeded":2
                          }
                        }
                        """
                        .formatted(
                            choreVersion(choreId),
                            startsOn,
                            startsOn,
                            owner.userId(),
                            nonAssignee.userId())))
        .andExpect(status().isOk());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                assignmentIds.getLast()))
        .isEqualTo("CANCELLED");
    String cancelledReminderKey = "cancelled-reminder-" + UUID.randomUUID();
    UUID cancelledReminderId = UUID.randomUUID();
    jdbcTemplate.update(
        """
                INSERT INTO notifications
                    (id, recipient_user_id, type, category, title, message, reference_type,
                     reference_id, status, scheduled_at, expires_at, deduplication_key)
                VALUES (?, ?, 'CHORE_OVERDUE', 'CHORE_REMINDER', 'Overdue', 'Reminder',
                        'CHORE_ASSIGNMENT', ?, 'PENDING', NOW(), NOW() + INTERVAL '1 hour', ?)
                """,
        cancelledReminderId,
        UUID.fromString(owner.userId()),
        assignmentIds.getLast(),
        cancelledReminderKey);
    jdbcTemplate.update(
        """
                INSERT INTO notification_deliveries (notification_id, channel, status)
                VALUES (?, 'IN_APP', 'PENDING'), (?, 'WEB_PUSH', 'PENDING')
                """,
        cancelledReminderId,
        cancelledReminderId);
    notificationScheduler.run();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notifications WHERE id=?", String.class, cancelledReminderId))
        .isEqualTo("CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT COUNT(*) FROM notification_deliveries
                WHERE notification_id=? AND status='CANCELLED'
                """,
                Integer.class,
                cancelledReminderId))
        .isEqualTo(2);
    String skippedReminderKey = "skipped-reminder-" + UUID.randomUUID();
    UUID skippedReminderId = UUID.randomUUID();
    jdbcTemplate.update(
        """
                INSERT INTO notifications
                    (id, recipient_user_id, type, category, title, message, reference_type,
                     reference_id, status, scheduled_at, expires_at, deduplication_key)
                VALUES (?, ?, 'CHORE_OVERDUE', 'CHORE_REMINDER', 'Overdue', 'Reminder',
                        'CHORE_ASSIGNMENT', ?, 'PENDING', NOW(), NOW() + INTERVAL '1 hour', ?)
                """,
        skippedReminderId,
        UUID.fromString(owner.userId()),
        assignmentIds.getLast(),
        skippedReminderKey);
    jdbcTemplate.update(
        """
                INSERT INTO notification_deliveries (notification_id, channel, status)
                VALUES (?, 'IN_APP', 'PENDING'), (?, 'WEB_PUSH', 'PENDING')
                """,
        skippedReminderId,
        skippedReminderId);
    jdbcTemplate.update(
        "UPDATE chore_assignments SET status='SKIPPED' WHERE id=?", assignmentIds.getLast());
    notificationScheduler.run();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notifications WHERE id=?", String.class, skippedReminderId))
        .isEqualTo("CANCELLED");
    mockMvc
        .perform(get(base + "/my-chores").param("status", "UPCOMING").cookie(member.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));
    MvcResult randomCreated =
        mockMvc
            .perform(
                post(base + "/chores")
                    .cookie(owner.cookie())
                    .header(owner.csrfHeader(), owner.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(
                        """
                        {
                          "title":"Random team task",
                          "schedule":{
                            "recurrenceRule":"FREQ=ONCE",
                            "startsOn":"%s",
                            "assignmentStrategy":"RANDOM",
                            "participantUserIds":["%s","%s","%s"],
                            "peopleNeeded":2
                          }
                        }
                        """
                            .formatted(
                                today, owner.userId(), member.userId(), nonAssignee.userId())))
            .andExpect(status().isCreated())
            .andExpect(jsonPath("$.schedule.peopleNeeded").value(2))
            .andReturn();
    UUID randomChoreId =
        UUID.fromString(
            objectMapper
                .readTree(randomCreated.getResponse().getContentAsString())
                .get("id")
                .asText());
    UUID randomAssignmentId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=?", UUID.class, randomChoreId);
    List<UUID> randomAssignees =
        jdbcTemplate.query(
            "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=? ORDER BY user_id",
            (rs, row) -> rs.getObject("user_id", UUID.class),
            randomAssignmentId);
    List<UUID> randomParticipants =
        List.of(
            UUID.fromString(owner.userId()),
            UUID.fromString(member.userId()),
            UUID.fromString(nonAssignee.userId()));
    assertThat(randomAssignees).hasSize(2).doesNotHaveDuplicates();
    assertThat(randomParticipants).containsAll(randomAssignees);
    mockMvc.perform(get(base + "/dashboard").cookie(owner.cookie())).andExpect(status().isOk());
    mockMvc.perform(get(base + "/dashboard").cookie(owner.cookie())).andExpect(status().isOk());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_assignments WHERE chore_id=?",
                Integer.class,
                randomChoreId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.query(
                "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=? ORDER BY user_id",
                (rs, row) -> rs.getObject("user_id", UUID.class),
                randomAssignmentId))
        .containsExactlyElementsOf(randomAssignees);
    mockMvc
        .perform(get(base + "/dashboard").cookie(owner.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.weekSummary.completedCount").isNumber())
        .andExpect(jsonPath("$.thisWeek").isArray())
        .andExpect(jsonPath("$.today").isArray());
    MvcResult memberStats =
        mockMvc
            .perform(get(base + "/members").cookie(owner.cookie()))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.length()").value(3))
            .andExpect(jsonPath("$[0].assignedThisWeek").isNumber())
            .andExpect(jsonPath("$[0].completedThisWeek").isNumber())
            // The membership's own creation time, the calendar's join-order tie-break.
            .andExpect(jsonPath("$[0].createdAt").isString())
            .andReturn();
    var stats = objectMapper.readTree(memberStats.getResponse().getContentAsString());
    // Each member's line of the open Progress week, by the one credit rule (CreditRules).
    java.time.Instant now = java.time.Instant.now();
    com.dirtyduty.app.progress.WeekSnapshotReader.Snapshot week =
        weekSnapshots.readLive(
            householdId,
            ZoneOffset.UTC,
            com.dirtyduty.app.progress.ProgressWeeks.openWeek(now, ZoneOffset.UTC),
            now);
    for (var memberStatsEntry : stats) {
      UUID memberId = UUID.fromString(memberStatsEntry.get("userId").asText());
      com.dirtyduty.app.progress.WeekSnapshotReader.MemberWeek expected = week.member(memberId);
      assertThat(memberStatsEntry.get("assignedThisWeek").asLong())
          .isEqualTo(expected == null ? 0 : expected.counted());
      assertThat(memberStatsEntry.get("completedThisWeek").asLong())
          .isEqualTo(expected == null ? 0 : expected.done());
    }
  }

  @Test
  void concurrentDashboardGenerationCreatesOneOccurrenceWithOnePersistedRandomTeam()
      throws Exception {
    WebSession owner = login("concurrentgeneration");
    WebSession member = login("concurrentmember");
    UUID householdId = createHousehold(owner, "Concurrent Home", "UTC");
    join(member, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    LocalDate scheduledFor = LocalDate.now(ZoneOffset.UTC).plusDays(1);
    String base = "/api/households/" + householdId;
    MvcResult created =
        mockMvc
            .perform(
                post(base + "/chores")
                    .cookie(owner.cookie())
                    .header(owner.csrfHeader(), owner.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(
                        """
                        {
                          "title":"Concurrent task",
                          "schedule":{
                            "recurrenceRule":"FREQ=ONCE",
                            "startsOn":"%s",
                            "assignmentStrategy":"RANDOM",
                            "participantUserIds":["%s","%s"],
                            "peopleNeeded":2
                          }
                        }
                        """
                            .formatted(scheduledFor, owner.userId(), member.userId())))
            .andExpect(status().isCreated())
            .andReturn();
    UUID choreId =
        UUID.fromString(
            objectMapper.readTree(created.getResponse().getContentAsString()).get("id").asText());
    UUID oldAssignment =
        jdbcTemplate.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=?", UUID.class, choreId);
    jdbcTemplate.update(
        "DELETE FROM chore_assignment_assignees WHERE assignment_id=?", oldAssignment);
    jdbcTemplate.update("DELETE FROM chore_assignments WHERE id=?", oldAssignment);

    CompletableFuture<MvcResult> first =
        CompletableFuture.supplyAsync(() -> performDashboard(base, owner));
    CompletableFuture<MvcResult> second =
        CompletableFuture.supplyAsync(() -> performDashboard(base, owner));
    CompletableFuture.allOf(first, second).join();
    assertThat(first.join().getResponse().getStatus()).isEqualTo(200);
    assertThat(second.join().getResponse().getStatus()).isEqualTo(200);
    UUID assignmentId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM chore_assignments WHERE chore_id=?", UUID.class, choreId);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_assignments WHERE chore_id=?", Integer.class, choreId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_assignment_assignees WHERE assignment_id=?",
                Integer.class,
                assignmentId))
        .isEqualTo(2);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(DISTINCT user_id) FROM chore_assignment_assignees WHERE assignment_id=?",
                Integer.class,
                assignmentId))
        .isEqualTo(2);
  }

  @Test
  void createRequiresAuthenticationAndCsrfAndValidInput() throws Exception {
    MvcResult anonymousCsrf = mockMvc.perform(get("/api/auth/csrf")).andReturn();
    CsrfResponse anonymousToken = readCsrf(anonymousCsrf);
    mockMvc
        .perform(
            post("/api/households")
                .cookie(anonymousCsrf.getResponse().getCookie("SESSION"))
                .header(anonymousToken.headerName(), anonymousToken.token())
                .contentType(APPLICATION_JSON)
                .content(validHouseholdJson()))
        .andExpect(status().isUnauthorized());

    WebSession owner = login("csrf-required");
    mockMvc
        .perform(
            post("/api/households")
                .cookie(owner.cookie())
                .contentType(APPLICATION_JSON)
                .content(validHouseholdJson()))
        .andExpect(status().isForbidden());

    mockMvc
        .perform(
            post("/api/households")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"name":"  ", "timezone":"America/Halifax"}
                        """))
        .andExpect(status().isBadRequest());

    mockMvc
        .perform(
            post("/api/households")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"name":"A", "timezone":"America/Halifax"}
                        """))
        .andExpect(status().isBadRequest());

    mockMvc
        .perform(
            post("/api/households")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(
                    """
                        {"name":"Valid Name", "timezone":"Mars/Olympus"}
                        """))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.message").value("A valid IANA timezone is required."));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM households WHERE created_by_user_id = ?",
                Integer.class,
                UUID.fromString(owner.userId())))
        .isZero();
  }

  @Test
  void householdCreationRollsBackIfOwnerMembershipPersistenceFails() throws Exception {
    WebSession owner = login("rollback-owner");
    doAnswer(
            invocation -> {
              HouseholdMembership membership = invocation.getArgument(0);
              if (failOwnerMembershipSave.get() && membership.getRole() == HouseholdRole.OWNER) {
                throw new DataIntegrityViolationException("internal database detail");
              }
              return invocation.callRealMethod();
            })
        .when(householdMembershipRepository)
        .save(any(HouseholdMembership.class));
    failOwnerMembershipSave.set(true);

    mockMvc
        .perform(
            post("/api/households")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content(validHouseholdJson()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.message").value("The request conflicts with existing data."));

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM households WHERE created_by_user_id = ?",
                Integer.class,
                UUID.fromString(owner.userId())))
        .isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM household_memberships WHERE user_id = ?",
                Integer.class,
                UUID.fromString(owner.userId())))
        .isZero();
  }

  @Test
  void householdListContainsOnlyCurrentUsersActiveMemberships() throws Exception {
    WebSession userA = login("list-a");
    WebSession userB = login("list-b");
    createHousehold(userA, "A household", "UTC");
    createHousehold(userB, "B household", "UTC");

    mockMvc
        .perform(get("/api/households").cookie(userA.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].name").value("A household"));

    UUID userAId = UUID.fromString(userA.userId());
    jdbcTemplate.update(
        "UPDATE household_memberships SET status = 'LEFT' WHERE user_id = ?", userAId);
    mockMvc
        .perform(get("/api/households").cookie(userA.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(0));

    mockMvc.perform(get("/api/households")).andExpect(status().isUnauthorized());
  }

  @Test
  void householdOwnerCanLeaveAfterTransferringOwnershipToAnActiveMember() throws Exception {
    WebSession owner = login("owner-leave");
    WebSession successor = login("owner-leave-successor");
    UUID householdId = createHousehold(owner, "Owner Leave Home", "UTC");
    join(successor, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    UUID fixedChoreId = UUID.randomUUID();
    jdbcTemplate.update(
        """
        INSERT INTO chores
            (id, household_id, title, default_priority, difficulty, created_by_user_id)
        VALUES (?, ?, 'Fixed household chore', 'NORMAL', 1, ?)
        """,
        fixedChoreId,
        householdId,
        UUID.fromString(owner.userId()));
    jdbcTemplate.update(
        """
        INSERT INTO chore_schedules
            (household_id, chore_id, recurrence_rule, timezone, starts_on,
             assignment_strategy, fixed_assignee_user_id, strategy_config)
        VALUES (?, ?, 'FREQ=DAILY', 'UTC', CURRENT_DATE, 'FIXED', ?, ?::jsonb)
        """,
        householdId,
        fixedChoreId,
        UUID.fromString(owner.userId()),
        "{\"participantUserIds\":[\"" + owner.userId() + "\"],\"peopleNeeded\":1}");

    mockMvc
        .perform(
            post("/api/households/" + householdId + "/leave")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken())
                .contentType(APPLICATION_JSON)
                .content("{\"newOwnerUserId\":\"" + successor.userId() + "\"}"))
        .andExpect(status().isNoContent());

    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT role FROM household_memberships
                WHERE household_id=? AND user_id=?
                """,
                String.class,
                householdId,
                UUID.fromString(owner.userId())))
        .isEqualTo("MEMBER");
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT status FROM household_memberships
                WHERE household_id=? AND user_id=?
                """,
                String.class,
                householdId,
                UUID.fromString(owner.userId())))
        .isEqualTo("LEFT");
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT role FROM household_memberships
                WHERE household_id=? AND user_id=?
                """,
                String.class,
                householdId,
                UUID.fromString(successor.userId())))
        .isEqualTo("OWNER");
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT assignment_strategy FROM chore_schedules WHERE chore_id=?
                """,
                String.class,
                fixedChoreId))
        .isEqualTo("FIXED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT fixed_assignee_user_id FROM chore_schedules WHERE chore_id=?",
                UUID.class,
                fixedChoreId))
        .isNull();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT is_active FROM chore_schedules WHERE chore_id=?",
                Boolean.class,
                fixedChoreId))
        .isFalse();
    mockMvc
        .perform(
            post("/api/households/" + householdId + "/chores/" + fixedChoreId + "/activate")
                .cookie(successor.cookie())
                .header(successor.csrfHeader(), successor.csrfToken()))
        .andExpect(status().isBadRequest());
  }

  @Test
  void householdNotificationDeletionPreservesOtherHouseholdAndAccountNotices() throws Exception {
    WebSession owner = login("delete-scope");
    UUID householdId = createHousehold(owner, "Delete Scope Home", "UTC");
    UUID otherHouseholdId = createHousehold(owner, "Other Delete Scope Home", "UTC");
    String householdKey = "delete-scope-household-" + UUID.randomUUID();
    String otherHouseholdKey = "delete-scope-other-" + UUID.randomUUID();
    String accountKey = "delete-scope-account-" + UUID.randomUUID();
    UUID ownerId = UUID.fromString(owner.userId());

    jdbcTemplate.update(
        """
        INSERT INTO notifications
            (recipient_user_id, type, category, title, message, status, scheduled_at,
             deduplication_key, reference_type, reference_id)
        VALUES (?, 'CHORE_DUE_SOON', 'CHORE_REMINDER', 'Household notice', 'Reminder',
                'PENDING', NOW() + INTERVAL '1 day', ?, 'HOUSEHOLD', ?)
        """,
        ownerId,
        householdKey,
        householdId);
    jdbcTemplate.update(
        """
        INSERT INTO notifications
            (recipient_user_id, type, category, title, message, status, scheduled_at,
             deduplication_key, reference_type, reference_id)
        VALUES (?, 'CHORE_DUE_SOON', 'CHORE_REMINDER', 'Other notice', 'Reminder',
                'PENDING', NOW() + INTERVAL '1 day', ?, 'HOUSEHOLD', ?)
        """,
        ownerId,
        otherHouseholdKey,
        otherHouseholdId);
    jdbcTemplate.update(
        """
        INSERT INTO notifications
            (recipient_user_id, type, category, title, message, status, scheduled_at,
             deduplication_key)
        VALUES (?, 'CHORE_DUE_SOON', 'CHORE_REMINDER', 'Account notice', 'Reminder',
                'PENDING', NOW() + INTERVAL '1 day', ?)
        """,
        ownerId,
        accountKey);

    UUID householdNotificationId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM notifications WHERE deduplication_key=?", UUID.class, householdKey);
    UUID otherNotificationId =
        jdbcTemplate.queryForObject(
            "SELECT id FROM notifications WHERE deduplication_key=?",
            UUID.class,
            otherHouseholdKey);
    jdbcTemplate.update(
        """
        INSERT INTO notification_deliveries (notification_id, channel, status)
        VALUES (?, 'IN_APP', 'PENDING'), (?, 'IN_APP', 'PENDING')
        """,
        householdNotificationId,
        otherNotificationId);

    new TransactionTemplate(transactionManager)
        .executeWithoutResult(
            status -> membershipExitCleanupService.deleteHouseholdNotifications(householdId));

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notifications WHERE deduplication_key=?",
                Integer.class,
                householdKey))
        .isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification_deliveries WHERE notification_id=?",
                Integer.class,
                householdNotificationId))
        .isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notifications WHERE deduplication_key=?",
                String.class,
                otherHouseholdKey))
        .isEqualTo("PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM notification_deliveries WHERE notification_id=?",
                Integer.class,
                otherNotificationId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notifications WHERE deduplication_key=?",
                String.class,
                accountKey))
        .isEqualTo("PENDING");
  }

  @Test
  void removedMembershipRejoinsOnlyWithNewValidInviteAndKeepsHistoryAndScheduleChanges()
      throws Exception {
    WebSession owner = login("removed-owner");
    WebSession removedUser = login("removed-user");
    WebSession inviteConsumer = login("removed-invite-consumer");
    UUID householdId = createHousehold(owner, "Removed Home", "UTC");
    join(removedUser, inviteLinkToken(owner, householdId)).andExpect(status().isOk());
    UUID otherHouseholdId = createHousehold(owner, "Other Home", "UTC");
    join(removedUser, inviteLinkToken(owner, otherHouseholdId)).andExpect(status().isOk());
    jdbcTemplate.update(
        "UPDATE household_memberships SET role = 'ADMIN' WHERE household_id = ? AND user_id = ?",
        householdId,
        UUID.fromString(removedUser.userId()));

    UUID choreId = UUID.randomUUID();
    jdbcTemplate.update(
        """
                INSERT INTO chores (id, household_id, title, default_priority, difficulty, created_by_user_id)
                VALUES (?, ?, 'Rejoin schedule', 'NORMAL', 1, ?)
                """,
        choreId,
        householdId,
        UUID.fromString(owner.userId()));
    jdbcTemplate.update(
        """
                INSERT INTO chore_schedules
                    (household_id, chore_id, recurrence_rule, timezone, starts_on,
                     assignment_strategy, strategy_config)
                VALUES (?, ?, 'FREQ=DAILY', 'UTC', (NOW() AT TIME ZONE 'UTC')::date, 'ROUND_ROBIN',
                        jsonb_build_object('peopleNeeded', 1, 'participantUserIds',
                            jsonb_build_array(?::text, ?::text)))
                """,
        householdId,
        choreId,
        owner.userId(),
        removedUser.userId());

    UUID historicalAssignmentId = UUID.randomUUID();
    jdbcTemplate.update(
        """
                INSERT INTO chore_assignments
                    (id, household_id, chore_id, scheduled_for, status, assigned_to_user_id,
                     title_snapshot, priority_snapshot, difficulty_snapshot)
                VALUES (?, ?, ?, (NOW() AT TIME ZONE 'UTC')::date - 1, 'COMPLETED', ?, 'Old chore title', 'NORMAL', 1)
                """,
        historicalAssignmentId,
        householdId,
        choreId,
        UUID.fromString(removedUser.userId()));
    jdbcTemplate.update(
        """
                INSERT INTO chore_completions (household_id, assignment_id, completed_by_user_id,
                    effort_points)
                VALUES (?, ?, ?, 1)
                """,
        householdId,
        historicalAssignmentId,
        UUID.fromString(removedUser.userId()));
    TestCompletionCredits.creditCompleters(jdbcTemplate, householdId);
    String futureNotificationKey = "removed-member-future-" + UUID.randomUUID();
    String otherHouseholdNotificationKey = "other-household-" + UUID.randomUUID();
    String unattributableNotificationKey = "unattributable-" + UUID.randomUUID();
    String sentHistoryKey = "sent-household-history-" + UUID.randomUUID();
    UUID sharedPrimaryAssignmentId = UUID.randomUUID();
    UUID sharedNonPrimaryAssignmentId = UUID.randomUUID();
    UUID lastAssigneeAssignmentId = UUID.randomUUID();
    UUID legacyPrimaryAssignmentId = UUID.randomUUID();
    UUID currentDateAssignmentId = UUID.randomUUID();
    UUID submittedAssignmentId = UUID.randomUUID();
    UUID overduePendingAssignmentId = UUID.randomUUID();
    String insertPendingAssignmentSql =
        """
        INSERT INTO chore_assignments
            (id, household_id, chore_id, assigned_to_user_id, scheduled_for, due_at, status,
             title_snapshot, priority_snapshot, difficulty_snapshot, estimated_minutes_snapshot)
        SELECT ?, c.household_id, c.id, ?, (NOW() AT TIME ZONE 'UTC')::date + ?, TIMESTAMPTZ '2030-01-01 12:00:00+00',
               'PENDING', 'Shared exit assignment', 'NORMAL', 1, 25
        FROM chores c WHERE c.household_id=? ORDER BY c.created_at LIMIT 1
        """;
    jdbcTemplate.update(
        insertPendingAssignmentSql,
        sharedPrimaryAssignmentId,
        UUID.fromString(removedUser.userId()),
        1,
        householdId);
    jdbcTemplate.update(
        insertPendingAssignmentSql,
        sharedNonPrimaryAssignmentId,
        UUID.fromString(owner.userId()),
        2,
        householdId);
    jdbcTemplate.update(
        insertPendingAssignmentSql,
        lastAssigneeAssignmentId,
        UUID.fromString(removedUser.userId()),
        3,
        householdId);
    jdbcTemplate.update(
        insertPendingAssignmentSql,
        legacyPrimaryAssignmentId,
        UUID.fromString(removedUser.userId()),
        4,
        householdId);
    jdbcTemplate.update(
        insertPendingAssignmentSql,
        currentDateAssignmentId,
        UUID.fromString(removedUser.userId()),
        0,
        householdId);
    jdbcTemplate.update(
        """
        INSERT INTO chore_assignments
            (id, household_id, chore_id, assigned_to_user_id, scheduled_for, due_at, status,
             title_snapshot, priority_snapshot, difficulty_snapshot, estimated_minutes_snapshot)
        SELECT ?, c.household_id, c.id, ?, (NOW() AT TIME ZONE 'UTC')::date, TIMESTAMPTZ '2030-01-01 12:00:00+00',
               'SUBMITTED', 'Submitted exit assignment', 'NORMAL', 1, 25
        FROM chores c WHERE c.household_id=? ORDER BY c.created_at LIMIT 1
        """,
        submittedAssignmentId,
        UUID.fromString(removedUser.userId()),
        householdId);
    jdbcTemplate.update(
        """
        INSERT INTO chore_assignments
            (id, household_id, chore_id, assigned_to_user_id, scheduled_for, due_at, status,
             title_snapshot, priority_snapshot, difficulty_snapshot, estimated_minutes_snapshot)
        SELECT ?, c.household_id, c.id, ?, (NOW() AT TIME ZONE 'UTC')::date - 1, NOW() - INTERVAL '1 day',
               'PENDING', 'Overdue exit assignment', 'NORMAL', 1, 25
        FROM chores c WHERE c.household_id=? ORDER BY c.created_at LIMIT 1
        """,
        overduePendingAssignmentId,
        UUID.fromString(removedUser.userId()),
        householdId);
    jdbcTemplate.update(
        """
        INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)
        VALUES (?, ?, ?), (?, ?, ?), (?, ?, ?)
        """,
        householdId,
        currentDateAssignmentId,
        UUID.fromString(removedUser.userId()),
        householdId,
        submittedAssignmentId,
        UUID.fromString(removedUser.userId()),
        householdId,
        overduePendingAssignmentId,
        UUID.fromString(removedUser.userId()));
    jdbcTemplate.update(
        """
        INSERT INTO chore_assignment_assignees (household_id, assignment_id, user_id)
        VALUES (?, ?, ?), (?, ?, ?), (?, ?, ?), (?, ?, ?), (?, ?, ?)
        """,
        householdId,
        sharedPrimaryAssignmentId,
        UUID.fromString(owner.userId()),
        householdId,
        sharedPrimaryAssignmentId,
        UUID.fromString(removedUser.userId()),
        householdId,
        sharedNonPrimaryAssignmentId,
        UUID.fromString(owner.userId()),
        householdId,
        sharedNonPrimaryAssignmentId,
        UUID.fromString(removedUser.userId()),
        householdId,
        lastAssigneeAssignmentId,
        UUID.fromString(removedUser.userId()));
    UUID notificationEventId =
        jdbcTemplate.queryForObject(
            """
                    INSERT INTO notification_events
                        (event_type, actor_user_id, household_id, reference_type, reference_id,
                         title, message, category)
                    VALUES ('CHORE_REMINDER', ?, ?, 'HOUSEHOLD', ?, 'Chore reminder', 'Upcoming chore',
                            'CHORE_REMINDER')
                    RETURNING id
                    """,
            UUID.class,
            UUID.fromString(owner.userId()),
            householdId,
            householdId);
    UUID otherHouseholdEventId =
        jdbcTemplate.queryForObject(
            """
                    INSERT INTO notification_events
                        (event_type, actor_user_id, household_id, reference_type, reference_id,
                         title, message, category)
                    VALUES ('CHORE_REMINDER', ?, ?, 'HOUSEHOLD', ?, 'Chore reminder', 'Upcoming chore',
                            'CHORE_REMINDER')
                    RETURNING id
                    """,
            UUID.class,
            UUID.fromString(owner.userId()),
            otherHouseholdId,
            otherHouseholdId);
    jdbcTemplate.update(
        """
                INSERT INTO notifications
                    (recipient_user_id, event_id, type, category, title, message, status, scheduled_at,
                     deduplication_key)
                VALUES (?, ?, 'CHORE_DUE_SOON', 'CHORE_REMINDER', 'Upcoming chore', 'Reminder',
                        'PENDING', NOW() + INTERVAL '1 day', ?)
                """,
        UUID.fromString(removedUser.userId()),
        notificationEventId,
        futureNotificationKey);
    jdbcTemplate.update(
        """
                INSERT INTO notifications
                    (recipient_user_id, event_id, type, category, title, message, status, scheduled_at,
                     deduplication_key)
                VALUES (?, ?, 'CHORE_DUE_SOON', 'CHORE_REMINDER', 'Other household', 'Reminder',
                        'PENDING', NOW() + INTERVAL '1 day', ?)
                """,
        UUID.fromString(removedUser.userId()),
        otherHouseholdEventId,
        otherHouseholdNotificationKey);
    jdbcTemplate.update(
        """
                INSERT INTO notifications
                    (recipient_user_id, type, category, title, message, status, scheduled_at,
                     deduplication_key)
                VALUES (?, 'CHORE_DUE_SOON', 'CHORE_REMINDER', 'Account notice', 'Reminder',
                        'PENDING', NOW() + INTERVAL '1 day', ?)
                """,
        UUID.fromString(removedUser.userId()),
        unattributableNotificationKey);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT event_id FROM notifications WHERE deduplication_key = ?",
                UUID.class,
                unattributableNotificationKey))
        .isNull();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT reference_type FROM notifications WHERE deduplication_key = ?",
                String.class,
                unattributableNotificationKey))
        .isNull();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT reference_id FROM notifications WHERE deduplication_key = ?",
                UUID.class,
                unattributableNotificationKey))
        .isNull();
    jdbcTemplate.update(
        """
                INSERT INTO notifications
                    (recipient_user_id, event_id, type, category, title, message, status, scheduled_at,
                     sent_at, read_at, deduplication_key)
                VALUES (?, ?, 'CHORE_DUE_SOON', 'CHORE_REMINDER', 'Sent history', 'Reminder',
                        'SENT', NOW() - INTERVAL '1 hour', NOW() - INTERVAL '1 hour',
                        NOW() - INTERVAL '30 minutes', ?)
                """,
        UUID.fromString(removedUser.userId()),
        notificationEventId,
        sentHistoryKey);
    jdbcTemplate.update(
        """
                INSERT INTO notification_deliveries (notification_id, channel, status)
                SELECT id, 'WEB_PUSH', 'PENDING' FROM notifications WHERE deduplication_key=?
                """,
        futureNotificationKey);
    jdbcTemplate.update(
        """
                INSERT INTO notification_deliveries (notification_id, channel, status)
                SELECT id, 'WEB_PUSH', 'PENDING' FROM notifications
                WHERE deduplication_key=?
                """,
        otherHouseholdNotificationKey);
    jdbcTemplate.update(
        """
                INSERT INTO notification_deliveries (notification_id, channel, status, sent_at)
                SELECT id, 'IN_APP', 'SENT', sent_at FROM notifications WHERE deduplication_key=?
                """,
        sentHistoryKey);
    jdbcTemplate.update(
        """
                INSERT INTO notification_deliveries (notification_id, channel, status)
                SELECT id, 'WEB_PUSH', 'FAILED' FROM notifications WHERE deduplication_key=?
                """,
        sentHistoryKey);

    mockMvc
        .perform(
            post("/api/households/" + householdId + "/members/" + removedUser.userId() + "/remove")
                .cookie(owner.cookie())
                .header(owner.csrfHeader(), owner.csrfToken()))
        .andExpect(status().isOk());
    assertMembership(removedUser, householdId, "MEMBER", "REMOVED");
    mockMvc
        .perform(get("/api/households").cookie(removedUser.cookie()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(1))
        .andExpect(jsonPath("$[0].id").value(otherHouseholdId.toString()));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notifications WHERE deduplication_key = ?",
                String.class,
                futureNotificationKey))
        .isEqualTo("CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT d.status FROM notification_deliveries d JOIN notifications n "
                    + "ON n.id=d.notification_id WHERE n.deduplication_key=? AND d.channel='WEB_PUSH'",
                String.class,
                futureNotificationKey))
        .isEqualTo("CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notifications WHERE deduplication_key = ?",
                String.class,
                otherHouseholdNotificationKey))
        .isEqualTo("PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT d.status FROM notification_deliveries d JOIN notifications n "
                    + "ON n.id=d.notification_id WHERE n.deduplication_key=? AND d.channel='WEB_PUSH'",
                String.class,
                otherHouseholdNotificationKey))
        .isEqualTo("PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notifications WHERE deduplication_key = ?",
                String.class,
                unattributableNotificationKey))
        .isEqualTo("PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM notifications WHERE deduplication_key = ?",
                String.class,
                sentHistoryKey))
        .isEqualTo("SENT");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT read_at FROM notifications WHERE deduplication_key = ?",
                OffsetDateTime.class,
                sentHistoryKey))
        .isNotNull();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT d.status FROM notification_deliveries d JOIN notifications n "
                    + "ON n.id=d.notification_id WHERE n.deduplication_key=? AND d.channel='WEB_PUSH'",
                String.class,
                sentHistoryKey))
        .isEqualTo("CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                sharedPrimaryAssignmentId))
        .isEqualTo("PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT assigned_to_user_id FROM chore_assignments WHERE id=?",
                UUID.class,
                sharedPrimaryAssignmentId))
        .isEqualTo(UUID.fromString(owner.userId()));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT due_at FROM chore_assignments WHERE id=?",
                OffsetDateTime.class,
                sharedPrimaryAssignmentId))
        .isEqualTo(OffsetDateTime.parse("2030-01-01T12:00:00Z"));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT title_snapshot FROM chore_assignments WHERE id=?",
                String.class,
                sharedPrimaryAssignmentId))
        .isEqualTo("Shared exit assignment");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT user_id FROM chore_assignment_assignees WHERE assignment_id=?",
                UUID.class,
                sharedPrimaryAssignmentId))
        .isEqualTo(UUID.fromString(owner.userId()));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                sharedNonPrimaryAssignmentId))
        .isEqualTo("PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT assigned_to_user_id FROM chore_assignments WHERE id=?",
                UUID.class,
                sharedNonPrimaryAssignmentId))
        .isEqualTo(UUID.fromString(owner.userId()));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                lastAssigneeAssignmentId))
        .isEqualTo("CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT assigned_to_user_id FROM chore_assignments WHERE id=?",
                UUID.class,
                lastAssigneeAssignmentId))
        .isNull();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                legacyPrimaryAssignmentId))
        .isEqualTo("CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT assigned_to_user_id FROM chore_assignments WHERE id=?",
                UUID.class,
                legacyPrimaryAssignmentId))
        .isNull();
    java.sql.Timestamp removedAt =
        jdbcTemplate.queryForObject(
            "SELECT left_at FROM household_memberships WHERE household_id = ? AND user_id = ?",
            java.sql.Timestamp.class,
            householdId,
            UUID.fromString(removedUser.userId()));
    assertThat(removedAt).isNotNull();
    String participantIdsAfterRemoval =
        jdbcTemplate.queryForObject(
            "SELECT strategy_config -> 'participantUserIds' ->> 0 FROM chore_schedules WHERE chore_id = ?",
            String.class,
            choreId);
    assertThat(participantIdsAfterRemoval).isEqualTo(owner.userId());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_completions WHERE assignment_id = ?",
                Integer.class,
                historicalAssignmentId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id = ?",
                String.class,
                historicalAssignmentId))
        .isEqualTo("COMPLETED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                currentDateAssignmentId))
        .isEqualTo("CANCELLED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                submittedAssignmentId))
        .isEqualTo("SUBMITTED");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT assigned_to_user_id FROM chore_assignments WHERE id=?",
                UUID.class,
                submittedAssignmentId))
        .isEqualTo(UUID.fromString(removedUser.userId()));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_assignment_assignees WHERE assignment_id=? AND user_id=?",
                Integer.class,
                submittedAssignmentId,
                UUID.fromString(removedUser.userId())))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM chore_assignments WHERE id=?",
                String.class,
                overduePendingAssignmentId))
        .isEqualTo("PENDING");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT assigned_to_user_id FROM chore_assignments WHERE id=?",
                UUID.class,
                overduePendingAssignmentId))
        .isEqualTo(UUID.fromString(removedUser.userId()));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_assignment_assignees WHERE assignment_id=? AND user_id=?",
                Integer.class,
                overduePendingAssignmentId,
                UUID.fromString(removedUser.userId())))
        .isEqualTo(1);

    // Exercise legacy rows that still retain an elevated role after removal.
    jdbcTemplate.update(
        "UPDATE household_memberships SET role = 'ADMIN' WHERE household_id = ? AND user_id = ?",
        householdId,
        UUID.fromString(removedUser.userId()));

    // The link that was current when they were removed doesn't bring them back.
    String staleLink = inviteLinkToken(owner, householdId);
    join(inviteConsumer, staleLink).andExpect(status().isOk());
    join(removedUser, staleLink).andExpect(status().isNotFound());
    assertMembership(removedUser, householdId, "ADMIN", "REMOVED");

    String newLink = resetInviteLink(owner, householdId);
    join(removedUser, newLink)
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.household.currentUserRole").value("MEMBER"));
    assertMembership(removedUser, householdId, "MEMBER", "ACTIVE");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM household_memberships WHERE household_id = ? AND user_id = ?",
                Integer.class,
                householdId,
                UUID.fromString(removedUser.userId())))
        .isEqualTo(1);
    java.sql.Timestamp joinedAt =
        jdbcTemplate.queryForObject(
            "SELECT joined_at FROM household_memberships WHERE household_id = ? AND user_id = ?",
            java.sql.Timestamp.class,
            householdId,
            UUID.fromString(removedUser.userId()));
    assertThat(joinedAt.toInstant()).isAfter(removedAt.toInstant());
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT left_at FROM household_memberships WHERE household_id = ? AND user_id = ?",
                java.sql.Timestamp.class,
                householdId,
                UUID.fromString(removedUser.userId())))
        .isNull();
    assertThat(
            jdbcTemplate.queryForObject(
                """
                SELECT EXISTS (
                    SELECT 1
                    FROM chore_schedules schedule,
                         jsonb_array_elements_text(schedule.strategy_config -> 'participantUserIds') participant_id
                    WHERE schedule.chore_id = ? AND participant_id = ?
                )
                """,
                Boolean.class,
                choreId,
                removedUser.userId()))
        .isFalse();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM chore_completions WHERE assignment_id = ?",
                Integer.class,
                historicalAssignmentId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM activity_events WHERE household_id = ? AND event_type = 'MEMBER_REJOINED' AND entity_id = ?",
                Integer.class,
                householdId,
                UUID.fromString(removedUser.userId())))
        .isEqualTo(1);
  }

  @Test
  void linkForAnotherHouseholdDoesNotReactivateOldMembership() throws Exception {
    WebSession ownerA = login("cross-household-owner-a");
    WebSession ownerB = login("cross-household-owner-b");
    WebSession formerMember = login("cross-household-former-member");
    UUID householdA = createHousehold(ownerA, "Old Household", "UTC");
    UUID householdB = createHousehold(ownerB, "Invited Household", "UTC");
    jdbcTemplate.update(
        """
                INSERT INTO household_memberships (household_id, user_id, role, status, left_at)
                VALUES (?, ?, 'OWNER', 'REMOVED', NOW())
                """,
        householdA,
        UUID.fromString(formerMember.userId()));

    join(formerMember, inviteLinkToken(ownerB, householdB))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.household.name").value("Invited Household"))
        .andExpect(jsonPath("$.household.currentUserRole").value("MEMBER"));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM household_memberships WHERE household_id = ? AND user_id = ?",
                String.class,
                householdA,
                UUID.fromString(formerMember.userId())))
        .isEqualTo("REMOVED");
    assertMembership(formerMember, householdB, "MEMBER", "ACTIVE");
    join(formerMember, resetInviteLink(ownerA, householdA))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.household.currentUserRole").value("MEMBER"));
    assertMembership(formerMember, householdA, "MEMBER", "ACTIVE");
  }

  private UUID createHousehold(WebSession session, String name, String timezone) throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/api/households")
                    .cookie(session.cookie())
                    .header(session.csrfHeader(), session.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content("{\"name\":\"" + name + "\",\"timezone\":\"" + timezone + "\"}"))
            .andExpect(status().isCreated())
            .andReturn();
    return UUID.fromString(
        objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
  }

  private UUID createHouseholdWithDescription(WebSession session, String name, String description)
      throws Exception {
    MvcResult result =
        mockMvc
            .perform(
                post("/api/households")
                    .cookie(session.cookie())
                    .header(session.csrfHeader(), session.csrfToken())
                    .contentType(APPLICATION_JSON)
                    .content(
                        objectMapper.writeValueAsString(
                            Map.of("name", name, "timezone", "UTC", "description", description))))
            .andExpect(status().isCreated())
            .andReturn();
    return UUID.fromString(
        objectMapper.readTree(result.getResponse().getContentAsString()).get("id").asText());
  }

  private String pushSubscriptionJson(String endpoint, String key, String auth) {
    return "{\"endpoint\":\""
        + endpoint
        + "\",\"publicKey\":\""
        + key
        + "\",\"authSecret\":\""
        + auth
        + "\"}";
  }

  private String pushSubscriptionHealthJson(String endpoint, String key, String auth) {
    return pushSubscriptionJson(endpoint, key, auth);
  }

  private void insertRetentionNotification(UUID userId, String key, String readAtExpression) {
    jdbcTemplate.update(
        """
                INSERT INTO notifications
                    (recipient_user_id, type, category, title, message, status,
                     scheduled_at, sent_at, read_at, deduplication_key)
                VALUES (?, 'HOUSEHOLD_JOINED', 'HOUSEHOLD', 'Update', 'Body', 'SENT',
                        NOW(), NOW(), %s, ?)
                """
            .formatted(readAtExpression == null ? "NULL" : readAtExpression),
        userId,
        key);
  }

  private int notificationCount(String key) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM notifications WHERE deduplication_key=?", Integer.class, key);
  }

  private void setNotificationPreferences(
      UUID userId,
      boolean remindersEnabled,
      boolean overdueEnabled,
      boolean competitiveEnabled,
      boolean householdEnabled,
      boolean pushEnabled) {
    jdbcTemplate.update(
        """
                INSERT INTO notification_preferences
                    (user_id, chore_reminders_enabled, overdue_enabled,
                     competitive_notifications_enabled, household_updates_enabled, push_enabled)
                VALUES (?, ?, ?, ?, ?, ?)
                ON CONFLICT (user_id) DO UPDATE SET
                    chore_reminders_enabled=EXCLUDED.chore_reminders_enabled,
                    overdue_enabled=EXCLUDED.overdue_enabled,
                    competitive_notifications_enabled=EXCLUDED.competitive_notifications_enabled,
                    household_updates_enabled=EXCLUDED.household_updates_enabled,
                    push_enabled=EXCLUDED.push_enabled
                """,
        userId,
        remindersEnabled,
        overdueEnabled,
        competitiveEnabled,
        householdEnabled,
        pushEnabled);
  }

  private int notificationCountByReference(UUID referenceId) {
    return jdbcTemplate.queryForObject(
        "SELECT COUNT(*) FROM notifications WHERE reference_id=?", Integer.class, referenceId);
  }

  private String notificationStatus(UUID referenceId) {
    return jdbcTemplate.queryForObject(
        "SELECT status FROM notifications WHERE reference_id=?", String.class, referenceId);
  }

  private String notificationDeliveryStatus(UUID referenceId, String channel) {
    return jdbcTemplate.queryForObject(
        """
                SELECT d.status FROM notification_deliveries d
                JOIN notifications n ON n.id=d.notification_id
                WHERE n.reference_id=? AND d.channel=?
                """,
        String.class,
        referenceId,
        channel);
  }

  /** The household's current invite-link token. */
  private String inviteLinkToken(WebSession session, UUID householdId) throws Exception {
    return inviteToken(mockMvc.perform(get(inviteLinkPath(householdId)).cookie(session.cookie())));
  }

  private String resetInviteLink(WebSession session, UUID householdId) throws Exception {
    return inviteToken(
        mockMvc.perform(
            post(inviteLinkPath(householdId) + "/reset")
                .cookie(session.cookie())
                .header(session.csrfHeader(), session.csrfToken())));
  }

  private String inviteToken(org.springframework.test.web.servlet.ResultActions actions)
      throws Exception {
    MvcResult result = actions.andExpect(status().isOk()).andReturn();
    return objectMapper.readTree(result.getResponse().getContentAsString()).get("token").asText();
  }

  private MvcResult performDashboard(String base, WebSession session) {
    try {
      return mockMvc.perform(get(base + "/dashboard").cookie(session.cookie())).andReturn();
    } catch (Exception exception) {
      throw new IllegalStateException(exception);
    }
  }

  private org.springframework.test.web.servlet.ResultActions join(WebSession session, String token)
      throws Exception {
    return mockMvc.perform(
        post("/api/household-links/join")
            .cookie(session.cookie())
            .header(session.csrfHeader(), session.csrfToken())
            .contentType(APPLICATION_JSON)
            .content("{\"token\":\"" + token + "\"}"));
  }

  private WebSession login(String prefix) throws Exception {
    String emailPrefix =
        prefix
            .substring(0, Math.min(prefix.length(), 8))
            .replaceAll("[^a-zA-Z0-9]", "")
            .toLowerCase(java.util.Locale.ROOT);
    String email = "hhtest-" + emailPrefix + "-" + UUID.randomUUID() + "@example.com";
    authService.register(new RegisterRequest("Test User", email, PASSWORD));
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
                    .content("{\"email\":\"" + email + "\",\"password\":\"" + PASSWORD + "\"}"))
            .andReturn();
    assertThat(loginResult.getResponse().getStatus())
        .as("login response: %s", loginResult.getResponse().getContentAsString())
        .isEqualTo(200);
    Cookie cookie = loginResult.getResponse().getCookie("SESSION");
    MvcResult authenticatedCsrfResult =
        mockMvc.perform(get("/api/auth/csrf").cookie(cookie)).andReturn();
    CsrfResponse csrf = readCsrf(authenticatedCsrfResult);
    return new WebSession(cookie, csrf.headerName(), csrf.token(), user.getId().toString());
  }

  private CsrfResponse readCsrf(MvcResult result) throws Exception {
    return objectMapper.readValue(result.getResponse().getContentAsString(), CsrfResponse.class);
  }

  private void assertMembership(
      WebSession session, UUID householdId, String role, String membershipStatus) {
    assertThat(
            jdbcTemplate.queryForMap(
                """
                SELECT role, status, joined_at
                FROM household_memberships
                WHERE household_id = ? AND user_id = ?
                """,
                householdId,
                UUID.fromString(session.userId())))
        .containsEntry("role", role)
        .containsEntry("status", membershipStatus)
        .containsKey("joined_at");
  }

  private String inviteLinkPath(UUID householdId) {
    return "/api/households/" + householdId + "/invite-link";
  }

  private String validHouseholdJson() {
    return "{\"name\":\"Valid Home\",\"timezone\":\"UTC\"}";
  }

  private void await(CountDownLatch latch, String description) {
    try {
      if (!latch.await(10, TimeUnit.SECONDS)) {
        throw new IllegalStateException("Timed out waiting for " + description + ".");
      }
    } catch (InterruptedException exception) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException(
          "Interrupted while waiting for " + description + ".", exception);
    }
  }

  private boolean awaitAnyBackendBlockedBy(int blockerPid) throws InterruptedException {
    long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
    while (System.nanoTime() < deadline) {
      Boolean blocked =
          jdbcTemplate.queryForObject(
              """
              SELECT EXISTS (
                  SELECT 1
                  FROM pg_stat_activity
                  WHERE ? = ANY(pg_blocking_pids(pid))
              )
              """,
              Boolean.class,
              blockerPid);
      if (Boolean.TRUE.equals(blocked)) {
        return true;
      }
      Thread.sleep(25);
    }
    return false;
  }

  private MvcResult requestWhileHouseholdDeletionCommits(
      WebSession owner, UUID householdId, String householdName, HouseholdHttpRequest request)
      throws Exception {
    CountDownLatch householdLocked = new CountDownLatch(1);
    CountDownLatch releaseDelete = new CountDownLatch(1);
    AtomicInteger blockerPid = new AtomicInteger();
    CompletableFuture<Void> deletion =
        CompletableFuture.runAsync(
            () ->
                new TransactionTemplate(transactionManager)
                    .executeWithoutResult(
                        status -> {
                          blockerPid.set(
                              jdbcTemplate.queryForObject(
                                  "SELECT pg_backend_pid()", Integer.class));
                          jdbcTemplate.queryForObject(
                              "SELECT id FROM households WHERE id = ? FOR UPDATE",
                              UUID.class,
                              householdId);
                          householdLocked.countDown();
                          await(releaseDelete, "household deletion release");
                          householdService.deleteHousehold(
                              householdId,
                              new DeleteHouseholdRequest(householdName, PASSWORD),
                              new UsernamePasswordAuthenticationToken(
                                  userRepository
                                      .findById(UUID.fromString(owner.userId()))
                                      .orElseThrow()
                                      .getEmail(),
                                  null));
                        }));
    try {
      assertThat(householdLocked.await(10, TimeUnit.SECONDS)).isTrue();
      CompletableFuture<MvcResult> waitingRequest =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  return request.perform();
                } catch (Exception exception) {
                  throw new IllegalStateException(exception);
                }
              });
      assertThat(awaitAnyBackendBlockedBy(blockerPid.get())).isTrue();
      releaseDelete.countDown();
      deletion.get(10, TimeUnit.SECONDS);
      return waitingRequest.get(10, TimeUnit.SECONDS);
    } finally {
      releaseDelete.countDown();
      deletion.get(10, TimeUnit.SECONDS);
    }
  }

  private void assertHouseholdForbiddenResponse(MvcResult response, String path) throws Exception {
    JsonNode body = objectMapper.readTree(response.getResponse().getContentAsString());
    assertThat(response.getResponse().getStatus()).isEqualTo(403);
    assertThat(body.path("status").asInt()).isEqualTo(403);
    assertThat(body.path("error").asText()).isEqualTo("Forbidden");
    assertThat(body.path("message").asText()).isNotBlank();
    assertThat(body.path("path").asText()).isEqualTo(path);
    assertThat(body.path("timestamp").isMissingNode()).isFalse();
  }

  private void clearHouseholdData() {
    String testUsers = "SELECT id FROM users WHERE email LIKE 'hhtest-%@example.com'";
    String testHouseholds =
        "SELECT id FROM households WHERE created_by_user_id IN (" + testUsers + ")";
    jdbcTemplate.update("DELETE FROM auth_rate_limit_bucket WHERE scope LIKE 'HOUSEHOLD_LINK_%'");
    jdbcTemplate.update(
        "DELETE FROM notifications WHERE recipient_user_id IN ("
            + testUsers
            + ") OR event_id IN (SELECT id FROM notification_events WHERE household_id IN ("
            + testHouseholds
            + ") OR actor_user_id IN ("
            + testUsers
            + "))");
    jdbcTemplate.update(
        "DELETE FROM notification_events WHERE household_id IN ("
            + testHouseholds
            + ") OR actor_user_id IN ("
            + testUsers
            + ")");
    jdbcTemplate.update(
        "DELETE FROM notification_preferences WHERE user_id IN (" + testUsers + ")");
    jdbcTemplate.update(
        "DELETE FROM activity_events WHERE household_id IN (" + testHouseholds + ")");
    jdbcTemplate.update(
        "DELETE FROM chore_completions WHERE household_id IN (" + testHouseholds + ")");
    jdbcTemplate.update(
        "DELETE FROM chore_assignment_assignees WHERE household_id IN (" + testHouseholds + ")");
    jdbcTemplate.update(
        "DELETE FROM chore_assignments WHERE household_id IN (" + testHouseholds + ")");
    jdbcTemplate.update(
        "DELETE FROM chore_schedules WHERE household_id IN (" + testHouseholds + ")");
    jdbcTemplate.update("DELETE FROM chores WHERE household_id IN (" + testHouseholds + ")");
    jdbcTemplate.update(
        "DELETE FROM chore_categories WHERE household_id IN (" + testHouseholds + ")");
    jdbcTemplate.update(
        "DELETE FROM household_memberships WHERE household_id IN ("
            + testHouseholds
            + ") OR user_id IN ("
            + testUsers
            + ")");
    jdbcTemplate.update("DELETE FROM households WHERE id IN (" + testHouseholds + ")");
    jdbcTemplate.update("DELETE FROM users WHERE email LIKE 'hhtest-%@example.com'");
  }

  private record WebSession(Cookie cookie, String csrfHeader, String csrfToken, String userId) {}

  @FunctionalInterface
  private interface HouseholdHttpRequest {
    MvcResult perform() throws Exception;
  }

  /** The version an edit form would have loaded for the chore (0 before it has a schedule). */
  private long choreVersion(UUID choreId) {
    return jdbcTemplate.queryForObject(
        "SELECT version FROM chores WHERE id=?", Long.class, choreId);
  }
}
