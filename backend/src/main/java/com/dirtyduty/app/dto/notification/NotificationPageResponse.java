package com.dirtyduty.app.dto.notification;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * One page of the notifications list, newest first. {@code waiting}, {@code newCount} and {@code
 * readUpTo} describe the whole list as it was when the first page was read; they are null on later
 * pages.
 *
 * @param nextCursor pass back for the next page; null at the end of the list
 * @param readUpTo pass to read-up-to: the newest notification there was; null when there is none
 * @param newCount unread notifications, without those shown as a request in {@code waiting}
 * @param waiting open requests that need this person's answer, oldest first
 */
public record NotificationPageResponse(
    List<NotificationResponse> items,
    String nextCursor,
    String readUpTo,
    Long newCount,
    List<WaitingRequest> waiting) {

  /** An open hand-off or swap request, worded as its notification is. */
  public record WaitingRequest(
      UUID id, UUID householdId, String title, String message, OffsetDateTime createdAt) {}
}
