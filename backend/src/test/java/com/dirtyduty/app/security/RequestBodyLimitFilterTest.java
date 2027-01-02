package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreScheduleRequest;
import com.dirtyduty.app.entity.enums.AssignmentStrategy;
import com.dirtyduty.app.entity.enums.ChorePriority;
import com.dirtyduty.app.exception.GlobalExceptionHandler;
import com.dirtyduty.app.service.ChoreStepService;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.json.JsonMapper;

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

  /** The largest request of any screen: a chore with every field full, each character 3 bytes. */
  @Test
  void theCapIsAtLeastThreeTimesTheLargestRealRequest() throws Exception {
    List<ChoreRequest.StepInput> steps =
        Collections.nCopies(
            ChoreStepService.MAX_STEPS,
            new ChoreRequest.StepInput(
                UUID.randomUUID(), "\u5b57".repeat(ChoreStepService.MAX_STEP_LENGTH)));
    ChoreRequest chore =
        new ChoreRequest(
            "\u5b57".repeat(160),
            "\u5b57".repeat(2000),
            UUID.randomUUID(),
            ChorePriority.NORMAL,
            5,
            1440,
            true,
            new ChoreScheduleRequest(
                "FREQ=MONTHLY;INTERVAL=12;BYDAY=MO,TU,WE,TH,FR,SA,SU;BYMONTHDAY=31;COUNT=999",
                "America/Argentina/ComodRivadavia",
                null,
                null,
                null,
                AssignmentStrategy.ROUND_ROBIN,
                UUID.randomUUID(),
                Collections.nCopies(50, UUID.randomUUID()),
                50),
            steps,
            "INTENSE",
            Long.MAX_VALUE);
    int bytes = JsonMapper.builder().build().writeValueAsBytes(chore).length;
    assertThat(bytes).isBetween(12_000, RequestBodyLimitFilter.MAX_BYTES / 3);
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
