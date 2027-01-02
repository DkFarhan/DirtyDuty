package com.dirtyduty.app;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

class SharedContextGuardTest {
  /**
   * Spring Security's csrf() helper swaps our CSRF token repository for its own in the context that
   * tests share and never puts ours back; take a token and session from GET /api/auth/csrf instead.
   */
  @Test
  void noTestUsesTheHelperThatReplacesOurCsrfTokenRepository() throws IOException {
    Pattern helper =
        Pattern.compile("SecurityMockMvcRequestPostProcessors\\s*\\.\\s*(csrf\\b|\\*)");
    List<Path> using = new ArrayList<>();
    try (Stream<Path> files = Files.walk(Path.of("src/test/java"))) {
      for (Path file : files.filter(path -> path.toString().endsWith(".java")).toList()) {
        if (helper.matcher(Files.readString(file)).find()) using.add(file);
      }
    }
    assertThat(using).isEmpty();
  }
}
