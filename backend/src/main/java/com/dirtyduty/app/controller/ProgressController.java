package com.dirtyduty.app.controller;

import com.dirtyduty.app.dto.progress.ProgressHouseholdResponse;
import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.progress.ProgressService;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Progress (points, levels, ranks). 404 while the household's progress_enabled flag is off. */
@RestController
@RequestMapping("/api/households/{householdId}/progress")
public class ProgressController {
  private final ProgressService progressService;

  public ProgressController(ProgressService progressService) {
    this.progressService = progressService;
  }

  @GetMapping("/me")
  public ProgressMeResponse me(@PathVariable UUID householdId, Authentication authentication) {
    return progressService.me(householdId, authentication);
  }

  @GetMapping("/household")
  public ProgressHouseholdResponse household(
      @PathVariable UUID householdId, Authentication authentication) {
    return progressService.household(householdId, authentication);
  }
}
