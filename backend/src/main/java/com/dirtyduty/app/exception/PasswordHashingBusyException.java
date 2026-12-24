package com.dirtyduty.app.exception;

public class PasswordHashingBusyException extends RuntimeException {
  public PasswordHashingBusyException() {
    super("DirtyDuty is busy right now. Please try again in a moment.");
  }
}
