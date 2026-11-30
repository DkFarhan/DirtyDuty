package com.dirtyduty.app.progress;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class SpecialityCatalogTest {
  @Test
  void matchesTheChoreNameAtAWordStartThenTheCategoryThenFallsBackToAllRounder() {
    assertThat(SpecialityCatalog.match("Wash the dishes", "General")).isEqualTo("dishes");
    assertThat(SpecialityCatalog.match("Vacuum the carpet", null)).isEqualTo("floors");
    assertThat(SpecialityCatalog.match("Take out the bins", "Kitchen")).isEqualTo("trash");
    // "car" doesn't match inside "Scarf"; the Kitchen category then makes it dishes.
    assertThat(SpecialityCatalog.match("Scarf drawer", "Kitchen")).isEqualTo("dishes");
    assertThat(SpecialityCatalog.match("Wash car", null)).isEqualTo("car");
    assertThat(SpecialityCatalog.match("Call the landlord", "General"))
        .isEqualTo(SpecialityCatalog.ALL_ROUNDER);
  }

  @Test
  void tiersUnlockAtTenTwentyFiveAndFifty() {
    assertThat(SpecialityCatalog.tierFor(9)).isZero();
    assertThat(SpecialityCatalog.tierFor(10)).isEqualTo(1);
    assertThat(SpecialityCatalog.tierFor(24)).isEqualTo(1);
    assertThat(SpecialityCatalog.tierFor(25)).isEqualTo(2);
    assertThat(SpecialityCatalog.tierFor(50)).isEqualTo(3);
  }
}
