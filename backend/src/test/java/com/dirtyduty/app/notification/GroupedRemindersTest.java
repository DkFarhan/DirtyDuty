package com.dirtyduty.app.notification;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.notification.GroupedReminderTexts.Kind;
import com.dirtyduty.app.notification.GroupedReminderTexts.Text;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GroupedRemindersTest {
  private static final OffsetDateTime NOON = OffsetDateTime.parse("2030-03-14T12:00:00Z");
  private static final OffsetDateTime SIX = NOON.plusHours(6);
  private static final Set<String> MEMBERS = Set.of("Maya");

  @Test
  void namesTheChoresAndCountsTheRest() {
    assertThat(now("Dishes", "Trash")).isEqualTo("Dishes and trash are due now.");
    assertThat(now("Dishes", "Trash", "Floors")).isEqualTo("Dishes, trash and floors are due now.");
    assertThat(now("Dishes", "Trash", "Floors", "Bins"))
        .isEqualTo("Dishes, trash and 2 more are due now.");
    assertThat(now("Dishes", "TV stand", "Maya's room"))
        .isEqualTo("Dishes, TV stand and Maya's room are due now.");
    assertThat(now("Dishes", "Monday bins")).isEqualTo("Dishes and Monday bins are due now.");
    assertThat(now("Dishes", "Dishes")).isEqualTo("Dishes (2 turns) are due now.");
    assertThat(now("Dishes", "Dishes", "Trash"))
        .isEqualTo("Dishes (2 turns) and trash are due now.");
  }

  @Test
  void aDueSoonPushSaysTheTimeOrTheEarliestOne() {
    Text plain = GroupedReminderTexts.texts(Kind.DUE_SOON, "NORMAL", 2).getFirst();
    assertThat(message(plain, chore("Dishes", SIX), chore("Trash", SIX)))
        .isEqualTo("Dishes and trash are due at 6:00 PM.");
    assertThat(
            message(
                plain,
                chore("Dishes", SIX),
                chore("Trash", SIX.plusHours(1)),
                chore("Floors", SIX.plusHours(2))))
        .isEqualTo("Dishes by 6:00 PM, and 2 more today.");
    assertThat(message(plain, chore("Dishes", SIX), chore("Trash", SIX.plusDays(1))))
        .isEqualTo("Dishes by 6:00 PM, and 1 more after that.");
    assertThat(
            message(
                plain,
                chore("Dishes", SIX.plusDays(1)),
                chore("Trash", SIX.plusDays(1).plusHours(1))))
        .isEqualTo("Dishes by 6:00 PM on Friday, and 1 more that day.");
  }

  /** Four lines of a lock screen are about 150 characters; the facts take the first two or so. */
  @ParameterizedTest
  @ValueSource(strings = {"NORMAL", "FUNNY", "MOTIVATIONAL", "COMPETITIVE", "MINIMAL"})
  void everyTextStartsWithTheChoresAndFitsOnALockScreen(String style) {
    String longName = "Take the recycling out to the street and bring the bins back";
    for (Kind kind : Kind.values()) {
      for (int count : new int[] {2, 3, 4, 120}) {
        List<Text> texts = GroupedReminderTexts.texts(kind, style, count);
        assertThat(texts).hasSizeGreaterThanOrEqualTo("FUNNY".equals(style) ? 8 : 4);
        for (int hours : kind == Kind.DUE_SOON ? new int[] {0, 1} : new int[] {0}) {
          List<GroupedReminders.Chore> chores =
              Stream.iterate(0, index -> index + 1)
                  .limit(count)
                  .map(index -> chore(index + longName, SIX.plusSeconds((long) index * hours)))
                  .toList();
          assertThat(texts)
              .allSatisfy(
                  text -> {
                    String said = GroupedReminders.message(text, chores, MEMBERS, NOON);
                    assertThat(said).startsWith("0Take the").doesNotContain("{");
                    assertThat(said.length()).isLessThanOrEqualTo(155);
                    if (count > 3) {
                      assertThat(said.indexOf(" more")).isBetween(1, 80);
                    }
                  });
        }
      }
    }
  }

  private static String now(String... titles) {
    return message(
        GroupedReminderTexts.texts(Kind.DUE_NOW, "NORMAL", titles.length).getFirst(),
        Stream.of(titles).map(title -> chore(title, NOON)).toArray(GroupedReminders.Chore[]::new));
  }

  private static String message(Text text, GroupedReminders.Chore... chores) {
    return GroupedReminders.message(text, List.of(chores), MEMBERS, NOON);
  }

  private static GroupedReminders.Chore chore(String title, OffsetDateTime dueAt) {
    return new GroupedReminders.Chore(
        UUID.randomUUID(), UUID.randomUUID(), title, dueAt, "UTC", "CALENDAR");
  }
}
