#!/usr/bin/env node
// PreToolUse (Bash): block Maven runs that would execute backend tests against the dev DB.
// Tests must go through backend/scripts/test-local.sh, which uses a scratch DB and the ci profile.
// Exit 2 blocks (reason on stderr); anything unexpected exits 0 so the hook never gets in the way.

const MESSAGE =
  "Run backend tests with backend/scripts/test-local.sh (scratch DB), e.g. ./scripts/test-local.sh -Dtest=Foo test (see the backend-test skill)";
// Lifecycle phases that run the test phase.
const TEST_PHASES = new Set(["test", "verify", "install", "package"]);

let raw = "";
process.stdin.on("data", (chunk) => (raw += chunk));
process.stdin.on("end", () => {
  try {
    const command = JSON.parse(raw)?.tool_input?.command;
    if (typeof command !== "string") process.exit(0);

    // Judge each chained command on its own, so `test-local.sh ... && ./mvnw verify` still blocks.
    for (const segment of command.split(/&&|\|\||[;|\n]/)) {
      if (segment.includes("test-local.sh")) continue;
      const tokens = segment.trim().split(/\s+/);
      const mvnw = tokens.findIndex((t) => /(^|\/)mvnw(\.cmd)?$/.test(t));
      if (mvnw === -1) continue;
      const args = tokens.slice(mvnw + 1);
      if (args.some((a) => a === "-DskipTests" || a.startsWith("-DskipTests="))) continue;
      if (args.some((a) => TEST_PHASES.has(a))) {
        process.stderr.write(MESSAGE + "\n");
        process.exit(2);
      }
    }
  } catch {
    // Unparseable input: never block.
  }
  process.exit(0);
});
