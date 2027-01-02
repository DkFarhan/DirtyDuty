package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.dto.ApiErrorResponse;
import com.dirtyduty.app.exception.GlobalExceptionHandler;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.security.authentication.InternalAuthenticationServiceException;
import org.springframework.test.annotation.DirtiesContext;

/** With every database connection taken, as when the database is away. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.datasource.hikari.maximum-pool-size=4",
      "spring.datasource.hikari.connection-timeout=300",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.scheduler-delay=3600000"
    })
@DirtiesContext
@ExtendWith(OutputCaptureExtension.class)
class DatabaseAwayIntegrationTest {
  @Autowired private DataSource dataSource;

  @Value("${local.server.port}")
  private int port;

  @Test
  void aRequestThatNeedsTheDatabaseIsAnswered503WithOneLineInTheLog(CapturedOutput output)
      throws Exception {
    try (HttpClient client = HttpClient.newHttpClient()) {
      HttpRequest request =
          HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/csrf")).build();
      int before = output.getAll().length();
      List<Connection> taken = new ArrayList<>();
      try {
        for (int i = 0; i < 4; i++) taken.add(dataSource.getConnection());
        HttpResponse<String> answer = client.send(request, BodyHandlers.ofString());
        assertThat(answer.statusCode()).isEqualTo(503);
        assertThat(answer.body()).contains("\"status\":503");
      } finally {
        for (Connection connection : taken) connection.close();
      }
      String logged = output.getAll().substring(before);
      assertThat(logged).contains("GET /api/auth/csrf: the database can't be reached");
      assertThat(logged).doesNotContain("\tat ");

      assertThat(client.send(request, BodyHandlers.discarding()).statusCode()).isEqualTo(200);
    }
  }

  @ParameterizedTest
  @CsvSource({"08006,503", "57P01,503", "53300,503", "23505,500"})
  void aFailureInAControllerIsAnswered503OnlyWhenTheDatabaseIsAway(String state, int status) {
    Exception failure =
        new DataAccessResourceFailureException("query", new SQLException("failed", state));

    ResponseEntity<ApiErrorResponse> answer =
        new GlobalExceptionHandler()
            .handleGeneralException(failure, new MockHttpServletRequest("GET", "/api/test"));

    assertThat(answer.getStatusCode().value()).isEqualTo(status);
    assertThat(Stream.of(answer.getBody()).map(ApiErrorResponse::status)).containsExactly(status);
  }

  /** The password was never checked, so it isn't called wrong. */
  @Test
  void aSignInThatLosesTheDatabaseIsAnswered503() {
    var failure =
        new InternalAuthenticationServiceException(
            "lookup",
            new DataAccessResourceFailureException("query", new SQLException("", "08006")));

    assertThat(
            new GlobalExceptionHandler()
                .handleAuthenticationFailure(
                    failure, new MockHttpServletRequest("POST", "/api/auth/login"))
                .getStatusCode()
                .value())
        .isEqualTo(503);
  }
}
