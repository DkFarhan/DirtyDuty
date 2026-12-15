package com.dirtyduty.app.service;

/**
 * One label for people who are no longer in a household, wherever their name is shown (history,
 * Board, Progress, notifications): "Former member". Their past work still counts; only the name
 * goes. A deleted account is never an active member, so it reads the same.
 */
public final class MemberNames {
  public static final String FORMER_MEMBER = "Former member";

  private MemberNames() {}
}
