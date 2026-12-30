import type { Said } from "@/components/public-page/words"

/** Pictures only this page uses. Each has its shadow in it, with room for it around the thing. */
export const PICTURES = "/families"

export const BEFORE: Said = {
  title: "Nobody did it.",
  lead: "DirtyDuty is the chore app for families with teens. Everyone gets a turn, parents too, and the app does the reminding.",
}
/** Once the kitchen is clean. */
export const AFTER: Said = {
  title: "Everybody did it.",
  lead: "Same kitchen, same family. Now every chore has a name on it.",
}

type Picture = [file: string, width: number, height: number]
export type Mess = {
  name: string
  /** Its class in families.module.css: place and size. */
  place: "roll" | "pizzabox" | "bowls" | "towel" | "bin"
  dirty: Picture
  clean: Picture
  who: string
  /** What happened with it, under the kitchen. */
  tell: string
}

/** In the order they get done. */
export const MESSES: Mess[] = [
  {
    name: "Toilet paper",
    place: "roll",
    dirty: ["k-roll", 519, 276],
    clean: ["k-roll2", 468, 446],
    who: "Zoe",
    tell: "New roll: Zoe. It took her nine seconds.",
  },
  {
    name: "Pizza box",
    place: "pizzabox",
    dirty: ["k-pizzabox", 577, 584],
    clean: ["k-boxes", 580, 367],
    who: "Leo",
    tell: "Pizza box: Leo, flat and tied up.",
  },
  {
    name: "Dishes",
    place: "bowls",
    dirty: ["k-bowls", 526, 560],
    clean: ["k-bowls2", 398, 375],
    who: "Dad",
    tell: "Dishes: Dad’s turn. Yes, Dad.",
  },
  {
    name: "Wet towel",
    place: "towel",
    dirty: ["k-towel", 629, 511],
    clean: ["k-towel2", 536, 425],
    who: "Leo",
    tell: "Wet towel: Leo’s turn. Washed and folded.",
  },
  {
    name: "Trash",
    place: "bin",
    dirty: ["k-bin", 360, 588],
    clean: ["k-bin2", 329, 504],
    who: "Mom",
    tell: "Trash: Mom’s turn. Next time it’s Leo’s.",
  },
]

/**
 * One evening on Leo's phone: the app's Standard reminders for dishes due at 6:00 PM, six hours
 * before, at the time and three hours after. `you` is what the parent does meanwhile.
 */
export const EVENING = [
  {
    time: "12:00",
    title: "Chore due soon",
    text: "Dishes is due soon at 6:00 PM.",
    you: "You’re at work.",
  },
  {
    time: "6:00",
    title: "Chore due now",
    text: "Dishes is due now.",
    you: "You’re on the couch.",
  },
  {
    time: "9:00",
    title: "Chore overdue",
    text: "Dishes is overdue.",
    you: "You heard his phone buzz. You said nothing.",
  },
  {
    time: "9:06",
    title: "Leo did it",
    text: "Tomorrow it’s Zoe’s turn",
    you: "The dishes are done. You never got up.",
  },
]
/** The same for screen readers, which don't get the phone. */
export const EVENING_IN_WORDS =
  "The dishes are due at 6:00 PM. The app reminds Leo at 12:00, at 6:00 and at 9:00, and at 9:06 he has done them. You asked zero times."

export type Day = {
  day: string
  title: string
  text: string
  picture: Picture
  color: string
}

export const WEEK: Day[] = [
  {
    day: "Mon",
    title: "“I did it last time.”",
    text: "That’s what Zoe says. The history says Leo, last Tuesday at 6:12. So the trash is hers.",
    picture: ["w-bin2", 710, 1188],
    color: "#ffcf8a",
  },
  {
    day: "Tue",
    title: "We’re out of milk.",
    text: "Zoe finishes it and puts it on the list. Dad’s at the store and taps I’ll get it.",
    picture: ["w-milk", 636, 1188],
    color: "#ffd84d",
  },
  {
    day: "Wed",
    title: "Grandma’s coming Sunday.",
    text: "Post it on the Board once. You can see who has seen it.",
    picture: ["w-cake", 1097, 1188],
    color: "#ffb3d1",
  },
  {
    day: "Thu",
    title: "Practice runs late.",
    text: "Zoe asks Leo to swap chores. He says yes, and the app moves both turns.",
    picture: ["w-ball", 1173, 1188],
    color: "#c9b8ff",
  },
  {
    day: "Fri",
    title: "Leo’s off to camp.",
    text: "He turns on Away mode. His turns go to the others, and nothing piles up for him.",
    picture: ["w-pack", 930, 1188],
    color: "#c4f94b",
  },
  {
    day: "Sat",
    title: "Dad cleans the bathroom.",
    text: "It’s his turn, same as everyone’s. Zoe thanks him with a sticker.",
    picture: ["w-spray", 693, 1188],
    color: "#ff9d86",
  },
  {
    day: "Sun",
    title: "Nothing to sort out.",
    text: "Next week’s turns are already planned.",
    picture: ["w-coffee", 816, 1188],
    color: "#fff1d6",
  },
]

/** Also the structured data search engines get. */
export const QUESTIONS = [
  {
    question: "How old do the kids have to be?",
    answer:
      "13 or older. Everyone has an account of their own. If they’re under the age of majority where you live, a parent has to agree to the terms for them.",
  },
  {
    question: "Do parents get turns too?",
    answer:
      "If you say so, and we think you should. Pick who takes turns for each chore: everyone, only the kids, or just the two of you.",
  },
  {
    question: "Does it pay allowance?",
    answer:
      "No. Points here aren’t money, and nothing is linked to a bank card. If you pay for chores, the history shows who did what.",
  },
  {
    question: "Can I check if it’s really done?",
    answer:
      "There’s no approval step. A tap counts. But every chore keeps its history, with names and times, so “I did it last time” is easy to look up.",
  },
  {
    question: "How do we start?",
    answer:
      "Name your home, send everyone one link, and add your first chore. It takes a few minutes, and nobody needs an app store.",
  },
]
