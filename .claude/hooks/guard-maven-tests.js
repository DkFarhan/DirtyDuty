#!/usr/bin/env node
// PreToolUse (Bash): block Maven runs that would execute backend tests against the dev DB.
// Tests must go through backend/scripts/test-local.sh, which uses a scratch DB and the ci profile.
// Exit 2 blocks (reason on stderr); anything unexpected exits 0 so the hook never gets in the way.

const MESSAGE =
  "Run backend tests with backend/scripts/test-local.sh (scratch DB), e.g. ./scripts/test-local.sh -Dtest=Foo test (see the backend-test skill)";
// Lifecycle phases that run the test phase.
const TEST_PHASES = new Set([
  "test",
  "package",
  "pre-integration-test",
  "integration-test",
  "post-integration-test",
  "verify",
  "install",
  "deploy",
]);
// Only a bare -DskipTests or -DskipTests=true (any case) skips tests; -DskipTests=false runs them.
const SKIPS_TESTS = /^-DskipTests(=true)?$/i;
// Direct test plugin goals, e.g. surefire:test, failsafe:integration-test, failsafe:verify.
const TEST_GOAL = /^[\w.-]+:(test|integration-test|verify)$/;
// Installed Maven or the wrapper: mvn, mvnw, mvn.cmd, mvnw.cmd.
const MAVEN = /(^|\/)mvnw?(\.cmd)?$/;
// `"test"` and `'test'` are the same argument to Maven as `test`.
const dequote = (token) => token.replace(/^(["'])(.*)\1$/, "$2");

let raw = "";
process.stdin.on("data", (chunk) => (raw += chunk));
process.stdin.on("end", () => {
  try {
    const command = JSON.parse(raw)?.tool_input?.command;
    if (typeof command !== "string") process.exit(0);

    // Judge each chained command on its own. test-local.sh runs pass because they have no mvnw token.
    for (const segment of command.split(/&&|\|\||[;|\n]/)) {
      const tokens = segment.trim().split(/\s+/);
      const maven = tokens.findIndex((t) => MAVEN.test(dequote(t)));
      if (maven === -1) continue;
      const args = tokens.slice(maven + 1).map(dequote);
      if (args.some((a) => SKIPS_TESTS.test(a))) continue;
      if (args.some((a) => TEST_PHASES.has(a) || TEST_GOAL.test(a))) {
        process.stderr.write(MESSAGE + "\n");
        process.exit(2);
      }
    }
  } catch {
    // Unparseable input: never block.
  }
  process.exit(0);
});
