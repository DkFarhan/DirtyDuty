package com.dirtyduty.app.exception;

/** Someone answered that they are under 13. Carries nothing about the answer. */
public class AgeRequirementException extends RuntimeException {
  /** Nothing was kept: no account was made, or the new one was deleted. */
  public static final String NOT_ALLOWED = "AGE_REQUIREMENT";

  /** An existing account, now locked (see {@code age_refused_at}). */
  public static final String ACCOUNT_LOCKED = "AGE_REFUSED";

  private final String code;

  public AgeRequirementException(String code) {
    super(
        "You can't create a DirtyDuty account right now."
            + " DirtyDuty is for people aged 13 and over.");
    this.code = code;
  }

  public String code() {
    return code;
  }
}
