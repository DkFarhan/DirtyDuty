package com.dirtyduty.app.notification;

import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * The 12-hour clock reminder text uses, the same as the app's shared formatter
 * (frontend/lib/datetime.ts formatClockTime): "6:00 PM", "9:30 AM".
 */
public final class ClockTime {
  private static final DateTimeFormatter FORMAT = DateTimeFormatter.ofPattern("h:mm a", Locale.US);

  private ClockTime() {}

  /** "6:00 PM". */
  public static String format(LocalTime time) {
    return FORMAT.format(time);
  }
}
