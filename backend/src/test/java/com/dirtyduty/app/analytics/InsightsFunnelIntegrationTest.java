package com.dirtyduty.app.analytics;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.notification.WebPushClient;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * The funnel's arithmetic on a seeded cohort. Seeded in 2099, so nothing other tests write today
 * falls in the window.
 */
@SpringBootTest
class InsightsFunnelIntegrationTest {
  private static final Instant NOW = Instant.parse("2099-06-30T00:00:00Z");
  private static final OffsetDateTime T =
      OffsetDateTime.of(2099, 6, 20, 8, 0, 0, 0, ZoneOffset.UTC);
  private static final long HOUR = 3600;

  @Autowired private InsightsService insights;
  @Autowired private JdbcTemplate jdbc;
  @MockitoBean private WebPushClient webPushClient;

  private UUID u1;

  @BeforeEach
  void seed() {
    jdbc.update("DELETE FROM product_events WHERE occurred_at >= '2099-01-01'");
    // u1: email, every step. u2: email, joined. u3: Google, joined, no completion.
    // u4: Google, before the window. u5: email, nothing after sign-up.
    u1 = user();
    UUID u2 = user();
    UUID u3 = user();
    UUID u4 = user();
    UUID u5 = user();
    signUp(u1, "EMAIL", T);
    step(u1, "email_verified", T.plusHours(1));
    household(u1, "CREATED", T.plusHours(2));
    step(u1, "first_chore_setup", T.plusHours(3));
    step(u1, "first_completion", T.plusHours(5));
    step(u1, "has_housemate", T.plusDays(1));
    step(u1, "returned_week", T.plusDays(7));

    signUp(u2, "EMAIL", T);
    step(u2, "email_verified", T.plusHours(3));
    household(u2, "JOINED", T.plusHours(4));

    signUp(u3, "GOOGLE", T);
    step(u3, "email_verified", T);
    household(u3, "JOINED", T.plusHours(1));
    step(u3, "first_chore_setup", T.plusHours(1));
    step(u3, "has_housemate", T.plusHours(1));

    signUp(u4, "GOOGLE", T.minusDays(40));
    signUp(u5, "EMAIL", T);

    // Before sign-up: a1 visits, starts, signs up as u1; a2 only visits; a3 first came earlier.
    UUID a1 = UUID.randomUUID();
    UUID a2 = UUID.randomUUID();
    UUID a3 = UUID.randomUUID();
    anon("visit", a1, T.minusHours(1));
    anon("auth_start", a1, T.minusMinutes(30));
    jdbc.update(
        "INSERT INTO product_events (name, occurred_at, user_id, anon_id) VALUES ('link_user', ?, ?, ?)",
        T,
        u1,
        a1);
    anon("visit", a2, T.minusHours(2));
    anon("visit", a3, T.minusDays(45));
    anon("visit", a3, T.minusHours(3));
  }

  @Test
  void countsSharesAndMediansForTheWholeCohort() {
    InsightsService.Funnel funnel = insights.funnel(30, "ALL", "ALL", NOW);

    assertThat(funnel.beforeSignUp())
        .extracting(InsightsService.Step::count)
        .containsExactly(2L, 1L);
    assertThat(funnel.beforeSignUp().get(1).pctOfPrevious()).isEqualTo(0.5);
    assertThat(funnel.beforeSignUp().get(1).medianSecondsFromPrevious()).isEqualTo(HOUR / 2);
    assertThat(funnel.visitorsWhoSignedUp()).isEqualTo(1);

    assertThat(funnel.steps())
        .extracting(InsightsService.Step::key)
        .containsExactlyElementsOf(InsightsService.STEP_KEYS);
    assertThat(funnel.steps())
        .extracting(InsightsService.Step::count)
        .containsExactly(4L, 3L, 3L, 2L, 1L, 2L, 1L);
    assertThat(funnel.steps())
        .extracting(InsightsService.Step::medianSecondsFromPrevious)
        .containsExactly(null, HOUR, HOUR, HOUR / 2, 2 * HOUR, 19 * HOUR, 6 * 24 * HOUR);

    InsightsService.Step verified = funnel.steps().get(1);
    assertThat(verified.pctOfPrevious()).isEqualTo(0.75);
    assertThat(verified.pctOfAccount()).isEqualTo(0.75);
    assertThat(verified.pctOfVisited()).isEqualTo(1.5);
    assertThat(funnel.steps().getFirst().pctOfPrevious()).isNull();

    assertThat(funnel.daily()).hasSize(31);
    assertThat(funnel.daily())
        .filteredOn(day -> day.day().equals(LocalDate.of(2099, 6, 20)))
        .singleElement()
        .satisfies(day -> assertThat(day.signUps()).isEqualTo(4));
  }

  @Test
  void methodAndPathFiltersNarrowTheCohort() {
    assertThat(insights.funnel(30, "GOOGLE", "ALL", NOW).steps())
        .extracting(InsightsService.Step::count)
        .containsExactly(1L, 1L, 1L, 1L, 0L, 1L, 0L);
    assertThat(insights.funnel(30, "ALL", "JOINED", NOW).steps())
        .extracting(InsightsService.Step::count)
        .containsExactly(2L, 2L, 2L, 1L, 0L, 1L, 0L);
    assertThat(insights.funnel(30, "GOOGLE", "JOINED", NOW).steps().getFirst().count())
        .isEqualTo(1);
    assertThat(insights.funnel(30, "EMAIL", "CREATED", NOW).steps().getFirst().count())
        .isEqualTo(1);
    // 90 days reaches u4's earlier sign-up.
    assertThat(insights.funnel(90, "GOOGLE", "ALL", NOW).steps().getFirst().count()).isEqualTo(2);
  }

  @Test
  void anEmptyWindowHasZerosAndNoShares() {
    InsightsService.Funnel funnel =
        insights.funnel(7, "ALL", "ALL", Instant.parse("2099-01-20T00:00:00Z"));
    assertThat(funnel.steps()).allSatisfy(step -> assertThat(step.count()).isZero());
    assertThat(funnel.steps().get(1).pctOfPrevious()).isNull();
    assertThat(funnel.beforeSignUp().getFirst().count()).isZero();
  }

  private UUID user() {
    UUID id = UUID.randomUUID();
    jdbc.update(
        "INSERT INTO users (id, email, display_name, created_at) VALUES (?, ?, 'C2 Seed', ?)",
        id,
        "c2-seed-" + id + "@example.test",
        T.minusDays(60));
    return id;
  }

  private void signUp(UUID user, String method, OffsetDateTime at) {
    jdbc.update(
        "INSERT INTO product_events (name, occurred_at, user_id, props)"
            + " VALUES ('account_created', ?, ?, jsonb_build_object('method', ?::text))",
        at,
        user,
        method);
  }

  private void household(UUID user, String path, OffsetDateTime at) {
    jdbc.update(
        "INSERT INTO product_events (name, occurred_at, user_id, props)"
            + " VALUES ('first_household', ?, ?, jsonb_build_object('path', ?::text))",
        at,
        user,
        path);
  }

  private void step(UUID user, String name, OffsetDateTime at) {
    jdbc.update(
        "INSERT INTO product_events (name, occurred_at, user_id) VALUES (?, ?, ?)", name, at, user);
  }

  private void anon(String name, UUID anonId, OffsetDateTime at) {
    jdbc.update(
        "INSERT INTO product_events (name, occurred_at, anon_id) VALUES (?, ?, ?)",
        name,
        at,
        anonId);
  }
}
