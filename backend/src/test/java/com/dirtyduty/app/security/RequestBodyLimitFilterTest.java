package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.exception.GlobalExceptionHandler;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestBodyLimitFilterTest {
  private final RequestBodyLimitFilter filter = new RequestBodyLimitFilter();

  /** A body with no Content-Length, as when it's sent chunked. */
  private static MockHttpServletRequest undeclared(int bytes) {
    MockHttpServletRequest request =
        new MockHttpServletRequest("POST", "/api/auth/register") {
          @Override
          public long getContentLengthLong() {
            return -1;
          }

          @Override
          public int getContentLength() {
            return -1;
          }
        };
    request.setContent(new byte[bytes]);
    return request;
  }

  @Test
  void aBodyWithoutADeclaredLengthIsCutOffAtTheCap() {
    assertThatThrownBy(
            () ->
                filter.doFilter(
                    undeclared(RequestBodyLimitFilter.MAX_BYTES + 1),
                    new MockHttpServletResponse(),
                    (request, response) -> request.getInputStream().readAllBytes()))
        .isInstanceOf(RequestBodyLimitFilter.BodyTooLargeException.class);
  }

  @Test
  void aBodyAtTheCapIsReadWhole() throws Exception {
    int[] read = new int[1];
    filter.doFilter(
        undeclared(RequestBodyLimitFilter.MAX_BYTES),
        new MockHttpServletResponse(),
        (request, response) -> read[0] = request.getInputStream().readAllBytes().length);
    assertThat(read[0]).isEqualTo(RequestBodyLimitFilter.MAX_BYTES);
  }

  @Test
  void theJsonReadersWrappedFailureBecomes413() throws Exception {
    var cause = new java.io.IOException(undeclaredFailure());
    var unreadable =
        new HttpMessageNotReadableException(
            "unreadable", cause, new MockHttpInputMessage(new byte[0]));
    var response =
        new GlobalExceptionHandler()
            .handleUnreadableRequest(unreadable, new MockHttpServletRequest("POST", "/api/x"));
    assertThat(response.getStatusCode().value()).isEqualTo(413);
  }

  private static RequestBodyLimitFilter.BodyTooLargeException undeclaredFailure() {
    try {
      new RequestBodyLimitFilter()
          .doFilter(
              undeclared(RequestBodyLimitFilter.MAX_BYTES + 1),
              new MockHttpServletResponse(),
              (request, response) -> request.getInputStream().readAllBytes());
    } catch (RequestBodyLimitFilter.BodyTooLargeException expected) {
      return expected;
    } catch (Exception other) {
      throw new AssertionError(other);
    }
    throw new AssertionError("no failure");
  }
}
