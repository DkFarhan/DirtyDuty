import { readFileSync } from "node:fs"
import { describe, expect, it } from "vitest"
import type { ActivityChange, ActivityEvent, ActivityPerson } from "./api"
import { detailsOf } from "./details"
import {
  ACTIVITY_TYPES,
  eventWording,
  joinNames,
  rowWording,
  sentenceText,
  type ActivityType,
  type Scope,
} from "./wording"

const ZONE = "America/Halifax"
const farhan = { userId: "f", name: "Farhan", key: "f" }
const salman = { userId: "s", name: "Salman", key: "s" }
const nadia = { userId: "n", name: "Nadia", key: "n" }

function event(type: string, extra: Partial<ActivityEvent> = {}): ActivityEvent {
  return {
    id: "e",
    type,
    category: "DONE",
    occurredAt: "2026-12-24T18:14:00Z",
    actor: farhan,
    choreId: null,
    title: null,
    subject: null,
    day: null,
    dueAt: null,
    assignees: [],
    creditedTo: [],
    coveredFor: null,
    turns: null,
    lastDay: null,
    reason: null,
    cause: null,
    requestType: null,
    requestedBy: null,
    asked: null,
    swapTitle: null,
    swapDay: null,
    listTitle: null,
    postType: null,
    allFuture: false,
    awayNotice: false,
    backfilled: false,
    changes: [],
    ...extra,
  }
}

const change = (field: string, from: string | null, to: string | null): ActivityChange => ({
  field,
  from,
  to,
  people: false,
  fromPeople: [],
  toPeople: [],
  hidden: false,
})
const people = (from: ActivityPerson[], to: ActivityPerson[], field = "people") => ({
  ...change(field, null, null),
  people: true,
  fromPeople: from,
  toPeople: to,
})
const hidden = (field: string) => ({ ...change(field, null, null), hidden: true })

/** "Farhan moved Bins | Fri, Dec 25 → Sun, Dec 27". */
function line(one: ActivityEvent, scope: Scope = "household") {
  const { sentence, detail, change } = eventWording(one, ZONE, scope)
  const under = change ? `${change.from} → ${change.to}` : detail
  return sentenceText(sentence) + (under ? ` | ${under}` : "")
}

const auto = { actor: null }
const awayCause = (type: string, awayUntil: string | null = null) => ({
  cause: { type, person: salman, awayUntil },
})
const bins = { title: "Bins", choreId: "c" }
const milk = { title: "Milk", listTitle: "Shopping list" }

/** Every type the server records, as the design words it. A new one has to be added here. */
const LINES: Record<ActivityType, [Partial<ActivityEvent>, string][]> = {
  CHORE_COMPLETED: [
    [{ ...bins, dueAt: "2026-12-24T19:00:00Z" }, "Farhan completed Bins | On time"],
    [{ ...bins, dueAt: "2026-12-24T18:13:40Z" }, "Farhan completed Bins | 1 minute late"],
    [{ ...bins, dueAt: "2026-12-24T16:00:00Z" }, "Farhan completed Bins | 2 hours late"],
    [
      { ...bins, dueAt: "2026-12-23T18:00:00Z", assignees: [salman] },
      "Farhan completed Bins for Salman | 1 day after it was due",
    ],
    [
      { ...bins, creditedTo: [farhan, nadia], assignees: [farhan, nadia] },
      "Farhan and Nadia completed Bins",
    ],
    [{ ...bins, dueAt: "2026-12-23T18:00:00Z", backfilled: true }, "Farhan completed Bins"],
  ],
  CHORE_UNDONE: [[bins, "Farhan undid Bins | Done → Not done"]],
  TURN_MOVED: [
    [
      { ...bins, changes: [change("day", "2026-12-25", "2026-12-27")] },
      "Farhan moved Bins | Fri, Dec 25 → Sun, Dec 27",
    ],
    [
      { ...bins, changes: [change("dueAt", "2026-12-25T22:00:00Z", "2026-12-26T00:00:00Z")] },
      "Farhan moved Bins | 6:00 PM → 8:00 PM",
    ],
    [
      { ...bins, ...auto, reason: "AWAY", ...awayCause("AWAY_SET") },
      "DirtyDuty moved Bins | Automatic, because Salman is away",
    ],
  ],
  TURN_SKIPPED: [
    [{ ...bins, day: "2026-12-15" }, "Farhan skipped Bins | For Tue, Dec 15"],
    [
      { ...bins, ...auto, reason: "AWAY", ...awayCause("AWAY_SET") },
      "DirtyDuty paused Bins | While Salman is away",
    ],
    [
      { ...bins, ...auto, reason: "AWAY", turns: 3 },
      "DirtyDuty paused 3 turns of Bins | While someone is away",
    ],
    [
      { ...bins, ...auto, turns: 2, reason: "CLOSED_AT_EXIT", ...awayCause("MEMBER_LEFT") },
      "DirtyDuty closed 2 turns of Bins | Not done, because Salman left",
    ],
    [
      { ...bins, ...auto, reason: "MEMBER_LEFT", ...awayCause("MEMBER_LEFT") },
      "DirtyDuty paused Bins | Salman left",
    ],
  ],
  TURN_UNSKIPPED: [
    [{ ...bins, day: "2026-12-15" }, "Farhan brought back Bins | For Tue, Dec 15"],
    [
      { ...bins, ...auto, reason: "AWAY", ...awayCause("AWAY_ENDED") },
      "DirtyDuty brought back Bins | Salman is back",
    ],
  ],
  CHORE_NEEDS_DOING: [[bins, "Farhan said Bins needs doing"]],
  AWAY_SET: [
    [
      {
        subject: farhan,
        changes: [change("startsOn", null, "2026-12-24"), change("endsOn", null, "2026-12-28")],
      },
      "Farhan turned on away mode | Dec 24 to Dec 28",
    ],
    [
      { subject: salman, changes: [change("startsOn", null, "2026-12-24")] },
      "Farhan turned on away mode for Salman | From Dec 24",
    ],
  ],
  AWAY_CHANGED: [
    [
      {
        subject: farhan,
        changes: [
          change("endsOn", "2026-12-28", "2027-03-24"),
          change("untilBack", "false", "true"),
        ],
      },
      "Farhan changed the away dates | Until Dec 28 → Until they’re back",
    ],
    [
      { subject: farhan, changes: [change("endsOn", "2026-12-28", "2026-12-30")] },
      "Farhan changed the away dates | Until Dec 28 → Until Dec 30",
    ],
    [
      { subject: farhan, changes: [change("endsOn", "2027-03-20", "2026-12-30")] },
      "Farhan changed the away dates | Until Mar 20 → Until Dec 30",
    ],
    // "Until I'm back" stayed on: endsOn is only the longest it can last.
    [
      {
        subject: farhan,
        changes: [
          change("startsOn", "2026-12-24", "2026-12-26"),
          change("endsOn", "2027-03-20", "2027-03-24"),
        ],
      },
      "Farhan changed the away dates | From Dec 24 → From Dec 26",
    ],
    [
      { subject: farhan, changes: [change("endsOn", "2027-03-20", "2027-03-24")] },
      "Farhan changed the away dates",
    ],
    // Newer entries say whether it's on, so nothing is guessed from how far ahead the day is.
    [
      {
        subject: farhan,
        untilBack: false,
        changes: [change("endsOn", "2027-03-20", "2027-03-24")],
      },
      "Farhan changed the away dates | Until Mar 20 → Until Mar 24",
    ],
    [
      {
        subject: farhan,
        untilBack: true,
        changes: [change("endsOn", "2026-12-28", "2026-12-30")],
      },
      "Farhan changed the away dates",
    ],
  ],
  AWAY_ENDED: [
    [{ subject: farhan }, "Farhan ended away mode early"],
    [{ ...auto, subject: salman }, "Salman’s away mode ended"],
  ],
  AWAY_CANCELLED: [
    [
      {
        subject: farhan,
        changes: [change("startsOn", "2026-12-24", null), change("endsOn", "2026-12-28", null)],
      },
      "Farhan cancelled away mode | Dec 24 to Dec 28",
    ],
  ],
  TURN_REASSIGNED: [
    [{ ...bins, changes: [people([salman], [nadia])] }, "Farhan reassigned Bins | Salman → Nadia"],
    [
      {
        ...bins,
        ...auto,
        turns: 12,
        reason: "AWAY",
        ...awayCause("AWAY_SET"),
        changes: [people([salman], [nadia])],
      },
      "DirtyDuty gave 12 turns of Bins to Nadia | Automatic, because Salman is away",
    ],
    [
      { ...bins, ...auto, reason: "MEMBER_JOINED", changes: [people([salman], [nadia])] },
      "DirtyDuty gave Bins to Nadia | Automatic, because someone joined",
    ],
    [
      {
        ...bins,
        ...auto,
        reason: "MEMBER_LEFT",
        ...awayCause("MEMBER_LEFT"),
        changes: [people([salman], [])],
      },
      "DirtyDuty released Bins | Automatic, because Salman left",
    ],
  ],
  REQUEST_SENT: [
    [
      { ...bins, asked: nadia, day: "2026-12-25" },
      "Farhan asked Nadia to take Bins | For Fri, Dec 25",
    ],
    [bins, "Farhan asked everyone to take Bins"],
    [
      { ...bins, requestType: "SWAP", asked: nadia, swapTitle: "Mop floors" },
      "Farhan asked Nadia to swap Bins for Mop floors",
    ],
  ],
  REQUEST_ACCEPTED: [
    [{ ...bins, changes: [people([nadia], [farhan])] }, "Farhan accepted Bins | Nadia → Farhan"],
  ],
  REQUEST_DECLINED: [[{ ...bins, requestedBy: nadia }, "Farhan declined Bins | Stays with Nadia"]],
  REQUEST_CANCELLED: [
    [bins, "Farhan cancelled the request for Bins"],
    [
      { ...bins, ...auto, requestedBy: nadia, ...awayCause("MEMBER_LEFT") },
      "DirtyDuty cancelled Nadia’s request for Bins | Automatic, because Salman left",
    ],
  ],
  REQUEST_CLOSED: [
    [
      { ...bins, ...auto, requestedBy: nadia, reason: "EXPIRED" },
      "DirtyDuty closed Nadia’s request for Bins | Nobody took it in time",
    ],
    [
      { ...bins, ...auto, requestedBy: nadia, reason: "TURN_CHANGED" },
      "DirtyDuty closed Nadia’s request for Bins | The chore changed",
    ],
  ],
  CHORE_CREATED: [
    [
      {
        ...bins,
        changes: [
          change("kind", null, "AFTER_COMPLETION"),
          change("interval", null, "2 WEEK"),
          change("startsOn", null, "2026-12-26"),
        ],
      },
      "Farhan created Bins | Every 2 weeks after it's done, starting Dec 26",
    ],
    [bins, "Farhan created Bins"],
  ],
  CHORE_EDITED: [
    [
      { ...bins, title: "Take out trash", changes: [change("title", "Bins", "Take out trash")] },
      "Farhan renamed Bins | Bins → Take out trash",
    ],
    [
      { ...bins, changes: [change("dueTime", "18:00", null)] },
      "Farhan edited Bins | 6:00 PM → Any time",
    ],
    [
      {
        ...bins,
        changes: [change("kind", "AS_NEEDED", "CALENDAR"), change("repeat", null, "FREQ=DAILY")],
      },
      "Farhan edited Bins | When needed → Daily",
    ],
    [
      { ...bins, changes: [change("strategy", "FIXED", "ROUND_ROBIN")] },
      "Farhan edited Bins | Specific people → Take turns",
    ],
    [{ ...bins, changes: [hidden("notes")] }, "Farhan edited Bins | Notes changed"],
    [
      { ...bins, changes: [hidden("notes"), change("priority", "LOW", "HIGH")] },
      "Farhan edited Bins | 2 changes",
    ],
    [
      { ...bins, changes: [change("somethingNew", "A_CODE", "B_CODE")] },
      "Farhan edited Bins | Something else changed",
    ],
  ],
  CHORE_PAUSED: [
    [bins, "Farhan paused Bins"],
    [{ ...bins, ...auto }, "DirtyDuty paused Bins | Nobody is left to do it"],
  ],
  CHORE_ACTIVATED: [[bins, "Farhan turned Bins back on"]],
  CHORE_ARCHIVED: [[bins, "Farhan archived Bins"]],
  CATEGORY_CREATED: [[{ title: "Garden" }, "Farhan created the category Garden"]],
  CATEGORY_EDITED: [
    [
      { title: "Yard", changes: [change("title", "Garden", "Yard")] },
      "Farhan renamed a category | Garden → Yard",
    ],
    [
      { title: "Yard", changes: [change("icon", "leaf", "tree")] },
      "Farhan edited the category Yard | Icon changed",
    ],
  ],
  CATEGORY_DELETED: [[{ title: "Garden" }, "Farhan deleted the category Garden"]],
  POST_CREATED: [
    [{ title: "Dinner", postType: "EVENT" }, "Farhan posted Dinner | Event"],
    [{ awayNotice: true }, "Farhan posted an away heads-up"],
  ],
  POST_EDITED: [
    [
      { title: "Dinner", changes: [change("day", "2026-12-25", "2026-12-26")] },
      "Farhan edited Dinner | Fri, Dec 25 → Sat, Dec 26",
    ],
    [
      { title: "Dinner", changes: [change("repeat", null, "FREQ=WEEKLY;BYDAY=FR")] },
      "Farhan edited Dinner | Doesn’t repeat → Every week",
    ],
    [
      { title: "Dinner", allFuture: true, changes: [change("repeat", "FREQ=DAILY", null)] },
      "Farhan stopped repeating Dinner",
    ],
    [{ awayNotice: true, changes: [hidden("title")] }, "Farhan edited the away heads-up"],
  ],
  POST_DELETED: [
    [{ title: "Dinner" }, "Farhan deleted the post Dinner"],
    [{ title: "Dinner", allFuture: true }, "Farhan deleted the post Dinner | This and later dates"],
  ],
  POST_HANDLED: [[{ title: "Leaky tap" }, "Farhan is handling Leaky tap"]],
  POST_RELEASED: [
    [{ title: "Leaky tap" }, "Farhan stopped handling Leaky tap"],
    [
      {
        title: "Leaky tap",
        ...auto,
        reason: "MEMBER_LEFT",
        changes: [people([salman], [], "handler")],
      },
      "DirtyDuty released Leaky tap | Automatic, because Salman left",
    ],
  ],
  POST_FIXED: [[{ title: "Leaky tap" }, "Farhan fixed Leaky tap"]],
  LIST_CREATED: [[{ title: "Shopping" }, "Farhan created the list Shopping"]],
  LIST_RENAMED: [
    [
      { title: "Groceries", changes: [change("title", "Shopping", "Groceries")] },
      "Farhan renamed a list | Shopping → Groceries",
    ],
  ],
  LIST_ARCHIVED: [[{ title: "Shopping" }, "Farhan removed the list Shopping"]],
  ITEM_ADDED: [[milk, "Farhan added Milk | Shopping list"]],
  ITEM_EDITED: [
    [
      { ...milk, changes: [change("title", "Milk", "Oat milk")] },
      "Farhan changed an item | Milk → Oat milk",
    ],
    [{ ...milk, changes: [hidden("notes")] }, "Farhan changed Milk | Note changed"],
  ],
  ITEM_REMOVED: [[milk, "Farhan removed Milk | Shopping list"]],
  ITEM_CLAIMED: [[milk, "Farhan will get Milk | Shopping list"]],
  ITEM_RELEASED: [
    [milk, "Farhan won’t get Milk after all | Shopping list"],
    [
      { ...milk, ...auto, ...awayCause("MEMBER_REMOVED") },
      "DirtyDuty released Milk | Automatic, because Salman was removed",
    ],
  ],
  ITEM_BOUGHT: [[milk, "Farhan bought Milk | Shopping list"]],
  ITEM_UNBOUGHT: [[milk, "Farhan put Milk back on the list | Bought → To buy"]],
  ITEM_NEEDED_TODAY: [
    [
      { ...milk, changes: [change("neededToday", "false", "true")] },
      "Farhan needs Milk today | Shopping list",
    ],
    [
      { ...milk, changes: [change("neededToday", "true", "false")] },
      "Farhan no longer needs Milk today | Shopping list",
    ],
  ],
  HOUSEHOLD_CREATED: [[{}, "Farhan created the household"]],
  HOUSEHOLD_SETTINGS_CHANGED: [
    [{ changes: [change("name", "1501", "Home")] }, "Farhan renamed the household | 1501 → Home"],
    [{ changes: [change("reminders", "GENTLE", "OFF")] }, "Farhan changed the reminder settings"],
    [
      { changes: [change("wallOfShame", "true", "false")] },
      "Farhan turned off the Wall of Shame | On → Off",
    ],
    [
      { changes: [hidden("description")] },
      "Farhan edited the household details | A little about this home changed",
    ],
  ],
  INVITE_LINK_RESET: [[{}, "Farhan reset the invite link | The old link stopped working"]],
  MEMBER_JOINED: [[{ subject: nadia }, "Nadia joined the household | As a member"]],
  MEMBER_REJOINED: [[{ subject: nadia }, "Nadia rejoined the household | As a member"]],
  MEMBER_LEFT: [[{ subject: nadia }, "Nadia left the household"]],
  MEMBER_REMOVED: [[{ subject: nadia }, "Farhan removed Nadia"]],
  MEMBER_PROMOTED: [
    [
      { subject: salman, changes: [change("role", "MEMBER", "ADMIN")] },
      "Farhan changed Salman’s role | Member → Admin",
    ],
    [{ subject: salman }, "Farhan made Salman an admin"],
  ],
  MEMBER_DEMOTED: [[{ subject: salman }, "Farhan made Salman a member"]],
  OWNERSHIP_TRANSFERRED: [[{ subject: salman }, "Farhan made Salman the owner | Farhan → Salman"]],
}

describe("activity wording", () => {
  it("knows every type the server records", () => {
    const java = readFileSync(
      new URL(
        "../../../backend/src/main/java/com/dirtyduty/app/activity/ActivityType.java",
        import.meta.url,
      ),
      "utf8",
    )
    const recorded = [...java.matchAll(/^ {2}([A-Z_]+)\(ActivityCategory\./gm)].map(
      ([, type]) => type,
    )
    expect(recorded.length).toBeGreaterThan(0)
    expect([...ACTIVITY_TYPES].sort()).toEqual(recorded.sort())
  })

  it.each(ACTIVITY_TYPES)("words %s", (type) => {
    for (const [extra, expected] of LINES[type]) expect(line(event(type, extra))).toBe(expected)
    // With nothing but its type (a damaged row), it still reads as a sentence.
    const bare = event(type, { actor: null })
    expect(line(bare)).not.toMatch(/null|undefined/)
    expect(JSON.stringify(detailsOf({ id: "r", events: [bare, bare] }, ZONE))).not.toMatch(
      /undefined/,
    )
  })

  it("says who changed something for a type it doesn't know", () => {
    expect(line(event("CHORE_TELEPORTED"))).toBe("Farhan changed something")
    // Nor is an object's own property a type.
    expect(line(event("constructor"))).toBe("Farhan changed something")
  })

  it("calls the chore it in its own history", () => {
    const own = (type: string, extra = {}) => line(event(type, { ...bins, ...extra }), "chore")
    expect(own("CHORE_COMPLETED")).toBe("Farhan completed it")
    expect(own("CHORE_CREATED")).toBe("Farhan created this chore")
    expect(own("REQUEST_ACCEPTED", { requestedBy: nadia })).toBe("Farhan accepted it from Nadia")
  })

  it("counts a group, as chores or as turns of one", () => {
    const of = (choreIds: string[]) =>
      sentenceText(
        rowWording(
          {
            id: "r",
            events: choreIds.map((choreId) => event("TURN_REASSIGNED", { title: "Bins", choreId })),
          },
          ZONE,
          "household",
        ).sentence,
      )
    expect(of(["a", "b"])).toBe("Farhan reassigned 2 chores")
    expect(of(["a", "a", "a"])).toBe("Farhan reassigned 3 turns of Bins")
    expect(of(["a", "a", "b"])).toBe("Farhan reassigned 2 chores")
    const [three, four] = [3, 4].map((turns) =>
      event("TURN_REASSIGNED", { ...bins, actor: null, turns }),
    )
    const row = { id: "r", events: [three, four] }
    expect(sentenceText(rowWording(row, ZONE, "household").sentence)).toBe(
      "DirtyDuty reassigned 7 turns of Bins",
    )
  })

  it("tells deleted accounts apart", () => {
    const former = (key: string) => ({ userId: null, name: "Former member", key })
    const by = (assignee: string) =>
      line(
        event("CHORE_COMPLETED", {
          ...bins,
          actor: former("former-1"),
          creditedTo: [former("former-1")],
          assignees: [former(assignee)],
        }),
      )
    expect(by("former-1")).toBe("Former member completed Bins")
    expect(by("former-2")).toBe("Former member completed Bins for Former member")
  })

  it("counts the people who don't fit", () => {
    const named = (...names: string[]) =>
      joinNames(names.map((name) => ({ userId: name, name, key: name })))
    expect(named("Farhan", "Salman", "Nadia")).toBe("Farhan, Salman and Nadia")
    expect(named("Farhan", "Salman", "Nadia", "Ana")).toBe("Farhan, Salman and 2 more")
    expect(named("Muhammad Abdur-Rahman", "Alexandrina Cunningham", "Nadia")).toBe(
      "Muhammad Abdur-Rahman and 2 more",
    )
  })
})

describe("activity details", () => {
  const details = (type: string, extra: Partial<ActivityEvent>) =>
    detailsOf({ id: "r", events: [event(type, extra)] }, ZONE)

  it("lists every change of an edit in the form's words, keeping writing private", () => {
    const { changes, chore } = details("CHORE_EDITED", {
      ...bins,
      changes: [
        change("interval", "1 WEEK", "2 WEEK"),
        change("dueTime", "18:00", "20:00"),
        people([salman], [salman, nadia]),
        change("rotationWeeks", null, "2"),
        hidden("notes"),
      ],
    })
    expect(changes).toEqual([
      { label: "Repeats", from: "Every week after it's done", to: "Every 2 weeks after it's done" },
      { label: "Due time", from: "6:00 PM", to: "8:00 PM" },
      { label: "People", from: "Salman", to: "Salman, Nadia" },
      { label: "Who does it", from: "Take turns", to: "Week by week · 2 weeks" },
      { label: "Notes", from: null, to: null, text: "Changed" },
    ])
    expect(chore).toEqual({ id: "c", title: "Bins" })
  })

  it("shows a move's days with their times", () => {
    expect(
      details("TURN_MOVED", {
        ...bins,
        changes: [
          change("day", "2026-12-25", "2026-12-27"),
          change("dueAt", "2026-12-25T22:00:00Z", "2026-12-27T22:00:00Z"),
        ],
      }).moved,
    ).toEqual({
      from: { day: "Fri, Dec 25", time: "6:00 PM" },
      to: { day: "Sun, Dec 27", time: "6:00 PM" },
    })
  })

  it("says why DirtyDuty did it, and until when", () => {
    const { facts } = details("TURN_REASSIGNED", {
      ...bins,
      ...auto,
      reason: "AWAY",
      ...awayCause("AWAY_SET", "2026-12-28"),
      changes: [people([salman], [nadia])],
    })
    expect(facts).toEqual([
      { label: "When", value: "Thu, Dec 24, 2026 at 2:14 PM" },
      { label: "Done by", value: "DirtyDuty, automatically" },
      { label: "Why", value: "Salman is away until Dec 28" },
    ])
  })

  it("doesn't take the limit of “Until I’m back” for the day they return", () => {
    const { facts } = details("TURN_REASSIGNED", {
      ...bins,
      ...auto,
      reason: "AWAY",
      ...awayCause("AWAY_CHANGED", "2027-03-24"),
      changes: [people([salman], [nadia])],
    })
    expect(facts.at(-1)).toEqual({ label: "Why", value: "Salman is away" })
  })

  it("shows a far-off return day once the entry says someone chose it", () => {
    const { cause } = awayCause("AWAY_CHANGED", "2027-03-24")
    const { facts } = details("TURN_REASSIGNED", {
      ...bins,
      ...auto,
      reason: "AWAY",
      cause: { ...cause, untilBack: false },
      changes: [people([salman], [nadia])],
    })
    expect(facts.at(-1)?.value).toMatch(/^Salman is away until Mar 24/)
  })

  it("doesn't list “Until I’m back” as a change when it didn't change", () => {
    const { changes } = details("AWAY_CHANGED", {
      subject: farhan,
      untilBack: false,
      changes: [change("endsOn", "2027-03-20", "2027-03-24")],
    })
    expect(changes).toEqual([{ label: "Away dates", from: "Until Mar 20", to: "Until Mar 24" }])
  })

  it("has no deadline, and a note, for what was saved before Activity", () => {
    const { facts, note } = details("CHORE_COMPLETED", {
      ...bins,
      backfilled: true,
      dueAt: "2026-12-23T18:00:00Z",
      assignees: [farhan],
    })
    expect(facts.map(({ label }) => label)).toEqual(["When", "Done by", "Whose turn"])
    expect(note).toMatch(/^This happened before Activity started/)
  })

  it("offers no history for what isn't about a chore", () => {
    expect(details("ITEM_BOUGHT", milk).chore).toBeNull()
  })
})
