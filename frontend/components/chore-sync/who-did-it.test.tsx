// @vitest-environment jsdom

import { cleanup, fireEvent, render, screen, within } from "@testing-library/react"
import { useRef } from "react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { api } from "@/lib/auth/api"
import { choreApi, type AssignmentDTO } from "@/lib/household/chores"
import { creditedNames, undoToastMessage, whoDidItOffer } from "@/lib/household/credits"
import { shortRepeatLabel } from "@/lib/household/recurrence"
import { createMyChoresApplicationViewModel } from "./redesign/my-chores-application-adapter"
import { yoursChore } from "./redesign/home-today"
import { useChoreSteps } from "./use-chore-steps"

const ME = { userId: "user-me", displayName: "Farhan Habib" }
const BEN = { userId: "user-ben", displayName: "Ben" }
const SAM = { userId: "user-sam", displayName: "Sam" }
const KAZI = { userId: "user-kazi", displayName: "Kazi" }
const ZONE = "America/Halifax"
/** Tuesday 15 Dec 2026, 9:40 PM in Halifax. */
const NOW = new Date("2026-12-16T01:40:00Z").getTime()

function assignment(overrides: Partial<AssignmentDTO> = {}): AssignmentDTO {
  return {
    id: "a-1",
    householdId: "home-1",
    choreId: "chore-1",
    categoryName: "Kitchen",
    categoryIcon: null,
    title: "Dishes",
    scheduledFor: "2026-12-15",
    dueAt: "2026-12-16T02:00:00Z",
    status: "PENDING",
    priority: "NORMAL",
    difficulty: 2,
    estimatedMinutes: null,
    assignees: [ME, BEN],
    canComplete: true,
    completedAt: null,
    completedByDisplayName: null,
    overdue: false,
    ...overrides,
  }
}

function done(credited: { userId: string; displayName: string }[], by = credited[0]) {
  return assignment({
    status: "COMPLETED",
    canComplete: false,
    completedAt: "2026-12-16T01:40:00Z",
    completedByDisplayName: by.displayName,
    completedByUserId: by.userId,
    credited,
  })
}

// jsdom has no PointerEvent, so pointer events would lose their clientY.
if (typeof window !== "undefined" && !window.PointerEvent) {
  window.PointerEvent = MouseEvent as unknown as typeof PointerEvent
}

const complete = vi.fn()

function Harness({ initial }: { initial: AssignmentDTO }) {
  const ref = useRef(initial)
  const steps = useChoreSteps({
    householdId: "home-1",
    householdTimezone: ZONE,
    viewer: ME,
    theme: "dark",
    find: (id) => (ref.current.id === id ? ref.current : null),
    apply: (next) => {
      ref.current = next
    },
    complete,
    isCompleting: () => false,
  })
  return (
    <main>
      <article data-occurrence-card={initial.id}>
        <button onClick={() => steps.requestComplete(initial.id)} type="button">
          I did it
        </button>
      </article>
      {steps.elements}
    </main>
  )
}

const handle = () => screen.getByTestId("who-did-it-handle")
function drag(target: HTMLElement, from: number, to: number) {
  fireEvent.pointerDown(target, { clientY: from, pointerId: 1 })
  fireEvent.pointerMove(target, { clientY: to, pointerId: 1 })
  fireEvent.pointerUp(target, { clientY: to, pointerId: 1 })
}
const tapIDidIt = () => fireEvent.click(screen.getByRole("button", { name: "I did it" }))
const sheet = () => screen.getByRole("dialog", { name: "Who did it?" })

describe("Who did it? sheet", () => {
  beforeEach(() => complete.mockReset())
  afterEach(cleanup)

  it("completes at once when nobody else can be included", () => {
    // On your own; or the only other assignee is away that day.
    for (const initial of [
      assignment({ assignees: [ME] }),
      assignment({ awayAssigneeIds: [BEN.userId] }),
    ]) {
      render(<Harness initial={initial} />)
      tapIDidIt()
      expect(screen.queryByRole("dialog")).toBeNull()
      expect(complete).toHaveBeenLastCalledWith("a-1", "card")
      cleanup()
    }
  })

  it("offers two people together or just me, and says who gets a heads-up", () => {
    render(<Harness initial={assignment()} />)
    tapIDidIt()
    expect(complete).not.toHaveBeenCalled()
    expect(within(sheet()).getByText("You & Ben's chore")).toBeTruthy()
    expect(within(sheet()).getByText("Dishes · everyone you include gets the points.")).toBeTruthy()
    expect(within(sheet()).getByText("Ben gets a heads-up if you include them.")).toBeTruthy()
    expect(within(sheet()).queryByRole("button", { name: /Pick who/ })).toBeNull()

    fireEvent.click(within(sheet()).getByRole("button", { name: /We did it together/ }))
    expect(complete).toHaveBeenCalledWith("a-1", "card", [ME.userId, BEN.userId])
    expect(screen.queryByRole("dialog")).toBeNull()
  })

  it("heads the sheet with the category and the repeat (A2 item 8)", () => {
    render(
      <Harness
        initial={assignment({ kind: "CALENDAR", recurrenceRule: "FREQ=DAILY;INTERVAL=1" })}
      />,
    )
    tapIDidIt()
    expect(within(sheet()).getByText("Kitchen · every day")).toBeTruthy()
  })

  it("keeps the category alone when the chore has no repeat rule", () => {
    render(<Harness initial={assignment({ kind: "CALENDAR", recurrenceRule: "FREQ=ONCE" })} />)
    tapIDidIt()
    expect(within(sheet()).getByText("Kitchen")).toBeTruthy()
  })

  it("'Just me' credits only the viewer", () => {
    render(<Harness initial={assignment()} />)
    tapIDidIt()
    fireEvent.click(within(sheet()).getByRole("button", { name: /Just me/ }))
    expect(complete).toHaveBeenCalledWith("a-1", "card", [ME.userId])
  })

  it("offers three or more 'We all did it' and leaves out anyone away", () => {
    render(
      <Harness
        initial={assignment({ assignees: [ME, BEN, SAM, KAZI], awayAssigneeIds: [KAZI.userId] })}
      />,
    )
    tapIDidIt()
    expect(within(sheet()).getByText("Shared by 3")).toBeTruthy()
    expect(within(sheet()).getByText("Anyone you include gets a heads-up.")).toBeTruthy()
    fireEvent.click(within(sheet()).getByRole("button", { name: /We all did it/ }))
    expect(complete).toHaveBeenCalledWith("a-1", "card", [ME.userId, BEN.userId, SAM.userId])
  })

  it("Pick who: You is checked and locked, others toggle, Done counts you", () => {
    render(<Harness initial={assignment({ assignees: [ME, BEN, SAM] })} />)
    tapIDidIt()
    fireEvent.click(within(sheet()).getByRole("button", { name: /Pick who/ }))
    expect(
      within(sheet()).getByText("Pick everyone who helped. They each get the points."),
    ).toBeTruthy()
    const rows = within(sheet()).getAllByRole("checkbox")
    // Each row is a face initial, then the name; "You" first.
    expect(rows.map((row) => row.textContent)).toEqual(["FYouThat's you", "BBen", "SSam"])
    const you = rows[0]
    expect(you.getAttribute("aria-checked")).toBe("true")
    fireEvent.click(you)
    expect(you.getAttribute("aria-checked")).toBe("true")
    expect(within(sheet()).getByRole("button", { name: "Done · 1 person" })).toBeTruthy()

    fireEvent.click(rows[2])
    fireEvent.click(rows[1])
    fireEvent.click(rows[1])
    expect(rows[1].getAttribute("aria-checked")).toBe("false")
    fireEvent.click(within(sheet()).getByRole("button", { name: "Done · 2 people" }))
    expect(complete).toHaveBeenCalledWith("a-1", "card", [ME.userId, SAM.userId])
  })

  it("Back returns to the choice without completing", () => {
    render(<Harness initial={assignment({ assignees: [ME, BEN, SAM] })} />)
    tapIDidIt()
    fireEvent.click(within(sheet()).getByRole("button", { name: /Pick who/ }))
    fireEvent.click(within(sheet()).getByRole("button", { name: "Back" }))
    expect(within(sheet()).getByRole("button", { name: /We all did it/ })).toBeTruthy()
    expect(complete).not.toHaveBeenCalled()
  })

  it("moves focus into each step: the first row in Pick who, Pick who again after Back", () => {
    render(<Harness initial={assignment({ assignees: [ME, BEN, SAM] })} />)
    tapIDidIt()
    const pickWho = within(sheet()).getByRole("button", { name: /Pick who/ })
    pickWho.focus()
    fireEvent.click(pickWho)
    expect(document.activeElement).toBe(within(sheet()).getAllByRole("checkbox")[0])

    fireEvent.click(within(sheet()).getByRole("button", { name: "Back" }))
    expect(document.activeElement).toBe(within(sheet()).getByRole("button", { name: /Pick who/ }))

    // Closing still hands focus back to the card's button.
    fireEvent.keyDown(document, { key: "Escape" })
    expect(document.activeElement).toBe(screen.getByRole("button", { name: "I did it" }))
  })

  it("closing it by tapping outside, Escape or dragging down completes nothing", () => {
    render(<Harness initial={assignment()} />)
    tapIDidIt()
    fireEvent.click(sheet().parentElement!)
    expect(screen.queryByRole("dialog")).toBeNull()

    tapIDidIt()
    fireEvent.keyDown(document, { key: "Escape" })
    expect(screen.queryByRole("dialog")).toBeNull()

    tapIDidIt()
    drag(handle(), 100, 220)
    expect(screen.queryByRole("dialog")).toBeNull()
    expect(complete).not.toHaveBeenCalled()
  })

  it("only the handle drags: the sheet's body is left to scroll", () => {
    render(<Harness initial={assignment({ assignees: [ME, BEN, SAM] })} />)
    tapIDidIt()
    fireEvent.click(within(sheet()).getByRole("button", { name: /Pick who/ }))
    drag(within(sheet()).getByRole("list", { name: "Who helped" }), 100, 400)
    drag(sheet(), 100, 400)
    expect(sheet()).toBeTruthy()
    expect(sheet().style.transform).toBe("")
  })

  it("a short drag springs back and keeps it open", () => {
    render(<Harness initial={assignment()} />)
    tapIDidIt()
    drag(handle(), 100, 130)
    expect(sheet()).toBeTruthy()
    expect(sheet().style.transform).toBe("")
  })
})

describe("whoDidItOffer", () => {
  it("is for an assignee of an open shared turn only", () => {
    expect(whoDidItOffer(assignment(), ME.userId)).toEqual([ME, BEN])
    // A When-needed helper who isn't on the turn.
    expect(whoDidItOffer(assignment({ assignees: [BEN, SAM] }), ME.userId)).toBeNull()
    expect(whoDidItOffer(done([ME, BEN]), ME.userId)).toBeNull()
  })
})

describe("complete request body", () => {
  afterEach(() => vi.restoreAllMocks())

  it("sends the credited ids, and no body without them", async () => {
    const post = vi.spyOn(api, "post").mockResolvedValue(assignment())
    await choreApi.complete("home-1", "a-1", [ME.userId, BEN.userId])
    expect(post).toHaveBeenLastCalledWith("/api/households/home-1/assignments/a-1/complete", {
      creditedUserIds: [ME.userId, BEN.userId],
    })
    await choreApi.complete("home-1", "a-1")
    expect(post).toHaveBeenLastCalledWith(
      "/api/households/home-1/assignments/a-1/complete",
      undefined,
    )
  })
})

describe("done-together labels", () => {
  it("names everyone credited, the marker first and the viewer as you", () => {
    expect(creditedNames([ME, BEN], ME.userId)).toBe("you and Ben")
    expect(creditedNames([ME, BEN, SAM], ME.userId)).toBe("you, Ben and Sam")
    expect(creditedNames([ME, BEN, SAM, KAZI], ME.userId)).toBe("you and 3 others")
    expect(creditedNames([BEN, ME], ME.userId)).toBe("Ben and you")
    expect(creditedNames([BEN, SAM, KAZI, ME], ME.userId)).toBe("Ben, you and 2 others")
    expect(creditedNames([ME], ME.userId)).toBeNull()
  })

  it("the Undo toast says who did it", () => {
    expect(undoToastMessage(done([ME, BEN]), ME.userId)).toBe("Dishes · done by you and Ben")
    expect(undoToastMessage(done([ME, BEN, SAM]), ME.userId)).toBe(
      "Dishes · done by you, Ben and Sam",
    )
    expect(undoToastMessage(done([ME]), ME.userId)).toBe("Marked done")
  })

  it("Home's done card and My Chores' completed row say 'Done by'", () => {
    const context = { viewerId: ME.userId, timeZone: ZONE, now: NOW + 5 * 60_000 }
    expect(yoursChore(done([ME, BEN]), context, "card").doneLabel).toBe(
      "Done by you and Ben 9:40 PM",
    )
    // Ben was credited by Farhan.
    const asBen = { ...context, viewerId: BEN.userId }
    expect(yoursChore(done([ME, BEN]), asBen, "card").doneLabel).toBe(
      "Done by Farhan and you 9:40 PM",
    )

    const myChores = createMyChoresApplicationViewModel({
      upcoming: [],
      completed: [done([ME, BEN])],
      currentUserId: BEN.userId,
      currentUserName: BEN.displayName,
      householdName: "The Common Room",
      householdTimezone: ZONE,
      householdId: "home-1",
      completingIds: new Set(),
      now: NOW,
      status: "loaded",
      errorMessage: null,
      refreshError: null,
      actionError: null,
    })
    const rows = (myChores.completedGroups ?? []).flatMap((group) => group.chores)
    expect(rows.map((row) => row.sub)).toEqual(["Done by Farhan and you · 9:40 PM"])
  })
})

describe("the short repeat label", () => {
  it("says how a calendar chore repeats in a few words", () => {
    expect(shortRepeatLabel("FREQ=DAILY;INTERVAL=1")).toBe("every day")
    expect(shortRepeatLabel("FREQ=DAILY;INTERVAL=3")).toBe("every 3 days")
    expect(shortRepeatLabel("FREQ=WEEKLY;INTERVAL=2;BYDAY=MO")).toBe("every 2 weeks")
    expect(shortRepeatLabel("FREQ=WEEKLY;INTERVAL=1;BYDAY=MO")).toBe("Mondays")
    expect(shortRepeatLabel("FREQ=WEEKLY;INTERVAL=1;BYDAY=MO,TH")).toBe("Mon and Thu")
    expect(shortRepeatLabel("FREQ=MONTHLY;INTERVAL=1;BYMONTHDAY=1")).toBe("every month")
    expect(shortRepeatLabel("FREQ=ONCE")).toBeNull()
    expect(shortRepeatLabel(null)).toBeNull()
  })
})
