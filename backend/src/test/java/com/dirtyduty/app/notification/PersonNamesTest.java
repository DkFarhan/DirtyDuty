package com.dirtyduty.app.notification;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class PersonNamesTest {
  @Test
  void splitsOnUnicodeWhiteSpaceLikeTheApp() {
    assertThat(PersonNames.firstName("Maya Member")).isEqualTo("Maya");
    assertThat(PersonNames.firstName("Maya Member")).isEqualTo("Maya");
    assertThat(PersonNames.firstName(" Maya Member")).isEqualTo("Maya");
    assertThat(PersonNames.firstName("Ben 🧹")).isEqualTo("Ben");
    assertThat(PersonNames.firstName("  ")).isEqualTo("Someone");
    assertThat(PersonNames.firstName(null)).isEqualTo("Someone");
  }
}
