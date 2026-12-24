package com.dirtyduty.app.analytics;

import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.AccountStatus;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.security.ClientIps;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.json.JsonMapper;

/**
 * The usage beacon (C2). Anonymous visit and auth_start, plus link_user for a signed-in person.
 * Always 204, whatever happened, so it says nothing about validation, limits or bots.
 *
 * <p>No CSRF token (like the household link preview): a token needs a session, and so a cookie, for
 * every anonymous visitor. The browser's Origin must be one of the app's own origins instead, so
 * another site can't post events, or link an id to someone signed in here.
 */
@RestController
public class ProductEventController {
  static final int MAX_BODY_BYTES = 1024;
  private static final Pattern UUID_TEXT =
      Pattern.compile("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$");
  private static final Set<String> ANONYMOUS = Set.of("visit", "auth_start");

  private final ProductEvents productEvents;
  private final BeaconGuard guard;
  private final UserRepository userRepository;
  private final JsonMapper jsonMapper;
  private final Set<String> allowedOrigins;

  public ProductEventController(
      ProductEvents productEvents,
      BeaconGuard guard,
      UserRepository userRepository,
      JsonMapper jsonMapper,
      @Value("${app.frontend.origins:http://localhost:3000}") String origins) {
    this.productEvents = productEvents;
    this.guard = guard;
    this.userRepository = userRepository;
    this.jsonMapper = jsonMapper;
    this.allowedOrigins =
        Arrays.stream(origins.split(","))
            .map(String::trim)
            .filter(origin -> !origin.isBlank())
            .collect(Collectors.toUnmodifiableSet());
  }

  @PostMapping("/api/events")
  public ResponseEntity<Void> record(HttpServletRequest request, Authentication authentication) {
    try {
      handle(request, authentication);
    } catch (RuntimeException | IOException ignored) {
      // Never an error to the browser: a beacon is fire-and-forget.
    }
    return ResponseEntity.noContent().build();
  }

  private void handle(HttpServletRequest request, Authentication authentication)
      throws IOException {
    if (!allowedOrigins.contains(request.getHeader("Origin"))) return;
    if (BeaconGuard.isBot(request.getHeader("User-Agent"))) return;
    if (!guard.allow(ClientIps.of(request))) return;
    // The body is read here, bounded, rather than bound by Spring (which buffers all of it first):
    // an oversized beacon costs at most MAX_BODY_BYTES + 1 bytes, chunked or not.
    if (request.getContentLengthLong() > MAX_BODY_BYTES) return;
    byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
    if (body.length == 0 || body.length > MAX_BODY_BYTES) return;
    Map<?, ?> fields = jsonMapper.readValue(body, Map.class);
    if (!(fields.get("name") instanceof String name)) return;
    if (!(fields.get("anonId") instanceof String anonText)
        || !UUID_TEXT.matcher(anonText).matches()) return;
    UUID anonId = UUID.fromString(anonText);

    if (ANONYMOUS.contains(name)) {
      Map<String, Object> props = new LinkedHashMap<>();
      Object device = fields.get("device");
      if (device != null) {
        if (!"mobile".equals(device) && !"desktop".equals(device)) return;
        props.put("device", device);
      }
      Object standalone = fields.get("standalone");
      if (standalone != null) {
        if (!(standalone instanceof Boolean)) return;
        props.put("standalone", standalone);
      }
      productEvents.anonymous(name, anonId, props);
    } else if ("link_user".equals(name)) {
      User user = signedIn(authentication);
      if (user != null) productEvents.linkAnon(user.getId(), anonId);
    }
  }

  private User signedIn(Authentication authentication) {
    if (authentication == null
        || authentication instanceof AnonymousAuthenticationToken
        || !authentication.isAuthenticated()) {
      return null;
    }
    return userRepository
        .findByEmailIgnoreCase(authentication.getName())
        .filter(user -> user.getAccountStatus() == AccountStatus.ACTIVE)
        .orElse(null);
  }
}
