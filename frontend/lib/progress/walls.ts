/**
 * Pure builders for the monthly walls (Wall of Fame, Wall of Shame, Hall of Fame): copy and
 * numbers, so the components only render. No React, no fetching.
 */
import type { FameWinners, ProgressHallOfFame, ProgressWalls, WallWinner } from "./api"

export type FameKey = "mvp" | "mostReliable" | "bestTeammate"

export const FAME_AWARDS: readonly { key: FameKey; label: string; short: string }[] = [
  { key: "mvp", label: "MVP", short: "MVP" },
  { key: "mostReliable", label: "Most Reliable", short: "Most Reliable" },
  { key: "bestTeammate", label: "Best Teammate", short: "Best Teammate" },
]

/**
 * The Wall of Shame's joke titles, in the backend catalog's order (MonthRules.JOKE_TITLES). The
 * wall shows the title the backend picked; this list is only for the setting card's pool.
 */
export const JOKE_TITLES: readonly string[] = [
  "Dust Bunny of the Month",
  "Professional Couch Tester",
  "Laundry Mountain Climber",
  "Sink Archaeologist",
  "Chief Procrastination Officer",
  "Crumb Collector",
  "Master of “Later”",
  "Dish Pile Architect",
  "Champion Napper",
  "Lost Sock Explorer",
]

const MONTH_NAMES = [
  "January",
  "February",
  "March",
  "April",
  "May",
  "June",
  "July",
  "August",
  "September",
  "October",
  "November",
  "December",
]
const MONTH_SHORT = MONTH_NAMES.map((name) => name.slice(0, 3))

/** "2026-10-01" → { month: "October", year: 2026, index: 9 }. Calendar dates, no time zone. */
export function monthParts(isoMonth: string) {
  const [year, month] = isoMonth.split("-").map(Number)
  return { name: MONTH_NAMES[(month || 1) - 1] ?? "", year: year || 0, index: (month || 1) - 1 }
}

export function monthName(isoMonth: string) {
  return monthParts(isoMonth).name
}

/** "October 2026" */
export function monthYear(isoMonth: string) {
  const { name, year } = monthParts(isoMonth)
  return `${name} ${year}`
}

/** The month after an ISO month ("2026-12-01" → "2027-01-01"). */
export function nextMonth(isoMonth: string) {
  const { year, index } = monthParts(isoMonth)
  const next = index === 11 ? { y: year + 1, m: 1 } : { y: year, m: index + 2 }
  return `${next.y}-${String(next.m).padStart(2, "0")}-01`
}

/** "Dec 1": the day a month's winners are announced (its close, in the household's zone). */
export function announceDay(closesAt: string, timeZone: string) {
  try {
    const parts = new Intl.DateTimeFormat("en-US", {
      timeZone,
      month: "numeric",
      day: "numeric",
    }).formatToParts(new Date(closesAt))
    const month = Number(parts.find((part) => part.type === "month")?.value ?? 1)
    const day = parts.find((part) => part.type === "day")?.value ?? "1"
    return `${MONTH_SHORT[month - 1]} ${day}`
  } catch {
    return "the 1st"
  }
}

function plural(count: number, one: string, many = `${one}s`) {
  return count === 1 ? one : many
}

/** The stat a winner won on: "860 pts", "98% on time", "14 helps". */
export function statLine(key: FameKey, winner: WallWinner) {
  if (key === "mvp") return `${new Intl.NumberFormat("en-US").format(winner.points)} pts`
  if (key === "mostReliable") return `${Math.round((winner.onTimeRate ?? 0) * 100)}% on time`
  return `${winner.helps} ${plural(winner.helps, "help")}`
}

export type FameCard = {
  key: FameKey
  label: string
  winner: WallWinner | null
  stat: string | null
}

export function fameCards(fame: FameWinners): FameCard[] {
  return FAME_AWARDS.map(({ key, label }) => {
    const winner = fame[key]
    return { key, label, winner, stat: winner ? statLine(key, winner) : null }
  })
}

/** The Wall of Fame's state line and body, for each state. */
export function fameCopy(walls: ProgressWalls, timeZone: string) {
  const open = monthName(walls.openMonth)
  const day = announceDay(walls.openMonthClosesAt, timeZone)
  const footnote = `${open}’s winners are announced on ${day}.`
  if (walls.fameState === "none_yet") {
    // The same words as the empty Hall of Fame (Figma 487:862).
    return {
      title: `The first winners are announced on ${day}.`,
      body: `Do at least 3 chores in ${open} to qualify. MVP, Most Reliable and Best Teammate are decided when the month closes.`,
      footnote: null,
    }
  }
  if (walls.fameState === "not_enough_members") {
    const last = walls.month ? monthName(walls.month) : "Last month"
    return {
      title: `No awards for ${last}.`,
      body: "Awards need at least two people with 3 or more chores that month.",
      footnote,
    }
  }
  return { title: null, body: null, footnote }
}

/** The Wall of Shame's lines. */
export function shameCopy(walls: ProgressWalls, timeZone: string) {
  const shame = walls.shame
  if (!shame) return null
  const open = monthName(walls.openMonth)
  if (shame.state === "pending") {
    return {
      kind: "pending" as const,
      title: "No Dust Bunny yet.",
      body: `The first one is named on ${announceDay(walls.openMonthClosesAt, timeZone)}.`,
    }
  }
  const month = monthName(shame.month)
  if (shame.state === "not_enough_members") {
    return {
      kind: "not_enough_members" as const,
      title: `No Dust Bunny for ${month}.`,
      body: "It needs at least two people with 3 or more chores that month.",
    }
  }
  if (shame.state === "clean") {
    return {
      kind: "clean" as const,
      title: "Clean month, no Dust Bunny.",
      body: `Nobody left a chore unfinished in ${month}.`,
    }
  }
  return {
    kind: "winner" as const,
    eyebrow: `${month}’s joke award`,
    title: shame.jokeTitle,
    member: shame.member,
    unfinishedLabel: `Left unfinished in ${month}`,
    unfinished: `${shame.unfinished} ${plural(shame.unfinished, "chore")}`,
    nudge: `Shake it off in ${open}: finish everything before each week closes.`,
  }
}

/** "MVP 3, Best Teammate 2": the awards a person won, most first, zeros left out. */
export function winsBreakdown(entry: ProgressHallOfFame["allTime"][number]) {
  return FAME_AWARDS.map(({ key, short }) => ({ short, count: entry[key] }))
    .filter((item) => item.count > 0)
    .sort((a, b) => b.count - a.count)
    .map((item) => `${item.short} ${item.count}`)
    .join(", ")
}

/** Bar widths for "All-time wins": each total against the leader's, at least a sliver. */
export function allTimeBars(allTime: ProgressHallOfFame["allTime"]) {
  const top = Math.max(1, ...allTime.map((entry) => entry.total))
  return allTime.map((entry) => ({
    ...entry,
    fraction: Math.max(0.04, entry.total / top),
    breakdown: winsBreakdown(entry),
  }))
}

/** The empty Hall of Fame (Figma 487:862): when the first awards come, and whether you qualify. */
export function hallEmptyCopy(
  upcoming: NonNullable<ProgressHallOfFame["upcoming"]>,
  timeZone: string,
  now: number,
) {
  const day = announceDay(upcoming.closesAt, timeZone)
  const month = monthName(upcoming.month)
  const days = Math.max(0, Math.ceil((Date.parse(upcoming.closesAt) - now) / 86_400_000))
  const yours = upcoming.yourChores
  const need = yours === null ? null : Math.max(0, upcoming.qualifyAt - yours)
  return {
    title: `The first winners are announced on ${day}.`,
    body: `Do at least ${upcoming.qualifyAt} chores in ${month} to qualify. MVP, Most Reliable and Best Teammate are decided when the month closes.`,
    days: String(days),
    daysLabel: `${plural(days, "day")} until the first awards`,
    qualify:
      yours === null
        ? null
        : need === 0
          ? `You have ${yours} ${plural(yours, "chore")} this month, so you qualify.`
          : `${need} more ${plural(need!, "chore")} this month and you qualify.`,
  }
}
