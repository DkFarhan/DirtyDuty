package com.dirtyduty.app.dto.auth;

import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/**
 * {@code userId} is the account the review screen was showing, so an answer given for one account
 * is never saved on another. {@code bornIn} is only needed while {@code ageConfirmationRequired}.
 */
public record LegalAcceptanceRequest(
    @NotNull UUID userId,
    @NotNull @AssertTrue Boolean termsAccepted,
    @NotNull @AssertTrue Boolean privacyPolicyAcknowledged,
    BirthMonth bornIn) {}
