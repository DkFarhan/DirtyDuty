package com.dirtyduty.app.dto.household;

/** The public preview of a household link: only the name and the active member count. */
public record HouseholdLinkPreviewResponse(String householdName, long activeMemberCount) {}
