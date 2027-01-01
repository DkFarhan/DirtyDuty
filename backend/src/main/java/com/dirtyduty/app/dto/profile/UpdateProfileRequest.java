package com.dirtyduty.app.dto.profile;

import com.dirtyduty.app.text.DisplayText;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record UpdateProfileRequest(
    @NotBlank
        @Size(min = 2, max = 100, message = "Display name must be between 2 and 100 characters")
        @DisplayText
        String displayName) {}
