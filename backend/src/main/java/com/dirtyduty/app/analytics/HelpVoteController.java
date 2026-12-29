package com.dirtyduty.app.analytics;

import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.security.ClientIps;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Votes on the public help pages, and their owner-only summary. Like the usage beacon ({@link
 * ProductEventController}) the vote needs no session or CSRF token, checks the request's Origin
 * instead, and answers 204 whatever happened. Who is signed in is never looked at.
 */
@RestController
public class HelpVoteController {
  static final int MAX_BODY_BYTES = 256;

  private final HelpVotes votes;
  private final BeaconGuard guard;
  private final InsightsAccess access;
  private final UserRepository userRepository;
  private final JsonMapper jsonMapper;
  private final Set<String> allowedOrigins;

  public HelpVoteController(
      HelpVotes votes,
      BeaconGuard guard,
      InsightsAccess access,
      UserRepository userRepository,
      JsonMapper jsonMapper,
      @Value("${app.frontend.origins:http://localhost:3000}") String origins) {
    this.votes = votes;
    this.guard = guard;
    this.access = access;
    this.userRepository = userRepository;
    this.jsonMapper = jsonMapper;
    this.allowedOrigins =
        Arrays.stream(origins.split(","))
            .map(String::trim)
            .filter(origin -> !origin.isBlank())
            .collect(Collectors.toUnmodifiableSet());
  }

  @PostMapping("/api/help-votes")
  public ResponseEntity<Void> vote(HttpServletRequest request) {
    try {
      handle(request);
    } catch (RuntimeException | IOException ignored) {
      // Never an error to the page: it says thank you either way.
    }
    return ResponseEntity.noContent().build();
  }

  /** Owner-only, like the rest of Insights: anyone not on the admin list gets 404. */
  @GetMapping("/api/insights/help")
  public HelpSummary summary(Authentication authentication) {
    User user =
        authentication == null
            ? null
            : userRepository.findByEmailIgnoreCase(authentication.getName()).orElse(null);
    if (!access.isAdmin(user)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return new HelpSummary(HelpVotes.WINDOW_DAYS, votes.summary());
  }

  public record HelpSummary(int days, List<HelpVotes.Answer> answers) {}

  private void handle(HttpServletRequest request) throws IOException {
    if (!allowedOrigins.contains(request.getHeader("Origin"))) return;
    if (BeaconGuard.isBot(request.getHeader("User-Agent"))) return;
    if (!guard.allow(ClientIps.of(request))) return;
    // Read here, bounded, rather than bound by Spring (which buffers all of it first).
    if (request.getContentLengthLong() > MAX_BODY_BYTES) return;
    byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
    if (body.length == 0 || body.length > MAX_BODY_BYTES) return;
    Map<?, ?> fields = jsonMapper.readValue(body, Map.class);
    if (fields.get("answer") instanceof String answer
        && fields.get("vote") instanceof String vote) {
      votes.add(answer, vote);
    }
  }
}
