import { api } from "@/lib/auth/api"
import type { StickerKind } from "@/components/progress/sticker"

/** Thanks (Progress phase 7). The server decides every rule (canThank); nothing is repeated here. */
export type ThanksSourceType = "COMPLETION" | "BOARD_FIX"

export type ThanksPerson = { userId: string; displayName: string; avatarUrl: string | null }

/** Thanks on one finished chore or fixed Board problem (backend ThanksSummary). */
export type ThanksSummary = {
  sourceType: ThanksSourceType
  /** The completion id or the board post id. */
  sourceId: string
  /** Whoever finished it; null when their account is gone. */
  recipient: ThanksPerson | null
  count: number
  /** Everyone who thanked, oldest first. */
  senders: ThanksPerson[]
  topSticker: { key: string; count: number } | null
  viewerThanked: boolean
  viewerSticker: string | null
  canThank: boolean
  /** The sticker set's key ("bathroom") and name ("Bathroom set"). */
  set: string
  setName: string
  /** The set's four sticker keys, in the sheet's order. */
  stickers: string[]
}

/** GET /progress/thanks/today. */
export type ThanksToday = {
  count: number
  senders: ThanksPerson[]
  sources: { sourceType: ThanksSourceType; sourceId: string; title: string | null }[]
  /** Most sent first. */
  stickers: string[]
}

export const thanksApi = {
  send: (householdId: string, summary: ThanksSummary, stickerKey: string) =>
    api.post<ThanksSummary>(`/api/households/${encodeURIComponent(householdId)}/thanks`, {
      sourceType: summary.sourceType,
      sourceId: summary.sourceId,
      stickerKey,
    }),
  today: (householdId: string) =>
    api.get<ThanksToday>(
      `/api/households/${encodeURIComponent(householdId)}/progress/thanks/today`,
    ),
}

// ---- Stickers ------------------------------------------------------------------------------

const STICKER_NAMES: Record<string, string> = {
  sparkling: "Sparkling",
  lifesaver: "Lifesaver",
  squeaky_clean: "Squeaky clean",
  appreciated: "Appreciated",
  chefs_kiss: "Chef’s kiss",
  spotless: "Spotless",
  fresh: "Fresh",
  folded_to_perfection: "Folded to perfection",
  hero_of_the_cold: "Hero of the cold",
  strong_work: "Strong work",
}

/** The drawing for a server sticker key ("chefs_kiss" → "chefs-kiss"); unknown keys get a heart. */
export function stickerKind(key: string): StickerKind {
  const kind = key.replace(/_/g, "-")
  return (kind in KNOWN ? kind : "appreciated") as StickerKind
}

const KNOWN: Record<string, true> = Object.fromEntries(
  Object.keys(STICKER_NAMES).map((key) => [key.replace(/_/g, "-"), true]),
)

export function stickerName(key: string): string {
  return STICKER_NAMES[key] ?? key
}

// ---- Words ---------------------------------------------------------------------------------

/** "Sam", "Sam and Maya", "Sam, Maya and Lee", "Sam, Maya and 3 more". */
export function namesLine(names: string[]): string {
  if (names.length <= 1) return names[0] ?? ""
  if (names.length <= 3) return `${names.slice(0, -1).join(", ")} and ${names[names.length - 1]}`
  return `${names[0]}, ${names[1]} and ${names.length - 2} more`
}

function firstName(name: string) {
  return name.trim().split(/\s+/)[0] || name
}

/** "Sam and Maya thanked you". */
export function thankedYouLine(summary: ThanksSummary): string {
  return `${namesLine(summary.senders.map((sender) => firstName(sender.displayName)))} thanked you`
}

/** Home's card: "2 people thanked you today" / "Sam thanked you today". */
export function todayTitle(today: ThanksToday): string {
  if (today.count === 1)
    return `${firstName(today.senders[0]?.displayName ?? "")} thanked you today`
  return `${today.count} people thanked you today`
}

/** "Sam and Maya, for Washroom" (or "for Washroom and Dishes"). */
export function todayDetail(today: ThanksToday): string {
  const titles = today.sources.map((source) => source.title).filter(Boolean) as string[]
  const names = namesLine(today.senders.map((sender) => firstName(sender.displayName)))
  return titles.length ? `${names}, for ${namesLine(titles)}` : names
}

/**
 * The sheet's line under "Thank Sam": "Washroom, done today on time", "…, done today, late",
 * "…, done yesterday", "…, done Tue".
 */
export function finishedLine(
  title: string,
  finishedAt: string | null,
  timeZone: string,
  late: boolean | null,
  now: Date = new Date(),
): string {
  if (!finishedAt) return title
  const dayKey = (date: Date) => {
    try {
      return new Intl.DateTimeFormat("en-CA", { timeZone }).format(date)
    } catch {
      return date.toISOString().slice(0, 10)
    }
  }
  const done = new Date(finishedAt)
  const today = dayKey(now)
  // The calendar date before today in the household's zone (not now minus 24 hours, which
  // lands two days back just after midnight following a 23-hour DST-start day).
  const previous = new Date(`${today}T00:00:00Z`)
  previous.setUTCDate(previous.getUTCDate() - 1)
  const yesterday = previous.toISOString().slice(0, 10)
  const day =
    dayKey(done) === today
      ? "today"
      : dayKey(done) === yesterday
        ? "yesterday"
        : (() => {
            try {
              return new Intl.DateTimeFormat("en", { weekday: "short", timeZone }).format(done)
            } catch {
              return new Intl.DateTimeFormat("en", { weekday: "short" }).format(done)
            }
          })()
  const timing = late === null ? "" : late ? ", late" : " on time"
  return `${title}, done ${day}${timing}`
}

// ---- Optimistic update ---------------------------------------------------------------------

/** The summary as it will look once the viewer's sticker is in, before the server answers. */
export function withViewerThanks(
  summary: ThanksSummary,
  viewer: ThanksPerson,
  stickerKey: string,
): ThanksSummary {
  const senders = [...summary.senders, viewer]
  const counts = new Map<string, number>()
  if (summary.topSticker) counts.set(summary.topSticker.key, summary.topSticker.count)
  counts.set(stickerKey, (counts.get(stickerKey) ?? 0) + 1)
  // Only the previous top is known; the new sticker wins if it now has more.
  const previousTop = summary.topSticker
  const mine = counts.get(stickerKey) ?? 1
  const topSticker =
    previousTop && previousTop.key !== stickerKey && previousTop.count >= mine
      ? previousTop
      : { key: stickerKey, count: mine }
  return {
    ...summary,
    count: summary.count + 1,
    senders,
    topSticker,
    viewerThanked: true,
    viewerSticker: stickerKey,
    canThank: false,
  }
}

/**
 * What a card shows: "button" (the viewer may thank), "thanked" (their sticker, quietly),
 * "received" (the recipient: faces, names and the top sticker) or nothing.
 */
export function thanksState(
  summary: ThanksSummary | null | undefined,
  viewerId: string | null,
): "button" | "thanked" | "received" | null {
  if (!summary) return null
  if (summary.viewerThanked && summary.viewerSticker) return "thanked"
  if (summary.canThank) return "button"
  if (viewerId && summary.recipient?.userId === viewerId && summary.count > 0) return "received"
  return null
}
