package com.dirtyduty.app.service;

import com.dirtyduty.app.exception.InvalidHouseholdException;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** How many active households one person may own, however they came to own them. */
@Component
public class HouseholdOwnershipLimit {
  public static final int MAX_OWNED = 10;

  private final JdbcTemplate jdbc;

  public HouseholdOwnershipLimit(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Before creating a household. The caller holds the user row, so two can't slip in together. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void requireRoomToCreate(UUID lockedUserId) {
    if (owned(lockedUserId) >= MAX_OWNED) {
      throw new InvalidHouseholdException(
          "You can own at most " + MAX_OWNED + " households. Transfer or delete one first.");
    }
  }

  /** Before handing someone a household. The caller holds their user row. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void requireRoomToReceive(UUID lockedUserId) {
    if (owned(lockedUserId) >= MAX_OWNED) {
      throw new InvalidHouseholdException(
          "They already own " + MAX_OWNED + " households, so they can't take over this one.");
    }
  }

  private int owned(UUID userId) {
    Integer count =
        jdbc.queryForObject(
            """
            SELECT COUNT(*) FROM household_memberships
            WHERE user_id = ? AND role = 'OWNER' AND status = 'ACTIVE'
            """,
            Integer.class,
            userId);
    return count == null ? 0 : count;
  }
}
