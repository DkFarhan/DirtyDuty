#!/usr/bin/env node
// PreToolUse (Edit|Write|MultiEdit): block changes to
//   - Flyway migrations that already exist on origin/main (applied migrations are immutable;
//     new ones, including those created on the current branch, stay editable), and
//   - .env / .env.* files other than *.example templates.
// Exit 2 blocks (reason on stderr); anything unexpected exits 0.

const path = require("path");
const { spawnSync } = require("child_process");

const MIGRATION_DIR = "backend/src/main/resources/db/migration/";

let raw = "";
process.stdin.on("data", (chunk) => (raw += chunk));
process.stdin.on("end", () => {
  try {
    const input = JSON.parse(raw);
    const filePath = input?.tool_input?.file_path;
    if (typeof filePath !== "string" || filePath === "") process.exit(0);

    const base = path.basename(filePath);
    if ((base === ".env" || base.startsWith(".env.")) && !base.endsWith(".example")) {
      block(`${base} holds local secrets; edit it yourself (only *.example templates are editable here).`);
    }

    const root = process.env.CLAUDE_PROJECT_DIR || input.cwd || process.cwd();
    const rel = path.relative(root, path.resolve(root, filePath)).split(path.sep).join("/");
    if (rel.startsWith(MIGRATION_DIR)) {
      const onMain = spawnSync("git", ["cat-file", "-e", `origin/main:${rel}`], { cwd: root });
      if (onMain.status === 0) {
        block(`${base} is on origin/main, so it may already be applied; migrations are forward-only, add a new one (/new-migration).`);
      }
    }
  } catch {
    // Unparseable input: never block.
  }
  process.exit(0);
});

function block(reason) {
  process.stderr.write(reason + "\n");
  process.exit(2);
}
