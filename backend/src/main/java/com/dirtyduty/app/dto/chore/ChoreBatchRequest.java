package com.dirtyduty.app.dto.chore;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import java.util.List;

/** Several chores created together, all or none ("Start with the basics"). */
public record ChoreBatchRequest(List<@NotNull @Valid ChoreRequest> chores) {}
