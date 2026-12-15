package com.dirtyduty.app.exception;

/** Someone else saved the chore after this edit was opened: 409, nothing is overwritten. */
public class ChoreEditConflictException extends RuntimeException {
  public static final String CODE = "CHORE_EDIT_CONFLICT";

  public ChoreEditConflictException() {
    super("Someone else changed this chore. Reload to see their changes.");
  }
}
