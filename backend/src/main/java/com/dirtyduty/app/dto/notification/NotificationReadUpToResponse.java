package com.dirtyduty.app.dto.notification;

import java.time.OffsetDateTime;

/** The {@code readAt} given to every notification this call marked as read. */
public record NotificationReadUpToResponse(OffsetDateTime readAt) {}
