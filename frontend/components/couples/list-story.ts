/**
 * What the phone on the counter shows, step by step: a list that Maya and Sam share, as the app's
 * Lists tab draws it (lists-tab.tsx), and the things on the counter that go with it.
 */

type Person = "Maya" | "Sam"
export type ListItem = {
  name: string
  by?: Person
  /** Came on while the story plays. */
  added?: true
  ticked?: true
  leaving?: true
}
/** Missing and not on the list yet, on it (a shadow), or there. */
type Presence = "missing" | "wanted" | "there"
export type Thing = { name: string; is: Presence; by?: Person }

export type Scene = {
  /** Whose phone it is. */
  who: Person
  lists: { name: string; count: number }[]
  /** The list that shows. */
  at: number
  typed: string
  /** What the Undo line names. */
  undo: string | null
  bought: string[]
  items: ListItem[]
  things: Thing[]
}

type Step = {
  /** How long the scene before it stays, in milliseconds. */
  after: number
  change?: (scene: Scene) => Scene
  /** Where a finger taps: a `data-tap` in lists-tab.tsx. */
  tap?: string
}

/** The things of each list, in the order of `Scene.lists`. */
export const THINGS_OF = [
  ["Milk", "Dish soap", "Eggs", "Coffee"],
  ["Tent", "Sunscreen", "Speaker"],
  ["Cake", "Balloons", "Present"],
]
const NEW = ["Milk", "Dish soap"]
const THERE = ["Eggs", "Coffee"]

const count = (scene: Scene): Scene => ({
  ...scene,
  lists: scene.lists.map((list, index) =>
    index === scene.at ? { ...list, count: scene.items.length } : list,
  ),
})
const item = (name: string, change: Partial<ListItem>) => (scene: Scene) => ({
  ...scene,
  items: scene.items.map((one) => (one.name === name ? { ...one, ...change } : one)),
})
const thing = (scene: Scene, name: string, change: Partial<Thing>) => ({
  ...scene,
  things: scene.things.map((one) => (one.name === name ? { ...one, ...change } : one)),
})
/** At the end of the list, where the app puts what was added last. */
const put = (name: string, is: Presence) => (scene: Scene) =>
  thing(count({ ...scene, typed: "", items: [...scene.items, { name, added: true }] }), name, {
    is,
  })

const type = (name: string): Step[] => [
  ...[...name].map((_, index) => ({
    after: index ? 95 : 450,
    change: (scene: Scene) => ({ ...scene, typed: name.slice(0, index + 1) }),
  })),
  { after: 380, tap: "add" },
  { after: 240, change: put(name, "wanted") },
  { after: 560 },
]
const claim = (name: string): Step[] => [
  { after: 520, tap: `claim ${name}` },
  {
    after: 240,
    change: (scene) => thing(item(name, { by: "Sam" })(scene), name, { by: "Sam" }),
  },
]
const buy = (name: string): Step[] => [
  { after: 620, tap: `buy ${name}` },
  { after: 220, change: item(name, { ticked: true }) },
  {
    after: 380,
    change: (scene) => thing(item(name, { leaving: true })(scene), name, { is: "there" }),
  },
  {
    after: 340,
    change: (scene) =>
      count({
        ...scene,
        undo: name,
        bought: [name, ...scene.bought],
        items: scene.items.filter((one) => one.name !== name),
      }),
  },
]
const makeList = (at: number, name: string): Step[] => [
  {
    after: 260,
    change: (scene) => ({
      ...scene,
      lists: [...scene.lists, { name, count: 0 }],
      at,
      undo: null,
      bought: [],
      items: [],
      things: THINGS_OF[at].map((one) => ({ name: one, is: "missing" })),
    }),
  },
  ...THINGS_OF[at].map((one, index) => ({ after: index ? 430 : 650, change: put(one, "there") })),
]

const PARTS: Step[][] = [
  [{ after: 700 }, ...NEW.flatMap(type), { after: 1700 }],
  [{ after: 800 }, ...NEW.flatMap(claim), { after: 1100 }, ...NEW.flatMap(buy), { after: 2000 }],
  [
    { after: 900, tap: "new list" },
    ...makeList(1, "Weekend away"),
    {
      after: 800,
      change: (scene) => thing(item("Speaker", { by: "Sam" })(scene), "Speaker", { by: "Sam" }),
    },
    { after: 1700, tap: "new list" },
    ...makeList(2, "Party"),
    { after: 2400 },
  ],
]

export const lengthOf = (part: number) => PARTS[part].reduce((sum, step) => sum + step.after, 0)

/** For readers who asked for less motion. The last point stops at its first list. */
export const endOf = (part: number) =>
  part === 2
    ? PARTS[2].findLastIndex((step) => step.tap === "new list")
    : PARTS[part].findLastIndex((step) => step.change) + 1

const START: Scene[] = [0, 1, 2].map((part) => {
  const names = part === 1 ? [...THERE, ...NEW] : THERE
  return {
    who: part === 1 ? "Sam" : "Maya",
    lists: [{ name: "Shopping", count: names.length }],
    at: 0,
    typed: "",
    undo: null,
    bought: part === 2 ? NEW.toReversed() : [],
    items: names.map((name) => ({ name })),
    things: THINGS_OF[0].map((name) => ({
      name,
      is: THERE.includes(name) ? "wanted" : (["missing", "wanted", "there"] as const)[part],
    })),
  }
})

/** The scene of a part after so many of its steps, and the last tap in it. */
export function sceneAt(part: number, steps: number) {
  const done = PARTS[part].slice(0, steps)
  const tapped = done.findLastIndex((step) => step.tap)
  return {
    scene: done.reduce((scene, { change }) => change?.(scene) ?? scene, START[part]),
    tap: tapped < 0 ? null : { step: tapped, on: done[tapped].tap! },
  }
}

/** How many steps are done after so many milliseconds. */
export function stepsBy(part: number, time: number) {
  let sum = 0
  const next = PARTS[part].findIndex((step) => (sum += step.after) > time)
  return next < 0 ? PARTS[part].length : next
}
