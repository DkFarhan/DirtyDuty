import { randomBytes } from "node:crypto"
import {
  request,
  type APIRequestContext,
  type Browser,
  type BrowserContext,
} from "@playwright/test"
import { dayIn, runTimeZone } from "./time-zone"

/** Test data goes through the public API, as a person using the app would create it. */
export const API_URL = process.env.E2E_API_URL ?? "http://localhost:8090"
export const BASE_URL = process.env.E2E_BASE_URL ?? "http://localhost:3002"
const MAILPIT_URL = process.env.E2E_MAILPIT_URL ?? "http://localhost:58025"

/** A password made for this run; no fixed secrets in the suite. */
export function newPassword() {
  return `${randomBytes(12).toString("base64url")}9a`
}

export function uniqueEmail(label: string) {
  return `${label.toLowerCase().replace(/[^a-z]/g, "")}-${Date.now()}-${randomBytes(3).toString("hex")}@e2e.test`
}

export type ApiUser = {
  name: string
  email: string
  password: string
  userId: string
  api: Api
}

/** One person's API session: a cookie jar plus the CSRF token the backend expects on writes. */
export class Api {
  private csrf: { headerName: string; token: string } | null = null
  constructor(readonly context: APIRequestContext) {}

  static async create() {
    return new Api(
      await request.newContext({ baseURL: API_URL, extraHTTPHeaders: { Origin: BASE_URL } }),
    )
  }

  async call<T = unknown>(method: string, path: string, data?: unknown): Promise<T> {
    const headers: Record<string, string> = {}
    if (method !== "GET") {
      this.csrf ??= await (await this.context.get("/api/auth/csrf")).json()
      headers[this.csrf!.headerName] = this.csrf!.token
    }
    const response = await this.context.fetch(path, { method, data, headers })
    if (!response.ok()) {
      throw new Error(
        `${method} ${path} -> ${response.status()} ${(await response.text()).slice(0, 300)}`,
      )
    }
    const text = await response.text()
    return (text ? JSON.parse(text) : null) as T
  }

  /** Sessions rotate on login and verification; the next write fetches a fresh token. */
  resetCsrf() {
    this.csrf = null
  }

  get = <T = unknown>(path: string) => this.call<T>("GET", path)
  post = <T = unknown>(path: string, data?: unknown) => this.call<T>("POST", path, data ?? {})
  put = <T = unknown>(path: string, data?: unknown) => this.call<T>("PUT", path, data ?? {})
}

/** The newest verification code Mailpit received for this address. */
export async function verificationCode(email: string): Promise<string> {
  for (let attempt = 0; attempt < 40; attempt++) {
    const list = await (
      await fetch(`${MAILPIT_URL}/api/v1/search?query=${encodeURIComponent(`to:"${email}"`)}`)
    ).json()
    const message = list.messages?.[0]
    if (message) {
      const full = await (await fetch(`${MAILPIT_URL}/api/v1/message/${message.ID}`)).json()
      const code = String(full.Text ?? "").match(/\b(\d{6})\b/)?.[1]
      if (code) return code
    }
    await new Promise((resolve) => setTimeout(resolve, 250))
  }
  throw new Error(`No verification email for ${email}`)
}

/** Signs a person up through the API and verifies their email with the code Mailpit received. */
export async function signUp(name: string): Promise<ApiUser> {
  const api = await Api.create()
  const email = uniqueEmail(name)
  const password = newPassword()
  await api.post("/api/auth/register", {
    displayName: name,
    email,
    password,
    termsAccepted: true,
    privacyPolicyAcknowledged: true,
    bornIn: { month: 1, year: 1990 },
  })
  api.resetCsrf()
  await api.post("/api/auth/email-verification/verify", { code: await verificationCode(email) })
  api.resetCsrf()
  const me = await api.get<{ userId: string }>("/api/auth/me")
  return { name, email, password, userId: me.userId, api }
}

export type Household = { id: string; name: string }

export async function createHousehold(owner: ApiUser, name = "Maple Street"): Promise<Household> {
  const household = await owner.api.post<Household>("/api/households", {
    name,
    timezone: runTimeZone(),
  })
  return household
}

/** Joins `member` to the owner's household through the invite link, as a housemate would. */
export async function join(owner: ApiUser, household: Household, member: ApiUser) {
  const link = await owner.api.get<{ token?: string; url?: string }>(
    `/api/households/${household.id}/invite-link`,
  )
  const token = link.token ?? link.url!.split("/").pop()!
  await member.api.post("/api/household-links/join", { token })
}

export function today() {
  return dayIn(runTimeZone())
}

export async function createChore(
  owner: ApiUser,
  household: Household,
  title: string,
  assignee: ApiUser,
  /** Null: any time that day, so it is never overdue, however late the test runs. */
  dueTime: string | null = "23:30",
) {
  return owner.api.post<{ id: string }>(`/api/households/${household.id}/chores`, {
    title,
    difficulty: 2,
    defaultPriority: "NORMAL",
    schedule: {
      recurrenceRule: "FREQ=DAILY",
      timezone: runTimeZone(),
      startsOn: today(),
      dueTime,
      assignmentStrategy: "FIXED",
      fixedAssigneeUserId: assignee.userId,
    },
  })
}

/** A browser context already signed in as `user` (the API session's cookies). */
export async function signedInContext(
  browser: Browser,
  user: ApiUser,
  theme: "dark" | "light" = "dark",
) {
  const context: BrowserContext = await browser.newContext({
    baseURL: BASE_URL,
    viewport: { width: 390, height: 844 },
    timezoneId: runTimeZone(),
    storageState: await user.api.context.storageState(),
  })
  // Init scripts also run in about:blank, where storage is off limits: skip those documents.
  await context.addInitScript((value) => {
    try {
      localStorage.setItem("dirtyduty-theme", value)
    } catch {
      // about:blank: nothing to theme.
    }
  }, theme)
  return context
}
