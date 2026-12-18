import type { ProgressQuests, Quest, RecapQuests } from "@/lib/progress/api"

/** The Quests card states in the design preview (Figma Q1–Q4). */
export const questsPreviews = ["mid", "light", "all-done", "none"] as const
export type QuestsPreview = (typeof questsPreviews)[number]

export const questsPreviewLabel: Record<QuestsPreview, string> = {
  mid: "Quests: mid-week",
  light: "Quests: light week",
  "all-done": "Quests: all done",
  none: "Quests: none",
}

const BATHROOM: Quest = {
  id: "quest-bathroom",
  type: "ROOM_DUTY",
  title: "Bathroom duty",
  rule: "Do 2 bathroom chores",
  reason: "The bathroom hasn’t been cleaned in 9 days.",
  target: 2,
  progress: 1,
  reward: 20,
  status: "ACTIVE",
  completedAt: null,
  icon: "bathroom",
}

const AHEAD: Quest = {
  id: "quest-ahead",
  type: "AHEAD",
  title: "Ahead of the game",
  rule: "Finish 3 chores before they’re due",
  reason: "12+ hours early counts, and it builds Early Bird.",
  target: 3,
  progress: 3,
  reward: 20,
  status: "DONE",
  // Wednesday Nov 25 2026.
  completedAt: "2026-11-25T18:20:00Z",
  icon: "ahead",
}

const LEND: Quest = {
  id: "quest-lend",
  type: "LEND_A_HAND",
  title: "Lend a hand",
  rule: "Cover 1 chore for a housemate",
  reason: "Helping out counts toward Best Teammate.",
  target: 1,
  progress: 0,
  reward: 30,
  status: "ACTIVE",
  completedAt: null,
  icon: "lend_a_hand",
}

const SWEEP: Quest = {
  id: "quest-sweep",
  type: "CLEAN_SWEEP",
  title: "Clean sweep",
  rule: "Finish every chore you have this week. Ones you hand off or swap away still count.",
  reason: "A light week, so just one quest.",
  target: 2,
  progress: 1,
  reward: 20,
  status: "ACTIVE",
  completedAt: null,
  icon: "clean_sweep",
}

const MEDAL = { name: "Go-Getter", current: 4, target: 5, earnedTier: 0, maxTier: 3 }

function done(quest: Quest): Quest {
  return {
    ...quest,
    progress: quest.target,
    status: "DONE",
    completedAt: quest.completedAt ?? "2026-11-26T19:05:00Z",
  }
}

export function questsPreview(state: QuestsPreview): ProgressQuests {
  switch (state) {
    case "mid":
      return {
        week: "2026-11-23",
        quests: [BATHROOM, AHEAD, LEND],
        summary: { done: 1, total: 3, pointsEarned: 20, pointsAvailable: 70 },
        nudge: BATHROOM,
        medal: MEDAL,
      }
    case "light":
      return {
        week: "2026-11-23",
        quests: [SWEEP],
        summary: { done: 0, total: 1, pointsEarned: 0, pointsAvailable: 20 },
        nudge: SWEEP,
        medal: MEDAL,
      }
    case "all-done":
      return {
        week: "2026-11-23",
        quests: [done(BATHROOM), AHEAD, done(LEND)],
        summary: { done: 3, total: 3, pointsEarned: 70, pointsAvailable: 70 },
        nudge: null,
        medal: { name: "On a Mission", current: 7, target: 25, earnedTier: 1, maxTier: 3 },
      }
    case "none":
      return {
        week: "2026-11-23",
        quests: [],
        summary: { done: 0, total: 0, pointsEarned: 0, pointsAvailable: 0 },
        nudge: null,
        medal: MEDAL,
      }
  }
}

/** The quests nudge on Home (Figma H1): one more to go. */
export const NUDGE_PREVIEW: Quest = BATHROOM

/** The recap's quests panel (Figma R1). */
export const RECAP_QUESTS_PREVIEW: RecapQuests = {
  done: 2,
  total: 3,
  points: 40,
  results: [
    { title: "Bathroom duty", done: true },
    { title: "Ahead of the game", done: true },
    { title: "Lend a hand", done: false },
  ],
  newQuests: 3,
}
