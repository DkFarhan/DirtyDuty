import { afterEach, describe, expect, it, vi } from "vitest"
import type { AssignmentDTO } from "@/lib/household/chores"
import type { RequestItemView } from "@/lib/household/requests"
import { assignmentDate, assignmentTime } from "../chore-card"
import { formatUpcomingDateLabel } from "../week-summary"
import {
  houseToday,
  housemateSheetView,
  jobsSummary,
  upcomingOwner,
  yoursToday,
  type HomeTodayInput,
} from "./home-today"

const ME = { userId: "me", displayName: "Alex" }
const SAM = { userId: "sam", displayName: "Sam Lee" }
const KAZI = { userId: "kazi", displayName: "Kazi" }
const NOW = new Date("2026-12-04T19:00:00Z").getTime()

function a(id: string, overrides: Partial<AssignmentDTO> = {}): AssignmentDTO {
  return {
    id,
    householdId: "h",
    choreId: `c-${id}`,
    categoryName: "Kitchen",
    categoryIcon: null,
    title: id,
    scheduledFor: "2026-12-04",
    dueAt: "2026-12-04T23:00:00Z",
    status: "PENDING",
    priority: "NORMAL",
    difficulty: 1,
    estimatedMinutes: null,
    assignees: [ME],
    canComplete: true,
    completedAt: null,
    completedByDisplayName: null,
    overdue: false,
    kind: "CALENDAR",
    ...overrides,
  }
}

const request: RequestItemView = {
  id: "q1",
  type: "HANDOFF",
  name: "Sam Lee",
  initial: "S",
  title: "Water plants",
  sentence: " asks if you can take Water plants",
  detail: "Today by 5:00 PM",
  acceptLabel: "Take it",
}

function input(overrides: Partial<HomeTodayInput> = {}): HomeTodayInput {
  return {
    today: [],
    overdue: [],
    jobs: [],
    jobsDoneToday: [],
    requests: [],
    viewerId: ME.userId,
    viewerName: ME.displayName,
    timeZone: "UTC",
    livingAlone: false,
    now: NOW,
    thanksDetail: (assignment) => assignment.title,
    ...overrides,
  }
}

describe("Yours today", () => {
  it("puts waiting-on-you first, then overdue, then by due time, then done", () => {
    const late = a("late", {
      scheduledFor: "2026-12-03",
      dueAt: "2026-12-03T18:00:00Z",
      overdue: true,
    })
    const evening = a("evening", { dueAt: "2026-12-04T23:00:00Z" })
    const noon = a("noon", { dueAt: "2026-12-04T20:00:00Z" })
    const noTime = a("no-time", { dueAt: null })
    const done = a("done", {
      status: "COMPLETED",
      completedAt: "2026-12-04T14:00:00Z",
      completedByDisplayName: "Alex",
      actions: { canUndo: true } as AssignmentDTO["actions"],
    })
    const reminded = a("reminded", {
      dueAt: "2026-12-04T23:30:00Z",
      flag: { at: "2026-12-04T18:30:00Z", byUserId: "sam", byDisplayName: "Sam Lee" },
    })
    const myJob = a("job", { kind: "AS_NEEDED", dueAt: "2026-12-04T23:59:00Z", turn: ME })
    const theirJob = a("their-job", { kind: "AS_NEEDED", dueAt: null, turn: SAM, assignees: [SAM] })
    const housemate = a("housemate", { assignees: [SAM] })

    const yours = yoursToday(
      input({
        today: [done, evening, noTime, noon, reminded, housemate],
        overdue: [late],
        jobs: [myJob, theirJob],
        requests: [request],
      }),
    )

    expect(yours.items.map((item) => item.id)).toEqual([
      "reminded",
      "q1",
      "late",
      "noon",
      "evening",
      "job",
      "no-time",
      "done",
    ])
    expect(yours.label).toBe("7 LEFT")
    expect(yours.items[0]).toMatchObject({
      tone: "asked",
      statusText: "Sam reminded you 30 min ago",
    })
    expect(yours.items[1]).toMatchObject({ tone: "asked", statusText: "Sam asked you to take it" })
    expect(yours.items[2]).toMatchObject({ tone: "overdue" })
    expect(yours.items[7]).toMatchObject({ done: true, canUndo: true, doneLabel: "Done 2:00 PM" })
  })

  it("says ALL DONE when only done lines are left, and 0 LEFT when there is nothing", () => {
    const done = a("done", { status: "COMPLETED", completedAt: "2026-12-04T18:59:30Z" })
    expect(yoursToday(input({ today: [done] }))).toMatchObject({ label: "ALL DONE", allDone: true })
    expect(yoursToday(input({ today: [done] })).items[0]).toMatchObject({
      doneLabel: "Done just now",
    })
    expect(yoursToday(input())).toMatchObject({ label: "0 LEFT", allDone: false, items: [] })
  })

  it("keeps a housemate's chore the viewer took over as their done line, with Undo", () => {
    const takenOver = a("taken", {
      assignees: [SAM],
      status: "COMPLETED",
      completedAt: "2026-12-04T15:00:00Z",
      completedByDisplayName: "Alex",
      actions: { canUndo: true } as AssignmentDTO["actions"],
    })
    expect(yoursToday(input({ today: [takenOver] })).items).toMatchObject([
      { id: "taken", done: true, canUndo: true },
    ])
    expect(houseToday(input({ today: [takenOver] }))?.rows).toEqual([])
  })

  it("keeps the done line of a job the viewer finished today", () => {
    const job = a("job", {
      kind: "AS_NEEDED",
      status: "COMPLETED",
      completedAt: "2026-12-04T15:00:00Z",
      actions: { canUndo: true } as AssignmentDTO["actions"],
    })
    expect(yoursToday(input({ jobsDoneToday: [job] })).items).toMatchObject([
      { id: "job", surface: "job", done: true, canUndo: true },
    ])
  })
})

describe("The house today", () => {
  it("lists everyone else's chores today: overdue, then by time, then done", () => {
    const later = a("later", { assignees: [SAM], dueAt: "2026-12-04T23:00:00Z" })
    const overdue = a("overdue", {
      assignees: [KAZI],
      dueAt: "2026-12-04T17:00:00Z",
      overdue: true,
      flag: { at: "2026-12-04T18:00:00Z", byUserId: "me", byDisplayName: "Alex" },
    })
    const done = a("done", {
      assignees: [SAM],
      status: "COMPLETED",
      completedAt: "2026-12-04T16:20:00Z",
      completedByDisplayName: "Sam Lee",
    })
    const mine = a("mine")
    const house = houseToday(input({ today: [done, later, mine, overdue] }))!

    expect(house.label).toBe("1 OF 3 DONE")
    expect(house.rows.map((row) => row.id)).toEqual(["overdue", "later", "done"])
    expect(house.rows[0]).toMatchObject({
      state: "overdue",
      meta: "Overdue 2h",
      whoLine: "Kazi · reminded 1h",
      people: { faces: [{ userId: "kazi", initial: "K" }], more: 0 },
    })
    const pair = houseToday(
      input({ today: [a("pair", { assignees: [SAM, KAZI], dueAt: "2026-12-04T23:00:00Z" })] }),
    )!
    expect(pair.rows[0]).toMatchObject({
      whoLine: "Sam, Kazi",
      people: { faces: [{ userId: "sam" }, { userId: "kazi" }], more: 0 },
    })
    expect(house.rows[2]).toMatchObject({
      state: "done",
      whoLine: expect.stringMatching(/^Sam · done /),
    })
  })

  it("says how many are overdue when it only lists earlier days' overdue chores", () => {
    const earlier = (id: string) =>
      a(id, {
        assignees: [SAM],
        scheduledFor: "2026-12-02",
        dueAt: "2026-12-02T23:00:00Z",
        overdue: true,
      })
    const onlyEarlier = houseToday(input({ houseOverdue: [earlier("one"), earlier("two")] }))!
    expect(onlyEarlier.label).toBe("2 OVERDUE")
    const mixed = houseToday(
      input({ houseOverdue: [earlier("one")], today: [a("today", { assignees: [SAM] })] }),
    )!
    expect(mixed.label).toBe("0 OF 2 DONE")
  })

  it("is hidden for someone living alone, and Up next drops the names", () => {
    expect(
      houseToday(input({ livingAlone: true, today: [a("x", { assignees: [SAM] })] })),
    ).toBeNull()
    expect(upcomingOwner(a("x"), ME.userId, true)).toBeNull()
    expect(upcomingOwner(a("x"), ME.userId, false)).toEqual({ label: "You", mine: true })
    expect(upcomingOwner(a("x", { assignees: [SAM] }), ME.userId, false)).toEqual({
      label: "Sam",
      mine: false,
    })
  })
})

describe("The house today: overdue from earlier days", () => {
  it("shows a housemate's chore overdue since an earlier day, once, first, as Overdue <time>", () => {
    const organic = a("organic", {
      assignees: [SAM],
      scheduledFor: "2026-12-02",
      dueAt: "2026-12-02T19:00:00Z",
      overdue: true,
    })
    const tonight = a("tonight", { assignees: [KAZI], dueAt: "2026-12-04T21:00:00Z" })
    const house = houseToday(input({ today: [tonight], houseOverdue: [organic, organic] }))!
    expect(house.rows.map((row) => [row.id, row.state, row.meta])).toEqual([
      ["organic", "overdue", "Overdue 2d"],
      ["tonight", "due", "9:00 PM"],
    ])
    expect(house.label).toBe("0 OF 2 DONE")
  })
})

describe("one time and date format on Home", () => {
  afterEach(() => vi.unstubAllGlobals())

  it("uses 12-hour times and Thu, Dec 3 dates even on a 24-hour device", () => {
    // A device whose own locale says "18:00" and "Thu 3 Dec".
    const RealFormat = Intl.DateTimeFormat
    const device = Object.create(Intl) as typeof Intl
    Object.defineProperty(device, "DateTimeFormat", {
      value: function DateTimeFormat(
        locale?: string | string[],
        options?: Intl.DateTimeFormatOptions,
      ) {
        return new RealFormat(locale ?? "en-GB", options)
      },
    })
    vi.stubGlobal("Intl", device)

    const evening = a("evening", { scheduledFor: "2026-12-03", dueAt: "2026-12-03T18:00:00Z" })
    expect(assignmentTime(evening, "UTC")).toBe("6:00 PM")
    expect(assignmentDate(evening, "UTC")).toBe("Thu, Dec 3 · 6:00 PM")
    // The household's zone, not the device's.
    expect(assignmentTime(evening, "America/New_York")).toBe("1:00 PM")
    expect(formatUpcomingDateLabel("2026-12-05", "2026-12-03")).toBe("Saturday, Dec 5")
    const sam = a("sam", { assignees: [SAM], dueAt: "2026-12-04T23:00:00Z" })
    expect(houseToday(input({ today: [sam] }))!.rows[0].meta).toBe("11:00 PM")
  })
})

describe("Household jobs", () => {
  it("summarises the jobs waiting on others in one row, and lists every open job", () => {
    const mine = a("mine", { kind: "AS_NEEDED", turn: ME, title: "Recycling", dueAt: null })
    const kazi = a("kazi", { kind: "AS_NEEDED", turn: KAZI, assignees: [KAZI], title: "Bins" })
    const summary = jobsSummary(input({ jobs: [kazi, mine] }))!
    // F55: a fresh job isn't waiting on anyone until it's asked for or past its backstop.
    expect(summary).toMatchObject({
      count: 2,
      label: "2 JOBS",
      line: "2 when needed · Bins (Kazi)",
    })
    expect(summary.rows.map((row) => [row.id, row.meta])).toEqual([
      ["kazi", "When needed"],
      ["mine", "When needed"],
    ])
    // The viewer's own turn is here too until it is part of their day; then it's in Yours today.
    expect(jobsSummary(input({ jobs: [mine] }))?.line).toBe("1 when needed · Recycling (your turn)")
    expect(jobsSummary(input({ jobs: [{ ...mine, dueAt: "2026-12-04T23:00:00Z" }] }))).toBeNull()
    const both = input({ jobs: [kazi, { ...mine, dueAt: "2026-12-04T23:00:00Z" }] })
    expect(yoursToday(both).items.map((item) => item.id)).toEqual(["mine"])
    expect(jobsSummary(both)?.rows.map((row) => row.id)).toEqual(["kazi"])

    const asked = {
      ...kazi,
      flag: { at: new Date(NOW).toISOString(), byUserId: "me", byDisplayName: "Alex" },
    }
    expect(jobsSummary(input({ jobs: [asked, mine] }))).toMatchObject({
      label: "1 WAITING",
      line: "1 waiting · Bins (Kazi)",
    })
    expect(jobsSummary(input({ jobs: [{ ...kazi, overdue: true }] }))?.label).toBe("1 WAITING")
    // A backstop that passes after load turns it waiting with no refetch (overdue still false).
    const passed = { ...kazi, overdue: false, dueAt: new Date(NOW - 60_000).toISOString() }
    const late = jobsSummary(input({ jobs: [passed] }))!
    expect(late.label).toBe("1 WAITING")
    expect(late.rows[0].meta).not.toBe("When needed")
  })
})

describe("the housemate sheet", () => {
  const flaggable = (flagAt: string | null) =>
    a("organic", {
      assignees: [SAM],
      dueAt: "2026-12-04T17:00:00Z",
      overdue: true,
      flag: flagAt ? { at: flagAt, byUserId: "me", byDisplayName: "Alex" } : null,
      actions: { canFlag: true } as AssignmentDTO["actions"],
    })
  const sheet = (assignment: AssignmentDTO) =>
    housemateSheetView(assignment, ME.userId, "UTC", NOW, (item) => item.title)

  it("gives a timed chore's time and an all-day chore's day", () => {
    const later = (dueAt: string | null, kind?: AssignmentDTO["kind"]) =>
      sheet({ ...flaggable(null), dueAt, overdue: false, kind })
    expect(later("2026-12-04T22:00:00Z").statusText).toBe("Due by 10:00 PM today")
    expect(later("2026-12-04T23:59:00Z", "AFTER_COMPLETION").statusText).toBe("Due today")
  })

  it("offers only Needs doing on an overdue chore, then Reminder sent until the 2-hour window ends", () => {
    expect(sheet(flaggable(null))).toMatchObject({
      whose: "Sam's chore",
      tone: "overdue",
      canComplete: false,
      canRemind: true,
      reminder: { state: "needs-doing" },
      footnote: "Sends Sam a reminder. One every 2 hours.",
    })
    expect(sheet(flaggable("2026-12-04T18:30:00Z"))).toMatchObject({
      reminder: { state: "reminder-sent" },
      footnote: expect.stringMatching(/^You can remind again at .*\.$/),
    })
    expect(sheet(flaggable("2026-12-04T16:30:00Z"))).toMatchObject({
      reminder: { state: "remind-again" },
      footnote: "Your last reminder was 3 hours ago.",
    })
  })

  it("says a chore that is not overdue can be reminded once it is", () => {
    const later = a("later", {
      assignees: [SAM],
      actions: { canFlag: false } as AssignmentDTO["actions"],
    })
    expect(sheet(later)).toMatchObject({
      canComplete: false,
      canRemind: false,
      reminder: null,
      footnote: "You can send a reminder if it becomes overdue.",
    })
  })

  it("names every assignee of a shared chore, and reminds them all", () => {
    const MATTHEW = { userId: "matthew", displayName: "Matthew" }
    const ABUBAKAR = { userId: "abubakar", displayName: "Abubakar Khan" }
    const shared = (assignees: AssignmentDTO["assignees"]) =>
      sheet({ ...flaggable(null), assignees: [ME, ...assignees] })
    expect(shared([MATTHEW, ABUBAKAR])).toMatchObject({
      whose: "Matthew & Abubakar's chore",
      people: { faces: [{ userId: "matthew" }, { userId: "abubakar" }], more: 0 },
      footnote: "Sends them both a reminder. One every 2 hours.",
    })
    expect(shared([MATTHEW, ABUBAKAR, SAM, KAZI])).toMatchObject({
      whose: "Shared by 4",
      people: { faces: [{ userId: "matthew" }, { userId: "abubakar" }], more: 2 },
      footnote: "Sends all 4 a reminder. One every 2 hours.",
    })
  })

  it("offers I did it and Needs doing on a household job, with its steps", () => {
    const job = a("job", {
      kind: "AS_NEEDED",
      assignees: [KAZI],
      turn: KAZI,
      dueAt: null,
      steps: { total: 6, ticked: 2, canTick: true, items: [] },
      actions: { canFlag: true } as AssignmentDTO["actions"],
    })
    expect(sheet(job)).toMatchObject({
      whose: "Kazi's turn",
      canComplete: true,
      canRemind: true,
      stepsLabel: "2 of 6 steps",
      footnote: "Sends Kazi a reminder. One every 2 hours.",
    })
  })
})

describe("a job whose deadline came from Needs doing (F53)", () => {
  // Asked for 30 minutes ago, so its deadline is still ahead.
  const flagAt = "2026-12-04T18:30:00Z"
  const flagDue = "2026-12-05T06:30:00Z"
  const afterwards = Date.parse("2026-12-05T08:45:00Z")
  function flagged(byUser: { userId: string; displayName: string }, deadlineFromFlag: boolean) {
    return a("bins", {
      kind: "AS_NEEDED",
      title: "Bins",
      assignees: [ME],
      turn: ME,
      dueAt: deadlineFromFlag ? flagDue : "2026-12-04T17:00:00Z",
      overdue: !deadlineFromFlag,
      deadlineFromFlag,
      flag: { at: flagAt, byUserId: byUser.userId, byDisplayName: byUser.displayName },
    })
  }

  it("shows the viewer's own card as amber Needs doing, sorted where Overdue was", () => {
    const job = flagged(ME, true)
    const late = a("late", {
      scheduledFor: "2026-12-03",
      dueAt: "2026-12-03T18:00:00Z",
      overdue: true,
    })
    const later = a("later", { dueAt: "2026-12-04T23:00:00Z" })
    const items = yoursToday(input({ overdue: [late], today: [later], jobs: [job] })).items
    const card = items.find((item) => item.id === "bins")
    expect(card).toMatchObject({
      tone: "needs",
      statusText: "Needs doing by 6:30 AM tomorrow",
      detail: "You asked 30 min ago",
    })
    expect(card?.kind === "chore" && card.statusText).not.toContain("Overdue")
    // Same rank as overdue: by due time among the overdue ones, before today's.
    expect(items.map((item) => item.id)).toEqual(["late", "bins", "later"])
  })

  it("says who asked in place of the last completion, and brings that back once it's late", () => {
    const job: AssignmentDTO = {
      ...flagged(KAZI, true),
      lastDone: { at: "2026-12-02T19:00:00Z", byUserId: "sam", byDisplayName: "Sam Lee" },
    }
    const card = (assignment: AssignmentDTO, now = NOW) =>
      yoursToday(input({ jobs: [assignment], now })).items[0]
    expect(card(job)).toMatchObject({ detail: "Kazi asked 30 min ago", lastDoneThanks: null })
    expect(card({ ...job, awayFrom: { userId: "leo", displayName: "Leo Roy" } })).toMatchObject({
      detail: "Covering for Leo · Kazi asked 30 min ago",
    })
    expect(card(job, afterwards)).toMatchObject({
      tone: "overdue",
      detail: "Last done 3 days ago by Sam",
    })
    expect(card({ ...job, flag: null, deadlineFromFlag: false })).toBeUndefined()
  })

  it("says Needs doing when a housemate asked, keeping asked first on Home and the sheet", () => {
    const job = flagged(KAZI, true)
    const late = a("late", {
      scheduledFor: "2026-12-03",
      dueAt: "2026-12-03T18:00:00Z",
      overdue: true,
    })
    const items = yoursToday(input({ overdue: [late], jobs: [job] })).items
    expect(items[0]).toMatchObject({
      id: "bins",
      tone: "asked",
      statusText: "Needs doing by 6:30 AM tomorrow",
      detail: "Kazi asked 30 min ago",
    })
    expect(items.map((item) => item.id)).toEqual(["bins", "late"])
    // The housemate sheet says the same of a job a housemate flagged.
    const theirs = { ...job, assignees: [SAM], turn: SAM }
    expect(housemateSheetView(theirs, ME.userId, "UTC", NOW, (item) => item.title)).toMatchObject({
      tone: "needs",
      statusText: "Needs doing by 6:30 AM tomorrow",
      asked: "Kazi asked 30 min ago",
    })
  })

  it("is Overdue when it was already late as someone asked, on Home and in the sheet", () => {
    const job = flagged(KAZI, false)
    const card = yoursToday(input({ jobs: [job] })).items[0]
    expect(card).toMatchObject({ tone: "overdue" })
    expect(card.kind === "chore" && card.statusText).toMatch(/^Overdue · was due/)
    const sheet = housemateSheetView(job, SAM.userId, "UTC", NOW, (item) => item.title)
    expect(sheet.tone).toBe("overdue")
    expect(sheet.statusText).toMatch(/^Overdue · was due/)
    // And in the opened "Household jobs", whether or not anyone asked.
    const theirs = { ...job, assignees: [SAM], turn: SAM }
    for (const flag of [job.flag, null]) {
      expect(jobsSummary(input({ jobs: [{ ...theirs, flag }] }))?.rows[0]).toMatchObject({
        state: "overdue",
        meta: "Overdue 2h",
      })
    }
  })

  it("is Overdue everywhere once that deadline has passed, whoever asked", () => {
    for (const by of [ME, KAZI]) {
      const late = { now: afterwards, jobs: [flagged(by, true)] }
      const card = yoursToday(input(late)).items[0]
      expect(card).toMatchObject({ tone: "overdue" })
      expect(card.kind === "chore" && card.statusText).toMatch(/^Overdue · was due/)
      const theirs = { ...late.jobs[0], assignees: [SAM], turn: SAM }
      expect(jobsSummary(input({ ...late, jobs: [theirs] }))?.rows[0]).toMatchObject({
        state: "overdue",
        meta: "Overdue 2h",
      })
      const sheet = housemateSheetView(theirs, ME.userId, "UTC", afterwards, (item) => item.title)
      expect(sheet.tone).toBe("overdue")
      expect(sheet.statusText).toMatch(/^Overdue · was due/)
    }
  })

  it("keeps Overdue when the planned deadline was earlier than the flag", () => {
    const card = yoursToday(input({ jobs: [flagged(ME, false)] })).items[0]
    expect(card).toMatchObject({ tone: "overdue" })
    expect(card.kind === "chore" && card.statusText).toMatch(/^Overdue · was due/)
  })

  it("marks the Household jobs row as needs, not overdue", () => {
    const theirs = (fromFlag: boolean) => ({
      ...flagged(SAM, fromFlag),
      assignees: [KAZI],
      turn: KAZI,
    })
    expect(jobsSummary(input({ jobs: [theirs(true)] }))?.rows[0].state).toBe("needs")
    expect(jobsSummary(input({ jobs: [theirs(false)] }))?.rows[0].state).toBe("overdue")
  })

  it("titles the housemate sheet Needs doing in amber, else Overdue", () => {
    const theirs = (fromFlag: boolean) => ({
      ...flagged(SAM, fromFlag),
      assignees: [KAZI],
      turn: KAZI,
    })
    const sheet = (fromFlag: boolean) =>
      housemateSheetView(theirs(fromFlag), ME.userId, "UTC", NOW, (item) => item.title)
    expect(sheet(true)).toMatchObject({
      tone: "needs",
      statusText: "Needs doing by 6:30 AM tomorrow",
      asked: "Sam asked 30 min ago",
      lastDone: null,
    })
    expect(sheet(false).asked).toBeNull()
    expect(sheet(false).tone).toBe("overdue")
    expect(sheet(false).statusText).toMatch(/^Overdue · was due/)
  })
})
