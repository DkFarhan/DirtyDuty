package com.dirtyduty.app.dto.progress;

import java.util.List;
import java.util.UUID;

/**
 * Thanks the viewer received today (household time) in this household, for Home's "N people thanked
 * you today" card.
 *
 * @param count distinct people who thanked the viewer today
 * @param senders those people, first thanks first
 * @param sources what they thanked the viewer for, first thanked first
 * @param stickers the stickers sent, most sent first (ties: first sent)
 */
public record ThanksTodayResponse(
    int count, List<ThanksSummary.Person> senders, List<Source> sources, List<String> stickers) {

  public record Source(String sourceType, UUID sourceId, String title) {}
}
