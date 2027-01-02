package com.dirtyduty.app.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.http.MediaType.APPLICATION_JSON;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;

import com.dirtyduty.app.dto.auth.RegisterRequest;
import com.dirtyduty.app.notification.PushEndpointPolicy;
import com.dirtyduty.app.notification.WebPushClient;
import com.dirtyduty.app.service.AuthService;
import com.dirtyduty.app.service.PasswordResetService;
import com.dirtyduty.app.service.SignedOutDevices;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.net.InetAddress;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.http.HttpMethod;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.convention.TestBean;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

/** A device that is signed out gets no more pushes; one that is signed in keeps its own. */
@SpringBootTest(
    properties = {
      "app.auth.password-reset.enabled=true",
      "app.base-url=https://dirtyduty.test",
      "spring.mail.host=localhost",
      "spring.mail.username=test-user",
      "spring.mail.password=${random.uuid}",
      "MAIL_FROM_ADDRESS=verify@dirtyduty.test",
      "app.notifications.scheduler-initial-delay=3600000",
      "app.notifications.scheduler-delay=3600000"
    })
@AutoConfigureMockMvc
@DirtiesContext
class SignedOutDevicesIntegrationTest {
  @Autowired private MockMvc mockMvc;
  @Autowired private AuthService authService;
  @Autowired private PasswordResetService passwordReset;
  @Autowired private SignedOutDevices devices;
  @Autowired private JdbcTemplate jdbc;
  @Autowired private PlatformTransactionManager transactionManager;
  @TestBean private Clock clock;
  @MockitoBean private WebPushClient webPushClient;
  @MockitoBean private PushEndpointPolicy.Resolver resolver;

  /** The limits count by the day and by the quarter of an hour: each test starts at noon. */
  static Clock clock() {
    return new WriteRateLimitsTest.TestClock();
  }

  private final ObjectMapper json = new ObjectMapper();
  private final String email = "devices-" + UUID.randomUUID() + "@example.com";
  private final String password = "Pw-" + UUID.randomUUID();
  private final long noon =
      LocalDate.now(ZoneOffset.UTC).atTime(12, 0).toInstant(ZoneOffset.UTC).toEpochMilli();
  private UUID userId;

  private final class Device {
    final String endpoint = "https://fcm.googleapis.com/fcm/send/" + UUID.randomUUID();
    final String key = random(65);
    final String secret = random(16);
    Cookie session;
    String csrf;
    String csrfHeader;

    void signIn(String password) throws Exception {
      session = null;
      readCsrf();
      MockHttpServletResponse response =
          send(
              "POST",
              "/api/auth/login",
              json.writeValueAsString(Map.of("email", email, "password", password)));
      assertThat(response.getStatus()).isEqualTo(200);
      session = response.getCookie("SESSION");
      readCsrf();
    }

    String sessionId() {
      return new String(Base64.getDecoder().decode(session.getValue()));
    }

    void readCsrf() throws Exception {
      var ask = get("/api/auth/csrf");
      MockHttpServletResponse response =
          mockMvc.perform(session == null ? ask : ask.cookie(session)).andReturn().getResponse();
      if (session == null) session = response.getCookie("SESSION");
      JsonNode answer = json.readTree(response.getContentAsString());
      csrf = answer.get("token").asText();
      csrfHeader = answer.get("headerName").asText();
    }

    MockHttpServletResponse send(String method, String path, String body) throws Exception {
      var request =
          request(HttpMethod.valueOf(method), path).cookie(session).header(csrfHeader, csrf);
      if (body != null) request = request.contentType(APPLICATION_JSON).content(body);
      return mockMvc.perform(request).andReturn().getResponse();
    }

    private String subscription() throws Exception {
      return json.writeValueAsString(
          Map.of("endpoint", endpoint, "publicKey", key, "authSecret", secret));
    }

    void turnPushesOn() throws Exception {
      assertThat(send("PUT", "/api/notifications/push-subscriptions", subscription()).getStatus())
          .isEqualTo(204);
      assertThat(confirm()).isEqualTo("CONFIRMED");
    }

    /** What the app does by itself when it opens: the answer's status, or the refusal's. */
    String confirm() throws Exception {
      MockHttpServletResponse response =
          send("POST", "/api/notifications/push-subscriptions/confirm", subscription());
      return response.getStatus() == 200
          ? json.readTree(response.getContentAsString()).get("status").asText()
          : String.valueOf(response.getStatus());
    }

    boolean getsPushes() {
      return Boolean.TRUE.equals(
          jdbc.queryForObject(
              "SELECT active FROM push_subscriptions WHERE endpoint=?", Boolean.class, endpoint));
    }
  }

  private final Device phone = new Device();
  private final Device laptop = new Device();

  @BeforeEach
  void twoDevicesWithPushes() throws Exception {
    at(0);
    when(resolver.resolve(anyString()))
        .thenReturn(new InetAddress[] {InetAddress.getByAddress(new byte[] {8, 8, 8, 8})});
    userId = authService.register(new RegisterRequest("Somebody", email, password)).userId();
    phone.signIn(password);
    phone.turnPushesOn();
    laptop.signIn(password);
    laptop.turnPushesOn();
  }

  @Test
  void signingOutTheOtherDevicesStopsTheirPushes() throws Exception {
    assertThat(laptop.send("POST", "/api/auth/sign-out-others", null).getStatus()).isEqualTo(204);

    assertThat(laptop.confirm()).isEqualTo("CONFIRMED");
    assertThat(laptop.getsPushes()).isTrue();
    assertThat(phone.confirm()).isIn("401", "403");
    assertThat(phone.getsPushes()).isFalse();

    // Back again once it signs in, without turning anything on.
    phone.signIn(password);
    assertThat(phone.confirm()).isEqualTo("CONFIRMED");
    assertThat(phone.getsPushes()).isTrue();
  }

  @Test
  void aNewPasswordStopsThePushesUntilADeviceSignsInWithIt() throws Exception {
    String next = "Pw-" + UUID.randomUUID();
    assertThat(
            laptop
                .send(
                    "POST",
                    "/api/auth/change-password",
                    json.writeValueAsString(
                        Map.of("currentPassword", password, "newPassword", next)))
                .getStatus())
        .isEqualTo(204);
    assertThat(phone.getsPushes()).isFalse();
    assertThat(laptop.getsPushes()).isFalse();

    laptop.signIn(next);
    assertThat(laptop.confirm()).isEqualTo("CONFIRMED");
    assertThat(laptop.getsPushes()).isTrue();
    assertThat(phone.getsPushes()).isFalse();
  }

  @Test
  void aPasswordResetStopsThePushes() throws Exception {
    String token = random(32);
    jdbc.update(
        """
        INSERT INTO password_reset_token(user_id, token_hash, created_at, expires_at)
        VALUES (?, encode(sha256(?::bytea), 'hex'), NOW(), NOW() + INTERVAL '30 minutes')
        """,
        userId,
        token);
    assertThat(passwordReset.confirm(token, "Pw-" + UUID.randomUUID(), "198.51.100.20")).isTrue();
    assertThat(phone.getsPushes()).isFalse();
    assertThat(laptop.getsPushes()).isFalse();
  }

  @Test
  void turningPushesOnNeedsASessionThatIsStillSignedIn() throws Exception {
    String phoneSession = phone.sessionId();
    TransactionTemplate transaction = new TransactionTemplate(transactionManager);
    transaction.executeWithoutResult(status -> devices.requireStillSignedIn(userId, phoneSession));

    assertThat(laptop.send("POST", "/api/auth/sign-out-others", null).getStatus()).isEqualTo(204);

    assertThatThrownBy(
            () ->
                transaction.executeWithoutResult(
                    status -> devices.requireStillSignedIn(userId, phoneSession)))
        .isInstanceOf(ResponseStatusException.class);
    transaction.executeWithoutResult(
        status -> devices.requireStillSignedIn(userId, laptop.sessionId()));
  }

  @Test
  void tenResetLinksADayForAnAccountFromAnAddress() {
    for (int i = 0; i < 12; i++) {
      // The short limits start over every fifteen minutes.
      at(15 * i);
      passwordReset.request(email, "198.51.100.21");
    }
    assertThat(links()).isEqualTo(10);
    // Counted for each address.
    passwordReset.request(email, "198.51.100.22");
    assertThat(links()).isEqualTo(11);
  }

  @Test
  void onlyLinksThatWereSentCountForTheDay() {
    for (int i = 0; i < 12; i++) passwordReset.request(email, "198.51.100.23");
    assertThat(links()).isEqualTo(3);
    at(15);
    passwordReset.request(email, "198.51.100.23");
    assertThat(links()).isEqualTo(4);
  }

  private void at(int minutesAfterNoon) {
    ((WriteRateLimitsTest.TestClock) clock).millis = noon + minutesAfterNoon * 60_000L;
  }

  private int links() {
    return jdbc.queryForObject(
        "SELECT COUNT(*) FROM password_reset_token WHERE user_id=?", Integer.class, userId);
  }

  private static String random(int length) {
    byte[] bytes = new byte[length];
    new SecureRandom().nextBytes(bytes);
    return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
  }
}
