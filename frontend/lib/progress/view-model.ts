/**
 * Pure builders for the Progress tab and the header ring: copy, numbers and layout decisions, so
 * the components only render. No React, no fetching.
 */
import { memberInitials } from "@/lib/names"
import { formatClockTime, formatWeekdayShort } from "@/lib/datetime"
import type { ProgressHousehold, ProgressMe, TitleKind, WeekOutcome } from "./api"
import { ORB_PALETTES, STREAK_LADDER, type StreakOrbName } from "./orbs"

// ---- Member faces --------------------------------------------------------------------------

/** Face gradients for the member colour tokens (lib/household/calendar.ts MEMBER_COLORS). */
export const MEMBER_FACES: Record<string, readonly [string, string]> = {
  teal: ["#5FDCCF", "#1A7F86"],
  sky: ["#9AD8F5", "#3A8FB8"],
  blue: ["#A3BFF7", "#3F6CC2"],
  lime: ["#D6EA97", "#7F9A2A"],
  violet: ["#CBB0F7", "#7652C4"],
  green: ["#AEE193", "#4D963A"],
  pink: ["#F7B0D4", "#C0548C"],
  sand: ["#DDD0B2", "#9A875C"],
  neutral: ["#A9C3C7", "#5B7C83"],
}

export function faceFor(colorToken: string | null | undefined): readonly [string, string] {
  return MEMBER_FACES[colorToken ?? "neutral"] ?? MEMBER_FACES.neutral
}

export function initialOf(name: string) {
  return (name.trim()[0] ?? "?").toUpperCase()
}

// ---- Small formatting helpers --------------------------------------------------------------

function plural(count: number, one: string, many = `${one}s`) {
  return count === 1 ? one : many
}

export function formatThousands(value: number) {
  return new Intl.NumberFormat("en-US").format(value)
}

export function percent(rate: number | null | undefined) {
  return rate === null || rate === undefined ? null : Math.round(rate * 100)
}

// ---- Avatar ring ---------------------------------------------------------------------------

/** The weekly ring's fill: done / counted, 0 when nothing is counted. */
export function ringProgress(counted: number, done: number) {
  if (counted <= 0) return 0
  return Math.min(1, Math.max(0, done / counted))
}

export function ringLabel(counted: number, done: number) {
  return `Open profile, ${done} of ${counted} ${plural(counted, "chore")} done this week`
}

// ---- Header --------------------------------------------------------------------------------

const MONTHS = ["JAN", "FEB", "MAR", "APR", "MAY", "JUN", "JUL", "AUG", "SEP", "OCT", "NOV", "DEC"]

/** "THE COMMON ROOM  /  WEEK OF NOV 23" (weekStart is a local ISO date). */
export function headerEyebrow(householdName: string, weekStart: string) {
  const [, month, day] = weekStart.split("-").map(Number)
  return `${householdName.toUpperCase()}  /  WEEK OF ${MONTHS[month - 1]} ${day}`
}

/** The one way Progress says when the week closes. */
export const WEEK_CLOSES = "Closes Mon at noon"

/** "Closes Mon at noon" (F50) in the household's time zone; another time reads "at 6:00 PM". */
export function closesLabel(closesAt: string, timeZone: string) {
  const date = new Date(closesAt)
  const time = formatClockTime(date, timeZone)
  return `Closes ${formatWeekdayShort(date, timeZone)} at ${time === "12:00 PM" ? "noon" : time}`
}

// ---- Streak hero ---------------------------------------------------------------------------

export type OrbCell = {
  orb: StreakOrbName
  label: string
  weeks: number
  /** Under each side orb: "Kindle · 2 weeks". */
  caption: string
  state: "earned" | "current" | "locked"
}

export type OrbRow = {
  cells: OrbCell[]
  /** The orb the row centres on: the current orb, or Spark before week 1. */
  currentIndex: number
  /** Streak 0: Spark is shown dimmed with a dashed outline. */
  empty: boolean
}

/** All 10 ladder orbs: earned up to the current one, the current one, then locked. */
export function orbRow(streak: number): OrbRow {
  let currentIndex = -1
  STREAK_LADDER.forEach((step, index) => {
    if (streak >= step.weeks) currentIndex = index
  })
  const cells = STREAK_LADDER.map((step, index) => ({
    orb: step.orb,
    label: ORB_PALETTES[step.orb].label,
    weeks: step.weeks,
    caption: `${ORB_PALETTES[step.orb].label} · ${step.weeks} ${plural(step.weeks, "week")}`,
    state:
      currentIndex < 0
        ? ("locked" as const)
        : index < currentIndex
          ? ("earned" as const)
          : index === currentIndex
            ? ("current" as const)
            : ("locked" as const),
  }))
  return { cells, currentIndex: Math.max(0, currentIndex), empty: currentIndex < 0 }
}

export type HeroCopy = {
  /** The current orb's name, uppercase; null before week 1. */
  eyebrow: string | null
  title: string
  /** What's next; null once Eternal is held. */
  next: string | null
  shields: { count: number; label: string }
  /** "Best: 9 weeks" (gold: earned); null until there is one. */
  best: string | null
}

export function heroCopy(streak: ProgressMe["streak"]): HeroCopy {
  const { current, best, shields, shieldProgress, currentOrb, nextOrb, weeksToNextOrb } = streak
  const shieldLabel =
    shields > 0
      ? `${shields} ${plural(shields, "shield")} ready`
      : best === 0 && shieldProgress === 0
        ? "First shield at 4 weeks"
        : `Next shield in ${4 - shieldProgress} clean ${plural(4 - shieldProgress, "week")}`
  const bestLabel = best > 0 ? `Best: ${best} ${plural(best, "week")}` : null
  if (current <= 0 || !currentOrb) {
    return {
      eyebrow: null,
      title: "No streak yet",
      next: "Finish this week clean to light your first orb.",
      shields: { count: shields, label: shieldLabel },
      best: bestLabel,
    }
  }
  return {
    eyebrow: ORB_PALETTES[currentOrb].label.toUpperCase(),
    title: `${current}-week streak`,
    next:
      nextOrb && weeksToNextOrb
        ? `${weeksToNextOrb} more clean ${plural(weeksToNextOrb, "week")} ${plural(
            weeksToNextOrb,
            "unlocks",
            "unlock",
          )} ${ORB_PALETTES[nextOrb].label}.`
        : null,
    shields: { count: shields, label: shieldLabel },
    best: bestLabel,
  }
}

// ---- Level card ----------------------------------------------------------------------------

export type LevelCard = {
  rank: string
  level: string
  /** "Regular at 10"; null at Mythic. */
  nextRank: string | null
  /** 0–1 fill of the bar. */
  fraction: number
  points: string
  /** "320 to Level 13", or "Max level" at the cap. */
  toNext: string
  atCap: boolean
  /** The worn title ("Your title"); null from an older backend. */
  title: { name: string; kind: TitleKind } | null
}

export function levelCard(me: ProgressMe): LevelCard {
  const atCap = me.pointsForNextLevel === null
  const size = me.pointsForNextLevel ?? 0
  return {
    rank: me.rank,
    level: `Level ${me.level}`,
    nextRank: me.nextRank ? `${me.nextRank.name} at ${me.nextRank.level}` : null,
    fraction: atCap || size <= 0 ? 1 : Math.min(1, Math.max(0, me.pointsIntoLevel / size)),
    points: `${formatThousands(me.totalPoints)} points earned`,
    toNext: atCap
      ? "Max level"
      : `${formatThousands(Math.max(0, size - me.pointsIntoLevel))} to Level ${me.level + 1}`,
    atCap,
    // A title that only repeats the rank above it ("Rookie" twice) gives way to the next rank.
    title:
      me.chosenTitle && me.chosenTitle.name.toLowerCase() !== me.rank.toLowerCase()
        ? { name: me.chosenTitle.name, kind: me.chosenTitle.kind }
        : null,
  }
}

// ---- House card ----------------------------------------------------------------------------

export type HouseCard = {
  /** A solo home: the orb follows the member's own streak (system plan §6). */
  solo: boolean
  eyebrow: string
  stage: HouseStageName
  stageLabel: string
  title: string
  shield: string | null
  onTrack: boolean
  status: string
  percent: string
  /** 0–1 fill of the week bar. */
  fraction: number
  helper: string
}

type HouseStageName = ProgressHousehold["house"]["stage"]

/** How many more done chores reach the 90% goal (ceil(0.9 × due) − done, at least 0). */
export function choresToGoal(due: number, done: number) {
  return Math.max(0, Math.ceil((9 * due) / 10) - done)
}

export function houseCard(household: ProgressHousehold): HouseCard {
  const { house, thisWeek } = household
  const rate = thisWeek.rate ?? 0
  const solo = house.memberCount <= 1
  const need = choresToGoal(thisWeek.due, thisWeek.done)
  // A solo home follows the member's clean-week rule (every counted chore done), not the 90% goal.
  const onTrack =
    thisWeek.due === 0 || (solo ? thisWeek.done >= thisWeek.due : rate >= thisWeek.goal)
  return {
    solo,
    eyebrow: solo ? "HOME STREAK" : "HOUSE STREAK",
    stage: house.stage,
    stageLabel: house.stage.charAt(0).toUpperCase() + house.stage.slice(1),
    title: `${house.streak} ${plural(house.streak, "week")}${solo ? ", just you" : " together"}`,
    shield: house.shields > 0 ? `${house.shields} house shield` : null,
    onTrack,
    status: onTrack ? "On track this week" : "Behind this week",
    percent: `${Math.round(rate * 100)}%`,
    fraction: Math.min(1, Math.max(0, rate)),
    helper: solo
      ? "In a solo home, the orb follows your own streak."
      : thisWeek.due === 0
        ? "Nothing due yet this week."
        : need === 0
          ? "Goal reached. Keep it going."
          : `${need} more ${plural(need, "chore")} ${plural(need, "keeps", "keep")} the streak alive`,
  }
}

// ---- Ranking -------------------------------------------------------------------------------

export type RankedMember = {
  userId: string
  name: string
  /** The title they wear; null from an older backend. */
  title: { name: string; kind: TitleKind } | null
  initial: string
  points: number
  onTime: string
  rank: number
  isYou: boolean
  face: readonly [string, string]
}

export type RankingLayout =
  | { kind: "hidden" }
  | { kind: "rows"; rows: RankedMember[] }
  | { kind: "podium"; podium: RankedMember[]; rows: RankedMember[] }

/**
 * Solo households show no ranking; 4+ present members get a podium for the top 3 then rows; fewer
 * get rows only. {@code colorFor} gives each member's colour token.
 */
export function rankingLayout(
  household: ProgressHousehold,
  viewerId: string | null,
  colorFor: (userId: string) => string,
): RankingLayout {
  if (household.house.memberCount <= 1) return { kind: "hidden" }
  const initials = memberInitials(household.ranking)
  const members = household.ranking.map((entry) => ({
    userId: entry.userId,
    name: entry.displayName,
    title: entry.chosenTitle
      ? { name: entry.chosenTitle.name, kind: entry.chosenTitle.kind }
      : null,
    initial: initials.get(entry.userId) ?? initialOf(entry.displayName),
    points: entry.points,
    onTime: entry.onTimeRate === null ? "No chores yet" : `${percent(entry.onTimeRate)}% on time`,
    rank: entry.rank,
    isYou: entry.userId === viewerId,
    face: faceFor(colorFor(entry.userId)),
  }))
  if (members.length >= 4) {
    return { kind: "podium", podium: members.slice(0, 3), rows: members.slice(3) }
  }
  return { kind: "rows", rows: members }
}

// ---- History -------------------------------------------------------------------------------

export type HistoryCell = {
  weekStart: string
  kind: "clean" | "shield" | "missed" | "off" | "empty" | "now"
  /** The legend's word for it. */
  label: string
  /** What a screen reader hears for the cell. */
  spoken: string
  /** This week only: how much is done, done ÷ counted (0 with nothing counted). */
  fill?: number
}

const OUTCOME_CELL: Record<WeekOutcome, HistoryCell["kind"]> = {
  CLEAN: "clean",
  SHIELD_USED: "shield",
  MISSED: "missed",
  // Away all week, or nothing assigned: the Monday recap calls it a week off.
  FROZEN: "off",
}

const CELL_LABEL: Record<HistoryCell["kind"], string> = {
  clean: "Clean",
  shield: "Shield used",
  missed: "Missed",
  off: "Week off",
  empty: "No result",
  now: "This week",
}

const CELL_SPOKEN: Partial<Record<HistoryCell["kind"], string>> = {
  off: "Week off: nothing was yours this week",
}

function addWeeks(isoDate: string, weeks: number) {
  const date = new Date(`${isoDate}T00:00:00Z`)
  date.setUTCDate(date.getUTCDate() + weeks * 7)
  return date.toISOString().slice(0, 10)
}

/**
 * The history strip: the 11 weeks before this one (by date, so a week with no result is an empty
 * cell) and this week at the end, filling up as its chores get done, 12 cells in all as in the
 * design.
 */
export function historyCells(
  history: ProgressMe["history"],
  thisWeek: Pick<ProgressMe["thisWeek"], "weekStart" | "done" | "counted">,
): HistoryCell[] {
  const byWeek = new Map(history.map((week) => [week.weekStart, week.outcome]))
  const cells: HistoryCell[] = []
  for (let offset = 11; offset >= 1; offset--) {
    const weekStart = addWeeks(thisWeek.weekStart, -offset)
    const outcome = byWeek.get(weekStart)
    const kind = outcome ? OUTCOME_CELL[outcome] : "empty"
    cells.push({
      weekStart,
      kind,
      label: CELL_LABEL[kind],
      spoken: CELL_SPOKEN[kind] ?? CELL_LABEL[kind],
    })
  }
  const { counted, done } = thisWeek
  cells.push({
    weekStart: thisWeek.weekStart,
    kind: "now",
    label: CELL_LABEL.now,
    spoken: counted > 0 ? `This week: ${Math.min(done, counted)} of ${counted} done` : "This week",
    fill: counted > 0 ? Math.min(1, done / counted) : 0,
  })
  return cells
}

// ---- Records -------------------------------------------------------------------------------

export type RecordTile = { label: string; value: string; unit: string; record?: boolean }

export function recordTiles(records: ProgressMe["records"]): RecordTile[] {
  return [
    {
      label: "Best week",
      value: String(records.bestWeekChores),
      unit: plural(records.bestWeekChores, "chore"),
      record: records.bestWeekChores > 0,
    },
    {
      label: "Longest streak",
      value: String(records.longestStreak),
      unit: plural(records.longestStreak, "week"),
    },
    { label: "Chores done", value: formatThousands(records.totalChores), unit: "total" },
    {
      label: "On time",
      value: records.onTimeRate === null ? "—" : String(percent(records.onTimeRate)),
      unit: records.onTimeRate === null ? "" : "%",
    },
  ]
}

// ---- Solo and first-week states (Figma 487:6, 487:423) --------------------------------------

/** A brand-new member: no closed week here and nothing done yet this week. */
export function isNewMember(me: ProgressMe) {
  return me.history.length === 0 && me.thisWeek.done === 0 && me.records.totalChores === 0
}

/** "Sam, Maya and Rubayet" from the other people in the ranking. */
export function othersLine(household: ProgressHousehold, viewerId: string | null) {
  const names = household.ranking
    .filter((entry) => entry.userId !== viewerId)
    .map((entry) => entry.displayName)
  if (names.length <= 1) return names[0] ?? "your housemates"
  return `${names.slice(0, -1).join(", ")} and ${names.at(-1)}`
}
