import { MEDIA } from "@/components/landing/v8/content"

/** Pictures only this page uses. */
export const PICTURES = "/couples"

export type Words = { title: string; lead: string }
export const BEFORE: Words = {
  title: "Chores shouldn’t come between you.",
  lead: "DirtyDuty is the chore app for couples. It remembers the chores and the shopping, and it does the reminding, so neither of you has to.",
}
/** Once the couch is clear. */
export const AFTER: Words = {
  title: "There you are.",
  lead: "Same couch, nothing in between. That’s the whole idea.",
}

export type CouchThing = {
  name: string
  picture: string
  /** The picture's own size, in pixels. */
  size: [width: number, height: number]
  /** Width, and place from the left and the bottom of the couch, in percent of it. */
  wide: number
  x: number
  y: number
  /** What happened with it, under the couch. */
  tell: string
}

export const THINGS: CouchThing[] = [
  {
    name: "Trash",
    picture: `${MEDIA}/trash.webp`,
    size: [756, 928],
    wide: 21,
    x: 39,
    y: 40,
    tell: "Trash: the app reminded Sam.",
  },
  {
    name: "Laundry",
    picture: `${MEDIA}/laundry.webp`,
    size: [781, 911],
    wide: 20,
    x: 28,
    y: 36,
    tell: "Laundry: your turn, then Sam’s.",
  },
  {
    name: "Dishes",
    picture: `${MEDIA}/plates.webp`,
    size: [904, 800],
    wide: 19,
    x: 53,
    y: 35,
    tell: "Dishes: done before the movie.",
  },
  {
    name: "Bathroom",
    picture: `${MEDIA}/spray.webp`,
    size: [244, 394],
    wide: 9.5,
    x: 48,
    y: 31,
    tell: "Bathroom: traded for the vacuuming.",
  },
  {
    name: "Kitchen",
    picture: `${MEDIA}/sponge.webp`,
    size: [330, 232],
    wide: 11,
    x: 38,
    y: 29,
    tell: "New sponge: on the list.",
  },
]

/** What the phone plays, one point after the other (list-story.ts). */
export const LIST_POINTS = [
  { name: "You notice.", text: "Milk’s empty? Maya types it, and it’s off her mind." },
  {
    name: "One of you gets it.",
    text: "Sam taps I’ll get it, so you don’t both come home with milk.",
  },
  {
    name: "Not just groceries.",
    text: "The weekend away, the birthday, the hardware store. Make a list for anything.",
  },
]
/** The same for screen readers, which don't get the phone. */
export const LIST_IN_WORDS =
  "A shared list: Maya adds milk and dish soap, Sam taps I’ll get it and brings them. Then they make a list for a weekend away and one for a party."

/** The app's own screens, from a sample home of two (see frontend/CLAUDE.md). */
export const WORDS = [
  {
    word: "Remind.",
    line: "Trash is full? Tap Needs doing. The reminder comes from the app, not from you.",
    picture: `${PICTURES}/remind.webp`,
    alt: "The button Needs doing, which sends a reminder",
    /** Which part of the picture shows, from the top (0) to the bottom (100). */
    part: 100,
  },
  {
    word: "Trade.",
    line: "Your dishes for my bathroom? Ask, tap, done.",
    picture: `${PICTURES}/trade.webp`,
    alt: "A question to swap one chore for another",
    part: 46,
  },
  {
    word: "Thank.",
    line: "One tap, one sticker. It’s small, and it’s the part people forget.",
    picture: `${PICTURES}/thank.webp`,
    alt: "Stickers to say thank you with",
    part: 100,
  },
]

/** Also the structured data search engines get. */
export const QUESTIONS = [
  {
    question: "How do we start?",
    answer:
      "Name your home, send the other one a link, and add your first chore or your first list. It takes a few minutes.",
  },
  {
    question: "Will it keep score of us?",
    answer:
      "Only if you want to look. Points and a weekly ranking live in a tab of their own, for couples who like a race. Everything else works without them.",
  },
  {
    question: "Do we both have to install something?",
    answer:
      "Nothing from an app store. You open a link and make an account. On an iPhone, adding DirtyDuty to the Home Screen is what turns on notifications.",
  },
  {
    question: "Can one of us keep the chores they like?",
    answer:
      "Yes. A chore can always be one person’s, take turns, or be done together. You decide for each one.",
  },
]
