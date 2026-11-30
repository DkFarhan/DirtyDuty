/** Streak orb catalog: palettes from the approved Figma design, plus the weekly streak ladder. */

export const STREAK_ORBS = [
  "spark",
  "kindle",
  "steadfast",
  "unbroken",
  "ironclad",
  "relentless",
  "titan",
  "unstoppable",
  "invincible",
  "eternal",
] as const

export type StreakOrbName = (typeof STREAK_ORBS)[number]
export type OrbName = StreakOrbName | "house"

export type OrbPalette = {
  label: string
  /** Body radial gradient: centre, middle, edge. */
  body: readonly [centre: string, middle: string, edge: string]
  /** Swirl A conic stops: c1, c2 (body middle), c3 (body centre), c4, c2, c1. */
  swirlA: readonly string[]
  /** Swirl B conic stops: #FFFFFF, swirl at .6, centre at .9, #FFFFFF. */
  swirlB: readonly string[]
  /** Dark-mode glow colour and its opacity. */
  glow: string
  glowOpacity: number
  /** Last stop of the rim gradient, drawn at .45 opacity. */
  rimEnd: string
}

/** Swirl B as in Figma: a white highlight through the swirl colour (60%) and the centre (90%). */
function swirlHighlight(swirl: string, centre: string) {
  return ["#FFFFFF", `${swirl}99`, `${centre}E6`, "#FFFFFF"]
}

function streakPalette(
  label: string,
  body: [string, string, string],
  swirl: string,
  options: { c4?: string; swirlB?: string } = {},
): OrbPalette {
  const [centre, middle] = body
  const c4 = options.c4 ?? swirl
  const swirlB = options.swirlB ?? swirl
  return {
    label,
    body,
    swirlA: [swirl, middle, centre, c4, middle, swirl],
    swirlB: swirlHighlight(swirlB, centre),
    glow: middle,
    glowOpacity: 0.32,
    rimEnd: swirl,
  }
}

export const ORB_PALETTES: Record<OrbName, OrbPalette> = {
  spark: streakPalette("Spark", ["#FFFFFF", "#CFE9E6", "#3F6A70"], "#9FC9C6"),
  kindle: streakPalette("Kindle", ["#F2FFFB", "#A8E6CF", "#245C4E"], "#E9F7C8"),
  steadfast: streakPalette("Steadfast", ["#E6FFFA", "#4FD3C8", "#0B4A55"], "#9FD8FF"),
  unbroken: streakPalette("Unbroken", ["#DDFBFF", "#1AADB0", "#073443"], "#7FB2FF"),
  ironclad: streakPalette("Ironclad", ["#DCE6EC", "#5E7F93", "#0F2433"], "#A9C2CF", {
    c4: "#7FA0B2",
    swirlB: "#D9E6EE",
  }),
  relentless: streakPalette("Relentless", ["#F2FBFF", "#7FB2FF", "#183A63"], "#9FF5EC"),
  titan: streakPalette("Titan", ["#F0F2FF", "#6F86E8", "#1B2350"], "#9C8CF0"),
  unstoppable: streakPalette("Unstoppable", ["#FBF8FF", "#9C8CF0", "#24204A"], "#76E9DE"),
  invincible: streakPalette("Invincible", ["#FFF5FB", "#C99BE8", "#3A1F45"], "#FFB8C8"),
  eternal: streakPalette("Eternal", ["#FFFBEF", "#E9C77B", "#5A4318"], "#FFF1C9"),
  house: {
    label: "House",
    body: ["#FFF7E3", "#B9E9D2", "#0C4652"],
    swirlA: ["#F4D58D", "#76E9DE", "#FFF7E3", "#E9A85F", "#9FF5EC"],
    swirlB: swirlHighlight("#F4D58D", "#FFF7E3"),
    glow: "#E9C77B",
    glowOpacity: 0.42,
    rimEnd: "#E9C77B",
  },
}

/** Weeks of unbroken streak needed to reach each orb. */
export const STREAK_LADDER: readonly { weeks: number; orb: StreakOrbName }[] = [
  { weeks: 1, orb: "spark" },
  { weeks: 2, orb: "kindle" },
  { weeks: 4, orb: "steadfast" },
  { weeks: 8, orb: "unbroken" },
  { weeks: 12, orb: "ironclad" },
  { weeks: 16, orb: "relentless" },
  { weeks: 20, orb: "titan" },
  { weeks: 26, orb: "unstoppable" },
  { weeks: 39, orb: "invincible" },
  { weeks: 52, orb: "eternal" },
]

export type OrbStep = { orb: StreakOrbName; weeks: number }

/**
 * The orb held at `weeks` of streak (null before week 1) and the next one to reach (null once
 * Eternal is held).
 */
export function orbForWeeks(weeks: number): { current: OrbStep | null; next: OrbStep | null } {
  let current: OrbStep | null = null
  let next: OrbStep | null = null
  for (const step of STREAK_LADDER) {
    if (weeks >= step.weeks) current = step
    else {
      next = step
      break
    }
  }
  return { current, next }
}
