package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.SpringBootTest.WebEnvironment;
import org.springframework.test.annotation.DirtiesContext;

/** Over real connections: the server answers while other requests are still arriving. */
@SpringBootTest(
    webEnvironment = WebEnvironment.RANDOM_PORT,
    properties = {
      "server.tomcat.threads.max=10",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.scheduler-delay=3600000"
    })
@DirtiesContext
class RequestBodyArrivalIntegrationTest {
  @Value("${local.server.port}")
  private int port;

  @Test
  void theServerAnswersWhileOtherBodiesArrive() throws Exception {
    List<Socket> arriving = new ArrayList<>();
    try (HttpClient client = HttpClient.newHttpClient()) {
      for (int i = 0; i < 40; i++) {
        Socket socket = new Socket("localhost", port);
        arriving.add(socket);
        socket
            .getOutputStream()
            .write(
                """
                POST /api/auth/login HTTP/1.1\r
                Host: localhost\r
                Content-Type: application/json\r
                Content-Length: 60000\r
                \r
                {"""
                    .getBytes(StandardCharsets.US_ASCII));
      }
      for (int second = 0; second < 4; second++) {
        Thread.sleep(1000);
        for (Socket socket : arriving) {
          try {
            socket.getOutputStream().write(' ');
          } catch (java.io.IOException closed) {
            // The server is done with this one.
          }
        }
        HttpResponse<Void> answer =
            client.send(
                HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/auth/csrf"))
                    .timeout(Duration.ofSeconds(5))
                    .build(),
                HttpResponse.BodyHandlers.discarding());
        assertThat(answer.statusCode()).isEqualTo(200);
      }
    } finally {
      for (Socket socket : arriving) socket.close();
    }
  }

  /** Java can't read a character set it doesn't know: that is the sender's mistake. */
  @ParameterizedTest
  @ValueSource(
      strings = {
        "application/json; charset=nonsense",
        "application/json; charset=\"not a name\"",
        "application/x-www-form-urlencoded; charset=nonsense",
        "text/plain; charset=nonsense"
      })
  void anUnknownCharacterSetIsRefused(String contentType) throws Exception {
    try (HttpClient client = HttpClient.newHttpClient()) {
      for (String path : List.of("/api/auth/login", "/api/events", "/api/csp-report", "/else")) {
        for (String body : List.of("{}", "")) {
          HttpResponse<String> answer =
              client.send(
                  HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
                      .header("Content-Type", contentType)
                      .timeout(Duration.ofSeconds(5))
                      .POST(HttpRequest.BodyPublishers.ofString(body))
                      .build(),
                  HttpResponse.BodyHandlers.ofString());
          assertThat(answer.statusCode()).as(path + " '" + body + "'").isEqualTo(415);
          assertThat(answer.body()).contains("Unsupported Media Type");
        }
      }
    }
  }
}
