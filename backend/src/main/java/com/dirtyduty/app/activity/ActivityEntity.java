package com.dirtyduty.app.activity;

/**
 * What an event's {@code entity_id} is. Everything about a chore, one turn of it included, points
 * at the chore, so one index lookup reads its timeline; the turn is in the details.
 */
public enum ActivityEntity {
  CHORE,
  CHORE_CATEGORY,
  BOARD_POST,
  BOARD_LIST,
  BOARD_LIST_ITEM,
  HOUSEHOLD,
  /** The id is the member's user id. */
  HOUSEHOLD_MEMBERSHIP
}
