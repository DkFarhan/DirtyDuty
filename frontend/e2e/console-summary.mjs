/* global URL, console, process */
// Summarises e2e/.stack/console.jsonl after a run: the CSP violations Report-Only mode logged
// (grouped), and every other console or page error. Exits 1 if there is any non-CSP error.
// Usage (from frontend/): node e2e/console-summary.mjs
import { existsSync, readFileSync } from "node:fs"

const file = new URL("./.stack/console.jsonl", import.meta.url)
const lines = existsSync(file) ? readFileSync(file, "utf8").split("\n").filter(Boolean) : []
const entries = lines.map((line) => JSON.parse(line))

const csp = new Map()
for (const entry of entries.filter((e) => e.kind === "csp")) {
  const key = entry.text.replace(/'nonce-[^']+'/g, "'nonce-…'").slice(0, 300)
  csp.set(key, (csp.get(key) ?? 0) + 1)
}
const errors = entries.filter((e) => e.kind !== "csp")

console.log(`CSP report-only violations: ${[...csp.values()].reduce((a, b) => a + b, 0)}`)
for (const [text, count] of [...csp].sort((a, b) => b[1] - a[1])) console.log(`  ${count}× ${text}`)
console.log(`Other console/page errors: ${errors.length}`)
for (const error of errors)
  console.log(`  [${error.test}] ${error.kind}: ${error.text.slice(0, 300)}`)
process.exit(errors.length > 0 ? 1 : 0)
