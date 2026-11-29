package com.dirtyduty.app.progress;

import java.util.List;

/**
 * The streak orb ladder (weeks of streak → orb), mirroring {@code frontend/lib/progress/orbs.ts}.
 * Orb ids match the frontend catalog. Pure; no Spring.
 */
public final class OrbLadder {
  public record Step(int weeks, String orb) {}

  public static final List<Step> STEPS =
      List.of(
          new Step(1, "spark"),
          new Step(2, "kindle"),
          new Step(4, "steadfast"),
          new Step(8, "unbroken"),
          new Step(12, "ironclad"),
          new Step(16, "relentless"),
          new Step(20, "titan"),
          new Step(26, "unstoppable"),
          new Step(39, "invincible"),
          new Step(52, "eternal"));

  private OrbLadder() {}

  /** The orb held at {@code weeks} of streak, or null before week 1. */
  public static Step current(int weeks) {
    Step current = null;
    for (Step step : STEPS) {
      if (weeks >= step.weeks()) {
        current = step;
      }
    }
    return current;
  }

  /** The next orb to reach, or null once Eternal is held. */
  public static Step next(int weeks) {
    for (Step step : STEPS) {
      if (weeks < step.weeks()) {
        return step;
      }
    }
    return null;
  }
}
