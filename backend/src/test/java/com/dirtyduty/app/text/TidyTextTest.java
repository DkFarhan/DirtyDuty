package com.dirtyduty.app.text;

import static org.assertj.core.api.Assertions.assertThat;

import com.dirtyduty.app.dto.board.BoardListItemRequest;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

class TidyTextTest {
  @Test
  void whatPeopleWriteStaysAsItIs() {
    for (String text :
        new String[] {
          "Take out the bins",
          "  spaces  ",
          "two\nlines\tand a tab",
          "👨‍👩‍👧‍👦 🧹 ❤️ 🏳️‍🌈",
          "שלום עולם",
          "مرحبا\u200F!",
          "नमस्ते क्\u200Dष",
          "한국어",
          "葛\uDB40\uDD00",
          "e\u0301",
          "<b>5 < 6 & 7</b>",
          ""
        }) {
      assertThat(TidyText.tidy(text)).isEqualTo(text);
    }
    assertThat(TidyText.tidy(null)).isNull();
  }

  @Test
  void charactersThatCannotBeShownAreLeftOut() {
    assertThat(TidyText.tidy("a\u0000b\u0007c\u001B[31m\u0085d\u007F")).isEqualTo("abc[31md");
    assertThat(TidyText.tidy("\u202Eeman\u202C \u2066x\u2069")).isEqualTo("eman x");
    assertThat(TidyText.tidy("a\uD800b\uDC00")).isEqualTo("ab");
  }

  @Test
  void textWithNothingToSeeIsEmpty() {
    for (String text :
        new String[] {
          " \n ",
          "\u200B\u200B",
          "\uFEFF",
          "\u3164",
          "\u2800 \u00A0",
          "\u200D\uFE0F",
          "\uDB40\uDD00"
        }) {
      assertThat(TidyText.tidy(text)).isEmpty();
    }
  }

  @Test
  void aRequestsTextIsTidiedAsItIsRead() {
    BoardListItemRequest item =
        JsonMapper.builder()
            .build()
            .readValue(
                "{\"name\":\"Mi\\u0000lk\",\"note\":\"\\u200B\"}", BoardListItemRequest.class);
    assertThat(item).isEqualTo(new BoardListItemRequest("Milk", ""));
  }
}
