/**
 * The landing page's example names, chores and scores, and where they sit. Used by the server
 * markup (the words) and the scroll engine (the places and timings).
 */

export const MEDIA = "/landing/v8"

/** The picture of every link preview, also the help pages'. */
// share.png stays in the folder: previews made earlier still use it.
export const SHARE_IMAGE = {
  url: `${MEDIA}/share-2.png`,
  width: 1200,
  height: 630,
  alt: "Whose turn is it? A phone shows a DirtyDuty reminder: Wash the dishes has been waiting so long it now has seniority.",
}

/** The internal route behind "/" for visitors (see proxy.ts); its own address redirects to "/". */
export const LANDING_ROUTE = "/landing-v8"

export type ChatLine = {
  text: string
  who: string
  /** Centre of the bubble on wide screens and on phones, as a share of the screen. */
  wide: [x: number, y: number]
  phone: [x: number, y: number]
  size: number
  tilt: number
  look?: "me" | "dark"
}

export const CHAT: ChatLine[] = [
  {
    text: "who left the pan in the sink",
    who: "Maya",
    wide: [0.2, 0.22],
    phone: [0.42, 0.17],
    size: 30,
    tilt: -3,
  },
  {
    text: "not me",
    who: "Sam",
    wide: [0.82, 0.27],
    phone: [0.8, 0.24],
    size: 34,
    tilt: 4,
    look: "me",
  },
  {
    text: "it’s been there since monday",
    who: "Maya",
    wide: [0.27, 0.76],
    phone: [0.45, 0.76],
    size: 28,
    tilt: 2,
  },
  {
    text: "define monday",
    who: "Sam",
    wide: [0.76, 0.72],
    phone: [0.7, 0.68],
    size: 32,
    tilt: -3,
    look: "me",
  },
  {
    text: "the trash is moving",
    who: "Leo",
    wide: [0.52, 0.14],
    phone: [0.5, 0.12],
    size: 27,
    tilt: 2,
    look: "dark",
  },
  {
    text: "I did it last time",
    who: "Sam",
    wide: [0.14, 0.5],
    phone: [0.3, 0.36],
    size: 32,
    tilt: -5,
    look: "me",
  },
  {
    text: "no I did it last time",
    who: "Leo",
    wide: [0.85, 0.5],
    phone: [0.66, 0.47],
    size: 32,
    tilt: 3,
    look: "dark",
  },
  { text: "guys.", who: "Maya", wide: [0.5, 0.9], phone: [0.24, 0.88], size: 46, tilt: -2 },
  {
    text: "why is the floor sticky",
    who: "Maya",
    wide: [0.7, 0.91],
    phone: [0.6, 0.93],
    size: 26,
    tilt: 3,
  },
  {
    text: "someone vacuum pls",
    who: "Leo",
    wide: [0.18, 0.91],
    phone: [0.36, 0.82],
    size: 26,
    tilt: -2,
    look: "dark",
  },
  {
    text: "who’s someone",
    who: "Sam",
    wide: [0.4, 0.33],
    phone: [0.66, 0.31],
    size: 30,
    tilt: 4,
    look: "me",
  },
  {
    text: "literally WHOSE TURN IS IT",
    who: "Maya",
    wide: [0.5, 0.55],
    phone: [0.5, 0.56],
    size: 50,
    tilt: -4,
  },
  {
    text: "I’m not home",
    who: "Leo",
    wide: [0.9, 0.14],
    phone: [0.8, 0.15],
    size: 26,
    tilt: 5,
    look: "dark",
  },
  {
    text: "you’re online",
    who: "Maya",
    wide: [0.88, 0.88],
    phone: [0.77, 0.86],
    size: 28,
    tilt: -4,
  },
  {
    text: "the plants look tired",
    who: "Sam",
    wide: [0.09, 0.35],
    phone: [0.33, 0.43],
    size: 24,
    tilt: 3,
    look: "me",
  },
  {
    text: "same",
    who: "Leo",
    wide: [0.33, 0.45],
    phone: [0.14, 0.5],
    size: 38,
    tilt: -3,
    look: "dark",
  },
  { text: "ok new rule", who: "Maya", wide: [0.67, 0.38], phone: [0.3, 0.27], size: 34, tilt: 3 },
  {
    text: "we had a rule",
    who: "Sam",
    wide: [0.11, 0.67],
    phone: [0.62, 0.62],
    size: 28,
    tilt: -2,
    look: "me",
  },
  {
    text: "nobody read the rule",
    who: "Leo",
    wide: [0.57, 0.72],
    phone: [0.4, 0.7],
    size: 30,
    tilt: 2,
    look: "dark",
  },
  { text: "hello???", who: "Maya", wide: [0.5, 0.43], phone: [0.72, 0.4], size: 58, tilt: 5 },
]

export type Turn = { name: string; rest: string; background: string; color: string; note: string }

export const TURNS: Turn[] = [
  {
    name: "Maya’s",
    rest: "turn.",
    background: "#0fa79b",
    color: "#042a27",
    note: "Monday. The dishes are hers.",
  },
  {
    name: "Leo’s",
    rest: "turn.",
    background: "#c4f94b",
    color: "#17310a",
    note: "Tuesday. Trash night.",
  },
  {
    name: "Sam’s",
    rest: "turn.",
    background: "#ff7a5c",
    color: "#380f04",
    note: "Wednesday. Laundry.",
  },
  {
    name: "Sam’s",
    rest: "away.",
    background: "#dfe7e6",
    color: "#5f7678",
    note: "Gone until Sunday. So…",
  },
  {
    name: "Leo’s",
    rest: "got it.",
    background: "#c4f94b",
    color: "#17310a",
    note: "Same laundry. No group chat needed.",
  },
]

export type StickyNote = {
  lines: string[]
  background: string
  magnet: string
  /** Place under the Board's heading (share of the text column) and tilt, on wide screens. */
  x: number
  tilt: number
}

export const NOTES: StickyNote[] = [
  {
    lines: ["Oat milk", "Bin bags", "Sponges"],
    background: "#ffb3c7",
    magnet: "lemon",
    x: 0.02,
    tilt: -6,
  },
  {
    lines: ["Plumber Thursday 10 to 12!!"],
    background: "#9fe3f2",
    magnet: "heart",
    x: 0.36,
    tilt: 5,
  },
  { lines: ["Sam’s away till Sunday"], background: "#c4f94b", magnet: "button", x: 0.7, tilt: -4 },
]

export type Reminder = [title: string, text: string]

const SOON = "Chore due soon"
const NOW = "Chore due now"
const LATE = "Chore overdue"

export type ReminderStyle = {
  name: string
  /** Not offered on phones, where three buttons fit on one line. */
  wideOnly?: boolean
  wallpaper: string
  lines: Reminder[]
}

/** Every line is a real message from the app. */
export const REMINDER_STYLES: ReminderStyle[] = [
  {
    name: "Funny",
    wallpaper:
      "radial-gradient(75% 46% at 8% 16%,#d11f3c 0,transparent 100%),radial-gradient(85% 50% at 94% 84%,#4238e0 0,transparent 100%),linear-gradient(160deg,#4c0b1c,#120b33)",
    lines: [
      [SOON, "Just a heads-up: Wash the dishes is getting closer, unlike your motivation."],
      [NOW, "Wash the dishes is due. The procrastination trial period has expired."],
      [LATE, "Wash the dishes has been waiting so long it now has seniority."],
      [LATE, "Wash the dishes has been waiting long enough to qualify for loyalty points."],
      [LATE, "Wash the dishes is still waiting. At this point, it knows the Wi-Fi password."],
      [NOW, "Wash the dishes is due now. Refreshing the page will not change that."],
      [LATE, "Wash the dishes is overdue. It is now less of a reminder and more of a roommate."],
      [LATE, "Wash the dishes is overdue. The task has requested a manager."],
      [NOW, "The deadline is here. Wash the dishes has brought witnesses."],
      [NOW, "Wash the dishes is due now. No premium membership can remove it."],
    ],
  },
  {
    name: "Motivational",
    wallpaper:
      "radial-gradient(90% 40% at 50% 100%,#f0852f 0,transparent 100%),radial-gradient(120% 50% at 50% 74%,#c8436b 0,transparent 100%),linear-gradient(180deg,#26295f,#6b2f77 60%,#9c3d50)",
    lines: [
      [NOW, "Laundry is due now. Getting started is the hardest part, and you can do that."],
      [NOW, "You have got this. Laundry is the only target right now."],
      [NOW, "Laundry is ready to be crossed off. Go claim that feeling."],
    ],
  },
  {
    name: "Competitive",
    wideOnly: true,
    wallpaper:
      "radial-gradient(70% 40% at 84% 14%,#ffcf52 0,transparent 100%),radial-gradient(80% 46% at 6% 46%,#0f9d97 0,transparent 100%),radial-gradient(90% 46% at 90% 76%,#e2553a 0,transparent 100%),linear-gradient(180deg,#0d6f86,#123a63 60%,#0a1f3d)",
    lines: [
      [SOON, "Trash night is due soon. Time to make the scoreboard nervous."],
      [LATE, "The deadline won the first round. Finish Trash night and answer back."],
      [NOW, "Game time: Trash night. Put the point on the board."],
    ],
  },
  {
    name: "Minimal",
    wallpaper: "linear-gradient(180deg,#5c6a6e,#2b3639)",
    lines: [
      [NOW, "Now: Vacuuming."],
      [NOW, "Due now: Vacuuming."],
      [NOW, "Start Vacuuming."],
    ],
  },
  {
    name: "Normal",
    wideOnly: true,
    wallpaper:
      "radial-gradient(80% 44% at 80% 20%,#1fa79a 0,transparent 100%),linear-gradient(180deg,#0b5560,#04202b)",
    lines: [
      [NOW, "Reminder: Bathroom cleaning is due now."],
      [NOW, "It is time for Bathroom cleaning."],
      [NOW, "Now due: Bathroom cleaning."],
    ],
  },
]

/** The streak orbs, as in the app: from which week, and the four colours of each. */
export const ORBS: { week: number; name: string; colors: [string, string, string, string] }[] = [
  { week: 1, name: "Spark", colors: ["#FFFFFF", "#CFE9E6", "#3F6A70", "#9FC9C6"] },
  { week: 2, name: "Kindle", colors: ["#F2FFFB", "#A8E6CF", "#245C4E", "#E9F7C8"] },
  { week: 4, name: "Steadfast", colors: ["#E6FFFA", "#4FD3C8", "#0B4A55", "#9FD8FF"] },
  { week: 8, name: "Unbroken", colors: ["#DDFBFF", "#1AADB0", "#073443", "#7FB2FF"] },
  { week: 12, name: "Ironclad", colors: ["#DCE6EC", "#5E7F93", "#0F2433", "#A9C2CF"] },
  { week: 16, name: "Relentless", colors: ["#F2FBFF", "#7FB2FF", "#183A63", "#9FF5EC"] },
  { week: 20, name: "Titan", colors: ["#F0F2FF", "#6F86E8", "#1B2350", "#9C8CF0"] },
  { week: 26, name: "Unstoppable", colors: ["#FBF8FF", "#9C8CF0", "#24204A", "#76E9DE"] },
  { week: 39, name: "Invincible", colors: ["#FFF5FB", "#C99BE8", "#3A1F45", "#FFB8C8"] },
  { week: 52, name: "Eternal", colors: ["#FFFBEF", "#E9C77B", "#5A4318", "#FFF1C9"] },
]

export function orbSentence(week: number, next?: { name: string; week: number }) {
  const weeks = week === 1 ? "1 clean week" : `${week} clean weeks in a row`
  return `${weeks}. ${next ? `${next.name} arrives at week ${next.week}.` : "A full year. The rarest orb there is."}`
}

/** The example week's ranking; {@link height} is the bar's share of the highest one. */
export const RANKING = [
  { name: "Maya", points: 285, color: "#76e9de", height: 0.8 },
  { name: "Leo", points: 340, color: "#f5ae30", height: 1 },
  { name: "Sam", points: 210, color: "#c99be8", height: 0.58 },
]

/** Medals (with their icon) and titles running along the bottom of the ranking. */
export const BELT: { name: string; medal?: MedalIcon }[] = [
  { name: "Flawless", medal: "flawless" },
  { name: "Dish Wizard" },
  { name: "Comeback Kid", medal: "comeback" },
  { name: "Trash Titan" },
  { name: "House Favorite", medal: "thanks" },
  { name: "Early Bird", medal: "early" },
  { name: "Plant Whisperer" },
  { name: "MVP", medal: "mvp" },
  { name: "Mop Master" },
  { name: "Best Teammate", medal: "mate" },
  { name: "Clutch Legend", medal: "clutch" },
  { name: "Laundry Pro" },
  { name: "Quest Legend", medal: "quests" },
  { name: "Dust Buster" },
]

export type MedalIcon =
  "flawless" | "thanks" | "early" | "comeback" | "clutch" | "mvp" | "mate" | "quests"

export const CLAIMS = [
  {
    who: "Sam",
    claim: ["I did the dishes", "last time"],
    fact: ["Maya", "completed", "Wash the dishes"],
    when: "Tuesday, 7:42 PM, on time",
    picture: "plates",
  },
  {
    who: "Leo",
    claim: ["ok but I took", "the trash out"],
    fact: ["Sam", "completed", "Take out the trash"],
    when: "Monday, 9:10 PM, on Leo’s turn",
    picture: "trash",
  },
  {
    who: "Sam",
    claim: ["fine. I wiped the", "counters though"],
    fact: ["Nobody", "has done", "Wipe the counters"],
    when: "Sam’s turn, 2 days late",
    picture: "spray",
  },
]

/** Shown on the page and, word for word, in its structured data. */
export const QUESTIONS = [
  { question: "Is it free?", answer: "Yes, DirtyDuty is free to use." },
  {
    question: "How do I get it on my phone?",
    answer:
      "Open dirtyduty.app in your browser and add it to your home screen. It opens like any other app.",
  },
  {
    question: "How do my housemates join?",
    answer: "Share one household link. They open it, sign up and they’re in.",
  },
  {
    question: "Who can see my home?",
    answer:
      "Only the people in your household. Nobody can search for it, and joining takes your household link. We don’t sell your data.",
  },
]
