package com.dirtyduty.app.controller;

import com.dirtyduty.app.dto.chore.AssignmentResponse;
import com.dirtyduty.app.dto.chore.CalendarResponse;
import com.dirtyduty.app.dto.chore.ChoreBatchRequest;
import com.dirtyduty.app.dto.chore.ChoreCategoryOrderRequest;
import com.dirtyduty.app.dto.chore.ChoreCategoryRequest;
import com.dirtyduty.app.dto.chore.ChoreCategoryResponse;
import com.dirtyduty.app.dto.chore.ChoreManagementOptionsResponse;
import com.dirtyduty.app.dto.chore.ChoreRequest;
import com.dirtyduty.app.dto.chore.ChoreResponse;
import com.dirtyduty.app.dto.chore.ChoreStatusResponse;
import com.dirtyduty.app.dto.chore.CompleteAssignmentRequest;
import com.dirtyduty.app.dto.chore.DashboardResponse;
import com.dirtyduty.app.dto.chore.HouseholdMemberStatsResponse;
import com.dirtyduty.app.dto.chore.MoveAssignmentRequest;
import com.dirtyduty.app.dto.chore.ReassignAssignmentRequest;
import com.dirtyduty.app.dto.chore.StepTickRequest;
import com.dirtyduty.app.service.CalendarService;
import com.dirtyduty.app.service.ChoreService;
import com.dirtyduty.app.service.OccurrenceService;
import com.dirtyduty.app.service.SentRequests;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/households/{householdId}")
public class ChoreController {

  private final ChoreService choreService;
  private final OccurrenceService occurrenceService;
  private final CalendarService calendarService;

  public ChoreController(
      ChoreService choreService,
      OccurrenceService occurrenceService,
      CalendarService calendarService) {
    this.choreService = choreService;
    this.occurrenceService = occurrenceService;
    this.calendarService = calendarService;
  }

  /** The household calendar for {@code from}..{@code to} (inclusive; at most 45 days). */
  @GetMapping("/calendar")
  public CalendarResponse calendar(
      @PathVariable UUID householdId,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      Authentication authentication) {
    return calendarService.calendar(householdId, from, to, authentication);
  }

  /** One occurrence as the viewer sees it, with the actions they may take (the calendar). */
  @GetMapping("/assignments/{assignmentId}")
  public AssignmentResponse assignment(
      @PathVariable UUID householdId,
      @PathVariable UUID assignmentId,
      Authentication authentication) {
    return occurrenceService.occurrence(householdId, assignmentId, authentication);
  }

  /**
   * "I did it". An optional body names everyone who did a shared turn together ("Who did it?");
   * without one, only the person tapping is credited.
   */
  @PostMapping("/assignments/{assignmentId}/complete")
  public AssignmentResponse completeAssignment(
      @PathVariable UUID householdId,
      @PathVariable UUID assignmentId,
      @RequestBody(required = false) CompleteAssignmentRequest request,
      Authentication authentication) {
    return occurrenceService.complete(
        householdId,
        assignmentId,
        request == null ? null : request.creditedUserIds(),
        authentication);
  }

  /** Undoes "I did it": the person who did it, until midnight household time that day. */
  @PostMapping("/assignments/{assignmentId}/uncomplete")
  public AssignmentResponse uncompleteAssignment(
      @PathVariable UUID householdId,
      @PathVariable UUID assignmentId,
      Authentication authentication) {
    return occurrenceService.uncomplete(householdId, assignmentId, authentication);
  }

  /** Ticks or unticks one checklist step on an open occurrence (E12). */
  @PutMapping("/assignments/{assignmentId}/steps/{stepId}")
  public AssignmentResponse tickStep(
      @PathVariable UUID householdId,
      @PathVariable UUID assignmentId,
      @PathVariable UUID stepId,
      @Valid @RequestBody StepTickRequest request,
      Authentication authentication) {
    return occurrenceService.tickStep(
        householdId, assignmentId, stepId, request.ticked(), authentication);
  }

  /** "Needs doing" on a When needed chore, or "Remind" on a housemate's chore due today. */
  @PostMapping("/assignments/{assignmentId}/flag")
  public AssignmentResponse flagAssignment(
      @PathVariable UUID householdId,
      @PathVariable UUID assignmentId,
      Authentication authentication) {
    return occurrenceService.flag(householdId, assignmentId, authentication);
  }

  @PostMapping("/assignments/{assignmentId}/move")
  public AssignmentResponse moveAssignment(
      @PathVariable UUID householdId,
      @PathVariable UUID assignmentId,
      @RequestBody MoveAssignmentRequest request,
      Authentication authentication) {
    return occurrenceService.move(
        householdId, assignmentId, request.date(), request.time(), authentication);
  }

  @PostMapping("/assignments/{assignmentId}/skip")
  public AssignmentResponse skipAssignment(
      @PathVariable UUID householdId,
      @PathVariable UUID assignmentId,
      Authentication authentication) {
    return occurrenceService.skip(householdId, assignmentId, authentication);
  }

  @PostMapping("/assignments/{assignmentId}/unskip")
  public AssignmentResponse unskipAssignment(
      @PathVariable UUID householdId,
      @PathVariable UUID assignmentId,
      Authentication authentication) {
    return occurrenceService.unskip(householdId, assignmentId, authentication);
  }

  @PutMapping("/assignments/{assignmentId}/assignees")
  public AssignmentResponse reassignAssignment(
      @PathVariable UUID householdId,
      @PathVariable UUID assignmentId,
      @RequestBody ReassignAssignmentRequest request,
      Authentication authentication) {
    return occurrenceService.reassign(householdId, assignmentId, request.userIds(), authentication);
  }

  @GetMapping("/my-chores")
  public List<AssignmentResponse> myChores(
      @PathVariable UUID householdId,
      @RequestParam(defaultValue = "UPCOMING") String status,
      Authentication authentication) {
    return occurrenceService.myChores(householdId, status, authentication);
  }

  @GetMapping("/dashboard")
  public DashboardResponse dashboard(
      @PathVariable UUID householdId, Authentication authentication) {
    return occurrenceService.dashboard(householdId, authentication);
  }

  @GetMapping("/members")
  public List<HouseholdMemberStatsResponse> members(
      @PathVariable UUID householdId, Authentication authentication) {
    return occurrenceService.members(householdId, authentication);
  }

  @GetMapping("/chore-categories")
  public List<ChoreCategoryResponse> listCategories(
      @PathVariable UUID householdId, Authentication authentication) {
    return choreService.listCategories(householdId, authentication);
  }

  @PostMapping("/chore-categories")
  public ResponseEntity<ChoreCategoryResponse> createCategory(
      @PathVariable UUID householdId,
      @RequestBody ChoreCategoryRequest request,
      Authentication authentication) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(choreService.createCategory(householdId, request, authentication));
  }

  @PutMapping("/chore-categories/order")
  public List<ChoreCategoryResponse> reorderCategories(
      @PathVariable UUID householdId,
      @RequestBody ChoreCategoryOrderRequest request,
      Authentication authentication) {
    return choreService.reorderCategories(householdId, request, authentication);
  }

  @PutMapping("/chore-categories/{categoryId}")
  public ChoreCategoryResponse updateCategory(
      @PathVariable UUID householdId,
      @PathVariable UUID categoryId,
      @RequestBody ChoreCategoryRequest request,
      Authentication authentication) {
    return choreService.updateCategory(householdId, categoryId, request, authentication);
  }

  @DeleteMapping("/chore-categories/{categoryId}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void deleteCategory(
      @PathVariable UUID householdId,
      @PathVariable UUID categoryId,
      Authentication authentication) {
    choreService.deleteCategory(householdId, categoryId, authentication);
  }

  @GetMapping("/chore-management-options")
  public ChoreManagementOptionsResponse managementOptions(
      @PathVariable UUID householdId, Authentication authentication) {
    return choreService.managementOptions(householdId, authentication);
  }

  @GetMapping("/chores")
  public List<ChoreResponse> listChores(
      @PathVariable UUID householdId,
      @RequestParam(defaultValue = "false") boolean includeArchived,
      Authentication authentication) {
    return choreService.listChores(householdId, includeArchived, authentication);
  }

  @PostMapping("/chores")
  public ResponseEntity<ChoreResponse> createChore(
      @PathVariable UUID householdId,
      @Valid @RequestBody ChoreRequest request,
      @RequestHeader(name = SentRequests.HEADER, required = false) String requestKey,
      Authentication authentication) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            choreService.createChore(
                householdId, request, authentication, SentRequests.key(requestKey)));
  }

  /** Whether the household has any chore; any member. */
  @GetMapping("/chore-status")
  public ChoreStatusResponse choreStatus(
      @PathVariable UUID householdId, Authentication authentication) {
    return occurrenceService.choreStatus(householdId, authentication);
  }

  /** Creates every chore or none of them; owners and admins only. */
  @PostMapping("/chores/batch")
  public ResponseEntity<List<ChoreResponse>> createChores(
      @PathVariable UUID householdId,
      @Valid @RequestBody ChoreBatchRequest request,
      @RequestHeader(name = SentRequests.HEADER, required = false) String requestKey,
      Authentication authentication) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .body(
            choreService.createChores(
                householdId, request.chores(), authentication, SentRequests.key(requestKey)));
  }

  @GetMapping("/chores/{choreId}")
  public ChoreResponse getChore(
      @PathVariable UUID householdId, @PathVariable UUID choreId, Authentication authentication) {
    return choreService.getChore(householdId, choreId, authentication);
  }

  @PutMapping("/chores/{choreId}")
  public ChoreResponse updateChore(
      @PathVariable UUID householdId,
      @PathVariable UUID choreId,
      @Valid @RequestBody ChoreRequest request,
      Authentication authentication) {
    // An edit says which version it was based on, so a stale one can't overwrite another save.
    return choreService.updateChore(householdId, choreId, request, authentication, true);
  }

  @PostMapping("/chores/{choreId}/pause")
  public ChoreResponse pauseChore(
      @PathVariable UUID householdId, @PathVariable UUID choreId, Authentication authentication) {
    return choreService.pauseChore(householdId, choreId, authentication);
  }

  @PostMapping("/chores/{choreId}/activate")
  public ChoreResponse activateChore(
      @PathVariable UUID householdId, @PathVariable UUID choreId, Authentication authentication) {
    return choreService.activateChore(householdId, choreId, authentication);
  }

  @PostMapping("/chores/{choreId}/archive")
  public ChoreResponse archiveChore(
      @PathVariable UUID householdId, @PathVariable UUID choreId, Authentication authentication) {
    return choreService.archiveChore(householdId, choreId, authentication);
  }
}
