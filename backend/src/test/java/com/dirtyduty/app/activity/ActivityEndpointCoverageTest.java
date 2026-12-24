package com.dirtyduty.app.activity;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.notification.WebPushClient;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Every endpoint that changes something in a household is either recorded as activity or listed
 * here as not recorded, with the reason. Fails for a new endpoint until someone decides.
 */
@SpringBootTest(
    properties = {
      "app.notifications.scheduler-delay=3600000",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.web-push.public-key=test-public-key",
      "app.notifications.web-push.private-key=test-private-key",
      "app.chores.generation.enabled=false"
    })
class ActivityEndpointCoverageTest {
  private static final String H = "/api/households/{householdId}";

  private static final Map<String, Set<ActivityType>> RECORDED =
      Map.ofEntries(
          recorded("POST /api/households", ActivityType.HOUSEHOLD_CREATED),
          recorded(
              "POST /api/household-links/join",
              ActivityType.MEMBER_JOINED,
              ActivityType.MEMBER_REJOINED),
          recorded("PUT " + H + "/settings", ActivityType.HOUSEHOLD_SETTINGS_CHANGED),
          recorded("PUT " + H + "/settings/reminders", ActivityType.HOUSEHOLD_SETTINGS_CHANGED),
          recorded("PUT " + H + "/settings/wall-of-shame", ActivityType.HOUSEHOLD_SETTINGS_CHANGED),
          recorded(
              "POST " + H + "/leave", ActivityType.MEMBER_LEFT, ActivityType.OWNERSHIP_TRANSFERRED),
          recorded("POST " + H + "/invite-link/reset", ActivityType.INVITE_LINK_RESET),
          recorded(
              "PUT " + H + "/members/{userId}/role",
              ActivityType.MEMBER_PROMOTED,
              ActivityType.MEMBER_DEMOTED),
          recorded("DELETE " + H + "/members/{userId}", ActivityType.MEMBER_REMOVED),
          recorded("POST " + H + "/members/{userId}/remove", ActivityType.MEMBER_REMOVED),
          recorded(
              "POST " + H + "/members/{userId}/transfer-ownership",
              ActivityType.OWNERSHIP_TRANSFERRED),
          recorded("POST " + H + "/transfer-ownership", ActivityType.OWNERSHIP_TRANSFERRED),
          recorded("POST " + H + "/members/{userId}/away", ActivityType.AWAY_SET),
          recorded("PUT " + H + "/members/{userId}/away", ActivityType.AWAY_CHANGED),
          recorded(
              "POST " + H + "/members/{userId}/away/end",
              ActivityType.AWAY_ENDED,
              ActivityType.AWAY_CANCELLED),
          recorded("DELETE " + H + "/members/{userId}/away", ActivityType.AWAY_CANCELLED),
          recorded(
              "POST " + H + "/assignments/{assignmentId}/complete", ActivityType.CHORE_COMPLETED),
          recorded(
              "POST " + H + "/assignments/{assignmentId}/uncomplete", ActivityType.CHORE_UNDONE),
          recorded(
              "POST " + H + "/assignments/{assignmentId}/flag", ActivityType.CHORE_NEEDS_DOING),
          recorded("POST " + H + "/assignments/{assignmentId}/move", ActivityType.TURN_MOVED),
          recorded("POST " + H + "/assignments/{assignmentId}/skip", ActivityType.TURN_SKIPPED),
          recorded("POST " + H + "/assignments/{assignmentId}/unskip", ActivityType.TURN_UNSKIPPED),
          recorded(
              "PUT " + H + "/assignments/{assignmentId}/assignees", ActivityType.TURN_REASSIGNED),
          recorded("POST " + H + "/requests", ActivityType.REQUEST_SENT),
          recorded("POST " + H + "/requests/{requestId}/accept", ActivityType.REQUEST_ACCEPTED),
          recorded("POST " + H + "/requests/{requestId}/decline", ActivityType.REQUEST_DECLINED),
          recorded("POST " + H + "/requests/{requestId}/cancel", ActivityType.REQUEST_CANCELLED),
          recorded("POST " + H + "/chores", ActivityType.CHORE_CREATED),
          recorded("POST " + H + "/chores/batch", ActivityType.CHORE_CREATED),
          recorded("PUT " + H + "/chores/{choreId}", ActivityType.CHORE_EDITED),
          recorded("POST " + H + "/chores/{choreId}/pause", ActivityType.CHORE_PAUSED),
          recorded("POST " + H + "/chores/{choreId}/activate", ActivityType.CHORE_ACTIVATED),
          recorded("POST " + H + "/chores/{choreId}/archive", ActivityType.CHORE_ARCHIVED),
          recorded("POST " + H + "/chore-categories", ActivityType.CATEGORY_CREATED),
          recorded("PUT " + H + "/chore-categories/{categoryId}", ActivityType.CATEGORY_EDITED),
          recorded("DELETE " + H + "/chore-categories/{categoryId}", ActivityType.CATEGORY_DELETED),
          recorded("POST " + H + "/board/posts", ActivityType.POST_CREATED),
          recorded("PUT " + H + "/board/posts/{postId}", ActivityType.POST_EDITED),
          recorded("DELETE " + H + "/board/posts/{postId}", ActivityType.POST_DELETED),
          recorded("POST " + H + "/board/posts/{postId}/handle", ActivityType.POST_HANDLED),
          recorded("POST " + H + "/board/posts/{postId}/release", ActivityType.POST_RELEASED),
          recorded("POST " + H + "/board/posts/{postId}/fix", ActivityType.POST_FIXED),
          recorded("POST " + H + "/board/lists", ActivityType.LIST_CREATED),
          recorded("PUT " + H + "/board/lists/{listId}", ActivityType.LIST_RENAMED),
          recorded("POST " + H + "/board/lists/{listId}/archive", ActivityType.LIST_ARCHIVED),
          recorded("POST " + H + "/board/lists/{listId}/items", ActivityType.ITEM_ADDED),
          recorded("PUT " + H + "/board/list-items/{itemId}", ActivityType.ITEM_EDITED),
          recorded("DELETE " + H + "/board/list-items/{itemId}", ActivityType.ITEM_REMOVED),
          recorded("POST " + H + "/board/list-items/{itemId}/claim", ActivityType.ITEM_CLAIMED),
          recorded("POST " + H + "/board/list-items/{itemId}/release", ActivityType.ITEM_RELEASED),
          recorded(
              "POST " + H + "/board/list-items/{itemId}/today", ActivityType.ITEM_NEEDED_TODAY),
          recorded(
              "DELETE " + H + "/board/list-items/{itemId}/today", ActivityType.ITEM_NEEDED_TODAY),
          recorded("POST " + H + "/board/list-items/{itemId}/buy", ActivityType.ITEM_BOUGHT),
          recorded("POST " + H + "/board/list-items/{itemId}/unbuy", ActivityType.ITEM_UNBOUGHT));

  /** Recorded only by the app itself, never as what an endpoint was asked to do. */
  private static final Set<ActivityType> SYSTEM_ONLY = Set.of(ActivityType.REQUEST_CLOSED);

  private static final Map<String, String> NOT_RECORDED =
      Map.ofEntries(
          Map.entry("DELETE " + H, "deletes the household and its activity"),
          Map.entry("POST /api/household-links/preview", "changes nothing"),
          Map.entry("POST " + H + "/members/{userId}/away/preview", "changes nothing"),
          Map.entry("PUT " + H + "/assignments/{assignmentId}/steps/{stepId}", "step ticks"),
          Map.entry("PUT " + H + "/chore-categories/order", "reordering"),
          Map.entry("POST " + H + "/board/seen", "seen"),
          Map.entry("POST " + H + "/board/posts/{postId}/got-it", "Got it"),
          Map.entry("POST " + H + "/board/posts/{postId}/remind", "reminders"),
          Map.entry("POST " + H + "/thanks", "thanks"),
          Map.entry("POST " + H + "/progress/moments/ack", "seen"),
          Map.entry("PUT " + H + "/progress/titles/chosen", "a person's own profile"),
          Map.entry("POST " + H + "/progress/welcome/seen", "seen"),
          Map.entry("POST " + H + "/progress/recap/seen", "seen"),
          Map.entry("POST " + H + "/progress/risk/dismiss", "seen"),
          Map.entry(
              "PUT /api/notifications/households/{householdId}/style", "notification preferences"));

  @Autowired
  @Qualifier("requestMappingHandlerMapping")
  private RequestMappingHandlerMapping mappings;

  @MockitoBean private WebPushClient webPushClient;

  @Test
  void everyMutatingHouseholdEndpointIsRecordedOrExplicitlyNot() {
    Set<String> mutating = new TreeSet<>();
    mappings
        .getHandlerMethods()
        .keySet()
        .forEach(
            info -> {
              for (String path : info.getPatternValues()) {
                if (!path.startsWith("/api/household") && !path.contains("{householdId}")) continue;
                // A mapping without a method answers all of them.
                Set<RequestMethod> methods = info.getMethodsCondition().getMethods();
                for (RequestMethod method :
                    methods.isEmpty() ? Set.of(RequestMethod.values()) : methods) {
                  if (!Set.of(RequestMethod.GET, RequestMethod.HEAD, RequestMethod.OPTIONS)
                      .contains(method)) {
                    mutating.add(method + " " + path);
                  }
                }
              }
            });
    Set<String> decided = new TreeSet<>(RECORDED.keySet());
    decided.addAll(NOT_RECORDED.keySet());

    assertThat(decided).hasSize(RECORDED.size() + NOT_RECORDED.size());
    assertThat(mutating)
        .as("record the new endpoint with ActivityRecorder, or list it as not recorded")
        .isEqualTo(decided);
    Set<ActivityType> covered = new HashSet<>();
    RECORDED.values().forEach(covered::addAll);
    assertThat(covered)
        .as("recorded by an endpoint after all")
        .doesNotContainAnyElementsOf(SYSTEM_ONLY);
    covered.addAll(SYSTEM_ONLY);
    assertThat(covered)
        .as("types no endpoint records")
        .containsAll(Arrays.asList(ActivityType.values()));
  }

  private static Map.Entry<String, Set<ActivityType>> recorded(
      String endpoint, ActivityType... types) {
    return Map.entry(endpoint, Set.of(types));
  }
}
