package com.dirtyduty.app.security;

import com.dirtyduty.app.analytics.BeaconGuard;
import com.dirtyduty.app.exception.WriteRateLimitException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Per-person limits on writes that notify other people, cost a push or add things to keep: far
 * above what anyone does by hand, low enough that a script can't flood a household. In memory, per
 * backend instance, fixed windows of a minute or an hour keyed by the signed-in user (no addresses
 * kept). Over the limit: 429.
 */
@Configuration
public class WriteRateLimits implements WebMvcConfigurer, HandlerInterceptor {
  /** Any one path segment: an ID can be written in more than one way. */
  private static final String ID = "[^/]+";

  record Rule(String name, Set<String> methods, Pattern path, BeaconGuard window) {}

  static final int HOUSEHOLD_WRITES_AN_HOUR = 1_500;

  private final List<Rule> rules;

  public WriteRateLimits(Clock clock) {
    String household = "/api/households/" + ID;
    rules =
        List.of(
            rule("board-post", household + "/board/posts", 10, clock),
            rule("board-remind", household + "/board/posts/" + ID + "/remind", 10, clock),
            rule("list-item", household + "/board/lists/" + ID + "/items", 60, clock),
            rule("thanks", household + "/thanks", 30, clock),
            rule("invite-reset", household + "/invite-link/reset", 5, clock),
            rule("push-test", "/api/notifications/push-subscriptions/test", 5, clock),
            rule("household-create", "/api/households", 10, clock),
            rule("chore-create", household + "/chores", 60, clock),
            rule("chore-batch", household + "/chores/batch", 10, clock),
            rule(
                "chore-request",
                household + "/requests(/" + ID + "/(accept|decline|cancel))?",
                30,
                clock),
            rule("category-create", household + "/chore-categories", 60, clock),
            rule("list-create", household + "/board/lists", 30, clock),
            // Edits that tell other people.
            rule("chore-edit", Set.of("PUT"), household + "/chores/" + ID, 60, clock),
            rule(
                "chore-reassign",
                Set.of("PUT"),
                household + "/assignments/" + ID + "/assignees",
                60,
                clock),
            rule("board-post-edit", Set.of("PUT"), household + "/board/posts/" + ID, 30, clock),
            rule("list-item-edit", Set.of("PUT"), household + "/board/list-items/" + ID, 60, clock),
            rule("away", Set.of("POST", "PUT"), household + "/members/" + ID + "/away", 30, clock),
            // Everything that changes a household, those above included: several times what the
            // busiest evening takes, by the hour.
            new Rule(
                "household-write",
                Set.of("POST", "PUT", "DELETE"),
                Pattern.compile(
                    household
                        + "/(assignments|chores|chore-categories|members|requests|settings|thanks"
                        + "|invite-link|board/(posts|lists|list-items))(/.*)?"),
                new BeaconGuard(HOUSEHOLD_WRITES_AN_HOUR, 3_600_000, clock)));
  }

  private static Rule rule(String name, String path, int perMinute, Clock clock) {
    return rule(name, Set.of("POST"), path, perMinute, clock);
  }

  private static Rule rule(
      String name, Set<String> methods, String path, int perMinute, Clock clock) {
    return new Rule(name, methods, Pattern.compile(path), new BeaconGuard(perMinute, clock));
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(this).addPathPatterns("/api/**");
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null || !authentication.isAuthenticated()) return true;
    // The routed (decoded) path, so ".../board/%70osts" counts as ".../board/posts".
    String path = RequestPaths.of(request);
    for (Rule rule : rules) {
      if (rule.methods().contains(request.getMethod())
          && rule.path().matcher(path).matches()
          && !rule.window().allow(rule.name() + ":" + authentication.getName())) {
        SecurityEvents.rateLimited(rule.name());
        throw new WriteRateLimitException();
      }
    }
    return true;
  }

  @Scheduled(fixedDelay = 60_000, initialDelay = 60_000)
  void sweepExpired() {
    rules.forEach(rule -> rule.window().sweepExpired());
  }
}
