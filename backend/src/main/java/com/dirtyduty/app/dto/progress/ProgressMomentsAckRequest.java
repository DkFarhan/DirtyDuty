package com.dirtyduty.app.dto.progress;

import java.util.List;

/**
 * Keys of moments the viewer has seen ({@code level:{n}}, {@code orb:{weekStart}}, {@code
 * medal:{badgeKey}:{tier}}, {@code quest:{questId}}).
 */
public record ProgressMomentsAckRequest(List<String> keys) {}
