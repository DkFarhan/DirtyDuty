package com.dirtyduty.app.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * While the database can't be reached, a request is answered with 503, so the app says that
 * DirtyDuty can't be reached, and logged as one line without a stack trace. This one covers what
 * fails before a controller (the session); GlobalExceptionHandler does the same for the rest.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 10)
public class DatabaseAwayFilter extends OncePerRequestFilter {
  private static final Logger log = LoggerFactory.getLogger(DatabaseAwayFilter.class);

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    try {
      chain.doFilter(request, response);
    } catch (ServletException | RuntimeException failure) {
      if (!isDatabaseAway(failure) || response.isCommitted()) throw failure;
      logAway(log, request);
      // Whole: the answer that could not be finished may have begun, and has set headers.
      response.reset();
      response.setStatus(HttpServletResponse.SC_SERVICE_UNAVAILABLE);
      response.setContentType(MediaType.APPLICATION_JSON_VALUE);
      response
          .getWriter()
          .write(
              "{\"status\":503,\"error\":\"Service Unavailable\","
                  + "\"message\":\"DirtyDuty can't be reached right now.\"}");
    }
  }

  public static void logAway(Logger log, HttpServletRequest request) {
    log.warn("{} {}: the database can't be reached", request.getMethod(), request.getRequestURI());
  }

  /**
   * No connection to be had, or one that broke: SQL state class 08 (connection), 53300 (too many
   * connections) or 57P (the server is stopping or starting).
   */
  public static boolean isDatabaseAway(Throwable failure) {
    for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
      if (cause instanceof java.sql.SQLTransientConnectionException) return true;
      if (cause instanceof SQLException sql && sql.getSQLState() != null) {
        String state = sql.getSQLState();
        if (state.startsWith("08") || state.startsWith("57P") || state.equals("53300")) return true;
      }
    }
    return false;
  }
}
