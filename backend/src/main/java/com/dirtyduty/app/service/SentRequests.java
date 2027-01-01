package com.dirtyduty.app.service;

import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.RemovedSinceException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Keeps a save from happening twice. The app gives each new thing a random key and sends the same
 * key again when no proper answer came; the key is stored with what it saved, in that transaction.
 *
 * <p>Ask after the permission check and under the lock that makes two saves wait for each other
 * (the household; for a new household its owner): then the second of two requests with the same key
 * finds what the first one saved. Without a key everything is saved as it comes, as older apps send
 * it.
 */
@Component
public class SentRequests {
  public static final String HEADER = "Idempotency-Key";

  static final String KEY_USED = "This was already used to save something else.";

  /** {@code UUID.fromString} alone also takes "1-1-1-1-1". */
  private static final Pattern KEY =
      Pattern.compile("\\p{XDigit}{8}(-\\p{XDigit}{4}){3}-\\p{XDigit}{12}");

  /** What was saved. Also in the table's CHECK. */
  enum Kind {
    CHORE,
    CHORES,
    BOARD_POST,
    HOUSEHOLD
  }

  private record Saved(String kind, UUID householdId, List<UUID> resultIds) {}

  private final JdbcTemplate jdbc;

  public SentRequests(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** The header's key. Null if it is missing or isn't one: that never stops a save. */
  public static UUID key(String header) {
    return header != null && KEY.matcher(header).matches() ? UUID.fromString(header) : null;
  }

  /**
   * What this person saved with this key before, if anything. {@code householdId} is null for a new
   * household. A key that saved something else, or in another household, is refused.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  Optional<List<UUID>> saved(UUID userId, UUID key, Kind kind, UUID householdId) {
    if (key == null) {
      return Optional.empty();
    }
    Optional<Saved> saved =
        jdbc
            .query(
                """
                SELECT kind, household_id, result_ids FROM sent_requests
                WHERE user_id=? AND request_key=?
                """,
                (rs, row) ->
                    new Saved(
                        rs.getString("kind"),
                        rs.getObject("household_id", UUID.class),
                        Arrays.asList((UUID[]) rs.getArray("result_ids").getArray())),
                userId,
                key)
            .stream()
            .findFirst();
    saved.ifPresent(
        was -> {
          if (!kind.name().equals(was.kind()) || !Objects.equals(householdId, was.householdId())) {
            throw new DuplicateResourceException(KEY_USED);
          }
        });
    return saved.map(Saved::resultIds);
  }

  /**
   * Notes what the key saved. If it saved something else at this same moment (two households don't
   * wait for each other), this save is refused and undone.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  void remember(UUID userId, UUID key, Kind kind, UUID householdId, List<UUID> resultIds) {
    if (key == null) {
      return;
    }
    int noted =
        jdbc.update(
            """
            INSERT INTO sent_requests (user_id, request_key, kind, household_id, result_ids)
            VALUES (?, ?, ?, ?, CAST(? AS uuid[]))
            ON CONFLICT (user_id, request_key) DO NOTHING
            """,
            userId,
            key,
            kind.name(),
            householdId,
            uuids(resultIds));
    if (noted == 0) {
      throw new DuplicateResourceException(KEY_USED);
    }
  }

  /** It was saved with this key, and all of it is gone by now. */
  static RemovedSinceException removedSince() {
    return new RemovedSinceException();
  }

  static String uuids(List<UUID> ids) {
    return ids.stream().map(UUID::toString).collect(Collectors.joining(",", "{", "}"));
  }
}
