package com.dirtyduty.app.text;

import tools.jackson.core.JsonParser;
import tools.jackson.databind.DeserializationContext;
import tools.jackson.databind.deser.jdk.StringDeserializer;
import tools.jackson.databind.deser.std.StdScalarDeserializer;

/** Reads a {@link DisplayText} as any other text, then tidies it. */
public final class TidyText extends StdScalarDeserializer<String> {
  public TidyText() {
    super(String.class);
  }

  @Override
  public String deserialize(JsonParser parser, DeserializationContext context) {
    return tidy(StringDeserializer.instance.deserialize(parser, context));
  }

  /**
   * The text without characters that can't be shown: control characters other than a tab or a new
   * line, half an emoji, and the marks that change the direction of the text around them. Text with
   * nothing to see in it is empty. Emoji and every script stay as they are.
   */
  public static String tidy(String text) {
    if (text == null) return null;
    StringBuilder tidied = new StringBuilder(text.length());
    boolean[] visible = {false};
    text.codePoints()
        .forEach(
            point -> {
              if (isDropped(point)) return;
              tidied.appendCodePoint(point);
              visible[0] |= isVisible(point);
            });
    return visible[0] ? tidied.toString() : "";
  }

  private static boolean isDropped(int point) {
    return switch (Character.getType(point)) {
      case Character.CONTROL -> point != '\n' && point != '\r' && point != '\t';
      case Character.SURROGATE -> true;
      // Embeddings, overrides and isolates. The plain left-to-right and right-to-left marks stay.
      case Character.FORMAT ->
          (point >= 0x202A && point <= 0x202E) || (point >= 0x2066 && point <= 0x2069);
      default -> false;
    };
  }

  private static boolean isVisible(int point) {
    return switch (Character.getType(point)) {
      case Character.CONTROL,
          Character.FORMAT,
          Character.SPACE_SEPARATOR,
          Character.LINE_SEPARATOR,
          Character.PARAGRAPH_SEPARATOR ->
          false;
      // Hangul fillers, the empty Braille pattern, and marks that only change their neighbour.
      default ->
          point != 0x115F
              && point != 0x1160
              && point != 0x3164
              && point != 0xFFA0
              && point != 0x2800
              && point != 0x034F
              && !(point >= 0xFE00 && point <= 0xFE0F)
              && !(point >= 0xE0100 && point <= 0xE01EF);
    };
  }
}
