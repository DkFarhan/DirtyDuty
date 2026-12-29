package com.dirtyduty.app.exception;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import org.apache.catalina.connector.ClientAbortException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.http.converter.HttpMessageNotWritableException;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.async.AsyncRequestNotUsableException;

@ExtendWith(OutputCaptureExtension.class)
class ClosedConnectionTest {
  private final GlobalExceptionHandler handler = new GlobalExceptionHandler();

  @Test
  void aBrowserThatClosesItsConnectionIsNoError(CapturedOutput output) {
    IOException broken = new IOException("Broken pipe");
    for (Exception closed :
        new Exception[] {
          new ClientAbortException(broken),
          new AsyncRequestNotUsableException("gone", broken),
          new HttpMessageNotWritableException("answer", new ClientAbortException(broken))
        }) {
      assertThat(handle(closed)).isNull();
    }
    assertThat(output).doesNotContain("ERROR");
  }

  @Test
  void aBrokenConnectionToAnythingElseStillIs(CapturedOutput output) {
    assertThat(handle(new IllegalStateException("mail", new IOException("Broken pipe"))))
        .isNotNull();
    assertThat(output).contains("ERROR").contains("Unhandled exception for GET /api/home");
  }

  private Object handle(Exception failure) {
    return handler.handleGeneralException(failure, new MockHttpServletRequest("GET", "/api/home"));
  }
}
