package com.dirtyduty.app.dto.board;

import com.dirtyduty.app.text.DisplayText;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.UUID;

/**
 * Create or edit a board post. {@code type} defaults to HEADS_UP and {@code notifyMode} to
 * EVERYONE; the date and times apply to events only. {@code urgent} (on create) notifies everyone
 * even during quiet hours, at most one urgent post per member per hour.
 *
 * <p>Repeating events (C1): {@code repeatRule} is the chores' RRULE subset (never FREQ=ONCE; null
 * means "Doesn't repeat") and {@code repeatEndsOn} its optional last date. When editing a post of a
 * series, {@code scope} is {@code THIS} (default: only this date) or {@code ALL_FUTURE} (the series
 * and this post); the repeat fields are read only for {@code ALL_FUTURE}, or when turning repeat on
 * for a post that doesn't repeat yet.
 */
public record BoardPostRequest(
    String type,
    @DisplayText String title,
    @DisplayText String details,
    LocalDate eventDate,
    LocalTime startTime,
    LocalTime endTime,
    Boolean pinned,
    String notifyMode,
    List<UUID> recipientUserIds,
    Boolean urgent,
    String repeatRule,
    LocalDate repeatEndsOn,
    String scope) {

  /** A post that may be urgent and doesn't repeat. */
  public BoardPostRequest(
      String type,
      String title,
      String details,
      LocalDate eventDate,
      LocalTime startTime,
      LocalTime endTime,
      Boolean pinned,
      String notifyMode,
      List<UUID> recipientUserIds,
      Boolean urgent) {
    this(
        type,
        title,
        details,
        eventDate,
        startTime,
        endTime,
        pinned,
        notifyMode,
        recipientUserIds,
        urgent,
        null,
        null,
        null);
  }

  /** A post that isn't urgent and doesn't repeat. */
  public BoardPostRequest(
      String type,
      String title,
      String details,
      LocalDate eventDate,
      LocalTime startTime,
      LocalTime endTime,
      Boolean pinned,
      String notifyMode,
      List<UUID> recipientUserIds) {
    this(
        type,
        title,
        details,
        eventDate,
        startTime,
        endTime,
        pinned,
        notifyMode,
        recipientUserIds,
        null);
  }
}
