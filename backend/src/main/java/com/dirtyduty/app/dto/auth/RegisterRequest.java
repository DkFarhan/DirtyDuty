package com.dirtyduty.app.dto.auth;

import com.dirtyduty.app.text.DisplayText;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record RegisterRequest(
    @NotBlank(message = "Display name is required")
        @Size(min = 2, max = 100, message = "Display name must be between 2 and 100 characters")
        @DisplayText
        String displayName,
    @NotBlank(message = "Email is required")
        @Email(message = "Email must be valid")
        @Size(max = 320, message = "Email must be 320 characters or fewer")
        String email,
    @NotBlank(message = "Password is required")
        @Size(min = 12, max = 128, message = "Password must be between 12 and 128 characters")
        String password,
    @NotNull @AssertTrue Boolean termsAccepted,
    @NotNull @AssertTrue Boolean privacyPolicyAcknowledged,
    BirthMonth bornIn) {

  /** An adult who accepts everything. */
  public RegisterRequest(String displayName, String email, String password) {
    this(displayName, email, password, true, true, new BirthMonth(1, 1990));
  }
}
