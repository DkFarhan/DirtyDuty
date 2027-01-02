package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.exception.WriteRateLimitException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;

class WriteRateLimitsTest {
  private static final String POSTS = "/api/households/" + UUID.randomUUID() + "/board/posts";

  static final class TestClock extends Clock {
    long millis = 1_800_000_000_000L; // the start of a minute

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }

    @Override
    public Instant instant() {
      return Instant.ofEpochMilli(millis);
    }
  }

  private final TestClock clock = new TestClock();
  private final WriteRateLimits limits = new WriteRateLimits(clock);

  @AfterEach
  void clearContext() {
    SecurityContextHolder.clearContext();
  }

  private boolean post(String person, String method, String path) {
    SecurityContextHolder.getContext()
        .setAuthentication(
            new UsernamePasswordAuthenticationToken(
                person, null, AuthorityUtils.createAuthorityList("ROLE_USER")));
    MockHttpServletRequest request = new MockHttpServletRequest(method, path);
    return limits.preHandle(request, new MockHttpServletResponse(), new Object());
  }

  @Test
  void tenBoardPostsAMinutePerPersonThenRefused() {
    for (int i = 0; i < 10; i++) assertThat(post("ana@example.com", "POST", POSTS)).isTrue();
    assertThatThrownBy(() -> post("ana@example.com", "POST", POSTS))
        .isInstanceOf(WriteRateLimitException.class);
    // Someone else has their own allowance; reads aren't limited.
    assertThat(post("ben@example.com", "POST", POSTS)).isTrue();
    assertThat(post("ana@example.com", "GET", POSTS)).isTrue();

    clock.millis += 60_000;
    assertThat(post("ana@example.com", "POST", POSTS)).isTrue();
  }

  @Test
  void anEncodedPathCountsAgainstTheSameLimit() {
    String encoded = POSTS.replace("/board/posts", "/board/%70osts");
    for (int i = 0; i < 5; i++) assertThat(post("ana@example.com", "POST", POSTS)).isTrue();
    for (int i = 0; i < 5; i++) assertThat(post("ana@example.com", "POST", encoded)).isTrue();
    assertThatThrownBy(() -> post("ana@example.com", "POST", encoded))
        .isInstanceOf(WriteRateLimitException.class);
  }

  @Test
  void anIdWrittenShorterCountsAgainstTheSameLimit() {
    String path = "/api/households/%s/chores/batch";
    String full = path.formatted("01234567-89ab-4cde-8fab-0123456789ab");
    String shorter = path.formatted("1234567-89ab-4cde-8fab-123456789ab");
    for (int i = 0; i < 5; i++) {
      assertThat(post("ana@example.com", "POST", full)).isTrue();
      assertThat(post("ana@example.com", "POST", shorter)).isTrue();
    }
    assertThatThrownBy(() -> post("ana@example.com", "POST", shorter))
        .isInstanceOf(WriteRateLimitException.class);
  }

  @Test
  void pushTestsAreLimitedToFiveAMinute() {
    String path = "/api/notifications/push-subscriptions/test";
    for (int i = 0; i < 5; i++) assertThat(post("ana@example.com", "POST", path)).isTrue();
    assertThatThrownBy(() -> post("ana@example.com", "POST", path))
        .isInstanceOf(WriteRateLimitException.class);
  }

  @Test
  void creatingThingsAndEditsThatTellOtherPeopleAreLimited() {
    String household = "/api/households/" + UUID.randomUUID();
    String id = "/" + UUID.randomUUID();
    assertLimit(10, "POST", "/api/households");
    assertLimit(60, "POST", household + "/chores");
    assertLimit(10, "POST", household + "/chores/batch");
    assertLimit(30, "POST", household + "/requests" + id + "/accept");
    assertLimit(60, "POST", household + "/chore-categories");
    assertLimit(30, "POST", household + "/board/lists");
    assertLimit(60, "PUT", household + "/chores" + id);
    assertLimit(60, "PUT", household + "/assignments" + id + "/assignees");
    assertLimit(30, "PUT", household + "/board/posts" + id);
    assertLimit(60, "PUT", household + "/board/list-items" + id);
    assertLimit(30, "PUT", household + "/members" + id + "/away");
  }

  private void assertLimit(int perMinute, String method, String path) {
    String person = UUID.randomUUID() + "@example.com";
    for (int i = 0; i < perMinute; i++) assertThat(post(person, method, path)).isTrue();
    assertThatThrownBy(() -> post(person, method, path))
        .as(method + " " + path)
        .isInstanceOf(WriteRateLimitException.class);
  }

  @Test
  void changesToAHouseholdHaveALimitByTheHour() {
    String household = "/api/households/" + UUID.randomUUID();
    String id = "/" + UUID.randomUUID();
    String[][] writes = {
      {"POST", household + "/assignments" + id + "/complete"},
      {"POST", household + "/assignments" + id + "/uncomplete"},
      {"POST", household + "/board/list-items" + id + "/claim"},
      {"DELETE", household + "/board/posts" + id},
      {"PUT", household + "/settings"}
    };
    for (int i = 0; i < WriteRateLimits.HOUSEHOLD_WRITES_AN_HOUR; i++) {
      String[] write = writes[i % writes.length];
      assertThat(post("ana@example.com", write[0], write[1])).isTrue();
    }
    clock.millis += 60_000;
    for (String[] write : writes) {
      assertThatThrownBy(() -> post("ana@example.com", write[0], write[1]))
          .isInstanceOf(WriteRateLimitException.class);
    }
    assertThat(post("ben@example.com", "PUT", household + "/settings")).isTrue();
    assertThat(post("ana@example.com", "POST", household + "/board/seen")).isTrue();
    clock.millis += 3_600_000;
    assertThat(post("ana@example.com", "PUT", household + "/settings")).isTrue();
  }

  @Test
  void otherWritesAndSignedOutRequestsPassThrough() {
    String completions =
        "/api/households/" + UUID.randomUUID() + "/assignments/" + UUID.randomUUID() + "/complete";
    for (int i = 0; i < 100; i++) assertThat(post("ana@example.com", "POST", completions)).isTrue();
    SecurityContextHolder.clearContext();
    MockHttpServletRequest anonymous = new MockHttpServletRequest("POST", POSTS);
    for (int i = 0; i < 20; i++) {
      assertThat(limits.preHandle(anonymous, new MockHttpServletResponse(), new Object())).isTrue();
    }
  }
}
