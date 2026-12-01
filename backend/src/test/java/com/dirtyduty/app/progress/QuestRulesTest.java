package com.dirtyduty.app.progress;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.progress.QuestRules.Candidate;
import com.dirtyduty.app.progress.QuestRules.Chore;
import com.dirtyduty.app.progress.QuestRules.Type;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Quest generation rules, on a Wednesday afternoon in UTC. */
class QuestRulesTest {
  private static final LocalDate WEEK = LocalDate.parse("2026-11-23");
  private static final Instant NOW = Instant.parse("2026-11-25T15:00:00Z");
  private static final UUID USER = UUID.fromString("00000000-0000-0000-0000-000000000001");

  @Test
  void questCountFollowsTheMembersChores() {
    assertThat(QuestRules.questCount(0)).isZero();
    assertThat(QuestRules.questCount(1)).isEqualTo(1);
    assertThat(QuestRules.questCount(2)).isEqualTo(1);
    assertThat(QuestRules.questCount(3)).isEqualTo(2);
    assertThat(QuestRules.questCount(5)).isEqualTo(2);
    assertThat(QuestRules.questCount(6)).isEqualTo(3);
    assertThat(QuestRules.questCount(12)).isEqualTo(3);
    assertThat(QuestRules.generate(inputs(List.of(), 2, Set.of()))).isEmpty();
  }

  @Test
  void aLightWeekIsOneCleanSweep() {
    List<Candidate> quests = QuestRules.generate(inputs(busyChores().subList(0, 2), 2, Set.of()));

    assertThat(quests).extracting(Candidate::type).containsExactly(Type.CLEAN_SWEEP);
    assertThat(quests.getFirst().target()).isEqualTo(2);
    assertThat(quests.getFirst().reason()).isEqualTo("A light week, so just one quest.");
  }

  @Test
  void onlyAchievableTypesAreOfferedAndCleanSweepFillsTheGap() {
    // Three all-round chores with no deadline, all on Thursday, in a solo home: no room, nothing
    // to finish early, too few days to be steady, nobody to help or thank.
    LocalDate thursday = WEEK.plusDays(3);
    List<Chore> plain =
        List.of(
            new Chore(SpecialityCatalog.ALL_ROUNDER, null, thursday, null, false),
            new Chore(SpecialityCatalog.ALL_ROUNDER, null, thursday, null, false),
            new Chore(SpecialityCatalog.ALL_ROUNDER, null, thursday, null, false));

    assertThat(QuestRules.generate(inputs(plain, 0, Set.of())))
        .extracting(Candidate::type)
        .containsExactly(Type.CLEAN_SWEEP);
    // A deadline already less than 12 hours away can't be beaten early.
    assertThat(
            QuestRules.ahead(
                inputs(
                    List.of(
                        new Chore("dishes", NOW.plusSeconds(3600), WEEK.plusDays(2), null, false)),
                    0,
                    Set.of())))
        .isNull();
  }

  @Test
  void aBusyWeekHasThreeDistinctTypesPickedTheSameWayEveryTime() {
    List<Candidate> quests = QuestRules.generate(inputs(busyChores(), 2, Set.of()));

    assertThat(quests).hasSize(3);
    assertThat(quests).extracting(Candidate::type).doesNotHaveDuplicates();
    assertThat(QuestRules.generate(inputs(busyChores(), 2, Set.of()))).isEqualTo(quests);
  }

  @Test
  void typesUsedLastWeekGiveWayWhenOthersAreAvailable() {
    Set<Type> lastWeek =
        QuestRules.generate(inputs(busyChores(), 2, Set.of())).stream()
            .map(Candidate::type)
            .collect(java.util.stream.Collectors.toCollection(() -> EnumSet.noneOf(Type.class)));

    List<Candidate> thisWeek = QuestRules.generate(inputs(busyChores(), 2, lastWeek));

    // Five types are on offer, so at least two of the three must be new.
    assertThat(thisWeek.stream().filter(q -> !lastWeek.contains(q.type())).count())
        .isGreaterThanOrEqualTo(2);
  }

  @Test
  void aSoloHomeGetsNoLendAHandOrThanks() {
    List<Type> offered =
        List.of(
                QuestRules.roomDuty(inputs(busyChores(), 0, Set.of())),
                QuestRules.ahead(inputs(busyChores(), 0, Set.of())),
                QuestRules.steady(inputs(busyChores(), 0, Set.of())))
            .stream()
            .map(Candidate::type)
            .toList();
    assertThat(offered).containsExactly(Type.ROOM_DUTY, Type.AHEAD, Type.STEADY);
    assertThat(QuestRules.lendAHand(inputs(busyChores(), 0, Set.of()))).isNull();
    assertThat(QuestRules.thanks(inputs(busyChores(), 0, Set.of()))).isNull();
    assertThat(QuestRules.generate(inputs(busyChores(), 0, Set.of())))
        .extracting(Candidate::type)
        .doesNotContain(Type.LEND_A_HAND, Type.THANKS);
  }

  @Test
  void theRoomIsTheOneLongestUndoneElseTheTitleWithinReach() {
    QuestRules.Inputs stale =
        new QuestRules.Inputs(
            USER,
            WEEK,
            NOW,
            ZoneOffset.UTC,
            busyChores(),
            2,
            true,
            true,
            Map.of("bathroom", 9L, "floors", 2L),
            Map.of(),
            Set.of());
    Candidate bathroom = QuestRules.roomDuty(stale);
    assertThat(bathroom.title()).isEqualTo("Bathroom duty");
    assertThat(bathroom.rule()).isEqualTo("Do 1 bathroom chore");
    assertThat(bathroom.reason()).isEqualTo("The bathroom hasn't been cleaned in 9 days.");
    assertThat(bathroom.params()).containsEntry("speciality", "bathroom");

    QuestRules.Inputs nearTitle =
        new QuestRules.Inputs(
            USER,
            WEEK,
            NOW,
            ZoneOffset.UTC,
            busyChores(),
            2,
            true,
            true,
            Map.of(),
            Map.of("floors", 23L),
            Set.of());
    Candidate floors = QuestRules.roomDuty(nearTitle);
    assertThat(floors.title()).isEqualTo("Floor duty");
    assertThat(floors.target()).isEqualTo(2);
    assertThat(floors.reason()).isEqualTo("2 more to reach Mop Master.");
  }

  /**
   * Six chores Thursday to Sunday with deadlines: two floors, a bathroom, dishes, trash, laundry.
   */
  private static List<Chore> busyChores() {
    return List.of(
        chore("floors", 1),
        chore("floors", 2),
        chore("bathroom", 2),
        chore("dishes", 3),
        chore("trash", 4),
        chore("laundry", 4));
  }

  private static Chore chore(String speciality, int daysAfterWednesday) {
    LocalDate day = WEEK.plusDays(2 + daysAfterWednesday);
    return new Chore(speciality, day.atTime(18, 0).toInstant(ZoneOffset.UTC), day, null, false);
  }

  private static QuestRules.Inputs inputs(List<Chore> chores, int housemates, Set<Type> lastWeek) {
    return new QuestRules.Inputs(
        USER,
        WEEK,
        NOW,
        ZoneOffset.UTC,
        chores,
        housemates,
        housemates > 0,
        housemates > 0,
        Map.of(),
        Map.of(),
        lastWeek);
  }
}
