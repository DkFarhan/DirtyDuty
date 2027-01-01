import { CONNECTION_ERROR } from "@/lib/connection-message"

const API_BASE_URL = (process.env.NEXT_PUBLIC_API_BASE_URL ?? "http://localhost:8080").replace(
  /\/$/,
  "",
)

const INVALID_INVITE_LINK_MESSAGE =
  "This invite isn’t valid anymore. Ask a housemate for a new link."

export const apiUrl = (path: string) => `${API_BASE_URL}${path}`

type HttpMethod = "GET" | "POST" | "PUT" | "PATCH" | "DELETE"

type ApiRequestOptions = {
  method?: HttpMethod
  body?: unknown
  headers?: Record<string, string>
  signal?: AbortSignal
}

export type ApiErrorKind =
  "validation" | "unauthenticated" | "forbidden" | "conflict" | "server" | "network"

export class ApiError extends Error {
  readonly status: number | null
  readonly kind: ApiErrorKind
  readonly details: unknown

  constructor(message: string, status: number | null, kind: ApiErrorKind, details: unknown = null) {
    super(message)
    this.name = "ApiError"
    this.status = status
    this.kind = kind
    this.details = details
  }
}

type CsrfResponse = {
  token: string
  headerName: string
}

let csrfState: CsrfResponse | null = null

/**
 * Routes whose 401 means "wrong password" (or no session yet), not "this session is gone". Every
 * other 401 comes from the server's sign-in check: the session expired or was signed out, e.g. by a
 * password change elsewhere.
 */
const CREDENTIAL_401_PATHS = new Set([
  "/api/auth/login",
  "/api/auth/logout",
  "/api/auth/register",
  "/api/auth/google/link",
  "/api/auth/email-verification/correct-email",
  "/api/auth/email-verification/recovery/complete",
])

/**
 * Calls whose success changes which session this browser has: signing in (login, register,
 * recovery, Google link) or out. Each one starts a new auth generation. Landing back from Google
 * sign-in is a full page load, which starts the count afresh with no older requests in flight.
 */
const SESSION_CHANGING_PATHS = new Set([
  "/api/auth/login",
  "/api/auth/register",
  "/api/auth/email-verification/recovery/complete",
  "/api/auth/google/link",
  "/api/auth/logout",
  "/api/auth/change-password",
  "/api/auth/delete-account",
  "/api/auth/email-verification/correct-email",
])

let authGeneration = 0

/**
 * Goes up whenever a sign-in or sign-out succeeds. A 401 only ends the session if the request was
 * sent in the current generation: a late answer to a request sent under an earlier session must not
 * sign out someone who has just signed in again.
 */
export function currentAuthGeneration() {
  return authGeneration
}

let sessionEndedHandler: (() => void) | null = null

/** Called whenever an API call finds the session gone, so the app can return to sign-in. */
export function setSessionEndedHandler(handler: (() => void) | null) {
  sessionEndedHandler = handler
}

let reviewDueHandler: (() => void) | null = null

/** Called whenever an API call is refused because the current policies aren't accepted yet. */
export function setReviewDueHandler(handler: (() => void) | null) {
  reviewDueHandler = handler
}

function errorKind(status: number): ApiErrorKind {
  if (status === 401) return "unauthenticated"
  if (status === 403) return "forbidden"
  if (status === 409) return "conflict"
  if (status >= 400 && status < 500) return "validation"
  return "server"
}

/** Chore category messages from the server that are safe and useful to show as written. */
const CATEGORY_MESSAGES = new Set([
  "Enter a category name.",
  "Category names can be at most 40 characters.",
  "Choose an icon for this category.",
  "A category with this name already exists.",
  "A household can have at most 40 categories.",
  "The new order must list every category in this household exactly once.",
  "Category was not found in this household.",
])

/** Single-occurrence action messages from the server that are safe to show as written. */
const OCCURRENCE_ACTION_MESSAGES = [
  /^You can only move chores that are assigned to you\.$/,
  /^Only a chore that is still to do can be (moved|skipped|reassigned)\.$/,
  /^Choose a day to move this chore to\.$/,
  /^Choose today or a later day\.$/,
  /^You can move your chore up to 7 days before or after its original day\.$/,
  /^This chore is already scheduled on that day\.$/,
  /^The selected due date has a cancelled assignment\. Choose another due date\.$/,
  /^Only household owners and admins can (skip|restore|reassign) a chore\.$/,
  /^Only a skipped chore can be restored\.$/,
  /^This day has passed, so the skip can't be undone\.$/,
  /^Turn this chore back on before restoring a skipped day\.$/,
  /^This day is no longer part of the chore's schedule\.$/,
  /^Choose one person for this chore\.$/,
  /^Choose between 1 and \d+ people for this chore\.$/,
  /^Everyone you choose must be a current household member\.$/,
  /^Assignment was not found in this household\.$/,
  /^A When needed chore can't be (moved|skipped)\.$/,
  /^This chore has already moved on to its next one, so the skip can't be undone\.$/,
  /^Choose someone in this chore's rotation\.$/,
]

/** Completing and flagging household jobs ("After it's done" and "When needed"). */
const JOB_MESSAGES = [
  /^Already done by [^\n]{1,80}\.$/,
  /^Already flagged at \d{1,2}:\d{2} (AM|PM)\.$/,
  /^Only people in this chore's rotation can complete it\.$/,
  /^Only a When needed chore can be flagged\.$/,
  /^This chore is already done\.$/,
  /^Assignment was not found in this household\.$/,
  /^This chore was cancelled, so it can't be done\.$/,
]

/** Ticking a chore's checklist steps (E12), as the server words them. */
const STEP_MESSAGES = [
  /^This step is no longer on the chore\.$/,
  /^Steps can only be ticked while the chore is still to do\.$/,
  /^Only the people doing this chore can tick its steps\.$/,
  /^Assignment was not found in this household\.$/,
]

/** Household Board messages from the server that are safe to show as written. */
const BOARD_MESSAGES = [
  /^Household was not found\.$/,
  /^This post is no longer on the board\.$/,
  /^Enter what's happening\.$/,
  /^Keep it to 120 characters\.$/,
  /^Details can be at most 2000 characters\.$/,
  /^Choose Event, Problem or Heads-up\.$/,
  /^Choose a date for this event\.$/,
  /^Choose today or a later date\.$/,
  /^Add a start time first\.$/,
  /^The end time must be after the start time\.$/,
  /^Only owners and admins can pin posts\.$/,
  /^Choose who gets a notification\.$/,
  /^Pick at least one person to notify\.$/,
  /^Everyone you pick must be a current household member\.$/,
  /^Only the person who posted it or an owner or admin can (edit this post|delete this post|send a reminder)\.$/,
  /^This post is in Past and can't be (edited|confirmed|reminded about) anymore\.$/,
  /^[^\n]{1,80} is already handling it\.$/,
  /^Only a problem can be (handled|marked fixed)\.$/,
  /^This problem is already fixed\.$/,
  /^Already fixed by [^\n]{1,80}\.$/,
  /^Already reminded at \d{1,2}:\d{2} (AM|PM)\.$/,
  /^Everyone has seen this post\.$/,
  /^Send at most 100 posts at a time\.$/,
  // Lists
  /^This list is no longer on the board\.$/,
  /^This item is no longer on the list\.$/,
  /^This item is already bought\.$/,
  /^Enter a name for the list\.$/,
  /^Keep list names to 40 characters\.$/,
  /^There's already a list called [^\n]{1,40}\.$/,
  /^You can have at most 20 lists\. Archive one to make room\.$/,
  /^Shopping can't be (renamed|archived)\.$/,
  /^Enter an item\.$/,
  /^Keep items to 80 characters\.$/,
  /^Keep the note to 60 characters\.$/,
  /^[^\n]{1,80} is already on this list\.$/,
  /^This action isn't available\.$/,
  /^You can post one urgent post an hour\. Try again at \d{1,2}:\d{2} (AM|PM)\.$/,
]

/** Away mode's date checks and states (E10), shown as the server words them. */
const AWAY_MESSAGES = new Set([
  "Choose when you're away from.",
  "Choose when you're back.",
  "Away mode can't start in the past.",
  "The end date can't be before the start date.",
  "Choose an end date from today on.",
  "Away mode can last up to 90 days.",
  "There are already away dates set. Change those instead.",
  "Away mode isn't on.",
  "Away mode has already started. Use I'm back now instead.",
  "Only owners and admins can set away mode for someone else.",
])

/** Hand-off and swap requests (E11), as the server words them. */
const REQUEST_MESSAGES = [
  /^This chore already has an open request\.$/,
  /^Only someone doing this chore can ask about it\.$/,
  /^This chore isn't waiting to be done\.$/,
  /^This chore is already due, so it's too late to ask\.$/,
  /^Nobody else can take it that day\.$/,
  /^A When needed chore can't be swapped\. Pass your turn\.$/,
  /^This request is no longer open\.$/,
  /^This chore changed, so the request was closed\.$/,
  /^Already taken by .+\.$/,
  /^Choose the chore to ask about\.$/,
  /^Choose a hand-off or a swap\.$/,
  /^Choose one of their chores to swap for\.$/,
  /^A hand-off doesn't trade another chore\.$/,
  /^Choose someone else\.$/,
  /^They already do this chore\.$/,
  /^Choose someone in this chore's rotation\.$/,
  /^Choose someone in this household\.$/,
  /^They're away that day, so they can't be asked\.$/,
  /^Choose one of their chores in the next 14 days\.$/,
  /^You can't take this one\.$/,
  /^This request is for someone else\.$/,
  /^You can't answer your own request\.$/,
  /^Only the person who asked can cancel it\.$/,
  /^Request was not found in this household\.$/,
  /^Assignment was not found in this household\.$/,
]

/** Notification settings the server checks when they're saved. */
const PREFERENCE_MESSAGES = new Set([
  "Quiet hours can't start and end at the same time.",
  "Both quiet hours start and end must be provided.",
])

/** Chore type settings checked when a chore is saved. */
const CHORE_KIND_MESSAGES = new Set([
  "An end date doesn't apply to this chore type.",
  "A number of times doesn't apply to this chore type.",
  "Choose how long after it's done the next one is due.",
  "Choose between 1 and 365 days after it's done.",
  "Choose between 1 and 52 weeks after it's done.",
  "Choose the first due date.",
  '"Do at least every" only applies to When needed chores.',
  "An interval after it's done doesn't apply to When needed chores.",
  'Choose "at least every" between 1 and 30 days.',
  "A When needed chore either rotates or has one fixed person.",
  "Balanced isn't available for When needed chores. Choose Take turns instead.",
  "Choose who does this chore: one fixed person, random, or a rotation.",
  "This chore type is done by one person at a time.",
  "This schedule never produces a date. Check its start date and active months.",
  "Choose either an end date or a number of times, not both.",
  "Schedule end date cannot be before its start date.",
  "Week by week is only for chores on a schedule. Choose Take turns instead.",
  "Week by week needs a chore that repeats.",
  "Week by week is one person at a time.",
  "Choose between 1 and 8 weeks for each person.",
  "Everyone only works with Take turns, Week by week, Balanced or Mix it up.",
  // Checklists (E12)
  "A chore can have at most 15 steps.",
  "Enter a step, or remove it.",
  "Keep each step to 80 characters.",
  "Choose between 1 and 10 chores to add.",
  "Notes can be at most 2000 characters.",
  "A household can have at most 300 chores. Archive one to make room.",
  // Reminder levels (E13)
  "Choose a reminder level.",
])

/** Reminders for new chores in household settings (E13), as the server words them. */
const REMINDER_SETTING_MESSAGES = new Set([
  "Choose a reminder level.",
  "Only the household owner or an admin can change reminders for new chores.",
])

/** How many households one person may own, as the server words it. */
const HOUSEHOLD_LIMIT_MESSAGES = new Set([
  "You can own at most 10 households. Transfer or delete one first.",
  "They already own 10 households, so they can't take over this one.",
])

/** The server's code for a 403 that only means the CSRF token is missing or out of date. */
const CSRF_TOKEN_INVALID = "CSRF_TOKEN_INVALID"

/**
 * Writes made before signing in, sent again by themselves with a new CSRF token. A signed-in write
 * isn't: this browser may have changed account in another tab since the screen was opened.
 */
const SIGNED_OUT_PATHS =
  /^\/api\/(auth\/(login|register|google\/link|password-reset\/(request|check|confirm)|email-verification\/recovery\/complete)|household-links\/preview)$/

export const MINIMUM_AGE_MESSAGE = "DirtyDuty is for people aged 13 and over."
export const AGE_REFUSAL_MESSAGE = `You can't create a DirtyDuty account right now. ${MINIMUM_AGE_MESSAGE}`
export const BIRTH_MONTH_MESSAGE = "Choose the month and year you were born."

/** Every sign-in or password check is busy: nothing was checked or changed. */
const BUSY_MESSAGE = "DirtyDuty is busy right now. Please try again in a moment."

/** Sent once more after a lost answer: the first try was saved, and somebody removed it since. */
const REMOVED_SINCE_MESSAGE = "This was saved, and has been removed since."

function messageFor(
  status: number,
  path: string,
  payload?: unknown,
  method: HttpMethod = "GET",
): string {
  if (
    status === 400 &&
    method === "PUT" &&
    /^\/api\/households\/[^/]+\/chores\/[^/]+$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    payload.message ===
      "A recurring chore with existing assignment history cannot be converted to one-time. Create a separate one-time chore to preserve its history."
  ) {
    return "This chore has recurring assignment history and can't be changed to a one-time chore. Keep its recurring schedule or create a new one-time chore."
  }
  if (
    status === 400 &&
    (method === "POST" || method === "PUT") &&
    /^\/api\/households\/[^/]+\/chores(\/[^/]+)?$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    payload.message === "Every selected participant must be an ACTIVE member of this household."
  ) {
    return "Someone you picked is no longer in the household. Check Who and try again."
  }
  if (
    status === 400 &&
    (method === "POST" || method === "PUT") &&
    /^\/api\/households\/[^/]+\/chores(\/[^/]+)?$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    (payload.message === "FIXED assignment requires exactly People Needed distinct members." ||
      payload.message === "Rotation and random pools must contain at least People Needed members.")
  ) {
    return "Not enough people are picked for how many do it each time. Check Who and try again."
  }
  if (
    (status === 400 || status === 404) &&
    /^\/api\/households\/[^/]+\/assignments\/[^/]+\/(move|skip|unskip|assignees)$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    OCCURRENCE_ACTION_MESSAGES.some((pattern) => pattern.test(payload.message as string))
  ) {
    return payload.message
  }
  if (
    (status === 400 || status === 403 || status === 404 || status === 409) &&
    /^\/api\/households\/[^/]+\/assignments\/[^/]+\/(complete|flag)$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    JOB_MESSAGES.some((pattern) => pattern.test(payload.message as string))
  ) {
    return payload.message
  }
  if (
    (status === 400 || status === 403 || status === 404) &&
    /^\/api\/households\/[^/]+\/assignments\/[^/]+\/steps\/[^/]+$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    STEP_MESSAGES.some((pattern) => pattern.test(payload.message as string))
  ) {
    return payload.message
  }
  if (
    (status === 400 || status === 403 || status === 404 || status === 409) &&
    /^\/api\/households\/[^/]+\/board(\/.*)?$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    BOARD_MESSAGES.some((pattern) => pattern.test(payload.message as string))
  ) {
    return payload.message
  }
  if (
    (status === 400 || status === 403 || status === 404 || status === 409) &&
    /^\/api\/households\/[^/]+\/(requests(\/[^/]+\/(accept|decline|cancel))?|assignments\/[^/]+\/request-candidates)$/.test(
      path,
    ) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    REQUEST_MESSAGES.some((pattern) => pattern.test(payload.message as string))
  ) {
    return payload.message
  }
  if (
    (status === 400 || status === 403) &&
    /^\/api\/households\/[^/]+\/members\/[^/]+\/away(\/(preview|end))?$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    AWAY_MESSAGES.has(payload.message)
  ) {
    return payload.message
  }
  if (
    status === 400 &&
    method === "PUT" &&
    path === "/api/notifications/preferences" &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    PREFERENCE_MESSAGES.has(payload.message)
  ) {
    return payload.message
  }
  if (
    status === 400 &&
    (method === "POST" || method === "PUT") &&
    /^\/api\/households\/[^/]+\/chores(\/[^/]+)?$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    CHORE_KIND_MESSAGES.has(payload.message)
  ) {
    return payload.message
  }
  if (
    (status === 400 || status === 403) &&
    method === "PUT" &&
    /^\/api\/households\/[^/]+\/settings\/reminders$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    REMINDER_SETTING_MESSAGES.has(payload.message)
  ) {
    return payload.message
  }
  if (
    (status === 400 || status === 404 || status === 409) &&
    /^\/api\/households\/[^/]+\/chore-categories(\/[^/]+)?$/.test(path) &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    CATEGORY_MESSAGES.has(payload.message)
  ) {
    return payload.message
  }
  if (status === 429 && (path === "/api/auth/login" || path === "/api/auth/google/link")) {
    return "Too many sign-in attempts. Please wait and try again, or reset your password."
  }
  if (status === 429 && path === "/api/auth/password-reset/confirm") {
    // The link may still be good: the reset screen keeps it for a retry.
    return "Too many attempts. Please wait a few minutes and try again."
  }
  if (status === 429 && path.startsWith("/api/auth/email-verification/")) {
    return "Please wait before trying again."
  }
  if (
    status === 400 &&
    (path === "/api/auth/email-verification/verify" ||
      path === "/api/auth/email-verification/recovery/complete") &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    payload.message === "The verification code is invalid or expired."
  ) {
    return payload.message
  }
  if (
    status === 400 &&
    path === "/api/auth/email-verification/recovery/complete" &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    payload.message === "Your new password must be different from your current password."
  ) {
    return payload.message
  }
  if (
    status === 409 &&
    path === "/api/auth/email-verification/correct-email" &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    payload.message ===
      "This email address cannot be changed automatically. Please contact DirtyDuty support."
  ) {
    return payload.message
  }
  if (
    status === 400 &&
    path === "/api/auth/password-reset/confirm" &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    payload.message === "Your new password must be different from your current password."
  ) {
    return payload.message
  }
  if (
    status === 400 &&
    path.startsWith("/api/households") &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    typeof payload.message === "string" &&
    HOUSEHOLD_LIMIT_MESSAGES.has(payload.message)
  ) {
    return payload.message
  }
  if (
    status === 503 &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    payload.message === BUSY_MESSAGE
  ) {
    return payload.message
  }
  if (status === 403 && isAgeRefusal(payload)) return AGE_REFUSAL_MESSAGE
  if (status === 400 && errorCode(payload) === "BIRTH_MONTH_INVALID") return BIRTH_MONTH_MESSAGE
  if (status === 401 && path === "/api/auth/login") return "Invalid email or password"
  // Invalid, reset or expired: one neutral message that never says which.
  if (status === 404 && path.startsWith("/api/household-links/")) return INVALID_INVITE_LINK_MESSAGE
  if (status === 401 && path === "/api/auth/logout") {
    return "Unable to confirm sign out. Your session may still be active."
  }
  if (status === 400 && path === "/api/auth/change-password") {
    return "Your current password is incorrect or the new password is not valid."
  }
  if (status === 400 && path === "/api/auth/password-reset/confirm") {
    return "This reset link is invalid or expired. Request a new one."
  }
  if (status === 400 && path === "/api/auth/delete-account") {
    return "We couldn't delete this account. Check your password and email confirmation."
  }
  if (status === 400 && path === "/api/auth/legal-acceptance") {
    return "Please accept the Terms of Service and acknowledge the Privacy Policy."
  }
  if (status === 401) return "Your session could not be verified. Please sign in again."
  if (status === 403 && hasCode(payload, "EMAIL_VERIFICATION_REQUIRED")) {
    return "Verify your email to continue."
  }
  if (status === 403 && hasCode(payload, "LEGAL_ACCEPTANCE_REQUIRED")) {
    return "Please accept the Terms of Service and acknowledge the Privacy Policy."
  }
  if (status === 403 && path.startsWith("/api/households")) {
    return "You are not authorized to perform this household action."
  }
  if (status === 403) return "Your security token expired. Please try again."
  if (status === 409 && path === "/api/auth/register")
    return "Unable to complete registration with this email. If you've registered before, try signing in or recovering your account."
  if (status === 409 && path === "/api/auth/delete-account") return "You still own households."
  if (status === 409 && path === "/api/auth/legal-acceptance") {
    return "You're signed in to a different account now. Please answer again."
  }
  if (status === 410 && CREATING_PATHS.test(path)) return REMOVED_SINCE_MESSAGE
  if (status === 409) return "This request conflicts with the current state."
  if (
    status === 429 &&
    payload !== null &&
    typeof payload === "object" &&
    "message" in payload &&
    payload.message === "You're doing that a lot. Wait a minute and try again."
  ) {
    return payload.message
  }
  if (status === 429) return "Too many attempts. Please wait a few minutes and try again."
  if (status >= 400 && status < 500) return "Please check your information and try again."
  return "Something went wrong. Please try again."
}

/** The server's machine-readable reason for a 403 (email verification, legal acceptance, CSRF). */
function hasCode(payload: unknown, code: string) {
  return (
    payload !== null && typeof payload === "object" && "code" in payload && payload.code === code
  )
}

const errorCode = (payload: unknown) =>
  payload !== null && typeof payload === "object" && "error" in payload ? payload.error : null

const isAgeRefusal = (payload: unknown) =>
  errorCode(payload) === "AGE_REQUIREMENT" || errorCode(payload) === "AGE_REFUSED"

/**
 * Someone answered that they are under 13. "not-allowed": there is no account (any more).
 * "locked": their existing account is locked. Null for any other error.
 */
export function ageRefusal(error: unknown): "not-allowed" | "locked" | null {
  if (!(error instanceof ApiError) || error.status !== 403) return null
  if (errorCode(error.details) === "AGE_REQUIREMENT") return "not-allowed"
  return errorCode(error.details) === "AGE_REFUSED" ? "locked" : null
}

/** The server couldn't use the month and year they chose. */
export const isBirthMonthError = (error: unknown) =>
  error instanceof ApiError && errorCode(error.details) === "BIRTH_MONTH_INVALID"

async function readPayload(response: Response): Promise<unknown> {
  const contentType = response.headers.get("content-type") ?? ""
  if (!contentType.includes("application/json")) return null

  try {
    return await response.json()
  } catch {
    return null
  }
}

/** Registration's field messages from the server, as written there, by the form field they belong to. */
const REGISTER_FIELD_MESSAGES: Record<string, { field: RegisterField; messages: string[] }> = {
  displayName: {
    field: "name",
    messages: ["Display name is required", "Display name must be between 2 and 100 characters"],
  },
  email: {
    field: "email",
    messages: ["Email is required", "Email must be valid", "Email must be 320 characters or fewer"],
  },
  password: {
    field: "password",
    messages: ["Password is required", "Password must be between 12 and 128 characters"],
  },
}

export type RegisterField = "name" | "email" | "password"

/**
 * The per-field messages in a failed registration (400 "{displayName=…, password=…}"), keyed by
 * the register form's fields. Only known messages are kept, each ending in a full stop.
 */
export function registerFieldErrors(error: unknown): Partial<Record<RegisterField, string>> {
  if (!(error instanceof ApiError) || error.status !== 400) return {}
  const details = error.details
  const raw =
    details !== null && typeof details === "object" && "message" in details
      ? (details as { message: unknown }).message
      : null
  if (typeof raw !== "string") return {}
  const body = /^\{([\s\S]*)\}$/.exec(raw)?.[1]
  if (!body) return {}
  const result: Partial<Record<RegisterField, string>> = {}
  const pattern = /(?:^|, )(\w+)=/g
  const starts = [...body.matchAll(pattern)]
  starts.forEach((match, index) => {
    const known = REGISTER_FIELD_MESSAGES[match[1]]
    const end = index + 1 < starts.length ? starts[index + 1].index : body.length
    const message = body.slice((match.index ?? 0) + match[0].length, end)
    if (known && known.messages.includes(message) && !result[known.field]) {
      result[known.field] = `${message}.`
    }
  })
  return result
}

/** Requests that make something new: a chore or several, a Board post, a household. */
const CREATING_PATHS = /^\/api\/households(\/[^/]+\/(chores|chores\/batch|board\/posts))?$/

/**
 * The key of each of those that got no proper answer, by what was sent and by whom. It may have been
 * saved all the same: sent once more with the same key, the server answers with what it saved then
 * instead of saving it twice. Anything else gets a new key. Only in this page's memory, so two tabs
 * never share one.
 */
const unansweredKeys = new Map<string, { key: string; at: number }>()
/** This long after the last try, the same words are something new and not a second try. */
const FORGOTTEN_MS = 3_600_000

/** A random UUID, also where crypto.randomUUID is missing (http on the local network). */
function newKey() {
  if (typeof crypto.randomUUID === "function") return crypto.randomUUID()
  const bytes = crypto.getRandomValues(new Uint8Array(16))
  bytes[6] = (bytes[6] & 0x0f) | 0x40
  bytes[8] = (bytes[8] & 0x3f) | 0x80
  const hex = Array.from(bytes, (byte) => byte.toString(16).padStart(2, "0")).join("")
  return hex.replace(/^(.{8})(.{4})(.{4})(.{4})(.{12})$/, "$1-$2-$3-$4-$5")
}

async function request<T>(path: string, options: ApiRequestOptions = {}): Promise<T> {
  if (options.method !== "POST" || !CREATING_PATHS.test(path)) return send<T>(path, options)
  const sent = `${authGeneration} ${path} ${JSON.stringify(options.body)}`
  const now = Date.now()
  for (const [old, { at }] of unansweredKeys)
    if (now - at > FORGOTTEN_MS) unansweredKeys.delete(old)
  const key = unansweredKeys.get(sent)?.key ?? newKey()
  // From now until an answer comes: the first try may still be on its way when the second one starts.
  unansweredKeys.set(sent, { key, at: now })
  /** Only its own: after an answer the same words may be on their way again, with a new key. */
  const end = () => {
    if (unansweredKeys.get(sent)?.key === key) unansweredKeys.delete(sent)
  }
  try {
    const headers = { ...options.headers, "Idempotency-Key": key }
    const answer = await send<T>(path, { ...options, headers })
    end()
    return answer
  } catch (cause) {
    const unsure = cause instanceof ApiError && ["network", "server"].includes(cause.kind)
    if (!unsure) end()
    throw cause
  }
}

/** How long a screen waits for what it shows: then it says so and offers to try again. */
const PATIENCE_MS = 30_000

async function send<T>(path: string, options: ApiRequestOptions): Promise<T> {
  // Only reading gives up. A change may well have been saved, so its answer is waited for.
  if (options.method && options.method !== "GET") return exchange<T>(path, options)
  let timer: ReturnType<typeof setTimeout> | undefined
  const patience = new Promise<never>((_, giveUp) => {
    timer = setTimeout(() => giveUp(noAnswer()), PATIENCE_MS)
  })
  try {
    return await Promise.race([exchange<T>(path, options), patience])
  } finally {
    clearTimeout(timer)
  }
}

const noAnswer = () => new ApiError(CONNECTION_ERROR, null, "network")

async function exchange<T>(path: string, options: ApiRequestOptions): Promise<T> {
  const generation = authGeneration
  const method = options.method ?? "GET"
  const headers = new Headers(options.headers)
  if (options.body !== undefined) headers.set("Content-Type", "application/json")

  if (method !== "GET") {
    const csrf = await getCsrfToken()
    headers.set(csrf.headerName, csrf.token)
  }

  const once = async () => {
    try {
      return await fetch(apiUrl(path), {
        method,
        credentials: "include",
        headers,
        body: options.body === undefined ? undefined : JSON.stringify(options.body),
        signal: options.signal,
      })
    } catch {
      throw noAnswer()
    }
  }

  let response = await once()
  let payload = response.ok ? null : await readPayload(response)
  if (
    SIGNED_OUT_PATHS.test(path) &&
    response.status === 403 &&
    hasCode(payload, CSRF_TOKEN_INVALID)
  ) {
    // The token's session ended, e.g. a sign-in page left open for a while. The server refused the
    // request before doing anything, so it is safe to send once more with a new token.
    csrfState = null
    const csrf = await getCsrfToken()
    headers.set(csrf.headerName, csrf.token)
    response = await once()
    payload = response.ok ? null : await readPayload(response)
  }

  if (!response.ok) {
    if (response.status === 403) csrfState = null
    if (
      response.status === 401 &&
      !CREDENTIAL_401_PATHS.has(path) &&
      generation === authGeneration
    ) {
      // The session's CSRF token went with it.
      csrfState = null
      sessionEndedHandler?.()
    }
    if (response.status === 403 && hasCode(payload, "LEGAL_ACCEPTANCE_REQUIRED")) {
      reviewDueHandler?.()
    }
    throw new ApiError(
      messageFor(response.status, path, payload, method),
      response.status,
      errorKind(response.status),
      payload,
    )
  }

  if (SESSION_CHANGING_PATHS.has(path)) authGeneration += 1
  const answer = await readPayload(response)
  // Cancelled halfway through the answer: that is no answer, not an empty one.
  if (options.signal?.aborted) {
    throw noAnswer()
  }
  return answer as T
}

export async function getCsrfToken(): Promise<CsrfResponse> {
  if (csrfState) return csrfState

  let response: Response
  try {
    response = await fetch(apiUrl("/api/auth/csrf"), { credentials: "include" })
  } catch {
    throw noAnswer()
  }

  const payload = response.ok ? await readPayload(response) : null
  if (
    !response.ok ||
    !payload ||
    typeof payload !== "object" ||
    !("token" in payload) ||
    !("headerName" in payload)
  ) {
    throw new ApiError(
      messageFor(response.status, "/api/auth/csrf"),
      response.status,
      errorKind(response.status),
    )
  }

  csrfState = {
    token: String(payload.token),
    headerName: String(payload.headerName),
  }
  return csrfState
}

export function clearCsrfToken() {
  csrfState = null
}

export const api = {
  get: <T>(path: string, options?: Pick<ApiRequestOptions, "signal">) => request<T>(path, options),
  post: <T>(path: string, body?: unknown) => request<T>(path, { method: "POST", body }),
  put: <T>(path: string, body?: unknown) => request<T>(path, { method: "PUT", body }),
  patch: <T>(path: string, body?: unknown) => request<T>(path, { method: "PATCH", body }),
  delete: <T>(path: string, body?: unknown) => request<T>(path, { method: "DELETE", body }),
}
