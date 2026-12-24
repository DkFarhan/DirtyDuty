package com.dirtyduty.app.ops;

/** Lets tests in other packages read the shared counts. */
public final class OpsSignalReadings {
  private OpsSignalReadings() {}

  public static int failures(OpsSignals.Job job) {
    return OpsSignals.shared().status(job).failures();
  }

  public static long lastHour(OpsSignals.Event event) {
    return OpsSignals.shared().lastHour(event);
  }
}
