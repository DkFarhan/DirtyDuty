package com.dirtyduty.app.dto.household;

import jakarta.validation.constraints.NotNull;

/** Switches the Wall of Shame on or off. */
public record WallOfShameRequest(@NotNull Boolean enabled) {}
