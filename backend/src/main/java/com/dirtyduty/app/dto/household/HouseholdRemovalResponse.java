package com.dirtyduty.app.dto.household;

/**
 * Why someone with no household has none (F67): an owner or admin removed them from the household
 * named here. {@code householdName} is null when it can't be shown.
 */
public record HouseholdRemovalResponse(String householdName) {}
