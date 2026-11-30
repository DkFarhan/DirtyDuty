package com.dirtyduty.app.progress;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class StickerCatalogTest {
  @Test
  void choresMapToTheirRoomSetThroughTheSpecialityMatch() {
    assertThat(set("Clean the bathroom", null)).isEqualTo("bathroom");
    assertThat(set("Weekly scrub", "Bathroom")).isEqualTo("bathroom");
    assertThat(set("Wash dishes", null)).isEqualTo("kitchen");
    assertThat(set("Cook dinner", null)).isEqualTo("kitchen");
    assertThat(set("Clean the oven", null)).isEqualTo("kitchen");
    assertThat(set("Laundry", null)).isEqualTo("laundry");
    assertThat(set("Change bed sheets", null)).isEqualTo("laundry");
    assertThat(set("Shovel snow", null)).isEqualTo("outdoor");
    assertThat(set("Water plants", null)).isEqualTo("outdoor");
    assertThat(set("Vacuum", null)).isEqualTo("house");
    assertThat(set("Something else", null)).isEqualTo("house");
    assertThat(StickerCatalog.forBoardFix().key()).isEqualTo("house");
  }

  @Test
  void everySetHasFourStickers() {
    StickerCatalog.SETS.forEach(set -> assertThat(set.stickers()).hasSize(4));
    assertThat(StickerCatalog.set("kitchen").stickers())
        .containsExactly("chefs_kiss", "spotless", "lifesaver", "appreciated");
  }

  @Test
  void pushTextNamesOneSenderAndCountsMany() {
    assertThat(
            ThanksPushService.text(
                    java.util.List.of("Sam"),
                    java.util.List.of("Washroom"),
                    java.util.List.of("sparkling"))
                .title())
        .isEqualTo("Sam thanked you for Washroom");
    assertThat(
            ThanksPushService.text(
                java.util.List.of("Sam", "Maya"),
                java.util.List.of("Washroom"),
                java.util.List.of("sparkling", "lifesaver")))
        .isEqualTo(
            new ThanksPushService.Composed(
                "2 people thanked you today", "Sam and Maya, for Washroom"));
  }

  private static String set(String chore, String category) {
    return StickerCatalog.forChore(chore, category).key();
  }
}
