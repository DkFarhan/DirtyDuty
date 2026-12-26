/* global console, fetch, process, setTimeout */
// Authenticated ZAP active scan against the throwaway e2e stack (never production, never the
// dev stack). Start the stack first and leave it up:
//   E2E_KEEP=1 pnpm e2e:local        # then
//   node e2e/zap/active-scan.mjs     # report: e2e/.stack/zap-active/zap-active.{html,json}
//   E2E_STOP=1 pnpm e2e:local
// Signs a fresh person up through the API (code from Mailpit), creates a household with a chore,
// list, item and post, then runs ZAP's automation framework: the session cookie and CSRF header
// on every request, the app's API routes seeded with real ids, a spider of the frontend, and an
// active scan of both. Exits 1 on any High alert.
import { execFileSync } from "node:child_process"
import { randomBytes } from "node:crypto"
import { chmodSync, mkdirSync, readFileSync, writeFileSync } from "node:fs"
import path from "node:path"
import { dayIn, runTimeZone } from "../support/time-zone.ts"

const API = "http://localhost:8090"
const WEB = "http://localhost:3002"
const MAILPIT = "http://localhost:58025"
// How ZAP's container reaches the stack: localhost on Linux (host network), host.docker.internal
// with Docker Desktop on macOS: ZAP_HOST=host.docker.internal node e2e/zap/active-scan.mjs
const ZAP_HOST = process.env.ZAP_HOST ?? "localhost"
const zapUrl = (url) => url.replace("localhost", ZAP_HOST)
const ZAP_IMAGE =
  "ghcr.io/zaproxy/zaproxy:stable@sha256:d0fa70b1d435b883ed66ab97f8b50a5406dc75e9fbaeef80a8884293c8f9437c"
const OUT = path.join(import.meta.dirname, "..", ".stack", "zap-active")

let cookie = ""
let csrf = null
/** fetch against the API with this script's session; keeps the session cookie it is given. */
async function raw(method, route, body, extra = {}) {
  const response = await fetch(API + route, {
    method,
    headers: { Origin: WEB, "Content-Type": "application/json", Cookie: cookie, ...extra },
    body: body === undefined ? undefined : JSON.stringify(body),
  })
  const set = response.headers.get("set-cookie")
  const session = set?.match(/SESSION=[^;]+/)?.[0]
  if (session && session !== cookie) {
    cookie = session
    csrf = null
  }
  return response
}
async function freshCsrf() {
  csrf ??= await (await raw("GET", "/api/auth/csrf")).json()
  return csrf
}
async function call(method, route, body) {
  const extra = {}
  if (method !== "GET") {
    const token = await freshCsrf()
    extra[token.headerName] = token.token
  }
  const response = await raw(method, route, body, extra)
  if (!response.ok) throw new Error(`${method} ${route} -> ${response.status}`)
  const text = await response.text()
  return text ? JSON.parse(text) : null
}
const idOf = (value) => value.id ?? Object.values(value).find((v) => v?.id)?.id

async function code(email) {
  for (let i = 0; i < 40; i++) {
    const list = await (
      await fetch(`${MAILPIT}/api/v1/search?query=${encodeURIComponent(`to:"${email}"`)}`)
    ).json()
    const id = list.messages?.[0]?.ID
    if (id) {
      const text = (await (await fetch(`${MAILPIT}/api/v1/message/${id}`)).json()).Text ?? ""
      const match = String(text).match(/\b(\d{6})\b/)
      if (match) return match[1]
    }
    await new Promise((resolve) => setTimeout(resolve, 250))
  }
  throw new Error("no verification email")
}

const email = `zap-${Date.now()}-${randomBytes(3).toString("hex")}@e2e.test`
await call("POST", "/api/auth/register", {
  displayName: "Zap Scanner",
  email,
  password: `${randomBytes(12).toString("base64url")}9a`,
  termsAccepted: true,
  privacyPolicyAcknowledged: true,
  bornIn: { month: 1, year: 1990 },
})
await call("POST", "/api/auth/email-verification/verify", { code: await code(email) })
const me = await call("GET", "/api/auth/me")
const house = await call("POST", "/api/households", {
  name: "Zap Home",
  timezone: runTimeZone(),
})
const h = `/api/households/${house.id}`
const chore = await call("POST", `${h}/chores`, {
  title: "Dishes",
  difficulty: 2,
  defaultPriority: "NORMAL",
  schedule: {
    recurrenceRule: "FREQ=DAILY",
    timezone: runTimeZone(),
    startsOn: dayIn(runTimeZone()),
    dueTime: "23:30",
    assignmentStrategy: "FIXED",
    fixedAssigneeUserId: me.userId,
  },
})
const list = await call("POST", `${h}/board/lists`, { name: "Shop" })
const item = await call("POST", `${h}/board/lists/${idOf(list)}/items`, { name: "Milk" })
const post = await call("POST", `${h}/board/posts`, {
  type: "HEADS_UP",
  title: "Hello",
  notifyMode: "NONE",
})
await freshCsrf()

const ids = {
  householdId: house.id,
  choreId: idOf(chore),
  listId: idOf(list),
  itemId: idOf(item),
  postId: idOf(post),
  userId: me.userId,
  memberId: me.userId,
}
// GET and a few JSON writes on every route the backend maps, with this person's real ids.
const endpoints = readFileSync(path.join(import.meta.dirname, "endpoints.txt"), "utf8")
  .split("\n")
  .filter((line) => line && !line.startsWith("#"))
  .map((line) => line.split(" "))
  .map(([method, route]) => [method, route.replace(/\{(\w+)\}/g, (_, name) => ids[name] ?? "x")])
  .filter(([method, route]) => !route.includes("/x") && method !== "DELETE")
  // Keep the scan's own session alive.
  .filter(([, route]) => !/logout|account|password|delete|leave|transfer|remove/.test(route))

const requests = endpoints.map(([method, route]) => ({
  url: zapUrl(API) + route,
  method,
  ...(method === "GET" ? {} : { data: "{}", headers: ["Content-Type: application/json"] }),
}))

const replacer = (description, name, value) => ({
  description,
  url: "",
  matchType: "req_header",
  matchString: name,
  matchRegex: false,
  replacementString: value,
})
const plan = {
  env: {
    contexts: [
      {
        name: "dirtyduty",
        urls: [zapUrl(WEB), zapUrl(API)],
        includePaths: [`${zapUrl(WEB)}.*`, `${zapUrl(API)}.*`],
      },
    ],
    parameters: { failOnError: false, progressToStdout: true },
  },
  jobs: [
    {
      type: "replacer",
      rules: [
        replacer("session", "Cookie", cookie),
        replacer("csrf", csrf.headerName, csrf.token),
        replacer("origin", "Origin", WEB),
      ],
    },
    { type: "requestor", requests },
    { type: "spider", parameters: { context: "dirtyduty", url: zapUrl(WEB), maxDuration: 3 } },
    { type: "passiveScan-wait", parameters: { maxDuration: 5 } },
    {
      type: "activeScan",
      parameters: { context: "dirtyduty", maxScanDurationInMins: 20, threadPerHost: 4 },
    },
    {
      type: "report",
      parameters: {
        template: "traditional-html",
        reportDir: "/zap/wrk",
        reportFile: "zap-active.html",
      },
    },
    {
      type: "report",
      parameters: {
        template: "traditional-json",
        reportDir: "/zap/wrk",
        reportFile: "zap-active.json",
      },
    },
  ],
}

mkdirSync(OUT, { recursive: true })
writeFileSync(path.join(OUT, "plan.yaml"), JSON.stringify(plan, null, 2)) // JSON is valid YAML
chmodSync(OUT, 0o777)
console.log(`Scanning ${requests.length} API requests plus the frontend…`)
execFileSync(
  "docker",
  [
    "run",
    "--rm",
    "--network",
    "host",
    "-v",
    `${OUT}:/zap/wrk:rw`,
    ZAP_IMAGE,
    "zap.sh",
    "-cmd",
    "-autorun",
    "/zap/wrk/plan.yaml",
  ],
  { stdio: "inherit" },
)
execFileSync(
  "node",
  [path.join(import.meta.dirname, "high-alerts.mjs"), path.join(OUT, "zap-active.json")],
  {
    stdio: "inherit",
  },
)
