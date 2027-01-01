package com.dirtyduty.app.exception;

/** Sent once more: it was saved the first time and is gone by now, so it isn't made again. */
public class RemovedSinceException extends RuntimeException {
  public static final String MESSAGE = "This was saved, and has been removed since.";

  public RemovedSinceException() {
    super(MESSAGE);
  }
}
