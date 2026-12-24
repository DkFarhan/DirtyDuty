package com.dirtyduty.app.dto.activity;

import java.util.List;
import java.util.UUID;

/** Who the activity can be filtered by: the members, and anyone else who has events. */
public record ActivityPeopleResponse(List<Choice> people) {

  /**
   * @param key pass as {@code person} to the activity list
   * @param userId null for DirtyDuty and for deleted accounts
   * @param role null for someone who isn't a member now
   */
  public record Choice(String key, UUID userId, String name, String role, Kind kind) {}

  public enum Kind {
    MEMBER,
    LEFT,
    FORMER_MEMBERS,
    DIRTYDUTY
  }
}
