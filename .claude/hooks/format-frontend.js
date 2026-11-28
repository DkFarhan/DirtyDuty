#!/usr/bin/env node
// PostToolUse (Edit|Write|MultiEdit): run Prettier on the one edited frontend .ts/.tsx/.css file.
// Never fails the edit: Prettier errors are ignored and the hook always exits 0.

const fs = require("fs");
const path = require("path");
const { spawnSync } = require("child_process");

let raw = "";
process.stdin.on("data", (chunk) => (raw += chunk));
process.stdin.on("end", () => {
  try {
    const input = JSON.parse(raw);
    const filePath = input?.tool_input?.file_path;
    if (typeof filePath !== "string" || !/\.(ts|tsx|css)$/.test(filePath)) process.exit(0);

    const root = process.env.CLAUDE_PROJECT_DIR || input.cwd || process.cwd();
    const frontend = path.join(root, "frontend");
    const abs = path.resolve(root, filePath);
    const rel = path.relative(frontend, abs);
    if (rel.startsWith("..") || path.isAbsolute(rel) || rel.split(path.sep).includes("node_modules")) {
      process.exit(0);
    }
    if (!fs.existsSync(abs)) process.exit(0);

    spawnSync("pnpm", ["exec", "prettier", "--write", rel], {
      cwd: frontend,
      stdio: "ignore",
      timeout: 30000,
    });
  } catch {
    // Ignore: formatting is best-effort.
  }
  process.exit(0);
});
