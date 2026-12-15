package com.dirtyduty.app.dto.chore;

import java.util.List;
import java.util.UUID;

/**
 * "Who did it?" (C-b): everyone credited with a shared turn, the person tapping included. Sent only
 * by an assignee of a turn with two or more assignees; without a body, the tapper alone is
 * credited.
 */
public record CompleteAssignmentRequest(List<UUID> creditedUserIds) {}
