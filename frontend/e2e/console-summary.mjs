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
// The app asks /api/auth/me whether anyone is signed in; on the sign-in screen the answer is 401,
// which Chrome logs as a failed resource. That one is expected.
const signedOutCheck = (e) =>
  e.kind === "error" && /status of 401/.test(e.text) && /\/api\/auth\/me$/.test(e.url)
// The under-13 test is refused an account with a 403, which Chrome logs the same way.
const ageRefusal = (e) =>
  /^someone under 13\b/.test(e.test) &&
  e.kind === "error" &&
  /status of 403/.test(e.text) &&
  /\/api\/auth\/register$/.test(e.url)
// The page-not-found test opens an address that doesn't exist; its 404 is what it checks.
const missingPage = (e) =>
  /^an address that doesn't exist\b/.test(e.test) &&
  e.kind === "error" &&
  /status of 404/.test(e.text) &&
  /\/no-such-page$/.test(e.url)
// These cut the connection themselves.
const lostConnection = (e) =>
  (/^(a chore whose answer got lost|offline: a chore can't be marked done|Home can't load: one message|back online: every screen|a form that could not save)\b/.test(
    e.test,
  ) &&
    e.kind === "error" &&
    /net::ERR_(CONNECTION_RESET|INTERNET_DISCONNECTED)/.test(e.text)) ||
  // This one only stops what My Chores loads, to see its message.
  (/^a 320 px phone\b/.test(e.test) &&
    e.kind === "error" &&
    /net::ERR_FAILED/.test(e.text) &&
    /\/my-chores(\?|$)/.test(e.url))
const expected = entries.filter(signedOutCheck)
const lost = entries.filter(lostConnection)
const refusals = entries.filter(ageRefusal)
const missing = entries.filter(missingPage)
const errors = entries.filter(
  (e) =>
    e.kind !== "csp" &&
    !signedOutCheck(e) &&
    !ageRefusal(e) &&
    !missingPage(e) &&
    !lostConnection(e),
)

console.log(`CSP report-only violations: ${[...csp.values()].reduce((a, b) => a + b, 0)}`)
for (const [text, count] of [...csp].sort((a, b) => b[1] - a[1])) console.log(`  ${count}× ${text}`)
console.log(`Expected signed-out 401s from /api/auth/me: ${expected.length}`)
console.log(`Expected age-check 403s from /api/auth/register: ${refusals.length}`)
console.log(`Expected 404s from the page-not-found test: ${missing.length}`)
console.log(`Expected failed requests from the lost-connection tests: ${lost.length}`)
console.log(`Other console/page errors: ${errors.length}`)
for (const error of errors)
  console.log(`  [${error.test}] ${error.kind}: ${error.text.slice(0, 300)}`)
process.exit(errors.length > 0 ? 1 : 0)
