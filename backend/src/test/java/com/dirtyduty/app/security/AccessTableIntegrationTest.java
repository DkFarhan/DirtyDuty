package com.dirtyduty.app.security;

import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.ADMIN;
import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.DELETED;
import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.LEFT;
import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.MEMBER;
import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.NO_TERMS;
import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.OTHER_HOME;
import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.OWNER;
import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.REMOVED;
import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.SIGNED_OUT;
import static com.dirtyduty.app.security.AccessTableIntegrationTest.Who.UNVERIFIED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.notification.PushEndpointPolicy;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.service.AuthService;
import com.dirtyduty.app.service.EmailVerificationMailer;
import com.dirtyduty.app.service.EmailVerificationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.persistence.EntityManager;
import jakarta.servlet.http.Cookie;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Who may do what: one table of every endpoint against everyone who can call it. The expected
 * answers are the written rules ("What can owners, admins and members do?" in Help), not read from
 * the code. A new endpoint without a row fails {@link #everyEndpointIsInTheTable}.
 *
 * <p>Each call is a real, valid request in a home with an owner, an admin and members, and is
 * undone afterwards, so every cell starts from the same home.
 */
@SpringBootTest(
    properties = {
      "app.auth.email-verification.enabled=true",
      "app.auth.email-verification.delivery-enabled=true",
      "app.base-url=https://dirtyduty.test",
      "spring.mail.host=localhost",
      "spring.mail.username=test-user",
      "spring.mail.password=${random.uuid}",
      "MAIL_FROM_ADDRESS=verify@dirtyduty.test",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.scheduler-delay=3600000",
      "app.chores.generation.enabled=false",
      "app.progress.week-close.enabled=false",
      "app.progress.reconcile.enabled=false"
    })
@AutoConfigureMockMvc
@DirtiesContext
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class AccessTableIntegrationTest {
  enum Who {
    SIGNED_OUT,
    /** The home's owner, before their email is confirmed. */
    UNVERIFIED,
    /** The home's owner, before they accepted the terms. */
    NO_TERMS,
    OTHER_HOME,
    REMOVED,
    LEFT,
    /** On the session they had when they deleted their account. */
    DELETED,
    MEMBER,
    ADMIN,
    OWNER
  }

  /** Who an endpoint is for. */
  private enum For {
    EVERYONE(EnumSet.allOf(Who.class)),
    /** Signed out, or signed in and ready to use the app. */
    VISITORS(EnumSet.complementOf(EnumSet.of(UNVERIFIED, NO_TERMS))),
    SIGNED_IN(EnumSet.of(OTHER_HOME, REMOVED, LEFT, MEMBER, ADMIN, OWNER)),
    MEMBERS(EnumSet.of(MEMBER, ADMIN, OWNER)),
    ADMINS(EnumSet.of(ADMIN, OWNER)),
    THE_OWNER(EnumSet.of(OWNER)),
    /** Not even the owner: Insights is for the people who run the app. */
    NOBODY(EnumSet.noneOf(Who.class));

    private final Set<Who> people;

    For(Set<Who> people) {
      this.people = people;
    }
  }

  /** {@code asOwner}: made by the owner, otherwise by whoever makes the call itself. */
  private record Step(boolean asOwner, boolean asOther, String call, String body, String saveId) {}

  /**
   * One request. {@code {name}} in the path and {@code $name} in the body stand for the ids of
   * {@link #ids}. {@code first} is done before it, in the same undone transaction.
   */
  private record Row(String endpoint, String call, String body, For who, List<Step> first) {
    Row after(String call, String body) {
      return with(new Step(false, false, call, body, null));
    }

    Row afterOwner(String call, String body) {
      return with(new Step(true, false, call, body, null));
    }

    Row afterOther(String call, String body, String saveId) {
      return with(new Step(false, true, call, body, saveId));
    }

    private Row with(Step step) {
      List<Step> steps = new ArrayList<>(first);
      steps.add(step);
      return new Row(endpoint, call, body, who, steps);
    }
  }

  private static final String H = "/api/households/{householdId}";

  private static Row row(String endpoint, String body, For who) {
    return new Row(endpoint, endpoint, body, who, List.of());
  }

  /** As {@link #row}, with other ids or parameters than the endpoint's own names. */
  private static Row row(String endpoint, String call, String body, For who) {
    return new Row(endpoint, call, body, who, List.of());
  }

  private static final String CHORE =
      "{\"title\":\"Sweep\",\"difficulty\":2,\"defaultPriority\":\"NORMAL\",\"version\":$version,"
          + "\"categoryId\":\"$categoryId\",\"schedule\":{\"recurrenceRule\":\"FREQ=DAILY\","
          + "\"timezone\":\"UTC\",\"startsOn\":\"$today\",\"dueTime\":\"23:30\","
          + "\"assignmentStrategy\":\"ROUND_ROBIN\",\"participantUserIds\":[\"$me\",\"$other\"]}}";
  private static final String NOTE =
      "{\"type\":\"HEADS_UP\",\"title\":\"Hello\",\"notifyMode\":\"PICKED\","
          + "\"recipientUserIds\":[\"$otherAdmin\"]}";
  private static final String PROBLEM =
      "{\"type\":\"PROBLEM\",\"title\":\"Leak\",\"notifyMode\":\"NONE\"}";
  private static final String AWAY =
      "{\"startsOn\":\"$soon\",\"endsOn\":\"$later\",\"postToBoard\":false}";
  private static final String ASK_ME =
      "{\"type\":\"HANDOFF\",\"occurrenceId\":\"$otherTurn\",\"targetUserId\":\"$me\"}";
  private static final String PREFERENCES =
      "{\"choreAssignedEnabled\":true,\"choreRemindersEnabled\":true,\"overdueEnabled\":true,"
          + "\"choreCompletionEnabled\":true,\"householdUpdatesEnabled\":true,\"pushEnabled\":true,"
          + "\"funnyNotificationsEnabled\":false,\"competitiveNotificationsEnabled\":false}";
  private static final String PUSH =
      "{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/$me\",\"publicKey\":\"$key65\","
          + "\"authSecret\":\"$key16\"}";

  private static final List<Row> TABLE =
      List.of(
          // --- The home, its people and its settings ---
          row("GET " + H + "/settings", null, For.MEMBERS),
          row(
              "PUT " + H + "/settings",
              "{\"name\":\"New name\",\"timezone\":\"UTC\"}",
              For.THE_OWNER),
          row(
              "PUT " + H + "/settings/reminders",
              "{\"defaultReminderMode\":\"FRIENDLY\"}",
              For.ADMINS),
          row("PUT " + H + "/settings/wall-of-shame", "{\"enabled\":false}", For.ADMINS),
          row(
              "DELETE " + H,
              "{\"householdName\":\"Table Home\",\"password\":\"$password\"}",
              For.THE_OWNER),
          row("GET " + H + "/members", null, For.MEMBERS),
          row("GET " + H + "/invite-link", null, For.MEMBERS),
          row("POST " + H + "/invite-link/reset", null, For.ADMINS),
          row("POST " + H + "/leave", "{\"newOwnerUserId\":\"$other\"}", For.MEMBERS),
          row("DELETE " + H + "/members/{userId}", null, For.ADMINS),
          row("POST " + H + "/members/{userId}/remove", null, For.ADMINS),
          row(
              "POST " + H + "/members/{userId}/remove",
              "POST " + H + "/members/{otherAdmin}/remove",
              null,
              For.THE_OWNER),
          row(
              "PUT " + H + "/members/{userId}/role",
              "PUT " + H + "/members/{otherAdmin}/role",
              "{\"role\":\"MEMBER\"}",
              For.THE_OWNER),
          row("PUT " + H + "/members/{userId}/role", "{\"role\":\"ADMIN\"}", For.THE_OWNER),
          row("POST " + H + "/members/{userId}/transfer-ownership", null, For.THE_OWNER),
          row("POST " + H + "/transfer-ownership", "{\"userId\":\"$other\"}", For.THE_OWNER),
          // --- Away mode: your own, and owners and admins for anyone ---
          row(
              "GET " + H + "/members/{userId}/away",
              "GET " + H + "/members/{me}/away",
              null,
              For.MEMBERS),
          row("GET " + H + "/members/{userId}/away", null, For.ADMINS),
          row(
              "POST " + H + "/members/{userId}/away/preview",
              "POST " + H + "/members/{me}/away/preview",
              AWAY,
              For.MEMBERS),
          row("POST " + H + "/members/{userId}/away/preview", AWAY, For.ADMINS),
          row(
              "POST " + H + "/members/{userId}/away",
              "POST " + H + "/members/{me}/away",
              AWAY,
              For.MEMBERS),
          row("POST " + H + "/members/{userId}/away", AWAY, For.ADMINS),
          row("PUT " + H + "/members/{userId}/away", AWAY, For.ADMINS)
              .afterOwner("POST " + H + "/members/{userId}/away", AWAY),
          row("POST " + H + "/members/{userId}/away/end", null, For.ADMINS)
              .afterOwner("POST " + H + "/members/{userId}/away", AWAY),
          row("DELETE " + H + "/members/{userId}/away", null, For.ADMINS)
              .afterOwner("POST " + H + "/members/{userId}/away", AWAY),
          // --- Chores: owners and admins manage them ---
          row("GET " + H + "/chores", null, For.ADMINS),
          row("GET " + H + "/chores/{choreId}", null, For.ADMINS),
          row("GET " + H + "/chores/{choreId}/history", null, For.MEMBERS),
          row("GET " + H + "/chore-status", null, For.MEMBERS),
          row("GET " + H + "/chore-categories", null, For.ADMINS),
          row("GET " + H + "/chore-management-options", null, For.ADMINS),
          row("POST " + H + "/chores", CHORE, For.ADMINS),
          row("POST " + H + "/chores/batch", "{\"chores\":[" + CHORE + "]}", For.ADMINS),
          row("PUT " + H + "/chores/{choreId}", CHORE, For.ADMINS),
          row("POST " + H + "/chores/{choreId}/pause", null, For.ADMINS),
          row("POST " + H + "/chores/{choreId}/activate", null, For.ADMINS)
              .afterOwner("POST " + H + "/chores/{choreId}/pause", null),
          row("POST " + H + "/chores/{choreId}/archive", null, For.ADMINS),
          row(
              "POST " + H + "/chore-categories",
              "{\"name\":\"Garden\",\"iconKey\":\"plants\"}",
              For.ADMINS),
          row(
              "PUT " + H + "/chore-categories/order",
              "{\"categoryIds\":[$allCategories]}",
              For.ADMINS),
          row(
              "PUT " + H + "/chore-categories/{categoryId}",
              "{\"name\":\"Garden\",\"iconKey\":\"plants\"}",
              For.ADMINS),
          row("DELETE " + H + "/chore-categories/{categoryId}", null, For.ADMINS),
          // --- Turns ---
          row("GET " + H + "/dashboard", null, For.MEMBERS),
          row("GET " + H + "/my-chores", null, For.MEMBERS),
          row(
              "GET " + H + "/calendar",
              "GET " + H + "/calendar?from={today}&to={later}",
              null,
              For.MEMBERS),
          row("GET " + H + "/assignments/{assignmentId}", null, For.MEMBERS),
          row(
              "POST " + H + "/assignments/{assignmentId}/complete",
              "POST " + H + "/assignments/{myTurn}/complete",
              null,
              For.MEMBERS),
          row("POST " + H + "/assignments/{assignmentId}/complete", null, For.NOBODY),
          row(
                  "POST " + H + "/assignments/{assignmentId}/uncomplete",
                  "POST " + H + "/assignments/{myTurn}/uncomplete",
                  null,
                  For.MEMBERS)
              .after("POST " + H + "/assignments/{myTurn}/complete", null),
          row(
              "PUT " + H + "/assignments/{assignmentId}/steps/{stepId}",
              "PUT " + H + "/assignments/{myTurn}/steps/{myStep}",
              "{\"ticked\":true}",
              For.MEMBERS),
          row(
              "PUT " + H + "/assignments/{assignmentId}/steps/{stepId}",
              "{\"ticked\":true}",
              For.NOBODY),
          row(
              "POST " + H + "/assignments/{assignmentId}/flag",
              "POST " + H + "/assignments/{whenNeeded}/flag",
              null,
              For.MEMBERS),
          row(
              "POST " + H + "/assignments/{assignmentId}/move",
              "POST " + H + "/assignments/{myOnce}/move",
              "{\"date\":\"$tomorrow\"}",
              For.MEMBERS),
          row(
              "POST " + H + "/assignments/{assignmentId}/move",
              "POST " + H + "/assignments/{otherOnce}/move",
              "{\"date\":\"$tomorrow\"}",
              For.ADMINS),
          row("POST " + H + "/assignments/{assignmentId}/skip", null, For.ADMINS),
          row("POST " + H + "/assignments/{assignmentId}/unskip", null, For.ADMINS)
              .afterOwner("POST " + H + "/assignments/{assignmentId}/skip", null),
          row(
              "PUT " + H + "/assignments/{assignmentId}/assignees",
              "{\"userIds\":[\"$me\"]}",
              For.ADMINS),
          // --- Asking and swapping ---
          row("GET " + H + "/requests", null, For.MEMBERS),
          row(
              "GET " + H + "/assignments/{assignmentId}/request-candidates",
              "GET " + H + "/assignments/{myTurn}/request-candidates",
              null,
              For.MEMBERS),
          row("GET " + H + "/assignments/{assignmentId}/request-candidates", null, For.NOBODY),
          row(
              "POST " + H + "/requests",
              "{\"type\":\"HANDOFF\",\"occurrenceId\":\"$myTurn\",\"targetUserId\":\"$other\"}",
              For.MEMBERS),
          row(
              "POST " + H + "/requests",
              "{\"type\":\"SWAP\",\"occurrenceId\":\"$myOnce\",\"targetUserId\":\"$other\","
                  + "\"swapOccurrenceId\":\"$otherOnce\"}",
              For.MEMBERS),
          row("POST " + H + "/requests/{requestId}/accept", null, For.MEMBERS)
              .afterOther("POST " + H + "/requests", ASK_ME, "requestId"),
          row("POST " + H + "/requests/{requestId}/decline", null, For.MEMBERS)
              .afterOther("POST " + H + "/requests", ASK_ME, "requestId"),
          row("POST " + H + "/requests/{requestId}/cancel", null, For.NOBODY)
              .afterOther("POST " + H + "/requests", ASK_ME, "requestId"),
          // --- The Board: everyone posts; the author, owners and admins change a post ---
          row("GET " + H + "/board", null, For.MEMBERS),
          row("GET " + H + "/board/past", null, For.MEMBERS),
          row("GET " + H + "/board/unseen", null, For.MEMBERS),
          row("POST " + H + "/board/seen", "{\"postIds\":[\"$postId\"]}", For.MEMBERS),
          row("POST " + H + "/board/posts", NOTE, For.MEMBERS),
          row("GET " + H + "/board/posts/{postId}", null, For.MEMBERS),
          row("PUT " + H + "/board/posts/{postId}", NOTE, For.ADMINS),
          row("DELETE " + H + "/board/posts/{postId}", null, For.ADMINS),
          row("POST " + H + "/board/posts/{postId}/got-it", null, For.MEMBERS),
          row("POST " + H + "/board/posts/{postId}/remind", null, For.ADMINS),
          row(
              "POST " + H + "/board/posts/{postId}/handle",
              "POST " + H + "/board/posts/{problemId}/handle",
              null,
              For.MEMBERS),
          row(
                  "POST " + H + "/board/posts/{postId}/release",
                  "POST " + H + "/board/posts/{problemId}/release",
                  null,
                  For.MEMBERS)
              .after("POST " + H + "/board/posts/{problemId}/handle", null),
          row(
              "POST " + H + "/board/posts/{postId}/fix",
              "POST " + H + "/board/posts/{problemId}/fix",
              null,
              For.MEMBERS),
          // --- Lists: everyone's ---
          row("GET " + H + "/board/lists", null, For.MEMBERS),
          row("POST " + H + "/board/lists", "{\"name\":\"Party\"}", For.MEMBERS),
          row("PUT " + H + "/board/lists/{listId}", "{\"name\":\"Party\"}", For.MEMBERS),
          row("POST " + H + "/board/lists/{listId}/archive", null, For.MEMBERS),
          row("GET " + H + "/board/lists/{listId}/items", null, For.MEMBERS),
          row("POST " + H + "/board/lists/{listId}/items", "{\"name\":\"Eggs\"}", For.MEMBERS),
          row("GET " + H + "/board/list-items/recent", null, For.MEMBERS),
          row("PUT " + H + "/board/list-items/{itemId}", "{\"name\":\"Tea\"}", For.MEMBERS),
          row("DELETE " + H + "/board/list-items/{itemId}", null, For.MEMBERS),
          row("POST " + H + "/board/list-items/{itemId}/claim", null, For.MEMBERS),
          row("POST " + H + "/board/list-items/{itemId}/release", null, For.MEMBERS)
              .after("POST " + H + "/board/list-items/{itemId}/claim", null),
          row("POST " + H + "/board/list-items/{itemId}/today", null, For.MEMBERS),
          row("DELETE " + H + "/board/list-items/{itemId}/today", null, For.MEMBERS),
          row("POST " + H + "/board/list-items/{itemId}/buy", null, For.MEMBERS),
          row("POST " + H + "/board/list-items/{itemId}/unbuy", null, For.MEMBERS)
              .after("POST " + H + "/board/list-items/{itemId}/buy", null),
          // --- Activity: owners and admins ---
          row(
              "GET " + H + "/activity",
              "GET " + H + "/activity?person={other}&search=Sweep",
              null,
              For.ADMINS),
          row("GET " + H + "/activity/latest", null, For.ADMINS),
          row("GET " + H + "/activity/people", null, For.ADMINS),
          // --- Progress and thanks ---
          row("GET " + H + "/progress/me", null, For.MEMBERS),
          row("GET " + H + "/progress/household", null, For.MEMBERS),
          row("GET " + H + "/progress/moments", null, For.MEMBERS),
          row("POST " + H + "/progress/moments/ack", "{\"keys\":[]}", For.MEMBERS),
          row("GET " + H + "/progress/trophy-case", null, For.MEMBERS),
          row("GET " + H + "/progress/titles", null, For.MEMBERS),
          row("PUT " + H + "/progress/titles/chosen", "{\"key\":null}", For.MEMBERS),
          row("GET " + H + "/progress/walls", null, For.MEMBERS),
          row("GET " + H + "/progress/hall-of-fame", null, For.MEMBERS),
          row("GET " + H + "/progress/housemate/{memberId}", null, For.MEMBERS),
          row("GET " + H + "/progress/welcome", null, For.MEMBERS),
          row("POST " + H + "/progress/welcome/seen", "{\"keys\":[]}", For.MEMBERS),
          row("GET " + H + "/progress/quests", null, For.MEMBERS),
          row("GET " + H + "/progress/recap", null, For.MEMBERS),
          row("POST " + H + "/progress/recap/seen", "{\"week\":\"$monday\"}", For.MEMBERS),
          row("POST " + H + "/progress/risk/dismiss", null, For.MEMBERS),
          row("GET " + H + "/progress/thanks/today", null, For.MEMBERS),
          row(
              "POST " + H + "/thanks",
              "{\"sourceType\":\"COMPLETION\",\"sourceId\":\"$completionId\","
                  + "\"stickerKey\":\"appreciated\"}",
              For.MEMBERS),
          // --- What is a person's own ---
          row("GET /api/households", null, For.SIGNED_IN),
          row("POST /api/households", "{\"name\":\"New\",\"timezone\":\"UTC\"}", For.SIGNED_IN),
          row("GET /api/households/removal", null, For.SIGNED_IN),
          row("POST /api/household-links/join", "{\"token\":\"$spareToken\"}", For.SIGNED_IN),
          row("GET /api/profile", null, For.SIGNED_IN),
          row("PUT /api/profile", "{\"displayName\":\"Somebody\"}", For.SIGNED_IN),
          row("POST /api/profile/display-name-personalization/complete", null, For.SIGNED_IN),
          row("GET /api/notifications", null, For.SIGNED_IN),
          row("GET /api/notifications/page", null, For.SIGNED_IN),
          row("GET /api/notifications/unread-count", null, For.SIGNED_IN),
          row("PATCH /api/notifications/read-all", null, For.SIGNED_IN),
          row(
              "PATCH /api/notifications/read-up-to",
              "{\"upTo\":\"$notificationPage\"}",
              For.SIGNED_IN),
          row("PATCH /api/notifications/{notificationId}/read", null, For.SIGNED_IN),
          row("GET /api/notifications/{notificationId}/target", null, For.SIGNED_IN),
          row("GET /api/notifications/preferences", null, For.SIGNED_IN),
          row("PUT /api/notifications/preferences", PREFERENCES, For.SIGNED_IN),
          row(
              "PUT /api/notifications/households/{householdId}/style",
              "{\"style\":\"MINIMAL\"}",
              For.ADMINS),
          row("GET /api/notifications/push/public-key", null, For.SIGNED_IN),
          row("PUT /api/notifications/push-subscriptions", PUSH, For.SIGNED_IN),
          row("POST /api/notifications/push-subscriptions/confirm", PUSH, For.SIGNED_IN),
          row(
              "POST /api/notifications/push-subscriptions/unsubscribe",
              "{\"endpoint\":\"https://fcm.googleapis.com/fcm/send/$me\"}",
              For.SIGNED_IN),
          // Nobody here has that browser: found out only after who is asking.
          row(
              "POST /api/notifications/push-subscriptions/test",
              "{\"endpointFingerprint\":\"$fingerprint\"}",
              For.NOBODY),
          row("GET /api/insights/funnel", null, For.NOBODY),
          row("GET /api/insights/csp", null, For.NOBODY),
          row("GET /api/insights/help", null, For.NOBODY),
          // --- Anyone ---
          row("POST /api/household-links/preview", "{\"token\":\"$spareToken\"}", For.VISITORS),
          row("POST /api/events", "{}", For.EVERYONE),
          row("POST /api/help-votes", "{}", For.EVERYONE),
          row("POST /api/csp-report", "{}", For.EVERYONE));

  /**
   * The account's own endpoints. They sign people in and out, so each call gets a person of its
   * own. What each of them answers, in this order: signed out, before the email is confirmed,
   * before the terms are accepted, signed in, after deleting the account (403 for a write: the
   * ended session's token).
   */
  private record AccountRow(String endpoint, String body, List<Integer> expected) {}

  private static AccountRow account(String endpoint, String body, Integer... expected) {
    return new AccountRow(endpoint, body, List.of(expected));
  }

  private static final List<AccountRow> ACCOUNT_TABLE =
      List.of(
          account("GET /api/auth/csrf", null, 200, 200, 200, 200, 200),
          account("GET /api/auth/providers", null, 200, 200, 200, 200, 200),
          account("GET /api/auth/me", null, 401, 200, 200, 200, 401),
          account("GET /api/auth/session", null, 401, 204, 204, 204, 401),
          account(
              "POST /api/auth/login",
              "{\"email\":\"$email\",\"password\":\"$password\"}",
              200,
              403,
              200,
              200,
              403),
          account(
              "POST /api/auth/register",
              "{\"displayName\":\"Somebody\",\"email\":\"$email\",\"password\":\"$password\","
                  + "\"termsAccepted\":true,\"privacyPolicyAcknowledged\":true,"
                  + "\"bornIn\":{\"month\":1,\"year\":1990}}",
              409,
              403,
              409,
              409,
              403),
          // Google sign-in is off in tests: reaching that answer takes an account.
          account("GET /api/auth/google/reauthenticate", null, 401, 403, 404, 404, 401),
          // Only with a Google sign-in waiting to be linked.
          account(
              "POST /api/auth/google/link",
              "{\"password\":\"$password\"}",
              401,
              401,
              401,
              401,
              403),
          account(
              "POST /api/auth/legal-acceptance",
              "{\"userId\":\"$me\",\"termsAccepted\":true,\"privacyPolicyAcknowledged\":true,"
                  + "\"bornIn\":{\"month\":1,\"year\":1990}}",
              401,
              403,
              200,
              200,
              403),
          account("GET /api/auth/email-verification/status", null, 401, 200, 200, 200, 401),
          account("POST /api/auth/email-verification/resend", null, 401, 200, 429, 429, 403),
          account(
              "POST /api/auth/email-verification/verify",
              "{\"code\":\"$wrongCode\"}",
              401,
              400,
              400,
              400,
              403),
          account(
              "POST /api/auth/email-verification/correct-email",
              "{\"email\":\"new-$email\",\"password\":\"$password\"}",
              401,
              204,
              409,
              409,
              403),
          account(
              "POST /api/auth/email-verification/recovery/complete",
              "{\"email\":\"$email\",\"code\":\"$wrongCode\",\"newPassword\":\"$newPassword\"}",
              400,
              400,
              400,
              400,
              403),
          account(
              "POST /api/auth/password-reset/request",
              "{\"email\":\"$email\"}",
              200,
              200,
              200,
              200,
              403),
          account(
              "POST /api/auth/password-reset/check",
              "{\"token\":\"$wrongToken\"}",
              200,
              200,
              200,
              200,
              403),
          account(
              "POST /api/auth/password-reset/confirm",
              "{\"token\":\"$wrongToken\",\"newPassword\":\"$newPassword\"}",
              400,
              400,
              400,
              400,
              403),
          account(
              "POST /api/auth/change-password",
              "{\"currentPassword\":\"$password\",\"newPassword\":\"$newPassword\"}",
              401,
              403,
              204,
              204,
              403),
          account("POST /api/auth/sign-out-others", null, 401, 403, 204, 204, 403),
          account(
              "POST /api/auth/delete-account",
              "{\"email\":\"$email\",\"password\":\"$password\"}",
              401,
              403,
              204,
              204,
              403));

  private static final Pattern ID =
      Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
  private static final String EMAIL_PREFIX = "accesstable-";

  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private EmailVerificationService verification;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private EntityManager entityManager;
  @Autowired private PlatformTransactionManager transactionManager;

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping mappings;

  /** Left out: the calls of a few hundred cells come within a minute (see WriteRateLimitsTest). */
  @MockitoBean private WriteRateLimits writeRateLimits;

  @MockitoBean private WebPushClient webPushClient;
  @MockitoBean private EmailVerificationMailer mailer;
  @MockitoBean private PushEndpointPolicy.Resolver resolver;

  private final ObjectMapper json = new ObjectMapper();
  private final Map<Who, Session> people = new EnumMap<>(Who.class);
  private Session other;
  private Map<String, String> home;
  private Map<String, String> elsewhere;
  private UUID spareHome;

  // --- the tests ---

  @Test
  void everyEndpointIsInTheTable() {
    Set<String> found = new TreeSet<>();
    for (RequestMappingInfo info : mappings.getHandlerMethods().keySet()) {
      for (String pattern : info.getPatternValues()) {
        if (!pattern.startsWith("/api/")) continue;
        for (RequestMethod method : info.getMethodsCondition().getMethods()) {
          found.add(method.name() + " " + pattern);
        }
      }
    }
    Set<String> listed = new TreeSet<>();
    TABLE.forEach(row -> listed.add(row.endpoint()));
    ACCOUNT_TABLE.forEach(row -> listed.add(row.endpoint()));
    assertThat(listed)
        .as("Add a row that says who may use a new endpoint (and take out a removed one's)")
        .isEqualTo(found);
  }

  @Test
  void everyoneGetsWhatTheTableSays() {
    List<String> wrong = new ArrayList<>();
    for (Row row : TABLE) {
      for (Who who : Who.values()) {
        String problem = check(row, who);
        if (problem != null) wrong.add(row.call() + " as " + who + ": " + problem);
      }
    }
    assertThat(wrong).as("answers that differ from the table").isEmpty();
  }

  @Test
  void theAccountsOwnEndpointsAnswerAsTheTableSays() throws Exception {
    List<Who> order = List.of(SIGNED_OUT, UNVERIFIED, NO_TERMS, MEMBER, DELETED);
    List<String> wrong = new ArrayList<>();
    for (AccountRow row : ACCOUNT_TABLE) {
      for (int i = 0; i < order.size(); i++) {
        Session person = person("account");
        Map<String, String> ids = accountIds(person);
        Session caller = prepareAccount(order.get(i), person);
        int status = send(caller, row.endpoint(), row.body(), ids).getStatus();
        if (status != row.expected().get(i)) {
          wrong.add(row.endpoint() + " as " + order.get(i) + " -> " + status);
        }
      }
    }
    assertThat(wrong).as("answers that differ from the table").isEmpty();
  }

  /**
   * An id of another home, in any place that takes one, is answered exactly as an id that doesn't
   * exist, and the other home stays as it was.
   */
  @Test
  void anotherHomesIdsAreAnsweredLikeIdsThatDoNotExist() {
    List<String> wrong = new ArrayList<>();
    int checked = 0;
    String before = fingerprint();
    for (Row row : TABLE) {
      if (!row.who().people.contains(OWNER)) continue;
      for (String name : idNames(row)) {
        checked++;
        String unknown = UUID.randomUUID().toString();
        String foreign = elsewhere.get(name);
        assertThat(foreign).as("the other home's %s", name).isNotNull();
        Answer forUnknown = undone(row, OWNER, Map.of(name, unknown));
        Answer forForeign = undone(row, OWNER, Map.of(name, foreign));
        if (forForeign.status() != forUnknown.status()
            || !forForeign.body().equals(forUnknown.body())) {
          wrong.add(row.call() + " {" + name + "}: " + forForeign + " but " + forUnknown);
        }
        if (!forForeign.fingerprint().equals(before)) {
          wrong.add(row.call() + " {" + name + "} changed the other home");
        }
        if (forForeign.status() >= 500) wrong.add(row.call() + " {" + name + "}: " + forForeign);
      }
    }
    assertThat(checked).as("places that take an id").isGreaterThan(100);
    assertThat(wrong).as("answers that tell another home's ids from unknown ones").isEmpty();
  }

  // --- one cell ---

  private record Answer(int status, String body, String fingerprint) {}

  private String check(Row row, Who who) {
    Answer answer = undone(row, who, Map.of());
    int status = answer.status();
    if (row.who().people.contains(who)) {
      return status >= 200 && status < 300 ? null : "expected to work, got " + answer;
    }
    boolean right =
        switch (who) {
          case SIGNED_OUT -> status == 401;
          // Their session is gone, and its token with it: a write stops at that.
          case DELETED ->
              status == 401 || status == 403 && answer.body().contains("CSRF_TOKEN_INVALID");
          case UNVERIFIED ->
              row.endpoint().contains("/api/insights/")
                  ? status == 404
                  : status == 403 && answer.body().contains("EMAIL_VERIFICATION_REQUIRED");
          case NO_TERMS -> status == 403 && answer.body().contains("LEGAL_ACCEPTANCE_REQUIRED");
          case OTHER_HOME, REMOVED, LEFT -> status == 403 || status == 404;
          // A few turn actions say it in a 400 that names who may.
          case MEMBER, ADMIN, OWNER ->
              status == 403
                  || status == 404 && row.who() == For.NOBODY
                  || status == 400 && answer.body().contains("nly household owners and admins can")
                  || status == 400 && answer.body().contains("You can only move chores");
        };
    return right ? null : "expected to be refused, got " + answer;
  }

  /** Sends the row's request, and undoes everything it did. */
  private Answer undone(Row row, Who who, Map<String, String> changed) {
    return new TransactionTemplate(transactionManager)
        .execute(
            transaction -> {
              transaction.setRollbackOnly();
              try {
                Session caller = people.get(who);
                Map<String, String> ids = ids(who);
                for (Step step : row.first()) {
                  Session by = step.asOwner() ? people.get(OWNER) : step.asOther() ? other : caller;
                  MockHttpServletResponse done = send(by, step.call(), step.body(), ids);
                  // Whoever may not do the row may not do its first step either.
                  if (step.saveId() != null && done.getStatus() < 300) {
                    ids.put(step.saveId(), idOf(done.getContentAsString()).toString());
                  }
                }
                ids.putAll(changed);
                if (who == UNVERIFIED) {
                  jdbc.update(
                      "UPDATE users SET email_verified_at=NULL WHERE id=?", caller.userId());
                } else if (who == NO_TERMS) {
                  jdbc.update(
                      "UPDATE users SET legal_accepted_at=NULL, age_confirmed_at=NULL WHERE id=?",
                      caller.userId());
                }
                entityManager.flush();
                entityManager.clear();
                MockHttpServletResponse response = send(caller, row.call(), row.body(), ids);
                String body = response.getContentAsString();
                return new Answer(
                    response.getStatus(),
                    ID.matcher(body)
                        .replaceAll("<id>")
                        .replaceAll("\"timestamp\":\"[^\"]*\"", "\"timestamp\""),
                    changed.isEmpty() ? "" : fingerprintIn());
              } catch (RuntimeException | Error exception) {
                throw exception;
              } catch (Exception exception) {
                throw new IllegalStateException(row.call() + " as " + who, exception);
              }
            });
  }

  /** The names in a row that stand for an id. */
  private Set<String> idNames(Row row) {
    Map<String, String> ids = ids(OWNER);
    Set<String> names = new TreeSet<>();
    Matcher used =
        Pattern.compile("\\{(\\w+)}|\\$(\\w+)")
            .matcher(row.call() + " " + String.valueOf(row.body()));
    while (used.find()) {
      String name = used.group(1) == null ? used.group(2) : used.group(1);
      String value = ids.get(name);
      if (name.equals("requestId")) {
        names.add(name);
      } else if (value != null && ID.matcher(value).matches()) {
        names.add(name);
      }
    }
    return names;
  }

  private String fingerprint() {
    return new TransactionTemplate(transactionManager).execute(status -> fingerprintIn());
  }

  /** Everything stored for the other home. */
  private String fingerprintIn() {
    StringBuilder all = new StringBuilder();
    for (String table :
        jdbc.queryForList(
            """
            SELECT c.table_name FROM information_schema.columns c
            JOIN information_schema.tables t
              ON t.table_schema=c.table_schema AND t.table_name=c.table_name
            WHERE c.table_schema=CURRENT_SCHEMA() AND c.column_name='household_id'
              AND t.table_type='BASE TABLE'
            ORDER BY c.table_name
            """,
            String.class)) {
      all.append(table)
          .append(
              jdbc.queryForObject(
                  "SELECT COALESCE(md5(string_agg(t::text, '|' ORDER BY t::text)), '') FROM "
                      + table
                      + " t WHERE household_id=?::uuid",
                  String.class,
                  elsewhere.get("householdId")));
    }
    // And what belongs to it without naming it.
    for (String rows :
        List.of(
            "households t WHERE t.id=?::uuid",
            "chore_steps t JOIN chores c ON c.id=t.chore_id WHERE c.household_id=?::uuid",
            "chore_step_ticks t JOIN chore_assignments a ON a.id=t.occurrence_id"
                + " WHERE a.household_id=?::uuid",
            "notifications t JOIN notification_events e ON e.id=t.event_id"
                + " WHERE e.household_id=?::uuid")) {
      all.append(
          jdbc.queryForObject(
              "SELECT COALESCE(md5(string_agg(t::text, '|' ORDER BY t::text)), '') FROM " + rows,
              String.class,
              elsewhere.get("householdId")));
    }
    return all.toString();
  }

  // --- requests ---

  private record Session(
      Cookie cookie, String csrf, String csrfHeader, UUID userId, String email, String password) {}

  private MockHttpServletResponse send(
      Session by, String call, String body, Map<String, String> ids) throws Exception {
    String[] parts = call.split(" ", 2);
    String path = parts[1];
    String content = body;
    for (Map.Entry<String, String> id : ids.entrySet()) {
      path = path.replace("{" + id.getKey() + "}", id.getValue());
    }
    if (content != null) {
      Matcher names = Pattern.compile("\\$(\\w+)").matcher(content);
      content =
          names.replaceAll(
              found ->
                  Matcher.quoteReplacement(
                      ids.getOrDefault(found.group(1), UUID.randomUUID().toString())));
    }
    path = path.replaceAll("\\{\\w+}", UUID.randomUUID().toString());
    MockHttpServletRequestBuilder request = request(HttpMethod.valueOf(parts[0]), path);
    if (content != null) request = request.contentType(APPLICATION_JSON).content(content);
    return mockMvc
        .perform(request.cookie(by.cookie()).header(by.csrfHeader(), by.csrf()))
        .andReturn()
        .getResponse();
  }

  private JsonNode ok(Session by, String call, String body, Map<String, String> ids)
      throws Exception {
    MockHttpServletResponse response = send(by, call, body, ids);
    assertThat(response.getStatus())
        .as("%s: %s", call, response.getContentAsString())
        .isLessThan(300);
    return response.getContentAsString().isEmpty()
        ? json.nullNode()
        : json.readTree(response.getContentAsString());
  }

  /** The created thing's id: top level, or inside a wrapper such as {"item": {...}}. */
  private UUID idOf(String text) throws Exception {
    JsonNode node = json.readTree(text);
    if (node.has("id")) return UUID.fromString(node.get("id").asText());
    for (var field : node.properties()) {
      if (field.getValue().has("id")) return UUID.fromString(field.getValue().get("id").asText());
    }
    throw new AssertionError("No id in " + text);
  }

  // --- the home and its people ---

  @BeforeEach
  void everyPushServiceHasAPublicAddress() throws Exception {
    when(resolver.resolve(anyString()))
        .thenReturn(new InetAddress[] {InetAddress.getByAddress(new byte[] {8, 8, 8, 8})});
  }

  @BeforeAll
  void makeTheHomes() throws Exception {
    clearData();
    Session owner = person("owner");
    people.put(OWNER, owner);
    people.put(UNVERIFIED, owner);
    people.put(NO_TERMS, owner);
    people.put(ADMIN, person("admin"));
    people.put(MEMBER, person("member"));
    people.put(REMOVED, person("removed"));
    people.put(LEFT, person("left"));
    people.put(OTHER_HOME, person("elsewhere"));
    people.put(SIGNED_OUT, anonymous());
    people.put(DELETED, person("deleted"));
    other = person("other");
    Session otherAdmin = person("other-admin");

    home = makeHome("Table Home", owner, other, otherAdmin);
    Map<String, String> ids = Map.of("householdId", home.get("householdId"));
    for (Who who : List.of(ADMIN, MEMBER, REMOVED, LEFT, DELETED)) join(people.get(who), home);
    // "Theirs" needs a chore each, after they joined.
    for (Who who : List.of(ADMIN, MEMBER)) giveTurns(owner, home, people.get(who));
    setRole(home, people.get(ADMIN), "ADMIN");
    ok(owner, "POST " + H + "/members/" + people.get(REMOVED).userId() + "/remove", null, ids);
    ok(people.get(LEFT), "POST " + H + "/leave", null, ids);
    Session gone = people.get(DELETED);
    authService.deleteAccount(gone.email(), gone.password(), gone.email(), false);

    Session elsewhereOther = person("elsewhere-other");
    Session elsewhereAdmin = person("elsewhere-admin");
    elsewhere = makeHome("Elsewhere", people.get(OTHER_HOME), elsewhereOther, elsewhereAdmin);
    elsewhere.put("me", people.get(OTHER_HOME).userId().toString());
    JsonNode asked =
        ok(
            elsewhereOther,
            "POST " + H + "/requests",
            "{\"type\":\"HANDOFF\",\"occurrenceId\":\"$otherTurn\"}",
            elsewhere);
    elsewhere.put("requestId", asked.get("id").asText());
    UUID theirOwner = people.get(OTHER_HOME).userId();
    elsewhere.put("myTurn", elsewhere.get("turn-" + theirOwner));
    elsewhere.put("myStep", elsewhere.get("step-" + theirOwner));
    elsewhere.put("myOnce", elsewhere.get("once-" + theirOwner));
    elsewhere.put(
        "notificationId",
        jdbc.queryForObject(
            "SELECT id::text FROM notifications WHERE recipient_user_id=? ORDER BY id LIMIT 1",
            String.class,
            theirOwner));

    // A third home, for its invite link.
    Session spare = person("spare");
    JsonNode made =
        ok(spare, "POST /api/households", "{\"name\":\"Spare\",\"timezone\":\"UTC\"}", Map.of());
    spareHome = UUID.fromString(made.get("id").asText());
    String token =
        ok(spare, "GET " + H + "/invite-link", null, Map.of("householdId", spareHome.toString()))
            .get("token")
            .asText();
    home.put("spareToken", token);
    // Everything they have to read has arrived (one waiting for its time can't be opened yet).
    jdbc.update(
        "UPDATE notifications SET status='SENT', sent_at=NOW() WHERE recipient_user_id IN"
            + " (SELECT id FROM users WHERE email LIKE '"
            + EMAIL_PREFIX
            + "%')");
  }

  private Map<String, String> makeHome(String name, Session owner, Session other, Session admin)
      throws Exception {
    Map<String, String> ids = new LinkedHashMap<>();
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    ids.put("today", today.toString());
    ids.put("tomorrow", today.plusDays(1).toString());
    ids.put("soon", today.plusDays(20).toString());
    ids.put("later", today.plusDays(22).toString());
    ids.put("monday", today.with(java.time.DayOfWeek.MONDAY).toString());
    JsonNode made =
        ok(
            owner,
            "POST /api/households",
            "{\"name\":\"" + name + "\",\"timezone\":\"UTC\"}",
            Map.of());
    ids.put("householdId", made.get("id").asText());
    join(other, ids);
    join(admin, ids);
    setRole(ids, admin, "ADMIN");
    ids.put("other", other.userId().toString());
    ids.put("userId", other.userId().toString());
    ids.put("memberId", other.userId().toString());
    ids.put("otherAdmin", admin.userId().toString());
    JsonNode category =
        ok(
            owner,
            "POST " + H + "/chore-categories",
            "{\"name\":\"Cellar\",\"iconKey\":\"plants\"}",
            ids);
    ids.put("categoryId", category.get("id").asText());
    List<String> categories = new ArrayList<>();
    for (JsonNode each : ok(owner, "GET " + H + "/chore-categories", null, ids)) {
      categories.add("\"" + each.get("id").asText() + "\"");
    }
    ids.put("allCategories", String.join(",", categories));
    giveTurns(owner, ids, owner);
    giveTurns(owner, ids, other);
    ids.put("otherTurn", ids.get("turn-" + other.userId()));
    ids.put("assignmentId", ids.get("otherTurn"));
    ids.put("stepId", ids.get("step-" + other.userId()));
    ids.put("choreId", ids.get("chore-" + other.userId()));
    ids.put("otherOnce", ids.get("once-" + other.userId()));
    ids.put(
        "version",
        jdbc.queryForObject(
            "SELECT version::text FROM chores WHERE id=?::uuid", String.class, ids.get("choreId")));
    // A chore done when needed, with everyone in it.
    JsonNode whenNeeded =
        ok(
            owner,
            "POST " + H + "/chores",
            "{\"title\":\"Bins\",\"difficulty\":1,\"schedule\":{\"timezone\":\"UTC\","
                + "\"startsOn\":\"$today\",\"kind\":\"AS_NEEDED\","
                + "\"assignmentStrategy\":\"ROUND_ROBIN\",\"everyone\":true}}",
            ids);
    ids.put("whenNeeded", turnOf(whenNeeded.get("id").asText()));
    // Something the other member finished, to thank them for.
    JsonNode finished = ok(owner, "POST " + H + "/chores", oneTime(other.userId(), "Oven"), ids);
    ok(
        other,
        "POST " + H + "/assignments/" + turnOf(finished.get("id").asText()) + "/complete",
        null,
        ids);
    ids.put(
        "completionId",
        jdbc.queryForObject(
            "SELECT id::text FROM chore_completions WHERE household_id=?::uuid",
            String.class,
            ids.get("householdId")));
    ids.put("postId", ok(other, "POST " + H + "/board/posts", note(), ids).get("id").asText());
    ids.put("problemId", ok(other, "POST " + H + "/board/posts", PROBLEM, ids).get("id").asText());
    ids.put(
        "listId",
        ok(other, "POST " + H + "/board/lists", "{\"name\":\"Shop\"}", ids).get("id").asText());
    ids.put(
        "itemId",
        idOf(ok(other, "POST " + H + "/board/lists/{listId}/items", "{\"name\":\"Milk\"}", ids)
                .toString())
            .toString());
    return ids;
  }

  private static String note() {
    return "{\"type\":\"HEADS_UP\",\"title\":\"Hi\",\"notifyMode\":\"NONE\"}";
  }

  private static String oneTime(UUID who, String title) {
    return "{\"title\":\""
        + title
        + "\",\"difficulty\":1,\"schedule\":{\"recurrenceRule\":\"FREQ=ONCE\",\"timezone\":\"UTC\","
        + "\"startsOn\":\"$today\",\"dueTime\":\"23:59\",\"assignmentStrategy\":\"FIXED\","
        + "\"fixedAssigneeUserId\":\""
        + who
        + "\"}}";
  }

  /** A daily chore with a step and a one-time chore, both this person's. */
  private void giveTurns(Session owner, Map<String, String> ids, Session who) throws Exception {
    JsonNode daily =
        ok(
            owner,
            "POST " + H + "/chores",
            "{\"title\":\"Dishes\",\"difficulty\":2,\"steps\":[{\"text\":\"Rinse\"}],"
                + "\"schedule\":{\"recurrenceRule\":\"FREQ=DAILY\",\"timezone\":\"UTC\","
                + "\"startsOn\":\"$today\",\"dueTime\":\"23:59\",\"assignmentStrategy\":\"FIXED\","
                + "\"fixedAssigneeUserId\":\""
                + who.userId()
                + "\"}}",
            ids);
    String chore = daily.get("id").asText();
    ids.put("chore-" + who.userId(), chore);
    ids.put("turn-" + who.userId(), turnOf(chore));
    ids.put(
        "step-" + who.userId(),
        jdbc.queryForObject(
            "SELECT id::text FROM chore_steps WHERE chore_id=?::uuid", String.class, chore));
    JsonNode once = ok(owner, "POST " + H + "/chores", oneTime(who.userId(), "Fridge"), ids);
    ids.put("once-" + who.userId(), turnOf(once.get("id").asText()));
  }

  private String turnOf(String chore) {
    return jdbc.queryForObject(
        "SELECT id::text FROM chore_assignments WHERE chore_id=?::uuid ORDER BY due_at LIMIT 1",
        String.class,
        chore);
  }

  private void join(Session who, Map<String, String> ids) throws Exception {
    UUID owner =
        jdbc.queryForObject(
            "SELECT user_id FROM household_memberships WHERE household_id=?::uuid AND role='OWNER'",
            UUID.class,
            ids.get("householdId"));
    Session by =
        people.values().stream()
            .filter(one -> owner.equals(one.userId()))
            .findFirst()
            .orElseThrow();
    String token = ok(by, "GET " + H + "/invite-link", null, ids).get("token").asText();
    ok(who, "POST /api/household-links/join", "{\"token\":\"" + token + "\"}", ids);
  }

  private void setRole(Map<String, String> ids, Session who, String role) {
    jdbc.update(
        "UPDATE household_memberships SET role=? WHERE household_id=?::uuid AND user_id=?",
        role,
        ids.get("householdId"),
        who.userId());
  }

  /** The home's ids as this person's request uses them. */
  private Map<String, String> ids(Who who) {
    Session caller = people.get(who);
    Map<String, String> ids = new LinkedHashMap<>(home);
    // Someone who isn't in the home tries what belongs to a person who is.
    UUID theirs = home.containsKey("turn-" + caller.userId()) ? caller.userId() : other.userId();
    UUID me = caller.userId() == null ? UUID.randomUUID() : caller.userId();
    ids.put("me", me.toString());
    ids.put("myTurn", home.get("turn-" + theirs));
    ids.put("myStep", home.get("step-" + theirs));
    ids.put("myOnce", home.get("once-" + theirs));
    ids.put("password", caller.password());
    ids.put("notificationPage", ids.get("today") + "T00:00:00Z_" + UUID.randomUUID() + "_1:1:");
    ids.put("key65", Base64.getUrlEncoder().withoutPadding().encodeToString(random(65)));
    ids.put("key16", Base64.getUrlEncoder().withoutPadding().encodeToString(random(16)));
    ids.put("fingerprint", java.util.HexFormat.of().formatHex(random(32)));
    List<UUID> notifications =
        jdbc.queryForList(
            "SELECT id FROM notifications WHERE recipient_user_id=? ORDER BY id LIMIT 1",
            UUID.class,
            me);
    if (!notifications.isEmpty()) ids.put("notificationId", notifications.getFirst().toString());
    return ids;
  }

  private static byte[] random(int length) {
    byte[] bytes = new byte[length];
    new SecureRandom().nextBytes(bytes);
    return bytes;
  }

  private Map<String, String> accountIds(Session person) {
    Map<String, String> ids = new LinkedHashMap<>();
    ids.put("me", person.userId().toString());
    ids.put("email", person.email());
    ids.put("password", person.password());
    ids.put("newPassword", "Pw-" + UUID.randomUUID());
    ids.put("wrongCode", "000000");
    ids.put("wrongToken", Base64.getUrlEncoder().withoutPadding().encodeToString(random(32)));
    return ids;
  }

  private Session prepareAccount(Who who, Session person) throws Exception {
    switch (who) {
      case SIGNED_OUT -> {
        return anonymous();
      }
      case UNVERIFIED -> {
        jdbc.update("UPDATE users SET email_verified_at=NULL WHERE id=?", person.userId());
        // As after signing up, long enough ago to ask for another code.
        verification.sendInitial(person.userId(), "198.51.100.7");
        jdbc.update(
            "UPDATE email_verification SET issued_at=NOW() - INTERVAL '2 minutes' WHERE user_id=?",
            person.userId());
      }
      case NO_TERMS ->
          jdbc.update(
              "UPDATE users SET legal_accepted_at=NULL, age_confirmed_at=NULL WHERE id=?",
              person.userId());
      case DELETED ->
          authService.deleteAccount(person.email(), person.password(), person.email(), false);
      default -> {
        // Signed in, as they are.
      }
    }
    return person;
  }

  private Session anonymous() throws Exception {
    MockHttpServletResponse response =
        mockMvc.perform(get("/api/auth/csrf")).andReturn().getResponse();
    JsonNode csrf = json.readTree(response.getContentAsString());
    return new Session(
        response.getCookie("SESSION"),
        csrf.get("token").asText(),
        csrf.get("headerName").asText(),
        null,
        null,
        "");
  }

  /** Someone with a confirmed email who is signed in. */
  private Session person(String label) throws Exception {
    String email = EMAIL_PREFIX + label + "-" + UUID.randomUUID() + "@example.com";
    String password = "Pw-" + UUID.randomUUID();
    UUID id = authService.register(new RegisterRequest("Test " + label, email, password)).userId();
    jdbc.update("UPDATE users SET email_verified_at=NOW() WHERE id=?", id);
    Session before = anonymous();
    MockHttpServletResponse signedIn =
        mockMvc
            .perform(
                post("/api/auth/login")
                    .cookie(before.cookie())
                    .header(before.csrfHeader(), before.csrf())
                    .contentType(APPLICATION_JSON)
                    .content(json.writeValueAsString(Map.of("email", email, "password", password))))
            .andReturn()
            .getResponse();
    assertThat(signedIn.getStatus()).isEqualTo(200);
    Cookie cookie = signedIn.getCookie("SESSION");
    JsonNode csrf =
        json.readTree(
            mockMvc
                .perform(get("/api/auth/csrf").cookie(cookie))
                .andReturn()
                .getResponse()
                .getContentAsString());
    return new Session(
        cookie, csrf.get("token").asText(), csrf.get("headerName").asText(), id, email, password);
  }

  @AfterAll
  void clearData() {
    String users = "SELECT id FROM users WHERE email LIKE '" + EMAIL_PREFIX + "%'";
    for (UUID householdId :
        jdbc.queryForList(
            "SELECT id FROM households WHERE created_by_user_id IN (" + users + ")", UUID.class)) {
      for (String table :
          List.of(
              "notifications_of_events",
              "notification_events",
              "activity_events",
              "board_posts",
              "board_post_series",
              "board_lists",
              "board_list_item_names",
              "chore_assignment_assignees",
              "progress_events",
              "weekly_results",
              "member_progress",
              "household_weeks",
              "household_progress",
              "chore_completions",
              "chore_assignments",
              "chore_schedules",
              "chores",
              "chore_categories",
              "household_memberships")) {
        if (table.equals("notifications_of_events")) {
          jdbc.update(
              "DELETE FROM notifications WHERE event_id IN"
                  + " (SELECT id FROM notification_events WHERE household_id=?)",
              householdId);
        } else {
          jdbc.update("DELETE FROM " + table + " WHERE household_id=?", householdId);
        }
      }
      jdbc.update("DELETE FROM households WHERE id=?", householdId);
    }
  }
}
