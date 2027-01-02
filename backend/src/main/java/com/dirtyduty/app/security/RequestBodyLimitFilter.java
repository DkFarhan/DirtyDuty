package com.dirtyduty.app.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Caps every API request body at {@link #MAX_BYTES}. The app takes only small JSON bodies (no
 * uploads); the largest real one, a chore with every field full, is about 14 KB. A declared length
 * over the cap is refused with 413 before anything reads it; a body without a declared length
 * (chunked) is counted as it is read and fails once it passes the cap.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public class RequestBodyLimitFilter extends OncePerRequestFilter {
  public static final int MAX_BYTES = 64 * 1024;

  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    // The routed (decoded) path: "/%61pi/..." reaches the /api controllers too.
    return !RequestPaths.of(request).startsWith("/api/");
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (request.getContentLengthLong() > MAX_BYTES) {
      response.setStatus(HttpServletResponse.SC_REQUEST_ENTITY_TOO_LARGE);
      response.setContentType(MediaType.APPLICATION_JSON_VALUE);
      response
          .getWriter()
          .write(
              "{\"status\":413,\"error\":\"Payload Too Large\","
                  + "\"message\":\"The request is too large.\"}");
      return;
    }
    chain.doFilter(new Limited(request), response);
  }

  /**
   * Thrown while a body without a declared length is read past the cap. The JSON reader wraps it;
   * GlobalExceptionHandler finds it in the cause chain and answers 413.
   */
  public static final class BodyTooLargeException extends IOException {
    BodyTooLargeException() {
      super("Request body exceeds " + MAX_BYTES + " bytes.");
    }
  }

  /** Counts bytes read from a body of unknown length and stops at the cap. */
  private static final class Limited extends HttpServletRequestWrapper {
    private ServletInputStream stream;

    Limited(HttpServletRequest request) {
      super(request);
    }

    @Override
    public ServletInputStream getInputStream() throws IOException {
      if (stream == null) stream = new Counting(super.getInputStream());
      return stream;
    }
  }

  private static final class Counting extends ServletInputStream {
    private final ServletInputStream delegate;
    private long read;

    Counting(ServletInputStream delegate) {
      this.delegate = delegate;
    }

    private void count(long n) throws IOException {
      if (n > 0 && (read += n) > MAX_BYTES) {
        throw new BodyTooLargeException();
      }
    }

    @Override
    public int read() throws IOException {
      int b = delegate.read();
      if (b >= 0) count(1);
      return b;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
      int n = delegate.read(buffer, offset, length);
      count(n);
      return n;
    }

    @Override
    public void close() throws IOException {
      delegate.close();
    }

    @Override
    public boolean isFinished() {
      return delegate.isFinished();
    }

    @Override
    public boolean isReady() {
      return delegate.isReady();
    }

    @Override
    public void setReadListener(ReadListener listener) {
      delegate.setReadListener(listener);
    }
  }
}
