package com.dirtyduty.app.analytics;

import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.security.ClientIps;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

/**
 * The CSP report collector and its owner-only summary.
 *
 * <p>POST /api/csp-report takes the report formats browsers send: the legacy report-uri body
 * ({@code application/csp-report}, one {@code csp-report} object), the Reporting API ({@code
 * application/reports+json}, an array of {@code csp-violation} reports) and Safari's (one such
 * report by itself). It is anonymous and CSRF-exempt (browsers send these without cookies or
 * tokens) but changes nothing but in-memory counters; it is size-capped, rate-limited per IP (the
 * IP is never stored), and always answers 204 so it reveals nothing about what it kept.
 */
@RestController
public class CspReportController {
  static final int MAX_BODY_BYTES = 8 * 1024;
  private static final int MAX_REPORTS_PER_REQUEST = 20;

  private final CspReports reports;
  private final InsightsAccess access;
  private final UserRepository userRepository;
  private final JsonMapper jsonMapper;

  public CspReportController(
      CspReports reports,
      InsightsAccess access,
      UserRepository userRepository,
      JsonMapper jsonMapper) {
    this.reports = reports;
    this.access = access;
    this.userRepository = userRepository;
    this.jsonMapper = jsonMapper;
  }

  @PostMapping("/api/csp-report")
  public ResponseEntity<Void> report(HttpServletRequest request) {
    try {
      handle(request);
    } catch (RuntimeException | IOException ignored) {
      // A malformed report is dropped; the browser never learns why.
    }
    return ResponseEntity.noContent().build();
  }

  /** Owner-only, like the rest of Insights: anyone not on the admin list gets 404. */
  @GetMapping("/api/insights/csp")
  public CspReports.Summary summary(Authentication authentication) {
    User user =
        authentication == null
            ? null
            : userRepository.findByEmailIgnoreCase(authentication.getName()).orElse(null);
    if (!access.isAdmin(user)) throw new ResponseStatusException(HttpStatus.NOT_FOUND);
    return reports.summary();
  }

  private void handle(HttpServletRequest request) throws IOException {
    if (request.getContentLengthLong() > MAX_BODY_BYTES) return;
    if (!reports.allow(ClientIps.of(request))) return;
    byte[] body = request.getInputStream().readNBytes(MAX_BODY_BYTES + 1);
    if (body.length == 0 || body.length > MAX_BODY_BYTES) return;
    Object parsed = jsonMapper.readValue(body, Object.class);
    if (parsed instanceof Map<?, ?> legacy && legacy.get("csp-report") instanceof Map<?, ?> r) {
      String directive = text(r.get("effective-directive"));
      reports.record(
          directive != null ? directive : text(r.get("violated-directive")),
          text(r.get("blocked-uri")),
          text(r.get("document-uri")));
    } else if (parsed instanceof List<?> list) {
      int handled = 0;
      for (Object item : list) {
        if (handled++ >= MAX_REPORTS_PER_REQUEST) break;
        recordViolation(item);
      }
    } else {
      recordViolation(parsed);
    }
  }

  private void recordViolation(Object item) {
    if (item instanceof Map<?, ?> report
        && "csp-violation".equals(report.get("type"))
        && report.get("body") instanceof Map<?, ?> b) {
      reports.record(
          text(b.get("effectiveDirective")), text(b.get("blockedURL")), text(b.get("documentURL")));
    }
  }

  private static String text(Object value) {
    return value instanceof String string ? string : null;
  }
}
