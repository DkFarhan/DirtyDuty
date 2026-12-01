package com.dirtyduty.app.dto.household;

import jakarta.validation.constraints.NotNull;

/** Switches Progress on or off for a household. */
public record ProgressSettingRequest(@NotNull Boolean enabled) {}
