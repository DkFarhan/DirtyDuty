package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestBodyArrivalFilterTest {
  private static final int THREADS = 100;

  private final RequestBodyArrivalFilter filter = new RequestBodyArrivalFilter(THREADS);
  private final ExecutorService threads = Executors.newCachedThreadPool();
  private final CountDownLatch rest = new CountDownLatch(1);
  private final List<Future<Integer>> waiting = new ArrayList<>();

  @AfterEach
  void stop() {
    rest.countDown();
    threads.shutdownNow();
  }

  /** A request whose body is on its way until {@link #rest}. */
  private void startSending(String address) throws Exception {
    CountDownLatch reading = new CountDownLatch(1);
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/api/auth/login") {
          @Override
          public ServletInputStream getInputStream() {
            return new ServletInputStream() {
              private int next;

              @Override
              public int read() throws IOException {
                if (next++ == 0) return '{';
                reading.countDown();
                try {
                  rest.await();
                } catch (InterruptedException interrupted) {
                  throw new IOException(interrupted);
                }
                return next == 2 ? '}' : -1;
              }

              @Override
              public boolean isFinished() {
                return false;
              }

              @Override
              public boolean isReady() {
                return true;
              }

              @Override
              public void setReadListener(ReadListener listener) {}
            };
          }
        };
    request.setRemoteAddr(address);
    request.setContent(new byte[2]);
    waiting.add(threads.submit(() -> status(request)));
    assertThat(reading.await(5, TimeUnit.SECONDS)).isTrue();
  }

  private MockHttpServletRequest whole(String address) {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/api/auth/login");
    request.setRemoteAddr(address);
    request.setContent("{}".getBytes());
    return request;
  }

  private int status(MockHttpServletRequest request) throws Exception {
    MockHttpServletResponse response = new MockHttpServletResponse();
    filter.doFilter(
        request,
        response,
        (arrived, answer) ->
            assertThat(new String(arrived.getInputStream().readAllBytes())).isEqualTo("{}"));
    return response.getStatus();
  }

  @Test
  void eachAddressHasItsOwnShare() throws Exception {
    for (int i = 0; i < RequestBodyArrivalFilter.PER_ADDRESS; i++) startSending("198.51.100.1");
    assertThat(status(whole("198.51.100.1"))).isEqualTo(503);
    assertThat(status(whole("198.51.100.2"))).isEqualTo(200);
    // All of a home's IPv6 addresses are one.
    for (int i = 1; i <= RequestBodyArrivalFilter.PER_ADDRESS; i++) startSending("2001:db8::" + i);
    assertThat(status(whole("2001:db8::ffff"))).isEqualTo(503);

    rest.countDown();
    for (Future<Integer> request : waiting) {
      assertThat(request.get(5, TimeUnit.SECONDS)).isEqualTo(200);
    }
    assertThat(status(whole("198.51.100.1"))).isEqualTo(200);
  }

  @Test
  void theCapAppliesToEveryPath() throws Exception {
    MockHttpServletRequest request = new MockHttpServletRequest("POST", "/elsewhere");
    request.setContent(new byte[RequestBodyLimitFilter.MAX_BYTES + 1]);
    int[] kept = new int[1];
    filter.doFilter(
        request,
        new MockHttpServletResponse(),
        (arrived, answer) -> {
          kept[0] = arrived.getInputStream().available();
          assertThatThrownBy(() -> arrived.getInputStream().readAllBytes())
              .isInstanceOf(RequestBodyLimitFilter.BodyTooLargeException.class);
        });
    assertThat(kept[0]).isLessThanOrEqualTo(RequestBodyLimitFilter.MAX_BYTES);
  }

  @Test
  void readingGoesOnWhileBodiesArrive() throws Exception {
    for (int i = 0; i < THREADS / 2; i++) startSending("198.51.100." + (i + 1));
    assertThat(status(whole("203.0.113.9"))).isEqualTo(503);
    MockHttpServletRequest read = new MockHttpServletRequest("GET", "/api/households");
    int[] passed = new int[1];
    filter.doFilter(read, new MockHttpServletResponse(), (request, response) -> passed[0]++);
    assertThat(passed[0]).isEqualTo(1);
  }
}
