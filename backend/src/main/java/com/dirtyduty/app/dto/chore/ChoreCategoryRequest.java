package com.dirtyduty.app.dto.chore;

import com.dirtyduty.app.text.DisplayText;

/** Create or update a chore category. Validation lives in the service for consistent messages. */
public record ChoreCategoryRequest(@DisplayText String name, String iconKey) {}
