package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.dto.auth.CsrfResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** More sign-ins than the pool has connections wait to hash, and none holds a connection. */
@SpringBootTest(
    properties = {
      "app.auth.password-hashing.max-concurrent=2",
      // Long enough that a slow machine never turns a waiting sign-in away.
      "app.auth.password-hashing.max-wait=60s"
    })
@AutoConfigureMockMvc
@DirtiesContext // its own context: give its connections back
class QueuedSignInsIntegrationTest {
  private static final int TURNS = 2;

  @Autowired private MockMvc mockMvc;
  @Autowired private PasswordHashingGate gate;
  @Autowired private DataSource dataSource;

  private final ObjectMapper json = new ObjectMapper();

  @Test
  void anotherEndpointAnswersWhileSignInsQueue() throws Exception {
    HikariDataSource pool = dataSource.unwrap(HikariDataSource.class);
    int signIns = pool.getMaximumPoolSize() + 4;
    List<MvcResult> tokens = new ArrayList<>();
    for (int i = 0; i < signIns; i++) {
      tokens.add(mockMvc.perform(get("/api/auth/csrf")).andReturn());
    }

    CountDownLatch hashing = new CountDownLatch(TURNS);
    CountDownLatch finish = new CountDownLatch(1);
    var executor = Executors.newFixedThreadPool(TURNS + signIns);
    try {
      for (int i = 0; i < TURNS; i++) {
        executor.submit(
            () ->
                gate.run(
                    () -> {
                      hashing.countDown();
                      try {
                        return finish.await(60, TimeUnit.SECONDS);
                      } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        return false;
                      }
                    }));
      }
      assertThat(hashing.await(10, TimeUnit.SECONDS)).isTrue();

      List<Future<Integer>> waiting = new ArrayList<>();
      for (MvcResult csrf : tokens) waiting.add(executor.submit(() -> signIn(csrf)));
      long giveUp = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
      while (gate.waitingForTests() < signIns && System.nanoTime() < giveUp) Thread.sleep(20);
      assertThat(gate.waitingForTests()).isEqualTo(signIns);

      // Would time out waiting for a connection if the queued sign-ins held the whole pool.
      mockMvc.perform(get("/api/auth/csrf")).andExpect(status().isOk());
      assertThat(waiting).noneMatch(Future::isDone);

      finish.countDown();
      for (Future<Integer> signIn : waiting) {
        assertThat(signIn.get(60, TimeUnit.SECONDS)).isEqualTo(401);
      }
    } finally {
      finish.countDown();
      executor.shutdownNow();
    }
  }

  private int signIn(MvcResult csrf) throws Exception {
    CsrfResponse token =
        json.readValue(csrf.getResponse().getContentAsString(), CsrfResponse.class);
    return mockMvc
        .perform(
            post("/api/auth/login")
                .cookie(csrf.getResponse().getCookie("SESSION"))
                .header(token.headerName(), token.token())
                .with(
                    request -> {
                      // Its own address: these failures don't count towards another test's limit.
                      request.setRemoteAddr("198.51.100.177");
                      return request;
                    })
                .contentType(APPLICATION_JSON)
                .content(
                    json.writeValueAsString(
                        Map.of(
                            "email",
                            "nobody-" + UUID.randomUUID() + "@example.com",
                            "password",
                            "Pw-" + UUID.randomUUID()))))
        .andReturn()
        .getResponse()
        .getStatus();
  }
}
