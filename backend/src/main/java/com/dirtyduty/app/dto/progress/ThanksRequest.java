package com.dirtyduty.app.dto.progress;

import java.util.UUID;

/** POST /api/households/{id}/thanks. */
public record ThanksRequest(String sourceType, UUID sourceId, String stickerKey) {}
