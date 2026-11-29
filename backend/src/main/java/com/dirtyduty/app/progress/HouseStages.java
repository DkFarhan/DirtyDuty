package com.dirtyduty.app.progress;

import java.util.List;

/** The house orb's stage by house streak (weeks). Pure; no Spring. */
public final class HouseStages {
  public record Stage(int weeks, String name) {}

  public static final List<Stage> STAGES =
      List.of(
          new Stage(0, "seed"),
          new Stage(1, "spark"),
          new Stage(2, "glow"),
          new Stage(4, "bloom"),
          new Stage(8, "radiant"),
          new Stage(12, "aurora"),
          new Stage(26, "celestial"),
          new Stage(52, "supernova"));

  private HouseStages() {}

  public static String stageFor(int houseStreak) {
    String stage = STAGES.getFirst().name();
    for (Stage candidate : STAGES) {
      if (houseStreak >= candidate.weeks()) {
        stage = candidate.name();
      }
    }
    return stage;
  }
}
