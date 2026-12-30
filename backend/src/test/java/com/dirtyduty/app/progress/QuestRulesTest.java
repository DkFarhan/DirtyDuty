package com.dirtyduty.app.progress;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.progress.QuestRules.Candidate;
import com.dirtyduty.app.progress.QuestRules.Chore;
import com.dirtyduty.app.progress.QuestRules.Credit;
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
            open(SpecialityCatalog.ALL_ROUNDER, null, thursday),
            open(SpecialityCatalog.ALL_ROUNDER, null, thursday),
            open(SpecialityCatalog.ALL_ROUNDER, null, thursday));

    List<Candidate> gap = QuestRules.generate(inputs(plain, 0, Set.of()));
    assertThat(gap).extracting(Candidate::type).containsExactly(Type.CLEAN_SWEEP);
    // Always true: nothing about the streak, which counts the chores at the close.
    assertThat(gap.getFirst().reason())
        .isEqualTo("Finish each of your chores before the week closes.");
    // A deadline already less than 12 hours away can't be beaten early.
    assertThat(
            QuestRules.ahead(
                inputs(
                    List.of(open("dishes", NOW.plusSeconds(3600), WEEK.plusDays(2))), 0, Set.of())))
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
            List.of(),
            2,
            true,
            2,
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
            List.of(),
            2,
            true,
            2,
            Map.of(),
            Map.of("floors", 23L),
            Set.of());
    Candidate floors = QuestRules.roomDuty(nearTitle);
    assertThat(floors.title()).isEqualTo("Floor duty");
    assertThat(floors.target()).isEqualTo(2);
    assertThat(floors.reason()).isEqualTo("2 more to reach Mop Master.");
  }

  @Test
  void aRoomLastDoneLongAgoIsStalerThanOneDoneLastWeek() {
    // Dishes 100 days ago beat the bathroom 8 days ago: the history has no cut-off.
    Candidate room =
        QuestRules.roomDuty(
            inputs(
                List.of(chore("dishes", 1), chore("bathroom", 2), chore("bathroom", 3)),
                List.of(),
                0,
                0,
                Map.of("dishes", 100L, "bathroom", 8L)));

    assertThat(room.params()).containsEntry("speciality", "dishes");
    assertThat(room.reason()).isEqualTo("The dishes haven't been done in 100 days.");
  }

  @Test
  void roomTargetsCountOnlyChoresTheMemberCanStillCredit() {
    // Three open dish chores: a target of three.
    List<Chore> open = List.of(chore("dishes", 1), chore("dishes", 2), chore("dishes", 3));
    assertThat(QuestRules.roomDuty(inputs(open, 0, Set.of())).target()).isEqualTo(3);

    // The same three, all finished by a housemate: nothing the member can do counts, so no quest.
    List<Chore> doneByHousemate =
        open.stream()
            .map(c -> new Chore(c.occurrenceId(), c.speciality(), c.dueAt(), c.dueDate(), false))
            .toList();
    assertThat(QuestRules.roomDuty(inputs(doneByHousemate, 0, Set.of()))).isNull();

    // One finished by the member (credited this week), one by a housemate, one open: a target of
    // two, which the credit and the open chore reach.
    List<Chore> mixed =
        List.of(done(doneByHousemate.get(0)), done(doneByHousemate.get(1)), chore("dishes", 3));
    Candidate room =
        QuestRules.roomDuty(
            inputs(mixed, List.of(credit("dishes", WEEK.plusDays(1))), 0, 0, Map.of()));
    assertThat(room.target()).isEqualTo(2);
    assertThat(room.rule()).isEqualTo("Do 2 dish chores");
  }

  @Test
  void steadyCountsOnlyDaysTheLedgerCreditsToTheWeek() {
    // Open chores on Friday and Saturday. The chore due Thursday was done on the Sunday before the
    // week opened: the ledger credits it to last week, so it isn't a credit here and its day
    // doesn't count. Two days: not offered.
    List<Chore> chores =
        List.of(
            new Chore(UUID.randomUUID(), "dishes", null, WEEK.plusDays(3), false),
            chore("floors", 2),
            chore("trash", 3));
    assertThat(QuestRules.steady(inputs(chores, List.of(), 0, 0, Map.of()))).isNull();

    // A completion credited to Tuesday makes three days, and progress counts that same credit.
    List<Credit> credits = List.of(credit("dishes", WEEK.plusDays(1)));
    Candidate steady = QuestRules.steady(inputs(chores, credits, 0, 0, Map.of()));
    assertThat(steady.target()).isEqualTo(3);
    assertThat(QuestRules.steadyDays(credits, ZoneOffset.UTC)).containsExactly(WEEK.plusDays(1));
  }

  @Test
  void thanksTargetsOnlyHousematesWhoCanBeThanked() {
    // Two housemates, but nobody has anything to thank: not offered.
    assertThat(QuestRules.thanks(inputs(busyChores(), List.of(), 2, 0, Map.of()))).isNull();

    // Two housemates, one thankable: one recipient, in the one-recipient wording.
    Candidate one = QuestRules.thanks(inputs(busyChores(), List.of(), 2, 1, Map.of()));
    assertThat(one.target()).isEqualTo(1);
    assertThat(one.rule()).isEqualTo("Thank a housemate");
    // A fixed Board problem or a single chore makes them thankable: "helped out", not "chores".
    assertThat(one.reason()).isEqualTo("A housemate helped out recently.");

    // A solo housemate keeps "your housemate".
    Candidate only = QuestRules.thanks(inputs(busyChores(), List.of(), 1, 1, Map.of()));
    assertThat(only.rule()).isEqualTo("Thank your housemate");
    assertThat(only.reason()).isEqualTo("Your housemate helped out recently.");

    // Three thankable: capped at two.
    Candidate two = QuestRules.thanks(inputs(busyChores(), List.of(), 3, 3, Map.of()));
    assertThat(two.target()).isEqualTo(2);
    assertThat(two.rule()).isEqualTo("Thank 2 housemates");
    assertThat(two.reason()).isEqualTo("Your housemates helped out recently.");
  }

  @Test
  void aheadStatesTheTwelveHourRule() {
    Candidate ahead = QuestRules.ahead(inputs(busyChores(), 0, Set.of()));
    assertThat(ahead.rule()).isEqualTo("Finish 3 chores at least 12 hours early");
    assertThat(QuestRules.ahead(inputs(List.of(chore("dishes", 1)), 0, Set.of())).rule())
        .isEqualTo("Finish 1 chore at least 12 hours early");
  }

  /** Whatever is already done raises the target, or the quest isn't offered: never met at once. */
  @Test
  void aQuestThatIsAlreadyMetIsNeverOffered() {
    Credit dishes = credit("dishes", WEEK.plusDays(1));
    Credit early =
        new Credit(
            WEEK.atTime(9, 0).toInstant(ZoneOffset.UTC),
            WEEK.plusDays(2).atTime(9, 0).toInstant(ZoneOffset.UTC),
            true,
            "trash");

    // The one early chore was done on Monday, and nothing else can still be early.
    List<Chore> noDeadline = List.of(open("floors", null, WEEK.plusDays(3)));
    assertThat(QuestRules.ahead(inputs(noDeadline, List.of(early), 0, 0, Map.of()))).isNull();
    // Three early already: one more is asked for.
    Candidate ahead =
        QuestRules.ahead(
            inputs(List.of(chore("floors", 2)), List.of(early, early, early), 0, 0, Map.of()));
    assertThat(ahead.target()).isEqualTo(4);
    assertThat(ahead.rule()).isEqualTo("Finish 4 chores at least 12 hours early");

    // The dishes are done for the week: another room.
    assertThat(
            QuestRules.roomDuty(
                    inputs(noDeadline, List.of(dishes), 0, 0, Map.of("dishes", 20L, "floors", 1L)))
                .params())
        .containsEntry("speciality", "floors");
    assertThat(QuestRules.roomDuty(inputs(List.of(), List.of(dishes), 0, 0, Map.of()))).isNull();

    Candidate hand = QuestRules.lendAHand(inputs(noDeadline, List.of(early), 2, 0, Map.of()));
    assertThat(hand.target()).isEqualTo(2);
    assertThat(hand.rule()).isEqualTo("Cover 2 chores for housemates");

    // Chores on four days already, and one more day to come; or none.
    List<Credit> fourDays =
        List.of(
            dishes,
            credit("trash", WEEK),
            credit("trash", WEEK.plusDays(2)),
            credit("trash", WEEK.minusDays(1)));
    assertThat(QuestRules.steady(inputs(noDeadline, fourDays, 0, 0, Map.of())).target())
        .isEqualTo(5);
    assertThat(QuestRules.steady(inputs(List.of(), fourDays, 0, 0, Map.of()))).isNull();

    assertThat(QuestRules.thanks(thanked(1, 1, 1))).isNull();
    assertThat(QuestRules.thanks(thanked(3, 3, 1)).target()).isEqualTo(2);
    assertThat(QuestRules.thanks(thanked(3, 3, 2)).rule()).isEqualTo("Thank 3 housemates");
    assertThat(QuestRules.thanks(thanked(3, 2, 2))).isNull();

    // Every chore of a light week is done: no clean sweep, but a housemate can be helped.
    List<Chore> allDone = List.of(done(chore("dishes", 1)));
    assertThat(QuestRules.generate(inputs(allDone, List.of(dishes), 0, 0, Map.of()))).isEmpty();
    assertThat(QuestRules.generate(inputs(allDone, List.of(dishes), 2, 0, Map.of())))
        .extracting(Candidate::type)
        .containsExactly(Type.LEND_A_HAND);
  }

  private static QuestRules.Inputs thanked(int housemates, int thankable, int thanked) {
    return new QuestRules.Inputs(
        USER,
        WEEK,
        NOW,
        ZoneOffset.UTC,
        busyChores(),
        List.of(),
        housemates,
        true,
        thankable,
        thanked,
        Map.of(),
        Map.of(),
        Set.of());
  }

  @Test
  void cleanSweepKeepsTheChoresItCovers() {
    List<Chore> chores = busyChores().subList(0, 2);
    Candidate sweep = QuestRules.generate(inputs(chores, 0, Set.of())).getFirst();
    assertThat(sweep.occurrences())
        .containsExactly(chores.get(0).occurrenceId(), chores.get(1).occurrenceId());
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
    return open(speciality, day.atTime(18, 0).toInstant(ZoneOffset.UTC), day);
  }

  /** An open chore; its id follows from the rest, so the same chore always has the same id. */
  private static Chore open(String speciality, Instant dueAt, LocalDate dueDate) {
    UUID id = UUID.nameUUIDFromBytes((speciality + "|" + dueAt + "|" + dueDate).getBytes());
    return new Chore(id, speciality, dueAt, dueDate, true);
  }

  private static Chore done(Chore chore) {
    return new Chore(
        chore.occurrenceId(), chore.speciality(), chore.dueAt(), chore.dueDate(), false);
  }

  /** A ledger credit in the room at noon on {@code day}, with no deadline. */
  private static Credit credit(String speciality, LocalDate day) {
    return new Credit(day.atTime(12, 0).toInstant(ZoneOffset.UTC), null, false, speciality);
  }

  private static QuestRules.Inputs inputs(List<Chore> chores, int housemates, Set<Type> lastWeek) {
    return new QuestRules.Inputs(
        USER,
        WEEK,
        NOW,
        ZoneOffset.UTC,
        chores,
        List.of(),
        housemates,
        housemates > 0,
        housemates,
        Map.of(),
        Map.of(),
        lastWeek);
  }

  private static QuestRules.Inputs inputs(
      List<Chore> chores,
      List<Credit> credits,
      int housemates,
      int thankable,
      Map<String, Long> daysSinceRoomDone) {
    return new QuestRules.Inputs(
        USER,
        WEEK,
        NOW,
        ZoneOffset.UTC,
        chores,
        credits,
        housemates,
        housemates > 0,
        thankable,
        daysSinceRoomDone,
        Map.of(),
        Set.of());
  }
}
