package com.dirtyduty.app.dto.board;

import com.dirtyduty.app.text.DisplayText;

/** Create or rename a list. */
public record BoardListRequest(@DisplayText String name) {}
