package com.dirtyduty.app.dto.household;

/**
 * A household link token. Not bean-validated on purpose: a malformed token gets the same generic
 * "doesn't work" answer as a reset or unknown one.
 */
public record HouseholdLinkTokenRequest(String token) {}
