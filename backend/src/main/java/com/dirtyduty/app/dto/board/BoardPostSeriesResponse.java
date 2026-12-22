package com.dirtyduty.app.dto.board;

import java.time.LocalDate;
import java.util.UUID;

/**
 * The repeat a board event belongs to. {@code rule} is the normalized RRULE, counted from {@code
 * startsOn}; {@code endsOn} is its last possible date, if any. {@code remainingCount} is how many
 * dates the repeat still makes after its current one when it ends after a number of times (null
 * when it has no COUNT). {@code canEdit}: the viewer may change or end the whole series (its author
 * or an owner/admin).
 */
public record BoardPostSeriesResponse(
    UUID id,
    String rule,
    LocalDate startsOn,
    LocalDate endsOn,
    Integer remainingCount,
    boolean canEdit) {}
