package com.dirtyduty.app.progress;

import com.dirtyduty.app.dto.progress.ProgressTitlesResponse;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

/**
 * The title engine. A user's unlocked titles are their unlocked speciality tiers, their monthly
 * award titles and every rank they have reached; the suggested title is the highest unlocked tier
 * of their top speciality over the last 30 days (their rank title before any speciality unlocks).
 * Titles belong to the user; the one worn is chosen per membership (member_progress.chosen_title).
 *
 * <p>Title keys: {@code spec:{speciality}:{tier}}, {@code award:{badge}}, {@code rank:{rank}}.
 */
@Service
public class TitleService {
  static final String SPECIALITY = "SPECIALITY";
  static final String AWARD = "AWARD";
  static final String RANK = "RANK";
  static final Duration SUGGESTION_WINDOW = Duration.ofDays(30);
  private static final DateTimeFormatter MONTH =
      DateTimeFormatter.ofPattern("MMMM yyyy", Locale.UK);

  private final JdbcTemplate jdbc;
  private final BadgeService badgeService;
  private final Clock clock;

  public TitleService(JdbcTemplate jdbc, BadgeService badgeService, Clock clock) {
    this.jdbc = jdbc;
    this.badgeService = badgeService;
    this.clock = clock;
  }

  /** A title as worn: its key, display name and kind (SPECIALITY, AWARD or RANK). */
  public record Worn(String key, String name, String kind) {}

  /** Completions per speciality, in total and over the last 30 days. */
  record SpecialityCount(SpecialityCatalog.Speciality speciality, long total, long recent) {}

  /** Everything titles are computed from, read once per user. */
  record State(
      List<SpecialityCount> specialities,
      Map<String, BadgeService.Award> awards,
      int level,
      Worn suggested,
      String suggestedReason) {

    Set<String> unlocked() {
      Set<String> keys = new LinkedHashSet<>();
      for (SpecialityCount count : specialities) {
        for (int tier = 1; tier <= SpecialityCatalog.tierFor(count.total()); tier++) {
          keys.add(specialityKey(count.speciality(), tier));
        }
      }
      awards.keySet().forEach(key -> keys.add("award:" + key));
      for (ProgressLevels.Rank rank : ProgressLevels.Rank.values()) {
        if (level >= rank.firstLevel()) {
          keys.add(rankKey(rank));
        }
      }
      return keys;
    }
  }

  /** The title the member wears here: their chosen one while it is unlocked, else the suggested. */
  @Transactional(readOnly = true)
  public Worn worn(UUID householdId, UUID userId) {
    return worn(householdId, List.of(userId)).get(userId);
  }

  /** The title each of these members wears here, read once for all of them. */
  @Transactional(readOnly = true)
  public Map<UUID, Worn> worn(UUID householdId, List<UUID> userIds) {
    Map<UUID, State> states = states(userIds);
    Map<UUID, String> chosen = chosenKeys(householdId, userIds);
    Map<UUID, Worn> worn = new HashMap<>();
    userIds.forEach(userId -> worn.put(userId, resolve(states.get(userId), chosen.get(userId))));
    return worn;
  }

  /** The title picker. */
  @Transactional(readOnly = true)
  public ProgressTitlesResponse titles(UUID householdId, UUID userId) {
    State state = state(userId);
    String chosen = chosenKeys(householdId, List.of(userId)).get(userId);
    Worn worn = resolve(state, chosen);
    Set<String> unlocked = state.unlocked();

    List<ProgressTitlesResponse.Title> suggested =
        List.of(
            new ProgressTitlesResponse.Title(
                state.suggested().key(),
                state.suggested().name(),
                state.suggested().kind(),
                true,
                null,
                null,
                state.suggestedReason()));

    List<ProgressTitlesResponse.Title> awards = new ArrayList<>();
    Map<String, Wins> wins = monthlyWins(userId);
    for (BadgeCatalog.Family family : BadgeCatalog.FAMILIES) {
      if (!family.award()) {
        continue;
      }
      BadgeService.Award award = state.awards().get(family.key());
      awards.add(
          new ProgressTitlesResponse.Title(
              "award:" + family.key(),
              family.tier(1).name(),
              AWARD,
              award != null,
              award == null ? 0 : null,
              award == null ? 1 : null,
              award == null ? family.earnRule() : wonLine(wins.get(family.key()), award)));
    }

    // Every unlocked tier, highest first within each speciality, then the next locked tier of each
    // speciality already started, with its progress.
    List<ProgressTitlesResponse.Title> specialities = new ArrayList<>();
    List<ProgressTitlesResponse.Title> lockedSpecialities = new ArrayList<>();
    for (SpecialityCount count : state.specialities()) {
      SpecialityCatalog.Speciality speciality = count.speciality();
      int tier = SpecialityCatalog.tierFor(count.total());
      for (int t = tier; t >= 1; t--) {
        int threshold = SpecialityCatalog.THRESHOLDS.get(t - 1);
        specialities.add(
            new ProgressTitlesResponse.Title(
                specialityKey(speciality, t),
                speciality.title(t),
                SPECIALITY,
                true,
                null,
                null,
                threshold + " " + speciality.unit()));
      }
      if (tier < 3 && count.total() > 0) {
        int target = SpecialityCatalog.THRESHOLDS.get(tier);
        lockedSpecialities.add(
            new ProgressTitlesResponse.Title(
                specialityKey(speciality, tier + 1),
                speciality.title(tier + 1),
                SPECIALITY,
                false,
                (int) count.total(),
                target,
                count.total() + " of " + target + " " + speciality.unit()));
      }
    }
    lockedSpecialities.sort(
        Comparator.comparingDouble(
                (ProgressTitlesResponse.Title title) -> -(double) title.current() / title.target())
            .thenComparing(ProgressTitlesResponse.Title::name));
    specialities.addAll(lockedSpecialities);

    List<ProgressTitlesResponse.Title> ranks = new ArrayList<>();
    for (ProgressLevels.Rank rank : ProgressLevels.Rank.values()) {
      boolean reached = state.level() >= rank.firstLevel();
      ranks.add(
          new ProgressTitlesResponse.Title(
              rankKey(rank),
              rank.displayName(),
              RANK,
              reached,
              reached ? null : state.level(),
              reached ? null : rank.firstLevel(),
              "Level " + rank.firstLevel()));
    }

    return new ProgressTitlesResponse(
        chosen != null && unlocked.contains(chosen) ? chosen : null,
        new ProgressTitlesResponse.WornTitle(worn.key(), worn.name(), worn.kind()),
        new ProgressTitlesResponse.WornTitle(
            state.suggested().key(), state.suggested().name(), state.suggested().kind()),
        state.level(),
        ProgressLevels.rankFor(state.level()).displayName(),
        List.of(
            new ProgressTitlesResponse.Group("suggested", "Suggested", suggested),
            new ProgressTitlesResponse.Group("awards", "Awards", awards),
            new ProgressTitlesResponse.Group("specialities", "Specialities", specialities),
            new ProgressTitlesResponse.Group("rank", "Rank", ranks)));
  }

  /**
   * Sets the title the member wears here. A null or blank key clears it (the suggested title is
   * worn); any other key must be one of the user's unlocked titles, else 400. Joins the caller's
   * transaction.
   */
  @Transactional
  public Worn choose(UUID householdId, UUID userId, String key) {
    String chosen = key == null || key.isBlank() ? null : key.trim();
    State state = state(userId);
    if (chosen != null && !state.unlocked().contains(chosen)) {
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "That title isn't unlocked yet.");
    }
    // Creates the member's row if the weekly close hasn't yet; its upsert leaves this column alone.
    jdbc.update(
        """
            INSERT INTO member_progress (household_id, user_id, chosen_title) VALUES (?, ?, ?)
            ON CONFLICT (household_id, user_id) DO UPDATE
                SET chosen_title = EXCLUDED.chosen_title, updated_at = NOW()
            """,
        householdId,
        userId,
        chosen);
    return resolve(state, chosen);
  }

  /** The worn title for a chosen key: the chosen one while unlocked, otherwise the suggested. */
  Worn resolve(State state, String chosenKey) {
    if (chosenKey != null && state.unlocked().contains(chosenKey)) {
      Worn worn = describe(chosenKey);
      if (worn != null) {
        return worn;
      }
    }
    return state.suggested();
  }

  State state(UUID userId) {
    return states(List.of(userId)).get(userId);
  }

  private Map<UUID, State> states(List<UUID> userIds) {
    if (userIds.isEmpty()) {
      return Map.of();
    }
    UUID[] ids = userIds.toArray(UUID[]::new);
    Map<UUID, Map<String, long[]>> counts = new HashMap<>();
    OffsetDateTime since = clock.instant().minus(SUGGESTION_WINDOW).atOffset(ZoneOffset.UTC);
    jdbc.query(
        """
            -- Counted per chore first, so its category is looked up once and not per completion. A
            -- lookup and not a join, which PostgreSQL would answer by reading every home's chores.
            SELECT t.user_id, t.chore, t.total, t.recent,
                   (SELECT cat.name FROM chores c
                    JOIN chore_categories cat ON cat.id = c.category_id
                    WHERE c.id = t.chore_id) AS category
            FROM (SELECT e.user_id, a.title_snapshot AS chore, a.chore_id,
                         COUNT(*) AS total, COUNT(*) FILTER (WHERE e.occurred_at >= ?) AS recent
                  FROM progress_events e
                  LEFT JOIN chore_assignments a ON a.id = (e.details->>'assignmentId')::uuid
                  WHERE e.user_id = ANY (?) AND e.event_type='CHORE_COMPLETED'
                  GROUP BY e.user_id, a.title_snapshot, a.chore_id) t
            """,
        rs -> {
          String key = SpecialityCatalog.match(rs.getString("chore"), rs.getString("category"));
          long[] sums =
              counts
                  .computeIfAbsent(rs.getObject("user_id", UUID.class), id -> new HashMap<>())
                  .computeIfAbsent(key, k -> new long[2]);
          sums[0] += rs.getLong("total");
          sums[1] += rs.getLong("recent");
        },
        since,
        ids);
    Map<UUID, List<BadgeService.Award>> awards = badgeService.awards(userIds);
    Map<UUID, Long> points = new HashMap<>();
    jdbc.query(
        "SELECT user_id, SUM(points) AS total FROM progress_events WHERE user_id = ANY (?)"
            + " GROUP BY user_id",
        rs -> {
          points.put(rs.getObject("user_id", UUID.class), rs.getLong("total"));
        },
        (Object) ids);
    Map<UUID, State> states = new HashMap<>();
    for (UUID userId : userIds) {
      states.put(
          userId,
          state(
              counts.getOrDefault(userId, Map.of()),
              awards.getOrDefault(userId, List.of()),
              points.getOrDefault(userId, 0L)));
    }
    return states;
  }

  private static State state(
      Map<String, long[]> counts, List<BadgeService.Award> earned, long points) {
    List<SpecialityCount> specialities = new ArrayList<>();
    for (SpecialityCatalog.Speciality speciality : SpecialityCatalog.SPECIALITIES) {
      long[] sums = counts.get(speciality.key());
      if (sums != null) {
        specialities.add(new SpecialityCount(speciality, sums[0], sums[1]));
      }
    }

    Map<String, BadgeService.Award> awards = new HashMap<>();
    for (BadgeService.Award award : earned) {
      if (BadgeCatalog.family(award.key()).award()) {
        awards.putIfAbsent(award.key(), award);
      }
    }

    int level = ProgressLevels.levelFor(points);

    // The top speciality of the last 30 days with an unlocked tier; ties go to the larger total,
    // then catalog order (the list is in catalog order and the sort is stable).
    SpecialityCount top =
        specialities.stream()
            .filter(count -> count.recent() > 0 && SpecialityCatalog.tierFor(count.total()) > 0)
            .sorted(
                Comparator.comparingLong(SpecialityCount::recent)
                    .thenComparingLong(SpecialityCount::total)
                    .reversed())
            .findFirst()
            .orElse(null);
    Worn suggested;
    String reason;
    if (top != null) {
      int tier = SpecialityCatalog.tierFor(top.total());
      suggested =
          new Worn(specialityKey(top.speciality(), tier), top.speciality().title(tier), SPECIALITY);
      reason =
          top.speciality().label()
              + (top.speciality().plural() ? " are" : " is")
              + " your top chore this month";
    } else {
      ProgressLevels.Rank rank = ProgressLevels.rankFor(level);
      suggested = new Worn(rankKey(rank), rank.displayName(), RANK);
      reason = "Your rank, until a speciality unlocks";
    }
    return new State(specialities, awards, level, suggested, reason);
  }

  private Map<UUID, String> chosenKeys(UUID householdId, List<UUID> userIds) {
    Map<UUID, String> chosen = new HashMap<>();
    jdbc.query(
        """
            SELECT user_id, chosen_title FROM member_progress
            WHERE household_id=? AND user_id = ANY (?)
            """,
        rs -> {
          chosen.put(rs.getObject("user_id", UUID.class), rs.getString("chosen_title"));
        },
        householdId,
        userIds.toArray(UUID[]::new));
    return chosen;
  }

  /** The name and kind for a well-formed key, or null. */
  static Worn describe(String key) {
    String[] parts = key.split(":");
    if (parts.length == 3 && parts[0].equals("spec")) {
      SpecialityCatalog.Speciality speciality = SpecialityCatalog.speciality(parts[1]);
      if (speciality != null && parts[2].matches("[123]")) {
        return new Worn(key, speciality.title(Integer.parseInt(parts[2])), SPECIALITY);
      }
    } else if (parts.length == 2 && parts[0].equals("award")) {
      BadgeCatalog.Family family = BadgeCatalog.family(parts[1]);
      if (family != null && family.award()) {
        return new Worn(key, family.tier(1).name(), AWARD);
      }
    } else if (parts.length == 2 && parts[0].equals("rank")) {
      for (ProgressLevels.Rank rank : ProgressLevels.Rank.values()) {
        if (rankKey(rank).equals(key)) {
          return new Worn(key, rank.displayName(), RANK);
        }
      }
    }
    return null;
  }

  static String specialityKey(SpecialityCatalog.Speciality speciality, int tier) {
    return "spec:" + speciality.key() + ":" + tier;
  }

  static String rankKey(ProgressLevels.Rank rank) {
    return "rank:" + rank.name().toLowerCase(Locale.ROOT);
  }

  /** A user's monthly wall wins per award key: how many, and the latest month won. */
  private record Wins(long count, LocalDate latest) {}

  private Map<String, Wins> monthlyWins(UUID userId) {
    Map<String, Wins> wins = new HashMap<>();
    jdbc.query(
        """
            SELECT award_key, COUNT(*) AS wins, MAX(month) AS latest FROM monthly_awards
            WHERE user_id=? AND award_key <> 'wall_of_shame'
            GROUP BY award_key
            """,
        rs -> {
          wins.put(
              rs.getString("award_key"),
              new Wins(rs.getLong("wins"), rs.getObject("latest", LocalDate.class)));
        },
        userId);
    return wins;
  }

  /**
   * "Won October 2026", or "Won 3 times, last in October 2026", from the months won (the medal's
   * earned_at is the month's close, which falls in the next month). Falls back to the medal's month
   * when the wins are gone (a deleted household keeps the medal).
   */
  private static String wonLine(Wins wins, BadgeService.Award award) {
    if (wins == null || wins.latest() == null) {
      return "Won " + MONTH.format(award.earnedAt().withOffsetSameInstant(ZoneOffset.UTC));
    }
    String month = MONTH.format(wins.latest());
    return wins.count() == 1 ? "Won " + month : "Won " + wins.count() + " times, last in " + month;
  }
}
