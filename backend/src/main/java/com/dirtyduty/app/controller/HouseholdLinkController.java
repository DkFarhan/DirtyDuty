package com.dirtyduty.app.controller;

import com.dirtyduty.app.dto.household.HouseholdLinkJoinResponse;
import com.dirtyduty.app.dto.household.HouseholdLinkPreviewResponse;
import com.dirtyduty.app.dto.household.HouseholdLinkTokenRequest;
import com.dirtyduty.app.security.ClientIps;
import com.dirtyduty.app.service.HouseholdInviteLinkService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Opening a household link. The token travels in the body, not the path, so it stays out of request
 * logs.
 */
@RestController
@RequestMapping("/api/household-links")
public class HouseholdLinkController {

  private final HouseholdInviteLinkService inviteLinkService;

  public HouseholdLinkController(HouseholdInviteLinkService inviteLinkService) {
    this.inviteLinkService = inviteLinkService;
  }

  /**
   * Public (no sign-in): household name and active member count; signed in, also whether the caller
   * is already a member. Rate-limited per IP.
   */
  @PostMapping("/preview")
  public HouseholdLinkPreviewResponse preview(
      @RequestBody HouseholdLinkTokenRequest request,
      Authentication authentication,
      HttpServletRequest httpRequest) {
    inviteLinkService.checkPreviewRate(ClientIps.of(httpRequest));
    return inviteLinkService.preview(request.token(), authentication);
  }

  @PostMapping("/join")
  public HouseholdLinkJoinResponse join(
      @RequestBody HouseholdLinkTokenRequest request,
      Authentication authentication,
      HttpServletRequest httpRequest) {
    inviteLinkService.checkJoinRate(authentication, ClientIps.of(httpRequest));
    return inviteLinkService.join(request.token(), authentication);
  }
}
