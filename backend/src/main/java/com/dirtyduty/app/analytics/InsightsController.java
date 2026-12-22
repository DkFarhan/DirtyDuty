package com.dirtyduty.app.analytics;

import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.repository.UserRepository;
import java.time.Clock;
import java.util.Locale;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/** Owner-only Insights. Anyone not on the admin list gets 404, as if it weren't there. */
@RestController
public class InsightsController {
  private final InsightsService insights;
  private final InsightsAccess access;
  private final UserRepository userRepository;
  private final Clock clock;

  public InsightsController(
      InsightsService insights, InsightsAccess access, UserRepository userRepository, Clock clock) {
    this.insights = insights;
    this.access = access;
    this.userRepository = userRepository;
    this.clock = clock;
  }

  @GetMapping("/api/insights/funnel")
  public InsightsService.Funnel funnel(
      Authentication authentication,
      @RequestParam(defaultValue = "30") String days,
      @RequestParam(defaultValue = "ALL") String method,
      @RequestParam(defaultValue = "ALL") String path) {
    User user =
        authentication == null
            ? null
            : userRepository.findByEmailIgnoreCase(authentication.getName()).orElse(null);
    if (!access.isAdmin(user)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);

    int window;
    try {
      window = Integer.parseInt(days);
    } catch (NumberFormatException exception) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
    String normalizedMethod = method.toUpperCase(Locale.ROOT);
    String normalizedPath = path.toUpperCase(Locale.ROOT);
    if (!InsightsService.WINDOWS.contains(window)
        || !InsightsService.METHODS.contains(normalizedMethod)
        || !InsightsService.PATHS.contains(normalizedPath)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
    }
    return insights.funnel(window, normalizedMethod, normalizedPath, clock.instant());
  }
}
