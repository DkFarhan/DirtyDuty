package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ThanksRequest;
import com.dirtyduty.app.dto.progress.ThanksSummary;
import com.dirtyduty.app.dto.progress.ThanksTodayResponse;
import com.dirtyduty.app.exception.DuplicateResourceException;
import com.dirtyduty.app.exception.HouseholdAccessDeniedException;
import com.dirtyduty.app.exception.InvalidHouseholdException;
import com.dirtyduty.app.exception.ResourceNotFoundException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Thanks (system plan §8): sending a sticker for a finished chore or a fixed Board problem, the
 * thanks summaries on read models, and today's received thanks. The daily push lives in {@link
 * ThanksPushService}; medals and the push are handled after the send commits ({@link
 * ProgressThanksListener}).
 *
 * <p>Rules, all checked here so the client never repeats them ({@code canThank}): the source is a
 * current completion (its occurrence still COMPLETED, the latest attempt) or a fixed PROBLEM post,
 * finished today or yesterday in the household's time zone (so open until the end of the day after
 * it was done, {@link #windowStart}); the sender is an active member; one thanks per sender per
 * source; the sticker is in the source's set. A completion's thanks go to everyone credited with it
 * ({@code completion_credits}) who is still an active member, except the sender: one row each, so
 * each of them receives it; a fix's to whoever fixed it.
 */
@Service
public class ThanksService {
  public static final String COMPLETION = "COMPLETION";
  public static final String BOARD_FIX = "BOARD_FIX";
  static final String ALREADY_THANKED = "You've already thanked them for this.";
  static final String OUTSIDE_WINDOW =
      "Thanks can be sent until the end of the day after it's done.";

  private final JdbcTemplate jdbc;
  private final ProgressService progressService;
  private final ApplicationEventPublisher events;
  private final Clock clock;

  public ThanksService(
      JdbcTemplate jdbc,
      ProgressService progressService,
      ApplicationEventPublisher events,
      Clock clock) {
    this.jdbc = jdbc;
    this.progressService = progressService;
    this.events = events;
    this.clock = clock;
  }

  /** A finished chore or fix as Thanks sees it. */
  record Source(
      String type,
      UUID id,
      UUID recipientId,
      String recipientName,
      String recipientAvatar,
      OffsetDateTime finishedAt,
      StickerCatalog.StickerSet set,
      String title,
      List<UUID> credited) {
    /** Who a thanks from {@code sender} goes to: everyone credited who is a member, but them. */
    List<UUID> recipientsFor(UUID sender, Set<UUID> members) {
      return credited.stream().filter(id -> !id.equals(sender) && members.contains(id)).toList();
    }
  }

  /** Published after a thanks row is inserted; handled after the commit. */
  public record ThanksSentEvent(UUID thanksId, UUID householdId, UUID senderId, UUID recipientId) {}

  // ---- Send ------------------------------------------------------------------------------------

  @Transactional
  public ThanksSummary send(
      UUID householdId, Authentication authentication, ThanksRequest request) {
    UUID senderId = progressService.requireActiveMember(householdId, authentication);
    progressService.requireEnabled(householdId);
    if (request == null
        || request.sourceId() == null
        || request.stickerKey() == null
        || !(COMPLETION.equals(request.sourceType()) || BOARD_FIX.equals(request.sourceType()))) {
      throw new InvalidHouseholdException("Pick a chore or a fixed problem, and a sticker.");
    }
    // Household row first, like every household write (see ProgressScoringService.lockAndLoad).
    if (jdbc.queryForList(
            "SELECT id FROM households WHERE id=? FOR KEY SHARE", UUID.class, householdId)
        .isEmpty()) {
      throw new ResourceNotFoundException(ProgressService.NOT_ENABLED);
    }
    // The sender may have left while this waited for the lock.
    Set<UUID> members = activeMembers(householdId);
    if (!members.contains(senderId)) {
      throw new HouseholdAccessDeniedException("You are not an ACTIVE household member.");
    }
    jdbc.query(
        "SELECT pg_advisory_xact_lock_shared(hashtextextended(?, 0))",
        rs -> {},
        ProgressScoringService.questLock(
            householdId,
            senderId,
            ProgressWeeks.openWeek(clock.instant(), householdZone(householdId))));
    // FOR SHARE: a reopen or delete of the source waits for this insert, so its trigger sees it.
    Source source =
        loadSources(householdId, request.sourceType(), List.of(request.sourceId()), true)
            .get(request.sourceId());
    if (source == null) {
      throw new ResourceNotFoundException(
          COMPLETION.equals(request.sourceType())
              ? "That chore isn't done, or it's gone."
              : "That problem isn't fixed, or it's gone.");
    }
    if (source.credited().isEmpty()) {
      throw new InvalidHouseholdException("They're no longer in this household.");
    }
    if (source.credited().equals(List.of(senderId))) {
      throw new InvalidHouseholdException("You can't thank yourself.");
    }
    if (!withinWindow(source.finishedAt(), householdZone(householdId))) {
      throw new InvalidHouseholdException(OUTSIDE_WINDOW);
    }
    List<UUID> recipients = source.recipientsFor(senderId, members);
    if (recipients.isEmpty()) {
      throw new InvalidHouseholdException("They're no longer in this household.");
    }
    if (!source.set().stickers().contains(request.stickerKey())) {
      throw new InvalidHouseholdException("That sticker isn't in this chore's set.");
    }
    if (Boolean.TRUE.equals(
        jdbc.queryForObject(
            """
                SELECT EXISTS (SELECT 1 FROM thanks
                               WHERE source_type=? AND source_id=? AND sender_user_id=?)
                """,
            Boolean.class,
            source.type(),
            source.id(),
            senderId))) {
      throw new DuplicateResourceException(ALREADY_THANKED);
    }
    // One row per recipient. A concurrent send by the same sender inserts the same rows: this one
    // then waits on them and inserts nothing, and is answered as a repeat.
    OffsetDateTime sentAt = now();
    Map<UUID, UUID> inserted = new LinkedHashMap<>();
    for (UUID recipient : recipients) {
      jdbc.queryForList(
              """
                  INSERT INTO thanks
                      (household_id, sender_user_id, recipient_user_id, source_type, source_id,
                       sticker_key, created_at)
                  VALUES (?, ?, ?, ?, ?, ?, ?)
                  ON CONFLICT (source_type, source_id, sender_user_id, recipient_user_id)
                      DO NOTHING
                  RETURNING id
                  """,
              UUID.class,
              householdId,
              senderId,
              recipient,
              source.type(),
              source.id(),
              request.stickerKey(),
              sentAt)
          .forEach(id -> inserted.put(id, recipient));
    }
    if (inserted.isEmpty()) {
      throw new DuplicateResourceException(ALREADY_THANKED);
    }
    inserted.forEach(
        (thanksId, recipient) ->
            events.publishEvent(new ThanksSentEvent(thanksId, householdId, senderId, recipient)));
    return summarise(householdId, senderId, Map.of(source.id(), source)).get(source.id());
  }

  // ---- Read models -----------------------------------------------------------------------------

  /**
   * Thanks summaries for completed occurrences, keyed by occurrence (assignment) id. Empty while
   * Progress is off. Four queries whatever the number of occurrences.
   */
  @Transactional(readOnly = true)
  public Map<UUID, ThanksSummary> forOccurrences(
      UUID householdId, UUID viewerId, Collection<UUID> assignmentIds) {
    if (assignmentIds.isEmpty() || !enabled(householdId)) {
      return Map.of();
    }
    Map<UUID, UUID> completionByAssignment = new HashMap<>();
    Map<UUID, Source> sources = new LinkedHashMap<>();
    jdbc.query(
        """
            SELECT DISTINCT ON (a.id) a.id AS assignment_id, c.id, c.completed_by_user_id,
                   CASE WHEN u.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=a.household_id AND fm.user_id=u.id AND fm.status='ACTIVE' OFFSET 0) THEN u.display_name ELSE 'Former member' END AS display_name,
                   u.avatar_url, c.completed_at, a.title_snapshot,
                   cat.name AS category_name,
                   ARRAY(SELECT cr.user_id FROM completion_credits cr
                         WHERE cr.completion_id=c.id ORDER BY cr.user_id) AS credited
            FROM chore_assignments a
            JOIN chore_completions c ON c.assignment_id=a.id
            JOIN chores ch ON ch.id=a.chore_id
            LEFT JOIN chore_categories cat ON cat.id=ch.category_id
            LEFT JOIN users u ON u.id=c.completed_by_user_id
            WHERE a.household_id=? AND a.id = ANY(CAST(? AS uuid[])) AND a.status='COMPLETED'
            ORDER BY a.id, c.attempt_number DESC
            """,
        rs -> {
          Source source = completionSource(rs);
          sources.put(source.id(), source);
          completionByAssignment.put(rs.getObject("assignment_id", UUID.class), source.id());
        },
        householdId,
        uuidArray(assignmentIds));
    Map<UUID, ThanksSummary> byCompletion = summarise(householdId, viewerId, sources);
    Map<UUID, ThanksSummary> byAssignment = new HashMap<>();
    completionByAssignment.forEach(
        (assignmentId, completionId) -> {
          ThanksSummary summary = byCompletion.get(completionId);
          if (summary != null) {
            byAssignment.put(assignmentId, summary);
          }
        });
    return byAssignment;
  }

  /**
   * Thanks summaries for completions, keyed by completion id (current ones only: a household job's
   * last completion). Empty while Progress is off.
   */
  @Transactional(readOnly = true)
  public Map<UUID, ThanksSummary> forCompletions(
      UUID householdId, UUID viewerId, Collection<UUID> completionIds) {
    if (completionIds.isEmpty() || !enabled(householdId)) {
      return Map.of();
    }
    return summarise(
        householdId, viewerId, loadSources(householdId, COMPLETION, completionIds, false));
  }

  /** Thanks summaries for fixed Board problems, keyed by post id. Empty while Progress is off. */
  @Transactional(readOnly = true)
  public Map<UUID, ThanksSummary> forBoardPosts(
      UUID householdId, UUID viewerId, Collection<UUID> postIds) {
    if (postIds.isEmpty() || !enabled(householdId)) {
      return Map.of();
    }
    return summarise(householdId, viewerId, loadSources(householdId, BOARD_FIX, postIds, false));
  }

  /** Today's thanks for the viewer here (household time). 404 while Progress is off. */
  @Transactional(readOnly = true)
  public ThanksTodayResponse today(UUID householdId, Authentication authentication) {
    UUID viewerId = progressService.requireActiveMember(householdId, authentication);
    ZoneId zone = ProgressScoringService.zone(progressService.requireEnabled(householdId));
    LocalDate today = LocalDate.ofInstant(clock.instant(), zone);
    Instant from = today.atStartOfDay(zone).toInstant();
    Instant until = today.plusDays(1).atStartOfDay(zone).toInstant();

    Map<UUID, ThanksSummary.Person> senders = new LinkedHashMap<>();
    Map<String, ThanksTodayResponse.Source> sources = new LinkedHashMap<>();
    Map<String, Integer> stickerCounts = new LinkedHashMap<>();
    jdbc.query(
        """
            SELECT t.sender_user_id, CASE WHEN u.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=t.household_id AND fm.user_id=u.id AND fm.status='ACTIVE' OFFSET 0) THEN u.display_name ELSE 'Former member' END AS display_name,
                   u.avatar_url, t.source_type, t.source_id,
                   t.sticker_key,
                   CASE t.source_type
                       WHEN 'COMPLETION' THEN (SELECT a.title_snapshot FROM chore_completions c
                                               JOIN chore_assignments a ON a.id=c.assignment_id
                                               WHERE c.id=t.source_id)
                       ELSE (SELECT p.title FROM board_posts p WHERE p.id=t.source_id)
                   END AS title
            FROM thanks t
            JOIN users u ON u.id=t.sender_user_id
            WHERE t.recipient_user_id=? AND t.household_id=?
              AND t.created_at >= ? AND t.created_at < ?
            ORDER BY t.created_at, t.id
            """,
        rs -> {
          UUID sender = rs.getObject("sender_user_id", UUID.class);
          senders.putIfAbsent(
              sender,
              new ThanksSummary.Person(
                  sender, rs.getString("display_name"), rs.getString("avatar_url")));
          String type = rs.getString("source_type");
          UUID sourceId = rs.getObject("source_id", UUID.class);
          sources.putIfAbsent(
              type + ":" + sourceId,
              new ThanksTodayResponse.Source(type, sourceId, rs.getString("title")));
          stickerCounts.merge(rs.getString("sticker_key"), 1, Integer::sum);
        },
        viewerId,
        householdId,
        utc(from),
        utc(until));
    return new ThanksTodayResponse(
        senders.size(),
        List.copyOf(senders.values()),
        List.copyOf(sources.values()),
        byCountThenFirst(stickerCounts));
  }

  // ---- Internals -------------------------------------------------------------------------------

  private Map<UUID, Source> loadSources(
      UUID householdId, String type, Collection<UUID> ids, boolean lock) {
    Map<UUID, Source> sources = new LinkedHashMap<>();
    if (COMPLETION.equals(type)) {
      // Current only: the latest attempt on an occurrence that is still COMPLETED.
      jdbc.query(
          """
              SELECT c.id, c.completed_by_user_id, CASE WHEN u.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=c.household_id AND fm.user_id=u.id AND fm.status='ACTIVE' OFFSET 0) THEN u.display_name ELSE 'Former member' END AS display_name,
                     u.avatar_url, c.completed_at,
                     a.title_snapshot, cat.name AS category_name,
                     ARRAY(SELECT cr.user_id FROM completion_credits cr
                           WHERE cr.completion_id=c.id ORDER BY cr.user_id) AS credited
              FROM chore_completions c
              JOIN chore_assignments a ON a.id=c.assignment_id AND a.status='COMPLETED'
              JOIN chores ch ON ch.id=a.chore_id
              LEFT JOIN chore_categories cat ON cat.id=ch.category_id
              LEFT JOIN users u ON u.id=c.completed_by_user_id
              WHERE c.household_id=? AND c.id = ANY(CAST(? AS uuid[]))
                AND NOT EXISTS (SELECT 1 FROM chore_completions later
                                WHERE later.assignment_id=c.assignment_id
                                  AND later.attempt_number > c.attempt_number)
              """
              + (lock ? " FOR SHARE OF c, a" : ""),
          rs -> {
            Source source = completionSource(rs);
            sources.put(source.id(), source);
          },
          householdId,
          uuidArray(ids));
    } else {
      jdbc.query(
          """
              SELECT p.id, p.fixed_by_user_id, CASE WHEN u.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=p.household_id AND fm.user_id=u.id AND fm.status='ACTIVE' OFFSET 0) THEN u.display_name ELSE 'Former member' END AS display_name,
                     u.avatar_url, p.fixed_at, p.title
              FROM board_posts p
              LEFT JOIN users u ON u.id=p.fixed_by_user_id
              WHERE p.household_id=? AND p.id = ANY(CAST(? AS uuid[]))
                AND p.type='PROBLEM' AND p.fixed_at IS NOT NULL
              """
              + (lock ? " FOR SHARE OF p" : ""),
          rs -> {
            UUID id = rs.getObject("id", UUID.class);
            sources.put(
                id,
                new Source(
                    BOARD_FIX,
                    id,
                    rs.getObject("fixed_by_user_id", UUID.class),
                    rs.getString("display_name"),
                    rs.getString("avatar_url"),
                    rs.getObject("fixed_at", OffsetDateTime.class),
                    StickerCatalog.forBoardFix(),
                    rs.getString("title"),
                    rs.getObject("fixed_by_user_id") == null
                        ? List.of()
                        : List.of(rs.getObject("fixed_by_user_id", UUID.class))));
          },
          householdId,
          uuidArray(ids));
    }
    return sources;
  }

  private static Source completionSource(java.sql.ResultSet rs) throws java.sql.SQLException {
    String title = rs.getString("title_snapshot");
    return new Source(
        COMPLETION,
        rs.getObject("id", UUID.class),
        rs.getObject("completed_by_user_id", UUID.class),
        rs.getString("display_name"),
        rs.getString("avatar_url"),
        rs.getObject("completed_at", OffsetDateTime.class),
        StickerCatalog.forChore(title, rs.getString("category_name")),
        title,
        java.util.Arrays.stream((Object[]) rs.getArray("credited").getArray())
            .map(UUID.class::cast)
            .toList());
  }

  /** One query for the thanks on every source, one for the household's active members. */
  private Map<UUID, ThanksSummary> summarise(
      UUID householdId, UUID viewerId, Map<UUID, Source> sources) {
    if (sources.isEmpty()) {
      return Map.of();
    }
    record Row(UUID sourceId, ThanksSummary.Person sender, String sticker) {}
    Map<UUID, List<Row>> rows = new HashMap<>();
    jdbc.query(
        """
            SELECT t.source_id, t.sender_user_id, CASE WHEN u.id IS NULL THEN NULL WHEN EXISTS (SELECT 1 FROM household_memberships fm WHERE fm.household_id=t.household_id AND fm.user_id=u.id AND fm.status='ACTIVE' OFFSET 0) THEN u.display_name ELSE 'Former member' END AS display_name,
                   u.avatar_url, t.sticker_key
            FROM thanks t
            JOIN users u ON u.id=t.sender_user_id
            WHERE t.household_id=? AND t.source_type=? AND t.source_id = ANY(CAST(? AS uuid[]))
            ORDER BY t.created_at, t.id
            """,
        rs -> {
          UUID sourceId = rs.getObject("source_id", UUID.class);
          rows.computeIfAbsent(sourceId, id -> new ArrayList<>())
              .add(
                  new Row(
                      sourceId,
                      new ThanksSummary.Person(
                          rs.getObject("sender_user_id", UUID.class),
                          rs.getString("display_name"),
                          rs.getString("avatar_url")),
                      rs.getString("sticker_key")));
        },
        householdId,
        sources.values().iterator().next().type(),
        uuidArray(sources.keySet()));
    Set<UUID> members = activeMembers(householdId);
    boolean viewerMember = members.contains(viewerId);
    ZoneId zone = householdZone(householdId);

    Map<UUID, ThanksSummary> summaries = new HashMap<>();
    for (Source source : sources.values()) {
      // One row per recipient: a sender counts once.
      Set<UUID> seen = new HashSet<>();
      List<Row> thanks =
          rows.getOrDefault(source.id(), List.of()).stream()
              .filter(row -> seen.add(row.sender().userId()))
              .toList();
      Map<String, Integer> stickerCounts = new LinkedHashMap<>();
      String viewerSticker = null;
      for (Row row : thanks) {
        stickerCounts.merge(row.sticker(), 1, Integer::sum);
        if (row.sender().userId().equals(viewerId)) {
          viewerSticker = row.sticker();
        }
      }
      List<String> ranked = byCountThenFirst(stickerCounts);
      ThanksSummary.TopSticker top =
          ranked.isEmpty()
              ? null
              : new ThanksSummary.TopSticker(
                  ranked.getFirst(), stickerCounts.get(ranked.getFirst()));
      boolean canThank =
          viewerSticker == null
              && viewerMember
              && !source.recipientsFor(viewerId, members).isEmpty()
              && withinWindow(source.finishedAt(), zone);
      summaries.put(
          source.id(),
          new ThanksSummary(
              source.type(),
              source.id(),
              source.recipientId() == null
                  ? null
                  : new ThanksSummary.Person(
                      source.recipientId(), source.recipientName(), source.recipientAvatar()),
              thanks.size(),
              thanks.stream().map(Row::sender).toList(),
              top,
              viewerSticker != null,
              viewerSticker,
              canThank,
              source.set().key(),
              source.set().name(),
              source.set().stickers()));
    }
    return summaries;
  }

  /** Keys by count, most first; ties keep first-seen order. */
  private static List<String> byCountThenFirst(Map<String, Integer> counts) {
    List<String> keys = new ArrayList<>(counts.keySet());
    // Stable sort: equal counts keep their insertion (first sent) order.
    keys.sort((a, b) -> Integer.compare(counts.get(b), counts.get(a)));
    return List.copyOf(keys);
  }

  /**
   * The earliest finish that can still be thanked at {@code now}: the start of yesterday in the
   * household's time zone, so a chore stays thankable until the end of the day after it was done.
   */
  static Instant windowStart(Instant now, ZoneId zone) {
    return LocalDate.ofInstant(now, zone).minusDays(1).atStartOfDay(zone).toInstant();
  }

  private boolean withinWindow(OffsetDateTime finishedAt, ZoneId zone) {
    return finishedAt != null
        && !finishedAt.toInstant().isBefore(windowStart(clock.instant(), zone));
  }

  private ZoneId householdZone(UUID householdId) {
    return ProgressScoringService.zone(
        jdbc.query(
            "SELECT timezone FROM households WHERE id=?",
            rs -> rs.next() ? rs.getString(1) : null,
            householdId));
  }

  private boolean enabled(UUID householdId) {
    return Boolean.TRUE.equals(
        jdbc.query(
            "SELECT progress_enabled FROM households WHERE id=?",
            rs -> rs.next() ? rs.getBoolean(1) : Boolean.FALSE,
            householdId));
  }

  private Set<UUID> activeMembers(UUID householdId) {
    return new HashSet<>(
        jdbc.queryForList(
            "SELECT user_id FROM household_memberships WHERE household_id=? AND status='ACTIVE'",
            UUID.class,
            householdId));
  }

  private OffsetDateTime now() {
    return utc(clock.instant());
  }

  private static OffsetDateTime utc(Instant instant) {
    return instant.atOffset(ZoneOffset.UTC);
  }

  static String uuidArray(Collection<UUID> ids) {
    return "{" + String.join(",", ids.stream().map(UUID::toString).toList()) + "}";
  }
}
