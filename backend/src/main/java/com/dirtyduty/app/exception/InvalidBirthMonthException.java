package com.dirtyduty.app.exception;

/** No usable birth month and year. The message never repeats what was sent. */
public class InvalidBirthMonthException extends RuntimeException {
  public static final String CODE = "BIRTH_MONTH_INVALID";

  public InvalidBirthMonthException() {
    super("Choose the month and year you were born.");
  }
}
