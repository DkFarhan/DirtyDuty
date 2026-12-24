package com.dirtyduty.app.activity;

/**
 * Everything the household's activity records. The name is what {@code activity_events.event_type}
 * stores, so a type is never renamed or removed while rows with it can exist (12 months).
 */
public enum ActivityType {
  CHORE_COMPLETED(ActivityCategory.DONE),
  CHORE_UNDONE(ActivityCategory.DONE),

  TURN_MOVED(ActivityCategory.SCHEDULE),
  TURN_SKIPPED(ActivityCategory.SCHEDULE),
  TURN_UNSKIPPED(ActivityCategory.SCHEDULE),
  CHORE_NEEDS_DOING(ActivityCategory.SCHEDULE),
  AWAY_SET(ActivityCategory.SCHEDULE),
  AWAY_CHANGED(ActivityCategory.SCHEDULE),
  AWAY_ENDED(ActivityCategory.SCHEDULE),
  AWAY_CANCELLED(ActivityCategory.SCHEDULE),

  TURN_REASSIGNED(ActivityCategory.WHO),
  REQUEST_SENT(ActivityCategory.WHO),
  REQUEST_ACCEPTED(ActivityCategory.WHO),
  REQUEST_DECLINED(ActivityCategory.WHO),
  REQUEST_CANCELLED(ActivityCategory.WHO),
  /** Closed by itself: time ran out or its turn changed (see the reason). Never a person. */
  REQUEST_CLOSED(ActivityCategory.WHO),

  CHORE_CREATED(ActivityCategory.CHORE_SETUP),
  CHORE_EDITED(ActivityCategory.CHORE_SETUP),
  CHORE_PAUSED(ActivityCategory.CHORE_SETUP),
  CHORE_ACTIVATED(ActivityCategory.CHORE_SETUP),
  CHORE_ARCHIVED(ActivityCategory.CHORE_SETUP),
  CATEGORY_CREATED(ActivityCategory.CHORE_SETUP),
  CATEGORY_EDITED(ActivityCategory.CHORE_SETUP),
  CATEGORY_DELETED(ActivityCategory.CHORE_SETUP),

  POST_CREATED(ActivityCategory.BOARD),
  POST_EDITED(ActivityCategory.BOARD),
  POST_DELETED(ActivityCategory.BOARD),
  POST_HANDLED(ActivityCategory.BOARD),
  POST_RELEASED(ActivityCategory.BOARD),
  POST_FIXED(ActivityCategory.BOARD),
  LIST_CREATED(ActivityCategory.BOARD),
  LIST_RENAMED(ActivityCategory.BOARD),
  LIST_ARCHIVED(ActivityCategory.BOARD),
  ITEM_ADDED(ActivityCategory.BOARD),
  ITEM_EDITED(ActivityCategory.BOARD),
  ITEM_REMOVED(ActivityCategory.BOARD),
  ITEM_CLAIMED(ActivityCategory.BOARD),
  ITEM_RELEASED(ActivityCategory.BOARD),
  ITEM_BOUGHT(ActivityCategory.BOARD),
  ITEM_UNBOUGHT(ActivityCategory.BOARD),
  /** "Need it today" turned on or off (see its old and new value). */
  ITEM_NEEDED_TODAY(ActivityCategory.BOARD),

  HOUSEHOLD_CREATED(ActivityCategory.HOUSEHOLD),
  HOUSEHOLD_SETTINGS_CHANGED(ActivityCategory.HOUSEHOLD),
  INVITE_LINK_RESET(ActivityCategory.HOUSEHOLD),
  MEMBER_JOINED(ActivityCategory.HOUSEHOLD),
  // These six were recorded before this enum existed.
  MEMBER_REJOINED(ActivityCategory.HOUSEHOLD),
  MEMBER_LEFT(ActivityCategory.HOUSEHOLD),
  MEMBER_REMOVED(ActivityCategory.HOUSEHOLD),
  MEMBER_PROMOTED(ActivityCategory.HOUSEHOLD),
  MEMBER_DEMOTED(ActivityCategory.HOUSEHOLD),
  OWNERSHIP_TRANSFERRED(ActivityCategory.HOUSEHOLD);

  private final ActivityCategory category;

  ActivityType(ActivityCategory category) {
    this.category = category;
  }

  public ActivityCategory category() {
    return category;
  }
}
