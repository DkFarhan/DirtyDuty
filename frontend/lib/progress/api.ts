import { api } from "@/lib/auth/api"
import type { StreakOrbName } from "./orbs"

/** House orb stages by house streak (backend HouseStages; lowercase ids). */
type HouseStage =
  "seed" | "spark" | "glow" | "bloom" | "radiant" | "aurora" | "celestial" | "supernova"

export type WeekOutcome = "CLEAN" | "SHIELD_USED" | "MISSED" | "FROZEN"

/** The rank rim on the avatar ring (backend ProgressLevels.ringTier). */
export type RankTier = 0 | 1 | 2 | 3

/** Award titles are gold (earned); speciality and rank titles are mint. */
export type TitleKind = "SPECIALITY" | "AWARD" | "RANK"

/** A title as worn (backend ProgressTitlesResponse.WornTitle). */
export type WornTitle = {
  /** "spec:floors:2", "award:most_reliable", "rank:regular" */
  key: string
  name: string
  kind: TitleKind
}

/** GET /api/households/{id}/progress/me (backend ProgressMeResponse). */
export type ProgressMe = {
  /** Summed over every household: the level belongs to the user. */
  totalPoints: number
  level: number
  rank: string
  /** The avatar ring's rank rim: 0 Rookie–Regular, 1 Veteran–Elite, 2 Guardian–Champion, 3 Master–Mythic. */
  rankTier: RankTier
  pointsIntoLevel: number
  /** The size of the current level; null at the cap (50). */
  pointsForNextLevel: number | null
  /** Null at the top rank (Mythic). */
  nextRank: { name: string; level: number } | null
  thisWeek: {
    weekStart: string
    points: number
    onTimeCount: number
    lateCount: number
    /** The viewer's counted chores this week, by the weekly close's rules. */
    counted: number
    done: number
  }
  streak: {
    current: number
    best: number
    shields: number
    /** Clean weeks towards the next shield (0–3). */
    shieldProgress: number
    currentOrb: StreakOrbName | null
    nextOrb: StreakOrbName | null
    weeksToNextOrb: number | null
    brokenWeek: string | null
  }
  /** The last 12 closed weeks, oldest first; weeks with no result are absent. */
  history: { weekStart: string; outcome: WeekOutcome }[]
  records: {
    bestWeekChores: number
    longestStreak: number
    totalChores: number
    /** 0–1, null before any chore. */
    onTimeRate: number | null
  }
  /** The title the viewer wears here (chosen, else suggested). Absent from an older backend. */
  chosenTitle?: WornTitle | null
  /**
   * The week that closes next (last week on Monday before noon, else this week), for the
   * streak-at-risk banner on Home. Absent from an older backend.
   */
  risk?: {
    weekStart: string
    /** Saturday 00:00 household time of that week. */
    opensAt: string
    /** The following Monday 12:00 household time. */
    closesAt: string
    counted: number
    done: number
    /** The week (its Monday) the banner was last dismissed. */
    dismissedWeek: string | null
  }
}

/** GET /api/households/{id}/progress/household (backend ProgressHouseholdResponse). */
export type ProgressHousehold = {
  house: {
    streak: number
    best: number
    shields: number
    perfectWeeks: number
    stage: HouseStage
    bestStage: HouseStage
    memberCount: number
  }
  thisWeek: {
    weekStart: string
    closesAt: string
    due: number
    done: number
    /** done / due; null while nothing is due. */
    rate: number | null
    goal: number
  }
  ranking: {
    userId: string
    displayName: string
    points: number
    onTimeRate: number | null
    rank: number
    /** The title the member wears here. Absent from an older backend. */
    chosenTitle?: WornTitle | null
  }[]
  lastWeek: {
    weekStart: string
    outcome: "MET" | "SHIELD_USED" | "MISSED" | "FROZEN"
    rate: number | null
    shieldUsed: boolean
    you: { outcome: WeekOutcome; points: number; rank: number } | null
  } | null
}

/** A new streak orb from a closed CLEAN week on the ladder (backend OrbUnlocked). */
export type OrbUnlockedMoment = {
  type: "ORB_UNLOCKED"
  /** "orb:{weekStart}" */
  key: string
  orb: StreakOrbName
  weeks: number
  shieldEarned: boolean
  /** Null once Eternal is held. */
  nextOrb: StreakOrbName | null
  weeksToNextOrb: number | null
}

/** A level reached since the last one seen (backend LevelUp). RANK_UP when the rank changed. */
export type LevelMoment = {
  type: "LEVEL_UP" | "RANK_UP"
  /** "level:{toLevel}" */
  key: string
  fromLevel: number
  toLevel: number
  rank: string
  previousRank: string
  /** Null at the top rank (Mythic). */
  nextRank: { name: string; level: number } | null
  ringTier: RankTier
  previousRingTier: RankTier
  pointsThisWeek: number
  /** Null at level 50. */
  pointsToNext: number | null
}

/** A medal tier earned since the last one seen in its family (backend MedalUnlocked). */
export type MedalUnlockedMoment = {
  type: "MEDAL_UNLOCKED"
  /** "medal:{family}:{tier}" */
  key: string
  /** The family key; the icon comes from it (lib/progress/medals.ts). */
  medal: string
  /** The family's name ("Takeovers"). */
  family?: string
  /** The tier's name ("Backup Hero"). */
  name: string
  /** "You did 10 When-needed jobs for your housemates." */
  reason: string
  tier: number
  maxTier: number
  /** Events counted so far; for a one-tier monthly award, how many times it was won. */
  count?: number
  /** Null at the top tier. */
  next: { name: string; remaining: string; current: number; target: number } | null
}

/** A weekly quest finished (backend QuestDone): a toast, not a full-screen moment. */
export type QuestDoneMoment = {
  type: "QUEST_DONE"
  /** "quest:{questId}" */
  key: string
  questId: string
  questType: QuestType
  title: string
  reward: number
  icon: string
}

export type ProgressMoment = QuestDoneMoment | OrbUnlockedMoment | MedalUnlockedMoment | LevelMoment

type QuestType = "ROOM_DUTY" | "AHEAD" | "LEND_A_HAND" | "STEADY" | "THANKS" | "CLEAN_SWEEP"

type QuestStatus = "ACTIVE" | "DONE" | "EXPIRED"

/** One weekly quest (backend ProgressQuestsResponse.Quest). */
export type Quest = {
  id: string
  type: QuestType
  /** "Bathroom duty" */
  title: string
  /** "Do 2 bathroom chores" */
  rule: string
  /** "The bathroom hasn't been cleaned in 9 days." */
  reason: string
  target: number
  /** Live, 0 to target. */
  progress: number
  reward: number
  status: QuestStatus
  completedAt: string | null
  /** The speciality key for a room quest ("bathroom"), else the type in lower case. */
  icon: string
}

/** GET /api/households/{id}/progress/quests */
export type ProgressQuests = {
  /** The Progress week's Monday. */
  week: string
  /** Display order; empty in a week with no chores. */
  quests: Quest[]
  summary: { done: number; total: number; pointsEarned: number; pointsAvailable: number }
  /** The active quest closest to done (Home's nudge); null when none is active. */
  nudge: Quest | null
  /** The Quest medal's next tier (its top tier once all are earned). */
  medal: { name: string; current: number; target: number; earnedTier: number; maxTier: number }
}

/** The recap's quests panel (backend ProgressRecapResponse.Quests). */
export type RecapQuests = {
  done: number
  total: number
  points: number
  results: { title: string; done: boolean }[]
  /** Quests waiting in the week now open. */
  newQuests: number
}

/** One earned medal family at its highest tier (backend ProgressTrophyCaseResponse.Medal). */
export type EarnedMedal = {
  key: string
  family: string
  tier: number
  maxTier: number
  name: string
  earnedAt: string
  /** Events counted so far, with their unit: "7 perfect weeks". */
  count: number
  unit: string
}

/** GET /api/households/{id}/progress/trophy-case */
export type ProgressTrophyCase = {
  earnedCount: number
  toUnlockCount: number
  /** The rarest earned medal; null before the first. */
  centrepiece: EarnedMedal | null
  /** Oldest first. */
  earned: EarnedMedal[]
  /** Closest first. */
  closestToNext: {
    key: string
    family: string
    /** Tier earned so far (0 for none). */
    tier: number
    maxTier: number
    /** The next tier's name. */
    name: string
    previousName: string | null
    current: number
    target: number
  }[]
  stillToEarn: { key: string; family: string; name: string; howToEarn: string; target: number }[]
}

export type TitleOption = {
  key: string
  name: string
  kind: TitleKind
  unlocked: boolean
  /** Progress toward a locked title; null when unlocked. */
  current: number | null
  target: number | null
  /** "25 floor chores", "Won October 2026", "Level 15", or how to earn it. */
  detail: string
}

/** GET /api/households/{id}/progress/titles (and the PUT's response). */
export type ProgressTitles = {
  /** Null wears the suggested title. */
  chosenKey: string | null
  worn: WornTitle
  suggested: WornTitle
  level: number
  rank: string
  groups: {
    key: "suggested" | "awards" | "specialities" | "rank"
    name: string
    titles: TitleOption[]
  }[]
}

/** GET /api/households/{id}/progress/housemate/{userId}: a public card, no points history. */
export type ProgressHousemate = {
  userId: string
  displayName: string
  level: number
  rank: string
  rankTier: RankTier
  title: WornTitle
  stats: {
    streak: number
    streakOrb: StreakOrbName | null
    weekDone: number
    weekCounted: number
    weekPoints: number
    /** This calendar month, 0–1; null before any chore. */
    onTimeRate: number | null
  }
  /** Rarest first. */
  medals: { key: string; tier: number; name: string }[]
  monthlyAwards: { key: string; name: string; count: number }[]
}

/** A member as the walls show them; the face colour comes from colorFor(userId). */
export type WallMember = { userId: string; displayName: string; avatarUrl: string | null }

/** One award's winner and the stats it was won on (backend ProgressWallsResponse.Winner). */
export type WallWinner = {
  member: WallMember
  points: number
  /** on time ÷ counted, 0–1. */
  onTimeRate: number | null
  /** Takeovers plus Clutch Saves that month. */
  helps: number
  counted: number
  done: number
}

/** The three Wall of Fame awards; null when nobody won that one. */
export type FameWinners = {
  mvp: WallWinner | null
  mostReliable: WallWinner | null
  bestTeammate: WallWinner | null
}

type FameState = "awarded" | "not_enough_members" | "none_yet"

/**
 * The Wall of Shame as shown now. "pending": switched on, but no month has closed with it on yet.
 */
type WallOfShame =
  | {
      state: "winner"
      month: string
      jokeTitleKey: string
      jokeTitle: string
      member: WallMember
      unfinished: number
    }
  | { state: "clean"; month: string }
  /** Fewer than two people had 3+ chores that month. */
  | { state: "not_enough_members"; month: string }
  | { state: "pending" }

/** GET /api/households/{id}/progress/walls */
export type ProgressWalls = {
  /** The latest closed month ("2026-10-01"); null before the first close. */
  month: string | null
  fameState: FameState
  fame: FameWinners
  /** The month still open, and when it closes (its winners are announced then). */
  openMonth: string
  openMonthClosesAt: string
  /** Present only while the household has the Wall of Shame switched on. */
  shame?: WallOfShame | null
}

/** GET /api/households/{id}/progress/hall-of-fame: awarded months, newest first. Never shame. */
export type ProgressHallOfFame = {
  months: ({ month: string } & FameWinners)[]
  /** The month that closes next, for the empty Hall. Absent from an older backend. */
  upcoming?: {
    month: string
    closesAt: string
    /** The viewer's counted chores in it so far; null once the Hall has a month. */
    yourChores: number | null
    qualifyAt: number
  }
  /** Wins per person in this household, most first. */
  allTime: {
    member: WallMember
    mvp: number
    mostReliable: number
    bestTeammate: number
    total: number
  }[]
}

/** One earned medal as the Welcome reveals it. */
export type RevealMedal = {
  key: string
  tier: number
  name: string
  reason: string
  earnedAt: string
  /** The rarest one: revealed last, with the gold sunburst. */
  rarest: boolean
}

/** GET /api/households/{id}/progress/welcome. Everything but show is null once seen. */
export type ProgressWelcome = {
  show: boolean
  start: {
    /** Chores completed in this household. */
    totalChores: number
    /** The 1st of the month the viewer joined this household. */
    joinedMonth: string | null
    level: number
    rank: string
    rankTier: RankTier
    totalPoints: number
    weekCounted: number
    weekDone: number
    streak: number
    orb: StreakOrbName | null
    medalsUnlocked: number
    rarest: RevealMedal | null
    title: WornTitle | null
  } | null
  /** By date, the rarest held back for last. */
  medals: RevealMedal[] | null
  revealMedals: boolean | null
  cabinet: { earnedCount: number; toUnlock: number; closestNext: string | null } | null
  /** The closed week it covers, sent back when it's seen; absent from an older backend. */
  week?: string | null
}

export type RecapOutcome = "CLEAN" | "SHIELD_USED" | "BROKEN" | "FROZEN"

export type RecapNextOrb = {
  orb: StreakOrbName
  weeksToGo: number
  current: number
  target: number
}

type RecapPlaced = { userId: string; displayName: string; points: number; place: number }

/** The Monday recap of one closed week (backend ProgressRecapResponse.Recap). */
export type ProgressRecap = {
  weekStart: string
  yourWeek: {
    outcome: RecapOutcome
    points: number
    chores: number
    unfinished: number
    onTimeRate: number | null
    streakAfter: number
    nextOrb: RecapNextOrb | null
    /** Null (or absent from an older backend) when the viewer had no quests that week. */
    quests?: RecapQuests | null
    /** Chores of earlier, closed weeks finished in this one: part of its points, not its chores. */
    late?: { chores: number; points: number } | null
  }
  /** Null in a solo home. */
  house: {
    outcome: "MET" | "SHIELD_USED" | "MISSED" | "FROZEN"
    done: number
    due: number
    rate: number | null
    goal: number
    stage: HouseStage
    streak: number
    members: { userId: string; displayName: string; done: number }[]
  } | null
  /** Null unless two or more people were ranked. */
  ranking: {
    place: number
    ranked: number
    points: number
    leader: RecapPlaced
    gap: number
    choresToClose: number | null
    top: RecapPlaced[]
    thanks: number
    takeovers: number
    cleanBonus: number
  } | null
  records: {
    newRecords: { key: "POINTS" | "CHORES" | "STREAK"; value: number }[]
    thisWeek: { chores: number; firstDue: string | null; nextOrb: RecapNextOrb | null }
  }
}

/** GET /api/households/{id}/progress/moments */
export type ProgressMoments = { moments: ProgressMoment[] }

function progressPath(householdId: string, resource: string) {
  return `/api/households/${encodeURIComponent(householdId)}/progress/${resource}`
}

export const progressApi = {
  me: (householdId: string) => api.get<ProgressMe>(progressPath(householdId, "me")),
  household: (householdId: string) =>
    api.get<ProgressHousehold>(progressPath(householdId, "household")),
  moments: (householdId: string) => api.get<ProgressMoments>(progressPath(householdId, "moments")),
  /** Marks moments as seen (204). */
  ackMoments: (householdId: string, keys: string[]) =>
    api.post<void>(`${progressPath(householdId, "moments")}/ack`, { keys }),
  quests: (householdId: string) => api.get<ProgressQuests>(progressPath(householdId, "quests")),
  trophyCase: (householdId: string) =>
    api.get<ProgressTrophyCase>(progressPath(householdId, "trophy-case")),
  titles: (householdId: string) => api.get<ProgressTitles>(progressPath(householdId, "titles")),
  /** Wears an unlocked title (400 if it isn't); null wears the suggested one. */
  chooseTitle: (householdId: string, key: string | null) =>
    api.put<ProgressTitles>(progressPath(householdId, "titles/chosen"), { key }),
  housemate: (householdId: string, userId: string) =>
    api.get<ProgressHousemate>(
      progressPath(householdId, `housemate/${encodeURIComponent(userId)}`),
    ),
  walls: (householdId: string) => api.get<ProgressWalls>(progressPath(householdId, "walls")),
  hallOfFame: (householdId: string) =>
    api.get<ProgressHallOfFame>(progressPath(householdId, "hall-of-fame")),
  welcome: (householdId: string) => api.get<ProgressWelcome>(progressPath(householdId, "welcome")),
  /**
   * Marks the Welcome seen (204) and baselines the recap and the moments to what it showed: its
   * level and medals as moment keys ("level:12", "medal:flawless:2") and the closed week it covered.
   */
  welcomeSeen: (householdId: string, keys: string[], week?: string | null) =>
    api.post<void>(progressPath(householdId, "welcome/seen"), { keys, week: week ?? null }),
  recap: (householdId: string) =>
    api.get<{ recap: ProgressRecap | null }>(progressPath(householdId, "recap")),
  /** Marks a recap seen (204), capped at the latest closed week. */
  recapSeen: (householdId: string, week: string) =>
    api.post<void>(progressPath(householdId, "recap/seen"), { week }),
  /** Dismisses the streak-at-risk banner for the week that closes next (204). */
  dismissRisk: (householdId: string) =>
    api.post<void>(progressPath(householdId, "risk/dismiss"), {}),
}
