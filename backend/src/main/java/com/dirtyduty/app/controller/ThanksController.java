package com.dirtyduty.app.controller;

import com.dirtyduty.app.dto.progress.ThanksRequest;
import com.dirtyduty.app.dto.progress.ThanksSummary;
import com.dirtyduty.app.dto.progress.ThanksTodayResponse;
import com.dirtyduty.app.progress.ThanksService;
import java.util.UUID;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** Thanks (Progress phase 7). 404 while the household's Progress is off, 403 for non-members. */
@RestController
public class ThanksController {
  private final ThanksService thanksService;

  public ThanksController(ThanksService thanksService) {
    this.thanksService = thanksService;
  }

  /** Sends a sticker; returns the source's updated thanks summary. */
  @PostMapping("/api/households/{householdId}/thanks")
  public ThanksSummary send(
      @PathVariable UUID householdId,
      @RequestBody(required = false) ThanksRequest request,
      Authentication authentication) {
    return thanksService.send(householdId, authentication, request);
  }

  /** Who thanked the viewer today, for Home's card. */
  @GetMapping("/api/households/{householdId}/progress/thanks/today")
  public ThanksTodayResponse today(@PathVariable UUID householdId, Authentication authentication) {
    return thanksService.today(householdId, authentication);
  }
}
