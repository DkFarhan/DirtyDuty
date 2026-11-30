package com.dirtyduty.app.controller;

import com.dirtyduty.app.dto.progress.ProgressHouseholdResponse;
import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.dto.progress.ProgressMomentsAckRequest;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse;
import com.dirtyduty.app.progress.ProgressMomentsService;
import com.dirtyduty.app.progress.ProgressService;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Progress (points, levels, ranks). 404 while the household's progress_enabled flag is off. */
@RestController
@RequestMapping("/api/households/{householdId}/progress")
public class ProgressController {
  private final ProgressService progressService;
  private final ProgressMomentsService momentsService;

  public ProgressController(
      ProgressService progressService, ProgressMomentsService momentsService) {
    this.progressService = progressService;
    this.momentsService = momentsService;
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

  /** Unseen moments; the first call sets the baseline and returns none. */
  @GetMapping("/moments")
  public ProgressMomentsResponse moments(
      @PathVariable UUID householdId, Authentication authentication) {
    return momentsService.moments(householdId, authentication);
  }

  /** Marks moments as seen. Unknown or malformed keys are ignored. */
  @PostMapping("/moments/ack")
  public ResponseEntity<Void> ack(
      @PathVariable UUID householdId,
      @RequestBody(required = false) ProgressMomentsAckRequest request,
      Authentication authentication) {
    momentsService.ack(householdId, authentication, request == null ? null : request.keys());
    return ResponseEntity.noContent().build();
  }
}
