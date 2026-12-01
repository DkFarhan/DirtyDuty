package com.dirtyduty.app.dto.progress;

import java.time.LocalDate;

/** POST /progress/recap/seen: the recapped week (its Monday). */
public record ProgressRecapSeenRequest(LocalDate week) {}
