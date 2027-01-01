package com.dirtyduty.app.dto.board;

import com.dirtyduty.app.text.DisplayText;

/** Add or edit an item: a name, and an optional note or quantity ("2%, 2L"). */
public record BoardListItemRequest(@DisplayText String name, @DisplayText String note) {}
