package com.dirtyduty.app.dto.notification;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** {@code upTo} is a page's {@code readUpTo}. */
public record NotificationReadUpToRequest(@NotBlank @Size(max = 4000) String upTo) {}
