package com.dirtyduty.app.dto.auth;

/**
 * The answer to "When were you born?". Only ever compared with today and dropped: never stored,
 * logged or sent back, so it doesn't print itself either.
 */
public record BirthMonth(Integer month, Integer year) {
  @Override
  public String toString() {
    return "BirthMonth[hidden]";
  }
}
