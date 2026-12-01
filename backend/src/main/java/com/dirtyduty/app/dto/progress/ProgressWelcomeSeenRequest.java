package com.dirtyduty.app.dto.progress;

import java.time.LocalDate;
import java.util.List;

/**
 * What the Welcome showed.
 *
 * @param keys its level and medals in the moments ack format ("level:12", "medal:flawless:2")
 * @param week the closed week it covered (the Welcome's {@code week}); null from an older client
 */
public record ProgressWelcomeSeenRequest(List<String> keys, LocalDate week) {}
