package com.dirtyduty.app.dto.auth;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;

/** {@code bornIn} is only needed while {@code ageConfirmationRequired}. */
public record LegalAcceptanceRequest(
    @NotNull @AssertTrue Boolean termsAccepted,
    @NotNull @AssertTrue Boolean privacyPolicyAcknowledged,
    BirthMonth bornIn) {}
