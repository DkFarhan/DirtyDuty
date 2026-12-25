package com.dirtyduty.app.dto.auth;

import java.util.List;
import java.util.UUID;

/**
 * {@code legalAcceptanceRequired}: the review screen is due. {@code ageConfirmationRequired}: it
 * also asks when they were born. {@code ageRefused}: they said under 13; the account is locked.
 * {@code signUpUnfinished}: a Google account that has never accepted any version of the terms.
 * {@code ownedHouseholds}: only filled while the review screen is due, which can't ask the
 * household APIs but offers to delete the account.
 */
public record LoginResponse(
    UUID userId,
    String displayName,
    String email,
    boolean emailVerified,
    boolean hasPassword,
    List<String> authProviders,
    boolean legalAcceptanceRequired,
    boolean ageConfirmationRequired,
    boolean ageRefused,
    boolean signUpUnfinished,
    List<OwnedHouseholdResponse> ownedHouseholds,
    boolean displayNamePersonalizationPending,
    boolean insightsAdmin) {}
