/**
 * Weekly quests: icons and the copy builders for the Quests card, Home's nudge, the quest-done
 * toast and the recap panel. Pure; no React state, no fetching.
 */
import { formatWeekdayLong } from "@/lib/datetime"
import {
  AppWindow,
  Bath,
  BedDouble,
  Brush,
  CalendarDays,
  Car,
  ChefHat,
  Clock,
  Flag,
  Heart,
  type LucideIcon,
  PawPrint,
  Receipt,
  Refrigerator,
  Shirt,
  ShoppingCart,
  Snowflake,
  Sparkles,
  SprayCan,
  Sprout,
  Trash2,
  Users,
  Utensils,
  Wrench,
} from "lucide-react"
import type { ProgressQuests, Quest, RecapQuests } from "./api"

/** One glyph per room (speciality key) and per non-room quest type (its icon key). */
const QUEST_ICONS: Record<string, LucideIcon> = {
  dishes: Utensils,
  bathroom: Bath,
  floors: Brush,
  laundry: Shirt,
  trash: Trash2,
  cooking: ChefHat,
  plants: Sprout,
  shopping: ShoppingCart,
  pets: PawPrint,
  dusting: SprayCan,
  windows: AppWindow,
  beds: BedDouble,
  outdoor: Snowflake,
  deep_clean: Refrigerator,
  repairs: Wrench,
  car: Car,
  bills: Receipt,
  ahead: Clock,
  lend_a_hand: Users,
  steady: CalendarDays,
  thanks: Heart,
  clean_sweep: Sparkles,
}

/** The quest's glyph; a flag for anything this build doesn't know. */
export function questIcon(icon: string | null | undefined): LucideIcon {
  return (icon && QUEST_ICONS[icon]) || Flag
}

/** The Quest medal's glyph (also the empty state's). */
export const QUEST_FLAG = Flag

/** The room nouns for "One more bathroom chore earns +20", by speciality key. */
const ROOM_UNITS: Record<string, [string, string]> = {
  dishes: ["dish chore", "dish chores"],
  bathroom: ["bathroom chore", "bathroom chores"],
  floors: ["floor chore", "floor chores"],
  laundry: ["laundry chore", "laundry chores"],
  trash: ["trash chore", "trash chores"],
  cooking: ["cooking chore", "cooking chores"],
  plants: ["garden chore", "garden chores"],
  shopping: ["shopping chore", "shopping chores"],
  pets: ["pet chore", "pet chores"],
  dusting: ["tidying chore", "tidying chores"],
  windows: ["window chore", "window chores"],
  beds: ["bed chore", "bed chores"],
  outdoor: ["outdoor chore", "outdoor chores"],
  deep_clean: ["deep clean", "deep cleans"],
  repairs: ["fix-it job", "fix-it jobs"],
  car: ["car chore", "car chores"],
  bills: ["admin chore", "admin chores"],
}

const WORDS = ["Zero", "One", "Two", "Three", "Four", "Five", "Six", "Seven", "Eight", "Nine"]

function word(n: number) {
  return n >= 0 && n < WORDS.length ? WORDS[n] : String(n)
}

/** What a quest counts, singular and plural: "bathroom chore", "early finish". */
function questUnit(quest: Pick<Quest, "type" | "icon">): [string, string] {
  switch (quest.type) {
    case "ROOM_DUTY":
      return ROOM_UNITS[quest.icon] ?? ["chore", "chores"]
    case "AHEAD":
      return ["early finish", "early finishes"]
    case "LEND_A_HAND":
      return ["chore for a housemate", "chores for a housemate"]
    case "STEADY":
      return ["day with a chore", "days with a chore"]
    case "THANKS":
      return ["housemate to thank", "housemates to thank"]
    case "CLEAN_SWEEP":
      return ["chore", "chores"]
  }
}

function remaining(quest: Pick<Quest, "target" | "progress">) {
  return Math.max(0, quest.target - quest.progress)
}

/** Home's nudge: "QUEST · 1 MORE TO GO" and "One more bathroom chore earns +20". */
export function nudgeCopy(quest: Quest) {
  const left = Math.max(1, remaining(quest))
  const [one, many] = questUnit(quest)
  return {
    eyebrow: `QUEST · ${left} MORE TO GO`,
    title: quest.title,
    line: `${word(left)} more ${left === 1 ? one : many} earns +${quest.reward}`,
  }
}

/** The Quests card's summary row, per state (Figma Q1–Q3). */
export function summaryCopy(summary: ProgressQuests["summary"]) {
  const { done, total, pointsEarned, pointsAvailable } = summary
  if (total > 0 && done === total) {
    return {
      left: total === 1 ? "Done" : `All ${total} done`,
      right: `+${pointsEarned} points earned`,
      allDone: true,
    }
  }
  if (done === 0) {
    return {
      left: `${total} ${total === 1 ? "quest" : "quests"} this week`,
      right: `up to +${pointsAvailable} points`,
      allDone: false,
    }
  }
  return {
    left: `${done} of ${total} done`,
    right: `+${pointsEarned} of ${pointsAvailable} points`,
    allDone: false,
  }
}

/** "Done Wednesday", in the household's time zone. */
export function doneLabel(completedAt: string | null, timeZone: string) {
  if (!completedAt) return "Done"
  const date = new Date(completedAt)
  if (Number.isNaN(date.getTime())) return "Done"
  return `Done ${formatWeekdayLong(date, timeZone)}`
}

/** The medal row: "Quest medal · finish 5 quests" or "Quest medal · unlocked" at the top. */
export function medalLine(medal: ProgressQuests["medal"]) {
  const maxed = medal.earnedTier >= medal.maxTier
  return {
    name: medal.name,
    line: maxed ? "Quest medal · unlocked" : `Quest medal · finish ${medal.target} quests`,
    count: `${Math.min(medal.current, medal.target)} / ${medal.target}`,
    maxed,
  }
}

/** The recap's quests panel copy. */
export function recapQuestsCopy(quests: RecapQuests) {
  return {
    headline:
      quests.done === quests.total
        ? quests.total === 1
          ? "Done"
          : `All ${quests.total} done`
        : `${quests.done} of ${quests.total} done`,
    points: `+${quests.points} points`,
    next:
      quests.newQuests > 0
        ? `This week: ${quests.newQuests} new ${quests.newQuests === 1 ? "quest is" : "quests are"} waiting.`
        : "New quests arrive Monday at noon.",
  }
}

// ---- "Open Progress at the Quests card" --------------------------------------------------------

/** The Quests card's element id, for scrolling to it. */
export const QUESTS_ANCHOR = "progress-quests"

let scrollRequested = false

/** The event a mounted Progress tab listens for (the toast can be tapped while it is open). */
export const QUESTS_SCROLL_EVENT = "dirtyduty:quests-scroll"

/** Home's nudge (or the quest toast) asks the Progress tab to open at the Quests card. */
export function requestQuestsScroll() {
  scrollRequested = true
  if (typeof window !== "undefined") window.dispatchEvent(new Event(QUESTS_SCROLL_EVENT))
}

/** The Progress tab takes the request once (true when there was one). */
export function takeQuestsScroll() {
  const requested = scrollRequested
  scrollRequested = false
  return requested
}

/** A quests response as loaded, with the household it was loaded for. */
export type LoadedQuests = { householdId: string; data: ProgressQuests }

/**
 * The loaded quests only while they belong to this household and to the Progress week /me shows;
 * otherwise null, so a response kept from an earlier week (its refresh failed after the close)
 * never shows last week's quests or nudge under the new week.
 */
export function currentQuests(
  loaded: LoadedQuests | null,
  householdId: string | null,
  weekStart: string | null | undefined,
): ProgressQuests | null {
  if (!loaded || !householdId || !weekStart) return null
  if (loaded.householdId !== householdId || loaded.data.week !== weekStart) return null
  return loaded.data
}
