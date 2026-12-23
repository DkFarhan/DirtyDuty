package com.dirtyduty.app.security;

import com.dirtyduty.app.analytics.BeaconGuard;
import com.dirtyduty.app.exception.WriteRateLimitException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Clock;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Per-person limits on writes that notify other people or cost a push: far above what anyone does
 * by hand, low enough that a script can't flood a household. In memory, per backend instance,
 * one-minute fixed windows keyed by the signed-in user (no addresses kept). Over the limit: 429.
 */
@Configuration
public class WriteRateLimits implements WebMvcConfigurer, HandlerInterceptor {
  private static final String UUID = "[0-9a-fA-F-]{36}";

  record Rule(String name, Pattern path, BeaconGuard window) {}

  private final List<Rule> rules;

  public WriteRateLimits(Clock clock) {
    String household = "/api/households/" + UUID;
    rules =
        List.of(
            rule("board-post", household + "/board/posts", 10, clock),
            rule("board-remind", household + "/board/posts/" + UUID + "/remind", 10, clock),
            rule("list-item", household + "/board/lists/" + UUID + "/items", 60, clock),
            rule("thanks", household + "/thanks", 30, clock),
            rule("invite-reset", household + "/invite-link/reset", 5, clock),
            rule("push-test", "/api/notifications/push-subscriptions/test", 5, clock));
  }

  private static Rule rule(String name, String path, int perMinute, Clock clock) {
    return new Rule(name, Pattern.compile(path), new BeaconGuard(perMinute, clock));
  }

  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(this).addPathPatterns("/api/**");
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, HttpServletResponse response, Object handler) {
    if (!"POST".equals(request.getMethod())) return true;
    Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
    if (authentication == null || !authentication.isAuthenticated()) return true;
    // The routed (decoded) path, so ".../board/%70osts" counts as ".../board/posts".
    String path = RequestPaths.of(request);
    for (Rule rule : rules) {
      if (rule.path().matcher(path).matches()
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
