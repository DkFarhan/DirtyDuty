package com.dirtyduty.app.controller;

import com.dirtyduty.app.dto.progress.ProgressChooseTitleRequest;
import com.dirtyduty.app.dto.progress.ProgressHallOfFameResponse;
import com.dirtyduty.app.dto.progress.ProgressHouseholdResponse;
import com.dirtyduty.app.dto.progress.ProgressHousemateResponse;
import com.dirtyduty.app.dto.progress.ProgressMeResponse;
import com.dirtyduty.app.dto.progress.ProgressMomentsAckRequest;
import com.dirtyduty.app.dto.progress.ProgressMomentsResponse;
import com.dirtyduty.app.dto.progress.ProgressQuestsResponse;
import com.dirtyduty.app.dto.progress.ProgressRecapResponse;
import com.dirtyduty.app.dto.progress.ProgressRecapSeenRequest;
import com.dirtyduty.app.dto.progress.ProgressTitlesResponse;
import com.dirtyduty.app.dto.progress.ProgressTrophyCaseResponse;
import com.dirtyduty.app.dto.progress.ProgressWallsResponse;
import com.dirtyduty.app.dto.progress.ProgressWelcomeResponse;
import com.dirtyduty.app.dto.progress.ProgressWelcomeSeenRequest;
import com.dirtyduty.app.progress.ProgressDetailsService;
import com.dirtyduty.app.progress.ProgressMomentsService;
import com.dirtyduty.app.progress.ProgressService;
import com.dirtyduty.app.progress.ProgressStoriesService;
import com.dirtyduty.app.progress.ProgressWallsService;
import com.dirtyduty.app.progress.QuestService;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Progress (points, levels, ranks). 404 while the household's progress_enabled flag is off. */
@RestController
@RequestMapping("/api/households/{householdId}/progress")
public class ProgressController {
  private final ProgressService progressService;
  private final ProgressMomentsService momentsService;
  private final ProgressDetailsService detailsService;
  private final ProgressWallsService wallsService;
  private final ProgressStoriesService storiesService;
  private final QuestService questService;

  public ProgressController(
      ProgressService progressService,
      ProgressMomentsService momentsService,
      ProgressDetailsService detailsService,
      ProgressWallsService wallsService,
      ProgressStoriesService storiesService,
      QuestService questService) {
    this.progressService = progressService;
    this.momentsService = momentsService;
    this.detailsService = detailsService;
    this.wallsService = wallsService;
    this.storiesService = storiesService;
    this.questService = questService;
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

  /** The viewer's medals: centrepiece, shelves, closest to next and still to earn. */
  @GetMapping("/trophy-case")
  public ProgressTrophyCaseResponse trophyCase(
      @PathVariable UUID householdId, Authentication authentication) {
    return detailsService.trophyCase(householdId, authentication);
  }

  /** The title picker. */
  @GetMapping("/titles")
  public ProgressTitlesResponse titles(
      @PathVariable UUID householdId, Authentication authentication) {
    return detailsService.titles(householdId, authentication);
  }

  /** Wears an unlocked title (400 if it isn't); a null or blank key wears the suggested one. */
  @PutMapping("/titles/chosen")
  public ProgressTitlesResponse chooseTitle(
      @PathVariable UUID householdId,
      @RequestBody(required = false) ProgressChooseTitleRequest request,
      Authentication authentication) {
    return detailsService.chooseTitle(
        householdId, authentication, request == null ? null : request.key());
  }

  /** Last month's Wall of Fame, and the Wall of Shame while the household has it on. */
  @GetMapping("/walls")
  public ProgressWallsResponse walls(
      @PathVariable UUID householdId, Authentication authentication) {
    return wallsService.walls(householdId, authentication);
  }

  /** Every month's winners and all-time wins per person. */
  @GetMapping("/hall-of-fame")
  public ProgressHallOfFameResponse hallOfFame(
      @PathVariable UUID householdId, Authentication authentication) {
    return wallsService.hallOfFame(householdId, authentication);
  }

  /** A housemate's public card; 404 when they aren't an active member here. */
  @GetMapping("/housemate/{memberId}")
  public ProgressHousemateResponse housemate(
      @PathVariable UUID householdId, @PathVariable UUID memberId, Authentication authentication) {
    return detailsService.housemate(householdId, memberId, authentication);
  }

  /** The one-time Welcome to Progress; {@code show} is false once it was finished or skipped. */
  @GetMapping("/welcome")
  public ProgressWelcomeResponse welcome(
      @PathVariable UUID householdId, Authentication authentication) {
    return storiesService.welcome(householdId, authentication);
  }

  /**
   * Marks the Welcome seen (idempotent) and, the first time, baselines the recap and the moments to
   * what it showed: {@code keys} are its level and medals in the moments ack format, {@code week}
   * the closed week it covered.
   */
  @PostMapping("/welcome/seen")
  public ResponseEntity<Void> welcomeSeen(
      @PathVariable UUID householdId,
      @RequestBody(required = false) ProgressWelcomeSeenRequest request,
      Authentication authentication) {
    storiesService.markWelcomeSeen(
        householdId,
        authentication,
        request == null ? null : request.keys(),
        request == null ? null : request.week());
    return ResponseEntity.noContent().build();
  }

  /** The viewer's weekly quests (generated on first read), with the nudge and the Quest medal. */
  @GetMapping("/quests")
  public ProgressQuestsResponse quests(
      @PathVariable UUID householdId, Authentication authentication) {
    return questService.quests(householdId, authentication);
  }

  /** The Monday recap of the latest closed week, or {@code recap: null} when there is none. */
  @GetMapping("/recap")
  public ProgressRecapResponse recap(
      @PathVariable UUID householdId, Authentication authentication) {
    return storiesService.recap(householdId, authentication);
  }

  /** Marks a recap seen, capped at the viewer's latest closed week. */
  @PostMapping("/recap/seen")
  public ResponseEntity<Void> recapSeen(
      @PathVariable UUID householdId,
      @RequestBody(required = false) ProgressRecapSeenRequest request,
      Authentication authentication) {
    storiesService.markRecapSeen(
        householdId, authentication, request == null ? null : request.week());
    return ResponseEntity.noContent().build();
  }

  /** Dismisses the streak-at-risk banner for the week that closes next. */
  @PostMapping("/risk/dismiss")
  public ResponseEntity<Void> dismissRisk(
      @PathVariable UUID householdId, Authentication authentication) {
    storiesService.dismissRisk(householdId, authentication);
    return ResponseEntity.noContent().build();
  }
}
