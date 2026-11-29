package com.dirtyduty.app.progress;

import java.util.UUID;

/**
 * Published by {@code OccurrenceService.complete()} after it inserts a completion row. Progress
 * scoring listens for it after the completion's transaction commits.
 */
public record ChoreCompletedEvent(UUID completionId) {}
