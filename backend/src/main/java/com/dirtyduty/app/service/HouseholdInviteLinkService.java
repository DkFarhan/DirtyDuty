package com.dirtyduty.app.service;

import com.dirtyduty.app.activity.ActivityDetails;
import com.dirtyduty.app.activity.ActivityEntity;
import com.dirtyduty.app.activity.ActivityRecorder;
import com.dirtyduty.app.activity.ActivityType;
import com.dirtyduty.app.analytics.ProductEvents;
import com.dirtyduty.app.dto.household.HouseholdInviteLinkResponse;
import com.dirtyduty.app.dto.household.HouseholdLinkJoinResponse;
import com.dirtyduty.app.dto.household.HouseholdLinkPreviewResponse;
import com.dirtyduty.app.entity.Household;
import com.dirtyduty.app.entity.HouseholdMembership;
import com.dirtyduty.app.entity.User;
import com.dirtyduty.app.entity.enums.HouseholdRole;
import com.dirtyduty.app.entity.enums.MembershipStatus;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.HouseholdLinkRateLimitException;
import com.dirtyduty.app.exception.InvalidHouseholdLinkException;
import com.dirtyduty.app.mapper.HouseholdMapper;
import com.dirtyduty.app.notification.NotificationEvent;
import com.dirtyduty.app.notification.NotificationEventService;
import com.dirtyduty.app.repository.HouseholdMembershipRepository;
import com.dirtyduty.app.repository.HouseholdRepository;
import com.dirtyduty.app.repository.UserRepository;
import com.dirtyduty.app.security.ClientIps;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * One reusable invite link per household.
 *
 * <p>The token is HMAC(secret, household id, link version), so it is never stored: any member can
 * be shown it again, and only its SHA-256 sits in {@code households.invite_link_hash} for lookup.
 * Resetting bumps the version, which changes the token and its hash, so the old link stops working.
 * Rotating the secret also retires every link; the next "get link" rewrites the hash.
 *
 * <p>Lock order matches the code join: household row, then user, then membership.
 */
@Service
public class HouseholdInviteLinkService {

  static final int MIN_SECRET_LENGTH = 32;
  private static final Pattern TOKEN_FORMAT = Pattern.compile("^[A-Za-z0-9_-]{43}$");
  private static final String HMAC_CONTEXT = "household-invite-link:v1:";

  private final JdbcTemplate jdbc;
  private final HouseholdRepository householdRepository;
  private final HouseholdMembershipRepository householdMembershipRepository;
  private final UserRepository userRepository;
  private final MembershipExitCleanupService membershipExitCleanupService;
  private final NotificationEventService notificationEventService;
  private final ObjectProvider<OccurrenceService> occurrenceService;
  private final MembershipNotices notices;
  private final PersistentAuthRateLimiter rateLimiter;
  private final ProductEvents productEvents;
  private final ActivityRecorder activity;
  private final AutomaticTurnChanges turnChanges;
  private final byte[] secret;
  private final String appBaseUrl;

  public HouseholdInviteLinkService(
      JdbcTemplate jdbc,
      HouseholdRepository householdRepository,
      HouseholdMembershipRepository householdMembershipRepository,
      UserRepository userRepository,
      MembershipExitCleanupService membershipExitCleanupService,
      NotificationEventService notificationEventService,
      ObjectProvider<OccurrenceService> occurrenceService,
      MembershipNotices notices,
      PersistentAuthRateLimiter rateLimiter,
      ProductEvents productEvents,
      ActivityRecorder activity,
      AutomaticTurnChanges turnChanges,
      @Value("${app.households.invite-link-secret:}") String secret,
      @Value("${app.base-url}") String appBaseUrl) {
    if (secret == null || secret.length() < MIN_SECRET_LENGTH) {
      throw new IllegalStateException(
          "Household invite links require HOUSEHOLD_INVITE_LINK_SECRET of at least "
              + MIN_SECRET_LENGTH
              + " characters.");
    }
    this.jdbc = jdbc;
    this.householdRepository = householdRepository;
    this.householdMembershipRepository = householdMembershipRepository;
    this.userRepository = userRepository;
    this.membershipExitCleanupService = membershipExitCleanupService;
    this.notificationEventService = notificationEventService;
    this.occurrenceService = occurrenceService;
    this.notices = notices;
    this.rateLimiter = rateLimiter;
    this.productEvents = productEvents;
    this.activity = activity;
    this.turnChanges = turnChanges;
    this.secret = secret.getBytes(StandardCharsets.UTF_8);
    this.appBaseUrl =
        appBaseUrl.endsWith("/") ? appBaseUrl.substring(0, appBaseUrl.length() - 1) : appBaseUrl;
  }

  /** Any active member gets the household's current link. */
  @Transactional
  public HouseholdInviteLinkResponse getLink(UUID householdId, Authentication authentication) {
    User user = resolveUser(authentication);
    // Under the household lock, like removeMember and resetLink: a member removed (and a reset
    // made) while this runs is seen before any token is handed out. Only the household row is
    // locked here, so this adds no new lock-order edge.
    membershipExitCleanupService.lockHousehold(householdId);
    requireActiveMembership(householdId, user.getId());
    LinkState state = readLinkState(householdId).orElseThrow(this::notMember);
    String token = deriveToken(householdId, state.version());
    String hash = hashToken(token);
    if (!hash.equals(state.hash())) {
      // First request (or a rotated secret): store the hash for lookup when the link is opened.
      jdbc.update("UPDATE households SET invite_link_hash=? WHERE id=?", hash, householdId);
    }
    return response(token);
  }

  /** Owners and admins replace the link; the old one stops working at once. Nobody is removed. */
  @Transactional
  public HouseholdInviteLinkResponse resetLink(UUID householdId, Authentication authentication) {
    membershipExitCleanupService.lockHousehold(householdId);
    User user = resolveUser(authentication);
    HouseholdMembership membership = requireActiveMembership(householdId, user.getId());
    if (membership.getRole() != HouseholdRole.OWNER
        && membership.getRole() != HouseholdRole.ADMIN) {
      throw new HouseholdAccessDeniedException("Only owners and admins can reset the invite link.");
    }
    Integer version =
        jdbc.queryForObject(
            "UPDATE households SET invite_link_version = invite_link_version + 1 WHERE id=?"
                + " RETURNING invite_link_version",
            Integer.class,
            householdId);
    String token = deriveToken(householdId, version);
    jdbc.update(
        "UPDATE households SET invite_link_hash=? WHERE id=?", hashToken(token), householdId);
    // That it was reset, never the link.
    activity.record(
        householdId,
        user.getId(),
        ActivityType.INVITE_LINK_RESET,
        ActivityEntity.HOUSEHOLD,
        householdId,
        ActivityDetails.none());
    return response(token);
  }

  /**
   * Public: the household's name and active member count. A signed-in caller also learns whether
   * they are already an active member, so the page can say so before they tap Join.
   */
  @Transactional(readOnly = true)
  public HouseholdLinkPreviewResponse preview(String token, Authentication authentication) {
    LinkTarget target = findTarget(token).orElseThrow(InvalidHouseholdLinkException::new);
    Long count =
        jdbc.queryForObject(
            "SELECT COUNT(*) FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
            Long.class,
            target.householdId());
    long activeMembers = count == null ? 0 : count;
    if (!isSignedIn(authentication)) {
      return new HouseholdLinkPreviewResponse(target.name(), activeMembers);
    }
    Boolean member =
        jdbc.queryForObject(
            """
            SELECT EXISTS (
              SELECT 1 FROM household_memberships m
              JOIN users u ON u.id = m.user_id
              WHERE m.household_id=? AND m.status='ACTIVE' AND LOWER(u.email)=LOWER(?)
            )
            """,
            Boolean.class,
            target.householdId(),
            authentication.getName());
    boolean alreadyMember = Boolean.TRUE.equals(member);
    return new HouseholdLinkPreviewResponse(
        target.name(), activeMembers, alreadyMember, alreadyMember ? target.householdId() : null);
  }

  private static boolean isSignedIn(Authentication authentication) {
    return authentication != null
        && authentication.isAuthenticated()
        && !(authentication
            instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)
        && authentication.getName() != null;
  }

  /**
   * Joins the signed-in person as a MEMBER. Idempotent: an active member gets {@code
   * alreadyMember}. A removed person is refused with the generic answer until the link is reset.
   */
  @Transactional
  public HouseholdLinkJoinResponse join(String token, Authentication authentication) {
    User user = resolveUser(authentication);
    UUID householdId =
        findTarget(token)
            .map(LinkTarget::householdId)
            .orElseThrow(InvalidHouseholdLinkException::new);
    if (!membershipExitCleanupService.tryLockHousehold(householdId)) {
      throw new InvalidHouseholdLinkException();
    }
    // Check again under the lock: a reset that committed while we waited retires this token.
    LinkTarget target =
        findTarget(token)
            .filter(found -> found.householdId().equals(householdId))
            .orElseThrow(InvalidHouseholdLinkException::new);

    if (!membershipExitCleanupService.lockActiveUser(user.getId())) {
      throw new HouseholdAccessDeniedException("Authenticated user is unavailable.");
    }
    Household household =
        householdRepository.findById(householdId).orElseThrow(InvalidHouseholdLinkException::new);
    HouseholdMembership membership =
        householdMembershipRepository
            .findByHousehold_IdAndUser_Id(householdId, user.getId())
            .orElse(null);
    if (membership != null && membership.getStatus() == MembershipStatus.ACTIVE) {
      return new HouseholdLinkJoinResponse(
          HouseholdMapper.toResponse(household, membership.getRole()), true);
    }
    if (membership != null && membership.getStatus() == MembershipStatus.REMOVED) {
      int removedAt =
          membership.getRemovedAtLinkVersion() == null ? 1 : membership.getRemovedAtLinkVersion();
      if (removedAt >= target.version()) {
        throw new InvalidHouseholdLinkException();
      }
    }

    boolean rejoining = membership != null;
    if (membership == null) {
      membership = new HouseholdMembership();
      membership.setHousehold(household);
      membership.setUser(user);
    }
    OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
    membership.setRole(HouseholdRole.MEMBER);
    membership.setStatus(MembershipStatus.ACTIVE);
    membership.setJoinedAt(now);
    membership.setLeftAt(null);
    membership.setRemovedAtLinkVersion(null);
    householdMembershipRepository.save(membership);
    // In a household again: an earlier exit no longer explains anything.
    membershipExitCleanupService.clearExit(user.getId());
    productEvents.joinedHousehold(user.getId(), householdId, false);
    // Chores shared with everyone take the new member in now (level), not on the next pass.
    // Anyone whose next turn moved because of that is told (not the person joining).
    householdMembershipRepository.flush();
    activity.record(
        householdId,
        user.getId(),
        rejoining ? ActivityType.MEMBER_REJOINED : ActivityType.MEMBER_JOINED,
        ActivityEntity.HOUSEHOLD_MEMBERSHIP,
        user.getId(),
        ActivityDetails.about(user.getId()));
    Map<UUID, Map<UUID, MembershipNotices.Turn>> turnsBefore = notices.nextTurns(householdId);
    Map<UUID, AutomaticTurnChanges.Turn> upcomingBefore = turnChanges.upcoming(householdId);
    occurrenceService.getObject().generateHousehold(householdId);
    turnChanges.record(householdId, upcomingBefore, ActivityDetails.Reason.MEMBER_JOINED);
    notices.turnsMoved(
        householdId, turnsBefore, notices.nextTurns(householdId), Set.of(user.getId()));

    List<UUID> otherMembers =
        householdMembershipRepository
            .findByHousehold_IdAndStatus(householdId, MembershipStatus.ACTIVE)
            .stream()
            .map(HouseholdMembership::getUser)
            .map(User::getId)
            .filter(memberId -> !memberId.equals(user.getId()))
            .toList();
    // A link has no inviter, so there is no INVITE_ACCEPTED: only the household hears about it.
    notificationEventService.publish(
        new NotificationEvent(
            "HOUSEHOLD_JOINED",
            user.getId(),
            householdId,
            "HOUSEHOLD",
            householdId,
            "HOUSEHOLD_UPDATE",
            Map.of(),
            otherMembers));
    return new HouseholdLinkJoinResponse(
        HouseholdMapper.toResponse(household, HouseholdRole.MEMBER), false);
  }

  /** Per-IP limit on the public preview, the same store as the auth endpoints. */
  public void checkPreviewRate(String sourceIp) {
    String ip = ClientIps.key(sourceIp);
    boolean shortWindow =
        rateLimiter.allow("HOUSEHOLD_LINK_PREVIEW_IP", ip, 30, Duration.ofMinutes(10));
    boolean daily =
        rateLimiter.allow("HOUSEHOLD_LINK_PREVIEW_IP_DAILY", ip, 300, Duration.ofDays(1));
    if (!shortWindow || !daily) {
      throw new HouseholdLinkRateLimitException();
    }
  }

  /** Per-account and per-IP limits on joining by link. */
  public void checkJoinRate(Authentication authentication, String sourceIp) {
    String account = authentication == null ? "anonymous" : authentication.getName();
    boolean perAccount =
        rateLimiter.allow("HOUSEHOLD_LINK_JOIN_ACCOUNT", account, 20, Duration.ofHours(1));
    boolean perIp =
        rateLimiter.allow(
            "HOUSEHOLD_LINK_JOIN_IP", ClientIps.key(sourceIp), 60, Duration.ofHours(1));
    if (!perAccount || !perIp) {
      throw new HouseholdLinkRateLimitException();
    }
  }

  String deriveToken(UUID householdId, int version) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      byte[] digest =
          mac.doFinal(
              (HMAC_CONTEXT + householdId + ":" + version).getBytes(StandardCharsets.UTF_8));
      return Base64.getUrlEncoder().withoutPadding().encodeToString(digest);
    } catch (GeneralSecurityException exception) {
      throw new IllegalStateException("Unable to derive the household invite link.", exception);
    }
  }

  static String hashToken(String token) {
    try {
      byte[] hash =
          MessageDigest.getInstance("SHA-256").digest(token.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (GeneralSecurityException exception) {
      throw new IllegalStateException("SHA-256 is unavailable.", exception);
    }
  }

  private Optional<LinkTarget> findTarget(String token) {
    if (token == null || !TOKEN_FORMAT.matcher(token).matches()) {
      return Optional.empty();
    }
    return jdbc
        .query(
            "SELECT id, name, invite_link_version FROM households WHERE invite_link_hash=?",
            (rs, row) ->
                new LinkTarget(
                    rs.getObject("id", UUID.class),
                    rs.getString("name"),
                    rs.getInt("invite_link_version")),
            hashToken(token))
        .stream()
        .findFirst()
        // The stored hash can outlive a secret rotation; only a token derivable now is valid.
        .filter(
            target ->
                MessageDigest.isEqual(
                    deriveToken(target.householdId(), target.version())
                        .getBytes(StandardCharsets.UTF_8),
                    token.getBytes(StandardCharsets.UTF_8)));
  }

  private Optional<LinkState> readLinkState(UUID householdId) {
    return jdbc
        .query(
            "SELECT invite_link_version, invite_link_hash FROM households WHERE id=?",
            (rs, row) ->
                new LinkState(rs.getInt("invite_link_version"), rs.getString("invite_link_hash")),
            householdId)
        .stream()
        .findFirst();
  }

  private HouseholdInviteLinkResponse response(String token) {
    return new HouseholdInviteLinkResponse(appBaseUrl + "/join/" + token, token);
  }

  private HouseholdMembership requireActiveMembership(UUID householdId, UUID userId) {
    return householdMembershipRepository
        .findByHousehold_IdAndUser_Id(householdId, userId)
        .filter(membership -> membership.getStatus() == MembershipStatus.ACTIVE)
        .orElseThrow(this::notMember);
  }

  private HouseholdAccessDeniedException notMember() {
    return new HouseholdAccessDeniedException("You are not an active member of this household.");
  }

  private User resolveUser(Authentication authentication) {
    if (authentication == null || authentication.getName() == null) {
      throw new HouseholdAccessDeniedException("Authentication is required.");
    }
    return userRepository
        .findByEmailIgnoreCase(authentication.getName())
        .orElseThrow(
            () -> new HouseholdAccessDeniedException("Authenticated user is unavailable."));
  }

  private record LinkState(int version, String hash) {}

  private record LinkTarget(UUID householdId, String name, int version) {}
}
