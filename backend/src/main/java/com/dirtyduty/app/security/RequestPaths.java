package com.dirtyduty.app.security;

import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.util.UrlPathHelper;

/**
 * The path a request is routed by: decoded, without the context path or ";" parameters. Filters
 * that pick requests by path match this, never the raw URI, so "/%61pi/households" (which reaches
 * the "/api/households" controller) is checked like "/api/households".
 */
final class RequestPaths {
  private RequestPaths() {}

  static String of(HttpServletRequest request) {
    return UrlPathHelper.defaultInstance.getPathWithinApplication(request);
  }
}
