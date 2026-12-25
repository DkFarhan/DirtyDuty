package com.dirtyduty.app.dto.activity;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

/**
 * One page of a household's activity, or of one chore's history, newest first. It never carries an
 * event's stored metadata, only the typed facts below with the people already named.
 *
 * @param nextCursor pass back for the next page; null at the end of the list
 * @param chore the chore a history is about, on its first page; otherwise null
 */
public record ActivityPageResponse(List<Row> rows, String nextCursor, ChoreSummary chore) {

  /**
   * One row of the list: one event, or several the same person did in one action (newest first).
   */
  public record Row(UUID id, List<Event> events) {}

  /**
   * One event. A fact that wasn't recorded is null, or an empty list.
   *
   * @param type the stored type; one this version doesn't know is passed on as it is
   * @param category null for a type this version doesn't know
   * @param actor who did it; null is DirtyDuty itself
   * @param choreId the chore it is about, or null when it isn't about a chore
   * @param subject the member it is about
   * @param cause what someone did, or what happened to them, that made DirtyDuty do this
   * @param untilBack for changed away dates, whether "Until I'm back" is on; null in entries from
   *     before this was recorded
   */
  public record Event(
      UUID id,
      String type,
      String category,
      OffsetDateTime occurredAt,
      Person actor,
      UUID choreId,
      String title,
      Person subject,
      LocalDate day,
      OffsetDateTime dueAt,
      List<Person> assignees,
      List<Person> creditedTo,
      Person coveredFor,
      Integer turns,
      LocalDate lastDay,
      String reason,
      Cause cause,
      String requestType,
      Person requestedBy,
      Person asked,
      String swapTitle,
      LocalDate swapDay,
      String listTitle,
      String postType,
      boolean allFuture,
      boolean awayNotice,
      boolean backfilled,
      Boolean untilBack,
      List<Change> changes) {}

  /**
   * @param type the event that caused it: someone went away, came back, joined or left
   * @param person whom that event is about
   * @param awayUntil their last day away, when it says so
   * @param untilBack as in {@link Event}
   */
  public record Cause(String type, Person person, LocalDate awayUntil, Boolean untilBack) {}

  /**
   * One changed field. {@code people} says that the values are the two people lists. When {@code
   * hidden}, only the fact that it changed is kept (notes, steps, descriptions).
   */
  public record Change(
      String field,
      String from,
      String to,
      boolean people,
      List<Person> fromPeople,
      List<Person> toPeople,
      boolean hidden) {}

  /**
   * {@code userId} is null for a deleted account, whose name is "Former member". {@code key} tells
   * whether two people of one page are the same person, deleted accounts included; it means nothing
   * beyond that page.
   */
  public record Person(UUID userId, String name, String key) {
    public Person(UUID userId, String name) {
      this(userId, name, userId.toString());
    }
  }

  /** What a history's header says about its chore. */
  public record ChoreSummary(
      UUID id,
      String title,
      boolean archived,
      String kind,
      String recurrenceRule,
      LocalDate startsOn,
      LocalDate endsOn,
      Integer intervalCount,
      String intervalUnit,
      Integer backstopDays) {}
}
