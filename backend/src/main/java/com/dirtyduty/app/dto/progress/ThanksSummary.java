package com.dirtyduty.app.dto.progress;

import java.util.List;
import java.util.UUID;

/**
 * Thanks on one finished chore or fixed Board problem, as the viewer sees it. Null on read models
 * while Progress is off for the household.
 *
 * @param sourceType COMPLETION or BOARD_FIX
 * @param sourceId the completion id or the board post id, for POST /thanks
 * @param recipient whoever finished it (null when their account is gone)
 * @param senders everyone who thanked, oldest first
 * @param topSticker the sticker sent most (ties: the first sent), or null with no thanks
 * @param viewerSticker the sticker the viewer sent, or null
 * @param canThank the viewer may send one now: someone else did it, today or yesterday in the
 *     household's time zone, both still members, and the viewer hasn't yet
 * @param set the sticker set's key; {@code stickers} are its four keys in order
 */
public record ThanksSummary(
    String sourceType,
    UUID sourceId,
    Person recipient,
    int count,
    List<Person> senders,
    TopSticker topSticker,
    boolean viewerThanked,
    String viewerSticker,
    boolean canThank,
    String set,
    String setName,
    List<String> stickers) {

  public record Person(UUID userId, String displayName, String avatarUrl) {}

  public record TopSticker(String key, int count) {}
}
