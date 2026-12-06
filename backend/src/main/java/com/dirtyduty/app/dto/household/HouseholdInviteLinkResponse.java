package com.dirtyduty.app.dto.household;

/** The household's current invite link. Every active member gets the same one. */
public record HouseholdInviteLinkResponse(String url, String token) {}
