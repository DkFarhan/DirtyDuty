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
  void pushTestsAreLimitedToFiveAMinute() {
    String path = "/api/notifications/push-subscriptions/test";
    for (int i = 0; i < 5; i++) assertThat(post("ana@example.com", "POST", path)).isTrue();
    assertThatThrownBy(() -> post("ana@example.com", "POST", path))
        .isInstanceOf(WriteRateLimitException.class);
  }

  @Test
  void otherWritesAndSignedOutRequestsPassThrough() {
    String chores = "/api/households/" + UUID.randomUUID() + "/chores";
    for (int i = 0; i < 100; i++) assertThat(post("ana@example.com", "POST", chores)).isTrue();
    SecurityContextHolder.clearContext();
    MockHttpServletRequest anonymous = new MockHttpServletRequest("POST", POSTS);
    for (int i = 0; i < 20; i++) {
      assertThat(limits.preHandle(anonymous, new MockHttpServletResponse(), new Object())).isTrue();
    }
  }
}
