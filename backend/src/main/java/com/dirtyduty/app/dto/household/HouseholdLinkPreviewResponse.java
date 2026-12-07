package com.dirtyduty.app.dto.household;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.UUID;

/**
 * The preview of a household link: the name and the active member count. {@code alreadyMember} is
 * only present for a signed-in caller, and {@code householdId} only for one who is already an
 * active member (so the page can open that household), so a signed-out preview, or a non-member's,
 * reveals nothing more.
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record HouseholdLinkPreviewResponse(
    String householdName, long activeMemberCount, Boolean alreadyMember, UUID householdId) {

  public HouseholdLinkPreviewResponse(String householdName, long activeMemberCount) {
    this(householdName, activeMemberCount, null, null);
  }
}
