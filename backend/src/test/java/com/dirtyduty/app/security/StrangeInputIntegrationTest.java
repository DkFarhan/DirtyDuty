package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.service.AuthService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Values no screen sends are refused clearly (4xx), and names never end up without a letter. */
@SpringBootTest
@AutoConfigureMockMvc
class StrangeInputIntegrationTest {
  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private JdbcTemplate jdbc;
  @MockitoBean private WebPushClient webPushClient;

  private final ObjectMapper json = new ObjectMapper();
  private final String email = "strange-" + UUID.randomUUID() + "@example.com";
  private final String password = "Pw-" + UUID.randomUUID();
  private Cookie session;
  private String csrfHeader;
  private String csrf;
  private UUID userId;
  private String home;

  @BeforeEach
  void signInWithAHome() throws Exception {
    userId = authService.register(new RegisterRequest("Somebody", email, password)).userId();
    readCsrf();
    MockHttpServletResponse signedIn =
        send(
            "POST",
            "/api/auth/login",
            json.writeValueAsString(Map.of("email", email, "password", password)));
    session = signedIn.getCookie("SESSION");
    readCsrf();
    home =
        "/api/households/"
            + body(send("POST", "/api/households", "{\"name\":\"Home\",\"timezone\":\"UTC\"}"))
                .get("id")
                .asText();
  }

  @AfterEach
  void clearData() {
    UUID householdId = UUID.fromString(home.substring(home.lastIndexOf('/') + 1));
    jdbc.update(
        "DELETE FROM notifications WHERE event_id IN"
            + " (SELECT id FROM notification_events WHERE household_id=?)",
        householdId);
    for (String table :
        List.of(
            "notification_events",
            "activity_events",
            "board_lists",
            "board_list_item_names",
            "chore_assignment_assignees",
            "progress_events",
            "weekly_results",
            "member_progress",
            "household_weeks",
            "household_progress",
            "chore_assignments",
            "chore_schedules",
            "chores",
            "chore_categories",
            "household_memberships")) {
      jdbc.update("DELETE FROM " + table + " WHERE household_id=?", householdId);
    }
    jdbc.update("DELETE FROM households WHERE id=?", householdId);
  }

  @Test
  void aDateNobodyMeansIsRefused() throws Exception {
    String today = LocalDate.now(ZoneOffset.UTC).toString();
    MockHttpServletResponse created = send("POST", home + "/chores", chore("\"" + today + "\""));
    assertThat(created.getStatus()).isEqualTo(201);
    String turn =
        jdbc.queryForObject(
            "SELECT id::text FROM chore_assignments WHERE chore_id=?::uuid ORDER BY due_at LIMIT 1",
            String.class,
            body(created).get("id").asText());
    for (String date :
        List.of("+999999999-12-31", "+294277-01-01", "-0001-01-01", "0027-01-01", "1899-12-31")) {
      assertThat(send("POST", home + "/chores", chore("\"" + date + "\"")).getStatus())
          .as(date)
          .isEqualTo(400);
      assertThat(
              send("POST", home + "/assignments/" + turn + "/move", "{\"date\":\"" + date + "\"}")
                  .getStatus())
          .as(date)
          .isEqualTo(400);
      for (String end : List.of("from", "to")) {
        assertThat(
                mockMvc
                    .perform(get(home + "/activity").queryParam(end, date).cookie(session))
                    .andReturn()
                    .getResponse()
                    .getStatus())
            .as(end + " " + date)
            .isEqualTo(400);
      }
    }
  }

  @Test
  void aPlaceInTheNotificationsThatCannotBeIsRefused() throws Exception {
    String place = "+1000000000-12-31T23:59:59.999999999Z_" + UUID.randomUUID();
    assertThat(
            mockMvc
                .perform(get("/api/notifications/page").queryParam("cursor", place).cookie(session))
                .andReturn()
                .getResponse()
                .getStatus())
        .isEqualTo(400);
    assertThat(
            send("PATCH", "/api/notifications/read-up-to", "{\"upTo\":\"" + place + "_1:1:\"}")
                .getStatus())
        .isEqualTo(400);
  }

  @Test
  void anEmptyPlaceInAListIsRefused() throws Exception {
    assertThat(send("POST", home + "/chores/batch", "{\"chores\":[null]}").getStatus())
        .isEqualTo(400);
    assertThat(
            send(
                    "POST",
                    home + "/board/posts",
                    "{\"type\":\"PROBLEM\",\"title\":\"Leak\",\"notifyMode\":\"PICKED\","
                        + "\"recipientUserIds\":[null]}")
                .getStatus())
        .isEqualTo(400);
  }

  @Test
  void anEmptyPlaceIsRefusedInAPostWithoutAnAuthorToo() throws Exception {
    String post =
        body(send(
                "POST",
                home + "/board/posts",
                "{\"type\":\"PROBLEM\",\"title\":\"Leak\",\"notifyMode\":\"NONE\"}"))
            .get("id")
            .asText();
    jdbc.update("UPDATE board_posts SET author_user_id=NULL WHERE id=?::uuid", post);
    String edit =
        "{\"type\":\"PROBLEM\",\"title\":\"Leak\",\"notifyMode\":\"PICKED\","
            + "\"recipientUserIds\":[%s\""
            + userId
            + "\"]}";
    String path = home + "/board/posts/" + post;
    assertThat(send("PUT", path, edit.formatted("null,")).getStatus()).isEqualTo(400);
    assertThat(send("PUT", path, edit.formatted("")).getStatus()).isEqualTo(200);
  }

  @Test
  void anActivityDateTooFarAheadIsRefusedByItself() throws Exception {
    for (String end : List.of("from", "to")) {
      assertThat(
              mockMvc
                  .perform(get(home + "/activity").queryParam(end, "2201-01-01").cookie(session))
                  .andReturn()
                  .getResponse()
                  .getStatus())
          .as(end)
          .isEqualTo(400);
    }
  }

  @Test
  void aRefusalKeepsItsStatusWhateverFormatIsAskedFor() throws Exception {
    assertThat(
            mockMvc
                .perform(
                    get("/api/households/" + UUID.randomUUID() + "/dashboard")
                        .header("Accept", "text/csv")
                        .cookie(session))
                .andReturn()
                .getResponse()
                .getStatus())
        .isIn(403, 404);
  }

  @Test
  void aChoreWithStepsButNoScheduleIsSaved() throws Exception {
    MockHttpServletResponse saved =
        send(
            "POST",
            home + "/chores",
            "{\"title\":\"Sweep\",\"difficulty\":1,\"steps\":[{\"text\":\"Hall\"}]}");
    assertThat(saved.getStatus()).isEqualTo(201);
    assertThat(body(saved).get("steps").get(0).get("text").asText()).isEqualTo("Hall");
  }

  @Test
  void anAnswerInAnotherFormatIsNotAvailable() throws Exception {
    for (String accept : List.of("text/csv", ";;;")) {
      MockHttpServletResponse response =
          mockMvc
              .perform(get("/api/households").header("Accept", accept).cookie(session))
              .andReturn()
              .getResponse();
      assertThat(response.getStatus()).as(accept).isEqualTo(406);
    }
  }

  @Test
  void aPasswordThatIsNotTextIsWrongOrRefused() throws Exception {
    String half = "half an emoji \\ud800";
    assertThat(
            send(
                    "POST",
                    "/api/auth/login",
                    "{\"email\":\"" + email + "\",\"password\":\"" + half + "\"}")
                .getStatus())
        .isEqualTo(401);
    assertThat(
            send(
                    "POST",
                    "/api/auth/change-password",
                    "{\"currentPassword\":\"" + password + "\",\"newPassword\":\"" + half + "\"}")
                .getStatus())
        .isEqualTo(400);
  }

  @Test
  void aNameNeedsSomethingToSee() throws Exception {
    String nothing = "\\u200b\\u200b\\u200b";
    Map<String, String> bodies =
        Map.of(
            "PUT /api/profile",
            "{\"displayName\":\"" + nothing + "\"}",
            "POST /api/households",
            "{\"name\":\"" + nothing + "\",\"timezone\":\"UTC\"}",
            "PUT " + home + "/settings",
            "{\"name\":\"" + nothing + "\",\"timezone\":\"UTC\"}",
            "POST " + home + "/board/lists",
            "{\"name\":\"" + nothing + "\"}",
            "POST " + home + "/board/posts",
            "{\"title\":\"" + nothing + "\",\"notifyMode\":\"NONE\"}",
            "POST " + home + "/chore-categories",
            "{\"name\":\"" + nothing + "\",\"iconKey\":\"plants\"}",
            "POST " + home + "/chores",
            chore("\"2030-01-01\"").replace("Sweep", nothing));
    for (Map.Entry<String, String> call : bodies.entrySet()) {
      String[] parts = call.getKey().split(" ");
      assertThat(send(parts[0], parts[1], call.getValue()).getStatus())
          .as(call.getKey())
          .isEqualTo(400);
    }
    MockHttpServletResponse list =
        send("POST", home + "/board/lists", "{\"name\":\"\\u202ePar\\u0000ty 🎉\"}");
    assertThat(list.getStatus()).isEqualTo(201);
    assertThat(
            jdbc.queryForObject(
                "SELECT name FROM board_lists WHERE id=?::uuid",
                String.class,
                body(list).get("id").asText()))
        .isEqualTo("Party 🎉");
  }

  private String chore(String startsOn) {
    return "{\"title\":\"Sweep\",\"difficulty\":1,\"schedule\":{\"recurrenceRule\":\"FREQ=ONCE\","
        + "\"timezone\":\"UTC\",\"startsOn\":"
        + startsOn
        + ",\"dueTime\":\"23:59\",\"assignmentStrategy\":\"FIXED\",\"fixedAssigneeUserId\":\""
        + userId
        + "\"}}";
  }

  private void readCsrf() throws Exception {
    var ask = get("/api/auth/csrf");
    MockHttpServletResponse response =
        mockMvc.perform(session == null ? ask : ask.cookie(session)).andReturn().getResponse();
    if (session == null) session = response.getCookie("SESSION");
    csrf = body(response).get("token").asText();
    csrfHeader = body(response).get("headerName").asText();
  }

  private MockHttpServletResponse send(String method, String path, String content)
      throws Exception {
    return mockMvc
        .perform(
            request(HttpMethod.valueOf(method), path)
                .cookie(session)
                .header(csrfHeader, csrf)
                .contentType(APPLICATION_JSON)
                .content(content))
        .andReturn()
        .getResponse();
  }

  private JsonNode body(MockHttpServletResponse response) throws Exception {
    return json.readTree(response.getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
  }
}
