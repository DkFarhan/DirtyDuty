import { MEDIA } from "@/components/landing/v8/content"

export const HEADLINE = "Retire the fridge notes."
/** The headline once every note is off the fridge. */
export const HEADLINE_DONE = "What changed? The app does the asking."

export type FridgeNote = {
  text: string
  magnet: string
  color: string
  /** Place on the door in percent, on wide screens and on phones, and tilt in degrees. */
  wide: [x: number, y: number]
  phone: [x: number, y: number]
  tilt: number
  /** What the app says instead. Those with a title are real messages from the app. */
  reminder: { title?: string; text: string }
}

const YELLOW = "#ffe27a"
const WHITE = "#fff"
const [LEMON, HEART, BUTTON] = ["lemon", "heart", "button"].map((name) => `${MEDIA}/${name}.webp`)

export const NOTES: FridgeNote[] = [
  {
    text: "whose PAN is this?? it’s been 4 days",
    magnet: LEMON,
    color: YELLOW,
    wide: [-6, 2],
    phone: [-3, 4],
    tilt: -5,
    reminder: {
      title: "Chore overdue",
      text: "Wash the dishes has been waiting so long it now has seniority.",
    },
  },
  {
    text: "the trash is not a tower game",
    magnet: HEART,
    color: WHITE,
    wide: [62, 9],
    phone: [57, 0],
    tilt: 4,
    reminder: {
      title: "Chore overdue",
      text: "Take out trash is overdue. The task has requested a manager.",
    },
  },
  {
    text: "HAIR. in the drain. again.",
    magnet: BUTTON,
    color: YELLOW,
    wide: [0, 44],
    phone: [3, 39],
    tilt: 4,
    reminder: {
      title: "Chore due now",
      text: "Clean the bathroom is due. The procrastination trial period has expired.",
    },
  },
  {
    text: "I’m not mad. :)",
    magnet: LEMON,
    color: WHITE,
    wide: [66, 42],
    phone: [60, 35],
    tilt: -4,
    reminder: { text: "Nobody is mad. It’s just Sam’s turn." },
  },
  {
    text: "pls vacuum. signed, everyone’s socks",
    magnet: HEART,
    color: YELLOW,
    wide: [26, 69],
    phone: [24, 65],
    tilt: -3,
    reminder: {
      title: "Chore due soon",
      text: "Just a heads-up: Vacuum is getting closer, unlike your motivation.",
    },
  },
]

/** The three points, each with its screen of the app and the part of it to show, in percent. */
export const POINTS = [
  {
    name: "Know whose turn it is",
    text: "Pick Take turns once. After that, everyone goes in order.",
    picture: "/help/whose-turn-1.webp",
    alt: "Who does it: Take turns is chosen",
    part: 34,
  },
  {
    name: "Show who does what",
    text: "Whoever does the chore gets the points. “I do everything here” is now a number.",
    picture: "/roommates/ranking.webp",
    alt: "This week’s ranking with everyone’s points",
    part: 80,
  },
  {
    name: "Cover for someone",
    text: "Sam’s away for a week? The others get his turns, and nothing piles up.",
    picture: "/help/going-away-4.webp",
    alt: "Away mode shows where each chore goes",
    part: 54,
  },
]

/** Shown on the page and, word for word, in its structured data. */
export const QUESTIONS = [
  {
    question: "How do we start?",
    answer:
      "Name your house, send everyone one link, and add your first chore. Choose Take turns, and the app handles whose turn it is from there.",
  },
  {
    question: "Do my roommates have to install something?",
    answer:
      "Nothing from an app store. You send one link, they make an account and they’re in. On an iPhone, adding DirtyDuty to the Home Screen is what turns on notifications.",
  },
  {
    question: "What if someone just ignores it?",
    answer:
      "They get reminded, the chore reads Overdue for the whole house, and doing it late earns half the points. It can’t hold the sponge for them, though.",
  },
  {
    question: "Can it split rent and bills?",
    answer:
      "No. It does chores, a Board for house news and shared shopping lists. For money, keep the app you already use.",
  },
]
