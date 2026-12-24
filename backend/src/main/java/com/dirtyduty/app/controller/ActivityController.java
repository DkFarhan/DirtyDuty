package com.dirtyduty.app.controller;

import com.dirtyduty.app.activity.ActivityCategory;
import com.dirtyduty.app.activity.ActivityFeedService;
import com.dirtyduty.app.activity.ActivityFeedService.Filters;
import com.dirtyduty.app.dto.activity.ActivityPageResponse;
import com.dirtyduty.app.dto.activity.ActivityPeopleResponse;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Reads what a household did. Nothing here, or anywhere else, changes or deletes an event. */
@RestController
@RequestMapping("/api/households/{householdId}")
public class ActivityController {
  private final ActivityFeedService feed;

  public ActivityController(ActivityFeedService feed) {
    this.feed = feed;
  }

  /** The household's activity, for its owner and admins. {@code from} and {@code to} are days. */
  @GetMapping("/activity")
  public ActivityPageResponse activity(
      @PathVariable UUID householdId,
      @RequestParam(required = false) String cursor,
      @RequestParam(required = false) String search,
      @RequestParam(required = false) List<String> person,
      @RequestParam(required = false) List<ActivityCategory> category,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      Authentication authentication) {
    return feed.household(
        householdId, new Filters(search, person, category, from, to), cursor, authentication);
  }

  /** The newest row alone, for the Household screen's tile. */
  @GetMapping("/activity/latest")
  public ActivityPageResponse latest(
      @PathVariable UUID householdId, Authentication authentication) {
    return feed.latest(householdId, authentication);
  }

  @GetMapping("/activity/people")
  public ActivityPeopleResponse people(
      @PathVariable UUID householdId, Authentication authentication) {
    return feed.people(householdId, authentication);
  }

  /** One chore's history, archived or not, for any member. */
  @GetMapping("/chores/{choreId}/history")
  public ActivityPageResponse choreHistory(
      @PathVariable UUID householdId,
      @PathVariable UUID choreId,
      @RequestParam(required = false) String cursor,
      Authentication authentication) {
    return feed.choreHistory(householdId, choreId, cursor, authentication);
  }
}
