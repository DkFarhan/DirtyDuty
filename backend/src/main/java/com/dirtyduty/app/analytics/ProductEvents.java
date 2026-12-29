package com.dirtyduty.app.analytics;

import com.dirtyduty.app.config.AfterRelease;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes first-party product events (C2) for the owner-only Insights funnel.
 *
 * <p>Step events are written after the action's transaction commits, each in a short transaction of
 * its own: a rolled-back action never logs an event, and a failed write is logged (by event name
 * only) and never reaches the action. Every insert is {@code ON CONFLICT DO NOTHING} against the
 * once-per-person unique index, so retries and races count a step once. Facts are read from the
 * committed tables, so when two requests race, the later one to commit sees both.
 *
 * <p>Each insert takes {@code FOR SHARE} on the person's users row and requires an ACTIVE account.
 * Account deletion holds that row {@code FOR NO KEY UPDATE} while it clears the person's events, so
 * an insert either lands before (and is cleared) or waits and then finds the account deleted. An
 * event with a household first takes {@code FOR KEY SHARE} on the household, in its own statement:
 * the app locks households before users (deletion, leaving, removal), and the insert's foreign-key
 * check would otherwise take the household after the users rows and close a cycle.
 *
 * <p>Once-per-person steps are only recorded while the account is younger than the 180-day raw
 * retention: a purged step can't be recorded a second time, and older accounts are outside every
 * Insights window anyway.
 */
@Service
public class ProductEvents {
  private static final Logger log = LoggerFactory.getLogger(ProductEvents.class);

  public static final Duration RETENTION = Duration.ofDays(180);
  static final int RETURN_AFTER_DAYS = 7;

  public static final String METHOD_EMAIL = "EMAIL";
  public static final String METHOD_GOOGLE = "GOOGLE";

  private final JdbcTemplate jdbc;
  private final TransactionTemplate newTransaction;
  private final JsonMapper jsonMapper;
  private final Clock clock;

  public ProductEvents(
      JdbcTemplate jdbc,
      PlatformTransactionManager transactionManager,
      JsonMapper jsonMapper,
      Clock clock) {
    this.jdbc = jdbc;
    this.jsonMapper = jsonMapper;
    this.clock = clock;
    this.newTransaction = new TransactionTemplate(transactionManager);
    this.newTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
  }

  /** account_created (and, for Google, email_verified: Google accounts arrive verified). */
  public void accountCreated(UUID userId, String method) {
    String checked = METHOD_GOOGLE.equals(method) ? METHOD_GOOGLE : METHOD_EMAIL;
    afterCommit(
        "account_created",
        () -> {
          jdbc.update(
              """
              INSERT INTO product_events (name, occurred_at, user_id, props)
              SELECT 'account_created', u.created_at, u.id, jsonb_build_object('method', ?::text)
              FROM users u
              WHERE u.id = ? AND u.account_status = 'ACTIVE' AND u.created_at > ?
              FOR SHARE OF u
              ON CONFLICT DO NOTHING
              """,
              checked,
              userId,
              horizon());
          if (METHOD_GOOGLE.equals(checked)) insertEmailVerified(userId);
        });
  }

  /** email_verified, at the stored verification time. */
  public void emailVerified(UUID userId) {
    afterCommit("email_verified", () -> insertEmailVerified(userId));
  }

  private void insertEmailVerified(UUID userId) {
    jdbc.update(
        """
        INSERT INTO product_events (name, occurred_at, user_id)
        SELECT 'email_verified', u.email_verified_at, u.id
        FROM users u
        WHERE u.id = ? AND u.account_status = 'ACTIVE' AND u.email_verified_at IS NOT NULL
          AND u.created_at > ?
        FOR SHARE OF u
        ON CONFLICT DO NOTHING
        """,
        userId,
        horizon());
  }

  /**
   * The person is in a household (created or joined): first_household, first_chore_setup if the
   * household already has an active chore, and has_housemate for everyone in it once it has two.
   */
  public void joinedHousehold(UUID userId, UUID householdId, boolean created) {
    String path = created ? "CREATED" : "JOINED";
    afterCommit(
        "first_household",
        () -> {
          if (!lockHousehold(householdId)) return;
          OffsetDateTime cutoff = horizon();
          jdbc.update(
              """
              INSERT INTO product_events (name, occurred_at, user_id, household_id, props)
              SELECT 'first_household', m.joined_at, u.id, m.household_id,
                     jsonb_build_object('path', ?::text)
              FROM household_memberships m
              JOIN users u ON u.id = m.user_id
              WHERE m.household_id = ? AND m.user_id = ? AND m.status = 'ACTIVE'
                AND u.account_status = 'ACTIVE' AND u.created_at > ?
              FOR SHARE OF u
              ON CONFLICT DO NOTHING
              """,
              path,
              householdId,
              userId,
              cutoff);
          insertChoreSetup(householdId, userId, cutoff);
          insertHousemates(householdId, cutoff);
        });
  }

  /** A chore was created or turned back on: everyone in the household has a chore set up. */
  public void choreActive(UUID householdId) {
    afterCommit(
        "first_chore_setup",
        () -> {
          if (lockHousehold(householdId)) insertChoreSetup(householdId, null, horizon());
        });
  }

  /**
   * Households before users, as everywhere else: waits behind a household lock (a leave, a removal,
   * an account deletion) while holding nothing. False when the household is gone.
   */
  private boolean lockHousehold(UUID householdId) {
    return !jdbc.queryForList(
            "SELECT id FROM households WHERE id = ? FOR KEY SHARE", UUID.class, householdId)
        .isEmpty();
  }

  /** first_chore_setup for the household's active members (or one of them) if it has a chore. */
  private void insertChoreSetup(UUID householdId, UUID onlyUserId, OffsetDateTime cutoff) {
    jdbc.update(
        """
        INSERT INTO product_events (name, occurred_at, user_id, household_id)
        SELECT 'first_chore_setup', ?, u.id, m.household_id
        FROM household_memberships m
        JOIN users u ON u.id = m.user_id
        WHERE m.household_id = ? AND m.status = 'ACTIVE' AND (?::uuid IS NULL OR m.user_id = ?)
          AND u.account_status = 'ACTIVE' AND u.created_at > ?
          AND EXISTS (
              SELECT 1 FROM chores c
              WHERE c.household_id = m.household_id AND c.is_active AND c.archived_at IS NULL)
        ORDER BY u.id
        FOR SHARE OF u
        ON CONFLICT DO NOTHING
        """,
        now(),
        householdId,
        onlyUserId,
        onlyUserId,
        cutoff);
  }

  private void insertHousemates(UUID householdId, OffsetDateTime cutoff) {
    jdbc.update(
        """
        INSERT INTO product_events (name, occurred_at, user_id, household_id)
        SELECT 'has_housemate', ?, u.id, m.household_id
        FROM household_memberships m
        JOIN users u ON u.id = m.user_id
        WHERE m.household_id = ? AND m.status = 'ACTIVE'
          AND u.account_status = 'ACTIVE' AND u.created_at > ?
          AND (SELECT COUNT(*) FROM household_memberships o
               WHERE o.household_id = m.household_id AND o.status = 'ACTIVE') >= 2
        ORDER BY u.id
        FOR SHARE OF u
        ON CONFLICT DO NOTHING
        """,
        now(),
        householdId,
        cutoff);
  }

  /**
   * first_completion, from a committed completion row (its completer and time). Two completions'
   * callbacks can commit in either order, so the earlier completion time wins.
   */
  public void completed(UUID completionId) {
    afterCommit(
        "first_completion",
        () -> {
          List<UUID> household =
              jdbc.queryForList(
                  "SELECT household_id FROM chore_completions WHERE id = ?",
                  UUID.class,
                  completionId);
          if (household.isEmpty() || !lockHousehold(household.getFirst())) return;
          jdbc.update(
              """
              INSERT INTO product_events (name, occurred_at, user_id, household_id)
              SELECT 'first_completion', c.completed_at, u.id, c.household_id
              FROM chore_completions c
              JOIN users u ON u.id = c.completed_by_user_id
              WHERE c.id = ? AND u.account_status = 'ACTIVE' AND u.created_at > ?
              FOR SHARE OF u
              ON CONFLICT (user_id, name)
                WHERE name IN ('account_created', 'email_verified', 'first_household',
                               'first_chore_setup', 'first_completion', 'has_housemate',
                               'returned_week')
              DO UPDATE SET occurred_at = EXCLUDED.occurred_at,
                            household_id = EXCLUDED.household_id
              WHERE product_events.occurred_at > EXCLUDED.occurred_at
              """,
              completionId,
              horizon());
        });
  }

  /**
   * An authenticated app load: app_active (once per UTC day), and returned_week once the person's
   * local day (household time zone, else UTC) is 7 or more days after sign-up. Returns when the
   * caller next needs to call again today (see {@link ActiveDay}), or null if it failed.
   */
  public ActiveDay active(UUID userId) {
    try {
      return newTransaction.execute(status -> recordActive(userId));
    } catch (RuntimeException exception) {
      log.warn("Product event app_active was not recorded: {}", exception.getClass().getName());
      return null;
    }
  }

  private ActiveDay recordActive(UUID userId) {
    OffsetDateTime now = now();
    LocalDate today = now.toLocalDate();
    // The household first, unlocked, then locked before the users row (see the class comment);
    // the membership is checked again under the locks.
    List<UUID> households =
        jdbc.queryForList(
            """
            SELECT household_id FROM household_memberships
            WHERE user_id = ? AND status = 'ACTIVE'
            ORDER BY joined_at, household_id
            LIMIT 1
            """,
            UUID.class,
            userId);
    UUID householdId = households.isEmpty() ? null : households.getFirst();
    if (householdId != null && !lockHousehold(householdId)) householdId = null;
    List<Person> people =
        jdbc.query(
            """
            SELECT u.created_at, h.id AS household_id, h.timezone
            FROM users u
            LEFT JOIN household_memberships m
              ON m.user_id = u.id AND m.household_id = ? AND m.status = 'ACTIVE'
            LEFT JOIN households h ON h.id = m.household_id
            WHERE u.id = ? AND u.account_status = 'ACTIVE'
            FOR SHARE OF u
            """,
            (rs, row) ->
                new Person(
                    rs.getObject("created_at", OffsetDateTime.class),
                    rs.getObject("household_id", UUID.class),
                    rs.getString("timezone")),
            householdId,
            userId);
    if (people.isEmpty()) return new ActiveDay(today, true, null);
    Person person = people.getFirst();
    jdbc.update(
        """
        INSERT INTO product_events (name, occurred_at, user_id, household_id)
        VALUES ('app_active', ?, ?, ?)
        ON CONFLICT DO NOTHING
        """,
        now,
        userId,
        person.householdId());

    if (!person.createdAt().isAfter(horizon())) return new ActiveDay(today, true, null);
    ZoneId zone = zoneOrUtc(person.timezone());
    Instant due =
        person
            .createdAt()
            .atZoneSameInstant(zone)
            .toLocalDate()
            .plusDays(RETURN_AFTER_DAYS)
            .atStartOfDay(zone)
            .toInstant();
    if (now.toInstant().isBefore(due)) return new ActiveDay(today, false, due);
    jdbc.update(
        """
        INSERT INTO product_events (name, occurred_at, user_id, household_id)
        VALUES ('returned_week', ?, ?, ?)
        ON CONFLICT DO NOTHING
        """,
        now,
        userId,
        person.householdId());
    return new ActiveDay(today, true, null);
  }

  /** Links a browser's anonymous id to the signed-in person, once (and only if it has visits). */
  public void linkAnon(UUID userId, UUID anonId) {
    run(
        "link_user",
        () ->
            jdbc.update(
                """
                INSERT INTO product_events (name, occurred_at, user_id, anon_id)
                SELECT 'link_user', ?, u.id, ?
                FROM users u
                WHERE u.id = ? AND u.account_status = 'ACTIVE'
                  AND EXISTS (
                      SELECT 1 FROM product_events e
                      WHERE e.anon_id = ? AND e.name IN ('visit', 'auth_start'))
                FOR SHARE OF u
                ON CONFLICT DO NOTHING
                """,
                now(),
                anonId,
                userId,
                anonId));
  }

  /** An anonymous beacon event (visit or auth_start). Props are already allowlisted. */
  public void anonymous(String name, UUID anonId, Map<String, Object> props) {
    run(
        name,
        () ->
            jdbc.update(
                """
                INSERT INTO product_events (name, occurred_at, anon_id, props)
                VALUES (?, ?, ?, ?::jsonb)
                """,
                name,
                now(),
                anonId,
                jsonMapper.writeValueAsString(props)));
  }

  /** Account deletion (inside its transaction): events stay for the totals, unlinked from them. */
  public void forgetUser(UUID userId) {
    jdbc.update(
        "UPDATE product_events SET user_id = NULL, household_id = NULL WHERE user_id = ?", userId);
  }

  /**
   * When the caller can skip the next app load today: {@code returnSettled} once returned_week is
   * recorded or can no longer be, else not before {@code returnDueAt}.
   */
  public record ActiveDay(LocalDate day, boolean returnSettled, Instant returnDueAt) {
    public boolean coversNow(Instant now, LocalDate today) {
      if (!day.equals(today)) return false;
      return returnSettled || (returnDueAt != null && now.isBefore(returnDueAt));
    }
  }

  private record Person(OffsetDateTime createdAt, UUID householdId, String timezone) {}

  private static ZoneId zoneOrUtc(String timezone) {
    if (timezone == null) return ZoneOffset.UTC;
    try {
      return ZoneId.of(timezone);
    } catch (RuntimeException exception) {
      return ZoneOffset.UTC;
    }
  }

  private OffsetDateTime now() {
    return OffsetDateTime.now(clock).withOffsetSameInstant(ZoneOffset.UTC);
  }

  private OffsetDateTime horizon() {
    return now().minus(RETENTION);
  }

  /** After the surrounding transaction commits (never if it rolls back), or now without one. */
  private void afterCommit(String name, Runnable work) {
    if (TransactionSynchronizationManager.isActualTransactionActive()
        && TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCommit() {
              AfterRelease.run(() -> run(name, work));
            }
          });
    } else {
      run(name, work);
    }
  }

  /**
   * In a new transaction opened inside the try block (as ProgressCompletionListener does), so a
   * failed statement can't surface as a commit error to the caller.
   */
  private void run(String name, Runnable work) {
    try {
      newTransaction.executeWithoutResult(status -> work.run());
    } catch (RuntimeException exception) {
      log.warn("Product event {} was not recorded: {}", name, exception.getClass().getName());
    }
  }
}
