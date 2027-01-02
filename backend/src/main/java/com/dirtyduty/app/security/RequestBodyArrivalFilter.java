package com.dirtyduty.app.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.InvalidMediaTypeException;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Reads a request's whole body before anything else works on it. A body has {@link #MAX_MILLIS} to
 * arrive. {@link #PER_ADDRESS} from one address may be on their way at the same time, and in all
 * half as many as the server has threads. Normally a body arrives together with its request.
 *
 * <p>The cap of {@link RequestBodyLimitFilter}, which runs first, applies here to every path. A
 * request that names a character set Java doesn't know is refused.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 21)
public class RequestBodyArrivalFilter extends OncePerRequestFilter {
  static final long MAX_MILLIS = 15_000;

  /** Room for a household, an office or a phone network behind one address. */
  static final int PER_ADDRESS = 20;

  private final Semaphore arriving;
  private final ConcurrentHashMap<String, Integer> perAddress = new ConcurrentHashMap<>();

  public RequestBodyArrivalFilter(@Value("${server.tomcat.threads.max:200}") int serverThreads) {
    this.arriving = new Semaphore(Math.max(1, serverThreads / 2));
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    if (!readable(request.getContentType())) {
      refuse(response, 415, "Unsupported Media Type", "Send this request as JSON in UTF-8.");
      return;
    }
    if (request.getContentLengthLong() == 0
        || (request.getContentLengthLong() < 0 && request.getHeader("Transfer-Encoding") == null)) {
      chain.doFilter(request, response);
      return;
    }
    String address = ClientIps.of(request);
    if (!enter(address)) {
      refuse(response, 503, "Service Unavailable", "We're busy right now. Try again in a moment.");
      return;
    }
    Arrived body;
    try {
      body = read(request.getInputStream());
    } catch (SlowBodyException slow) {
      refuse(response, 408, "Request Timeout", "The request took too long to arrive. Try again.");
      return;
    } finally {
      leave(address);
    }
    chain.doFilter(new Whole(request, body), response);
  }

  /** False for a content type that isn't one or names a character set Java doesn't know. */
  private static boolean readable(String contentType) {
    try {
      if (contentType != null && !contentType.isBlank()) MediaType.parseMediaType(contentType);
      return true;
    } catch (InvalidMediaTypeException unknown) {
      return false;
    }
  }

  private boolean enter(String address) {
    if (!arriving.tryAcquire()) return false;
    if (perAddress.merge(address, 1, Integer::sum) <= PER_ADDRESS) return true;
    leave(address);
    return false;
  }

  private void leave(String address) {
    perAddress.computeIfPresent(address, (ignored, count) -> count == 1 ? null : count - 1);
    arriving.release();
  }

  /** The bytes, and the failure that ended them, if any: it is met where the body is read. */
  private record Arrived(byte[] bytes, IOException failure) {}

  private static Arrived read(InputStream body) throws SlowBodyException {
    long deadline = System.nanoTime() + MAX_MILLIS * 1_000_000;
    ByteArrayOutputStream bytes = new ByteArrayOutputStream(1024);
    byte[] buffer = new byte[8192];
    try {
      for (int n = body.read(buffer); n >= 0; n = body.read(buffer)) {
        if (bytes.size() + n > RequestBodyLimitFilter.MAX_BYTES) {
          return new Arrived(
              bytes.toByteArray(), new RequestBodyLimitFilter.BodyTooLargeException());
        }
        bytes.write(buffer, 0, n);
        if (System.nanoTime() > deadline) throw new SlowBodyException();
      }
      return new Arrived(bytes.toByteArray(), null);
    } catch (SlowBodyException slow) {
      throw slow;
    } catch (java.net.SocketTimeoutException silent) {
      throw new SlowBodyException();
    } catch (IOException failure) {
      return new Arrived(bytes.toByteArray(), failure);
    }
  }

  private static final class SlowBodyException extends IOException {}

  private static void refuse(HttpServletResponse response, int status, String error, String message)
      throws IOException {
    response.setStatus(status);
    // What is still on its way isn't waited for.
    response.setHeader("Connection", "close");
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding(StandardCharsets.UTF_8.name());
    response
        .getWriter()
        .write(
            "{\"status\":%d,\"error\":\"%s\",\"message\":\"%s\"}"
                .formatted(status, error, message));
  }

  private static final class Whole extends HttpServletRequestWrapper {
    private final Arrived body;
    private ServletInputStream stream;
    private BufferedReader reader;

    Whole(HttpServletRequest request, Arrived body) {
      super(request);
      this.body = body;
    }

    @Override
    public ServletInputStream getInputStream() {
      if (stream == null) stream = new Bytes(body);
      return stream;
    }

    @Override
    public BufferedReader getReader() {
      if (reader == null) {
        String encoding = getCharacterEncoding();
        reader =
            new BufferedReader(
                new InputStreamReader(
                    getInputStream(),
                    encoding == null ? StandardCharsets.ISO_8859_1 : Charset.forName(encoding)));
      }
      return reader;
    }
  }

  private static final class Bytes extends ServletInputStream {
    private final Arrived body;
    private int next;

    Bytes(Arrived body) {
      this.body = body;
    }

    @Override
    public int read() throws IOException {
      if (next < body.bytes().length) return body.bytes()[next++] & 0xff;
      if (body.failure() != null) throw body.failure();
      return -1;
    }

    @Override
    public int read(byte[] target, int offset, int length) throws IOException {
      if (length == 0) return 0;
      int left = body.bytes().length - next;
      if (left == 0) {
        if (body.failure() != null) throw body.failure();
        return -1;
      }
      int n = Math.min(length, left);
      System.arraycopy(body.bytes(), next, target, offset, n);
      next += n;
      return n;
    }

    @Override
    public int available() {
      return body.bytes().length - next;
    }

    @Override
    public boolean isFinished() {
      return next == body.bytes().length && body.failure() == null;
    }

    @Override
    public boolean isReady() {
      return true;
    }

    @Override
    public void setReadListener(ReadListener listener) {
      throw new IllegalStateException("The whole body is here already");
    }
  }
}
