package com.dirtyduty.app.analytics;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.dirtyduty.app.notification.WebPushClient;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/** Help votes over HTTP. The same settings as InsightsAndBeaconHttpTest, to share its context. */
@SpringBootTest(
    properties = {
      "app.frontend.origins=http://localhost:3000",
      "app.insights.admin-emails= C2-Admin@Example.test , c2-admin-unverified@example.test"
    })
@AutoConfigureMockMvc
class HelpVotesHttpTest {
  private static final String ORIGIN = "http://localhost:3000";
  private static final String BROWSER =
      "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Mobile/15E148";

  @Autowired private MockMvc mockMvc;
  @Autowired private HelpVotes votes;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private JsonMapper jsonMapper;
  @MockitoBean private WebPushClient webPushClient;
  private int address;

  @BeforeEach
  @AfterEach
  void empty() {
    jdbc.update("DELETE FROM help_votes");
  }

  @Test
  void votesAreAddedUpPerAnswerWithoutASession() throws Exception {
    vote("swap-a-turn", "YES").andExpect(cookie().doesNotExist("SESSION"));
    vote("swap-a-turn", "YES");
    vote("swap-a-turn", "NO");
    vote("swap-a-turn", "UNCLEAR");
    vote("add-a-chore", "NO");
    vote("add-a-chore", "WRONG");
    vote("add-a-chore", "NO");
    vote("add-a-chore", "NOT_IT");

    // Older than the window: no longer in the summary.
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    jdbc.update("INSERT INTO help_votes VALUES (?, 'swap-a-turn', 'NO', 9)", today.minusDays(90));

    assertThat(votes.summary())
        .containsExactly(
            new HelpVotes.Answer("add-a-chore", 0, 2, 0, 1, 1),
            new HelpVotes.Answer("swap-a-turn", 2, 1, 1, 0, 0));
  }

  @Test
  void anythingElseIs204AndCountsNothing() throws Exception {
    vote("swap-a-turn", "MAYBE");
    vote("swap-a-turn", "yes");
    vote("Swap a turn", "YES");
    vote("", "YES");
    vote("a".repeat(61), "YES");
    vote("a".repeat(400), "YES");
    send(ORIGIN, BROWSER, "{not json").andExpect(status().isNoContent());
    send(ORIGIN, BROWSER, "{\"answer\":1,\"vote\":[]}").andExpect(status().isNoContent());
    String valid = body("swap-a-turn", "YES");
    send(ORIGIN, "Mozilla/5.0 (compatible; Googlebot/2.1)", valid)
        .andExpect(status().isNoContent());
    // CORS turns another site away; without an Origin the controller drops it.
    send("https://evil.example", BROWSER, valid).andExpect(status().isForbidden());
    send(null, BROWSER, valid).andExpect(status().isNoContent());

    assertThat(rows()).isZero();
  }

  @Test
  void aDayTakesFiveHundredDifferentRowsButKnownOnesKeepCounting() throws Exception {
    // Every answer with every vote fits: 67 answers x 5 votes when this was set.
    assertThat(HelpVotes.MAX_ROWS_PER_DAY).isEqualTo(500);
    fill(HelpVotes.MAX_ROWS_PER_DAY);

    vote("one-more", "YES");
    vote("invented-1", "YES");

    assertThat(rows()).isEqualTo(HelpVotes.MAX_ROWS_PER_DAY);
    assertThat(count("invented-1")).isEqualTo(2);
  }

  @Test
  void votesAtTheSameMomentAllCountAndStayUnderTheCap() throws Exception {
    together(List.of("swap-a-turn", "swap-a-turn"));
    assertThat(count("swap-a-turn")).isEqualTo(2);

    empty();
    fill(HelpVotes.MAX_ROWS_PER_DAY - 1);
    together(List.of("last-one-a", "last-one-b"));
    assertThat(rows()).isEqualTo(HelpVotes.MAX_ROWS_PER_DAY);
  }

  private void together(List<String> answers) throws Exception {
    CyclicBarrier start = new CyclicBarrier(answers.size());
    try (var executor = Executors.newFixedThreadPool(answers.size())) {
      List<Future<?>> sent =
          answers.stream()
              .<Future<?>>map(
                  answer ->
                      executor.submit(
                          () -> {
                            start.await();
                            votes.add(answer, "YES");
                            return null;
                          }))
              .toList();
      for (Future<?> vote : sent) vote.get();
    }
  }

  private void fill(int rows) {
    LocalDate today = LocalDate.now(ZoneOffset.UTC);
    jdbc.batchUpdate(
        "INSERT INTO help_votes VALUES (?, ?, 'YES', 1)",
        IntStream.range(0, rows).mapToObj(i -> new Object[] {today, "invented-" + i}).toList());
  }

  private long rows() {
    return jdbc.queryForObject("SELECT COUNT(*) FROM help_votes", Long.class);
  }

  private long count(String answer) {
    return jdbc.queryForObject(
        "SELECT SUM(count) FROM help_votes WHERE answer=?", Long.class, answer);
  }

  private ResultActions vote(String answer, String vote) throws Exception {
    return send(ORIGIN, BROWSER, body(answer, vote)).andExpect(status().isNoContent());
  }

  private String body(String answer, String vote) {
    return jsonMapper.writeValueAsString(Map.of("answer", answer, "vote", vote));
  }

  private ResultActions send(String origin, String agent, String content) throws Exception {
    var request =
        post("/api/help-votes")
            .header("User-Agent", agent)
            .contentType(APPLICATION_JSON)
            .content(content)
            .with(
                sent -> {
                  // Each request from its own address, so the per-IP limit stays out of it.
                  sent.setRemoteAddr("10.43." + (++address / 200) + "." + address % 200);
                  return sent;
                });
    return mockMvc.perform(origin == null ? request : request.header("Origin", origin));
  }
}
