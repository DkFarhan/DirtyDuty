/**
 * Pure builders for the Progress stories (Figma "Progress · Stories"): the Monday recap's cards and
 * copy, the Welcome's lines and the streak-at-risk banner's rules. No React, no fetching.
 */
import { formatMonthLong, formatShortDate, formatWeekdayLong, todayIn } from "@/lib/datetime"
import type { ProgressMe, ProgressRecap, ProgressWelcome, RecapNextOrb, RevealMedal } from "./api"
import { ORB_PALETTES } from "./orbs"

function plural(count: number, one: string, many = `${one}s`) {
  return count === 1 ? one : many
}

const WORDS = [
  "Zero",
  "One",
  "Two",
  "Three",
  "Four",
  "Five",
  "Six",
  "Seven",
  "Eight",
  "Nine",
  "Ten",
]

/** "Two" for 2 (to ten), else the digits. */
function countWord(count: number) {
  return WORDS[count] ?? String(count)
}

function ordinal(place: number) {
  const tens = place % 100
  if (tens >= 11 && tens <= 13) return `${place}th`
  return `${place}${({ 1: "st", 2: "nd", 3: "rd" } as Record<number, string>)[place % 10] ?? "th"}`
}

function capitalise(text: string) {
  return text.charAt(0).toUpperCase() + text.slice(1)
}

/** "Nov 23" from "2026-11-23" (a calendar date, so no time zone shift). */
function shortDate(isoDate: string) {
  return formatShortDate(isoDate)
}

function percent(rate: number | null | undefined) {
  return rate === null || rate === undefined ? null : Math.round(rate * 100)
}

// ---- Monday recap --------------------------------------------------------------------------

export type RecapCardKind = "week" | "house" | "ranking" | "records"

/** The cards in order: a solo home has no house card, and fewer than two ranked no ranking. */
export function recapCards(recap: ProgressRecap): RecapCardKind[] {
  return [
    "week",
    ...(recap.house ? (["house"] as const) : []),
    ...(recap.ranking ? (["ranking"] as const) : []),
    "records",
  ]
}

/** "Week of Nov 23, The Common Room" */
export function recapEyebrow(weekStart: string, householdName: string) {
  return householdName
    ? `Week of ${shortDate(weekStart)}, ${householdName}`
    : `Week of ${shortDate(weekStart)}`
}

/** Card 1's title and line, by the week's outcome. */
export function yourWeekCopy(week: ProgressRecap["yourWeek"]) {
  const n = week.streakAfter
  const k = week.unfinished
  switch (week.outcome) {
    case "CLEAN":
      return {
        title: "A clean week.",
        line: `Everything done before the close. Your streak is now ${n} ${plural(n, "week")}.`,
      }
    case "SHIELD_USED":
      return {
        title: "Saved by a shield.",
        line: `${k} left unfinished, so a shield kept your ${n}-week streak.`,
      }
    case "BROKEN":
      return {
        title: "The streak reset.",
        line: `${k} left unfinished at the close. Three clean weeks rebuild it.`,
      }
    case "FROZEN":
      return {
        title: "A week off.",
        line: `Nothing was yours this week, so your streak stays at ${n}.`,
      }
  }
}

/** Why card 1 has points for chores it doesn't count, or null. */
export function lateChoresLine({ late }: ProgressRecap["yourWeek"]) {
  if (!late) return null
  return late.chores === 1
    ? `${late.points} of your points are for a chore from an earlier week, done after that week closed.`
    : `${late.points} of your points are for ${late.chores} chores from earlier weeks, done after those weeks closed.`
}

/** "1 more clean week to Unbroken", with "7 / 8" and the bar's fraction. */
export function nextOrbLine(next: RecapNextOrb) {
  return {
    label: `${next.weeksToGo} more clean ${plural(next.weeksToGo, "week")} to ${ORB_PALETTES[next.orb].label}`,
    count: `${next.current} / ${next.target}`,
    fraction: Math.min(1, Math.max(0, next.current / Math.max(1, next.target))),
  }
}

/** The three stats of card 1: points, chores, on time. */
export function yourWeekStats(week: ProgressRecap["yourWeek"]) {
  const onTime = percent(week.onTimeRate)
  return [
    { value: week.points > 0 ? `+${week.points}` : "0", label: "points" },
    { value: String(week.chores), label: plural(week.chores, "chore") },
    { value: onTime === null ? "—" : `${onTime}%`, label: "on time" },
  ]
}

function stageName(stage: string) {
  return capitalise(stage)
}

/** Card 2's title and line. */
export function houseCopy(house: NonNullable<ProgressRecap["house"]>) {
  const pct = percent(house.rate)
  const goal = Math.round(house.goal * 100)
  const stage = stageName(house.stage)
  const weeks = `${house.streak} ${plural(house.streak, "week")}`
  switch (house.outcome) {
    case "MET":
      return {
        title: `${pct ?? 0}% done.`,
        line: `The house beat the ${goal}% goal. Your house orb stays ${stage}, ${weeks} running.`,
      }
    case "SHIELD_USED":
      return {
        title: `${pct ?? 0}% done.`,
        line: `Just under the ${goal}% goal, so the house shield kept the streak at ${weeks}.`,
      }
    case "MISSED":
      return {
        title: `${pct ?? 0}% done.`,
        line: `The house missed the ${goal}% goal, so the house orb starts again from Seed.`,
      }
    case "FROZEN":
      return {
        title: "A quiet week.",
        line: `Nothing was due, so the house streak stays at ${weeks}.`,
      }
  }
}

/** Card 3's title and line. */
export function rankingCopy(ranking: NonNullable<ProgressRecap["ranking"]>) {
  const title = `You came ${ordinal(ranking.place)}.`
  if (ranking.place === 1) {
    const second = ranking.top[1]
    const ahead = second ? Math.max(0, ranking.points - second.points) : 0
    return {
      title,
      line:
        second && ahead > 0
          ? `${ahead} ${plural(ahead, "point")} ahead of ${second.displayName}. Top of the house this week.`
          : "Top of the house this week.",
    }
  }
  const leader = ranking.leader.displayName
  if (ranking.gap === 0) {
    return { title, line: `Level with ${leader} on points; the on-time rate decided it.` }
  }
  const behind = `${ranking.gap} ${plural(ranking.gap, "point")} behind ${leader}.`
  const chores = ranking.choresToClose
  return {
    title,
    line: chores
      ? `${behind} ${countWord(chores)} on-time ${plural(chores, "chore")} would have closed it.`
      : behind,
  }
}

export function rankingStats(ranking: NonNullable<ProgressRecap["ranking"]>) {
  return [
    { value: String(ranking.thanks), label: plural(ranking.thanks, "thanks", "thanks") },
    { value: String(ranking.takeovers), label: plural(ranking.takeovers, "takeover") },
    {
      value: ranking.cleanBonus > 0 ? `+${ranking.cleanBonus}` : "0",
      label: "clean bonus",
    },
  ]
}

/** "Most points in a week, 340" */
export function recordTag(record: ProgressRecap["records"]["newRecords"][number]) {
  switch (record.key) {
    case "POINTS":
      return `Most points in a week, ${record.value}`
    case "CHORES":
      return `Most chores in a week, ${record.value}`
    case "STREAK":
      return `Longest streak, ${record.value} ${plural(record.value, "week")}`
  }
}

/** Card 4's title and line. */
export function recordsCopy(records: ProgressRecap["records"]) {
  const count = records.newRecords.length
  if (count === 0) {
    return {
      title: "On to this week.",
      line: "Every week you finish counts toward your records on Progress.",
    }
  }
  if (count === 1) {
    return { title: "A new record.", line: "It’s saved in your history on Progress." }
  }
  return {
    title: `${countWord(count)} new records.`,
    line: `Your best week since you joined. ${count === 2 ? "Both are" : "All are"} saved in your history on Progress.`,
  }
}

/** "today", "tomorrow" or the weekday, for a household-local date. */
function dueDay(isoDate: string, now: Date, timeZone: string) {
  const today = todayIn(timeZone, now)
  const days = Math.round(
    (Date.parse(`${isoDate}T00:00:00Z`) - Date.parse(`${today}T00:00:00Z`)) / 86_400_000,
  )
  if (days <= 0) return "today"
  if (days === 1) return "tomorrow"
  return `on ${formatWeekdayLong(isoDate)}`
}

/** The "This week" panel on card 4. */
export function thisWeekCopy(
  thisWeek: ProgressRecap["records"]["thisWeek"],
  now: Date,
  timeZone: string,
) {
  const next = thisWeek.nextOrb
  const goal = !next
    ? "Keep it clean to keep Eternal glowing"
    : next.weeksToGo === 1
      ? `Keep it clean to unlock ${ORB_PALETTES[next.orb].label}`
      : `Keep it clean: ${next.weeksToGo} weeks to ${ORB_PALETTES[next.orb].label}`
  const chores =
    thisWeek.chores === 0
      ? "Nothing is yours yet this week"
      : `${thisWeek.chores} ${plural(thisWeek.chores, "chore")} this week${
          thisWeek.firstDue
            ? `, first one due ${dueDay(thisWeek.firstDue, now, timeZone)}`
            : ", all done"
        }`
  return { goal, chores }
}

// ---- Welcome -------------------------------------------------------------------------------

function monthOf(isoDate: string) {
  return formatMonthLong(isoDate)
}

/** Welcome 2's copy. */
export function welcomeStartCopy(start: NonNullable<ProgressWelcome["start"]>) {
  const chores = new Intl.NumberFormat("en-US").format(start.totalChores)
  const since = start.joinedMonth ? ` since you joined in ${monthOf(start.joinedMonth)}` : ""
  const orb = start.orb ? ORB_PALETTES[start.orb].label : null
  return {
    headline: `${chores} ${plural(start.totalChores, "chore")}, counted.`,
    line: `Everything you’ve done${since}, turned into points, a streak and medals.`,
    level: {
      title: `${new Intl.NumberFormat("en-US").format(start.totalPoints)} points`,
      detail: `Level ${start.level}, ${start.rank}`,
    },
    streak: {
      title: start.streak > 0 ? `${start.streak}-week streak` : "No streak yet",
      detail: orb ? `Your orb is ${orb}` : "Finish a week clean to light your first orb",
    },
    medals: {
      title:
        start.medalsUnlocked > 0
          ? `${start.medalsUnlocked} ${plural(start.medalsUnlocked, "medal")} unlocked`
          : "No medals yet",
      // "Close" only once there's something done to be close with (F50).
      detail: start.rarest
        ? `Rarest: ${start.rarest.name}`
        : start.totalChores > 0
          ? "Your first one is close"
          : "Finish chores to earn your first",
      earned: start.medalsUnlocked > 0,
    },
    titleLine: start.title
      ? `Your title is ${start.title.name}. You can change it any time.`
      : null,
  }
}

/** "Earned Jul 14" */
export function earnedChip(medal: RevealMedal) {
  return `Earned ${shortDate(medal.earnedAt.slice(0, 10))}`
}

/** Welcome 3c's copy. */
export function cabinetCopy(cabinet: NonNullable<ProgressWelcome["cabinet"]>) {
  const more =
    cabinet.toUnlock > 0
      ? ` ${cabinet.toUnlock} more to unlock${cabinet.closestNext ? `, and the closest is ${cabinet.closestNext}` : ""}.`
      : ""
  return {
    title: `${cabinet.earnedCount} ${plural(cabinet.earnedCount, "medal")} from your history.`,
    line: `They live in your trophy case now.${more}`,
  }
}

// ---- Streak at risk ------------------------------------------------------------------------

export type RiskBanner = { show: false } | { show: true; streak: number; left: number }

/**
 * The Home banner: from Saturday 00:00 household time until the week closes, while the streak is
 * at least 1, no shield is left, at least one of the week's counted chores is unfinished, and it
 * wasn't dismissed for this week. The opt-in Saturday push applies the same rule on the server
 * (WeekRules.choresLeftToKeepStreak); keep the two in step.
 */
export function riskBanner(me: ProgressMe | null, now: number): RiskBanner {
  const risk = me?.risk
  if (!me || !risk) return { show: false }
  const left = risk.counted - risk.done
  const inWindow = now >= Date.parse(risk.opensAt) && now < Date.parse(risk.closesAt)
  if (
    !inWindow ||
    me.streak.current < 1 ||
    me.streak.shields > 0 ||
    left < 1 ||
    risk.dismissedWeek === risk.weekStart
  ) {
    return { show: false }
  }
  return { show: true, streak: me.streak.current, left }
}

export function riskCopy(banner: Extract<RiskBanner, { show: true }>) {
  return {
    title: `Your ${banner.streak}-week streak is at risk`,
    line: `${banner.left} ${plural(banner.left, "chore")} left. Closes Mon at noon.`,
  }
}
