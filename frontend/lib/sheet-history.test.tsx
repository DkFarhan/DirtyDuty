// @vitest-environment jsdom
/**
 * Sheet history (F56) driven through the real store and the real useBackCloses, on a fake
 * History whose traversals wait in a queue the test delivers (test/fake-history.ts). After every
 * settled step, invariants compare history and the rendered app with an independent model of what
 * the person did (the oracle).
 */
import { act, cleanup, render } from "@testing-library/react"
import { StrictMode, useState } from "react"
import { afterAll, afterEach, beforeEach, describe, expect, it } from "vitest"
import { useBackCloses } from "@/components/chore-sync/use-back-closes"
import { ChoreSyncProvider, useChoreSync } from "@/lib/chore-sync/store"
import { VISIT_VIEWS_KEY } from "@/lib/chore-sync/visit-views"
import { FakeHistory, seededRandom } from "@/test/fake-history"
import { openSheetEntryIds, resetSheetHistory } from "./sheet-history"

type Tab = "posts" | "lists"
const SCREENS = ["dashboard", "my-chores", "board", "progress"] as const
type TestScreen = (typeof SCREENS)[number]

type Store = ReturnType<typeof useChoreSync>
type Probe = {
  store: Store
  sheets: number[]
  open: () => number
  close: (id: number) => void
}

let nextSheetId = 1

function Sheet({ onClose }: { onClose: () => void }) {
  useBackCloses(true, onClose)
  return null
}

/** The open sheets of one screen, in stacking order (the last is on top). */
function ScreenSheets({ probe }: { probe: Probe }) {
  const [sheets, setSheets] = useState<number[]>([])
  const close = (id: number) => setSheets((open) => open.filter((x) => x !== id))
  probe.sheets = sheets
  probe.open = () => {
    const id = nextSheetId++
    setSheets((open) => [...open, id])
    return id
  }
  probe.close = close
  return sheets.map((id) => <Sheet key={id} onClose={() => close(id)} />)
}

function App({ probe }: { probe: Probe }) {
  probe.store = useChoreSync()
  // A screen change unmounts its sheets, as in the app.
  return <ScreenSheets key={probe.store.screen} probe={probe} />
}

/**
 * One visit of a screen: its tab, and the chore draft its entry keeps (a form clears the draft from
 * what is shown with record=false on the way out, so Back reopens it: see {@link Oracle.liveDraft}).
 */
type Visit = {
  screen: string
  tab: Tab
  draft: string | null
  /** Opened from the visit before it, and not reloaded since: the app knows where Back goes. */
  opened?: boolean
}

/** What the person should see and have in history, from what they did. */
class Oracle {
  screens: Visit[] = [{ screen: "dashboard", tab: "posts", draft: null }]
  index = 0
  sheets: number[] = []
  /** The draft shown now, which a record=false clear takes off without touching the entry. */
  liveDraft: string | null = null

  get current() {
    return this.screens[this.index]
  }

  /** A new visit, carrying the view shown now (as the store does). */
  push(screen: string) {
    this.screens.splice(this.index + 1)
    this.screens.push({ screen, tab: this.current.tab, draft: this.liveDraft, opened: true })
    this.index += 1
    this.sheets = []
  }

  navigate(screen: string) {
    if (screen === this.current.screen) return
    this.push(screen)
  }

  /** The chore form with a draft: a new visit, or the form's own entry if it is showing. */
  startDraft(title: string) {
    if (this.current.screen !== "create-chore") this.push("create-chore")
    this.current.draft = title
    this.liveDraft = title
  }

  /**
   * The form was saved and goes to {@link screen}: it is gone, and the visit it was opened from
   * shows (as it was) if that is the screen, else that screen takes the form's place.
   */
  finish(screen: string) {
    const below = this.screens[this.index - 1]
    if (this.current.opened && below?.screen === screen) {
      this.screens.splice(this.index, 1)
      this.show(this.index - 1)
    } else {
      const { tab, opened } = this.current
      this.screens[this.index] = { screen, tab, draft: this.liveDraft, opened }
      this.sheets = []
    }
  }

  /** The person's move landed on visit {@link index}: it shows with its entry's view. */
  show(index: number) {
    this.index = index
    this.liveDraft = this.current.draft
    this.sheets = []
  }

  /** A reload: the shown screen remounts with the initial view, and no sheet. */
  reload() {
    this.sheets = []
    this.current.tab = "posts"
    this.current.draft = null
    this.current.opened = false
    this.liveDraft = null
  }

  /**
   * A sheet's entry is a push: like any, it ends Forward history, once pushed (a sheet opened while
   * the app's step is in flight is pushed when history settles, if still open: {@link pushed}).
   */
  open(id: number, pushNow = true) {
    if (pushNow) this.pushed()
    this.sheets.push(id)
  }

  pushed() {
    this.screens.splice(this.index + 1)
  }

  /**
   * The person's Back as it lands: {@link pressedOn} is the sheet on top when they pressed. If the
   * app closed that sheet meanwhile, the Back is spent on it and nothing else changes.
   */
  back(pressedOn: number | undefined) {
    if (pressedOn !== undefined && !this.sheets.includes(pressedOn)) return
    if (this.sheets.length > 0) this.sheets.pop()
    else if (this.index > 0) this.show(this.index - 1)
  }

  forward() {
    if (this.sheets.length === 0 && this.index < this.screens.length - 1) this.show(this.index + 1)
  }
}

type State = {
  ddScreen?: string
  ddSheet?: string | number
  ddPos?: number
  ddOwner?: string
  ddView?: { boardTab?: Tab; choreDraft?: { title: string } | null }
} | null

/**
 * History from before entries were stamped (no ddPos, ddEntry or ddOwner): screen entries, and
 * sheet entries that only carry ddSheet (on a copy of their screen's state), with the page on
 * entry {@link index} (a screen entry).
 */
type Legacy = { states: State[]; index: number }

function legacyScreen(screen: TestScreen, tab: Tab): State {
  return { ddScreen: screen, ddView: { boardTab: tab, choreDraft: null } }
}

function legacySheet(below: State, id: number): State {
  return { ...below, ddSheet: id }
}

/** An older sheet entry history hasn't reached yet: a ddSheet marker, and no position. */
function isUnstampedSheet(state: State) {
  return state?.ddSheet !== undefined && state.ddPos === undefined
}

/**
 * A press: Back (the sheet on top then, if any), Forward, or a history-menu jump to a visit, with
 * the open sheets whose entries it passes (they close if it lands on their own visit).
 */
type Press = number | undefined | "forward" | "stay" | { jump: number; passed: number[] }

type ViewOnEntry = NonNullable<State>["ddView"]

/** The views the store keeps per visit (see lib/chore-sync/visit-views.ts), by owner key. */
function recordedViews() {
  const raw = window.sessionStorage.getItem(VISIT_VIEWS_KEY)
  const items = (raw ? JSON.parse(raw) : []) as [string, { view: ViewOnEntry }][]
  return new Map(items.map(([owner, { view }]) => [owner, view]))
}

class Harness {
  fake: FakeHistory
  probe = {} as Probe
  oracle = new Oracle()
  /** The person's queued presses, in order. */
  presses: Press[] = []
  /**
   * The person moved onto another visit's retired sheet entry, and the app is still stepping off it:
   * the earlier visit still shows. A change made on it now belongs to that visit, left already.
   */
  restoring = false
  /** The visit still shown while {@link restoring}: a change made now is recorded for it. */
  restoringFrom = 0
  /**
   * The visit a history-menu jump landed on (and whether it was another visit, shown anew), until
   * the next settled check or the next change.
   */
  landedJump: { visit: number; restored: boolean } | null = null
  /**
   * The app changed screen while the person's jump was pending ({@link navigateWhileJumpPending}):
   * until the jump lands, what shows is a visit the jump supersedes, which never gets an entry.
   */
  superseded = false
  /** Visits of saved forms: a closed sheet's entry ahead of one may still name it. */
  savedForms = new Set<string>()
  /** Sheets opened while history was moving: their entries are pushed once it settles. */
  waitingPushes: number[] = []
  private uninstall: () => void

  constructor(navigationApi: boolean, legacy?: Legacy) {
    this.fake = new FakeHistory(navigationApi)
    if (legacy) {
      this.fake.entries = legacy.states.map((state) => ({ state, url: window.location.href }))
      this.fake.index = legacy.index
      const visits = legacy.states.flatMap((state, index) =>
        state?.ddSheet === undefined ? [{ index, state }] : [],
      )
      this.oracle.screens = visits.map(({ state }) => ({
        screen: state!.ddScreen!,
        tab: state!.ddView?.boardTab ?? "posts",
        draft: null,
      }))
      this.oracle.index = visits.findIndex((v) => v.index === legacy.index)
      // The page loads on that entry: it shows with the initial view.
      this.oracle.reload()
    }
    this.uninstall = this.fake.install()
    this.mount(this.oracle.current.screen)
  }

  private mount(initialScreen: string) {
    // StrictMode, as in development: every sheet opens, closes and opens again at once.
    render(
      <StrictMode>
        <ChoreSyncProvider initialScreen={initialScreen as TestScreen}>
          <App probe={this.probe} />
        </ChoreSyncProvider>
      </StrictMode>,
    )
  }

  /**
   * A reload with no sheet open: the page (and its sheet history) starts again on the same
   * history, whose entries are now an earlier load's (retired sheet entries ahead included).
   */
  reload() {
    this.landedJump = null
    this.drain()
    cleanup()
    resetSheetHistory()
    this.mount(this.oracle.current.screen)
    this.oracle.reload()
  }

  dispose() {
    cleanup()
    this.uninstall()
  }

  get settled() {
    return this.fake.queue.length === 0
  }

  navigate(screen: TestScreen) {
    this.landedJump = null
    act(() => this.probe.store.navigate(screen))
    this.oracle.navigate(screen)
  }

  patch(tab: Tab) {
    act(() => this.probe.store.setBoardTab(tab))
    if (this.superseded) {
      // On the superseded visit: recorded for nothing in history.
    } else if (this.restoring) this.oracle.screens[this.restoringFrom].tab = tab
    else {
      this.oracle.current.tab = tab
      this.landedJump = null
    }
  }

  /**
   * The app changes screen while the person's history-menu jump to another visit is still pending,
   * with a sheet open: the screen change unmounts the sheet, and its entry write waits behind the
   * app's step off the sheet's entry. The jump supersedes it: no visit is added, and the jump's
   * target shows once it lands.
   */
  navigateWhileJumpPending(screen: TestScreen) {
    this.landedJump = null
    act(() => this.probe.store.navigate(screen))
    this.oracle.sheets = []
    this.superseded = true
  }

  startDraft(title: string) {
    this.landedJump = null
    act(() => this.probe.store.startChoreDraft({ title, returnTo: "board" }))
    this.oracle.startDraft(title)
  }

  /** The form was saved (from a sheet on it, maybe): it goes to {@link screen}. */
  finish(screen: TestScreen) {
    this.landedJump = null
    const owner = this.state()?.ddOwner
    if (owner) this.savedForms.add(owner)
    act(() => this.probe.store.finishForm(screen))
    this.oracle.finish(screen)
  }

  /** The form clears its draft on the way out, unrecorded, so Back reopens it. */
  clearDraft() {
    this.landedJump = null
    act(() => this.probe.store.clearChoreDraft())
    this.oracle.liveDraft = null
  }

  open() {
    // Whether its entry is pushed at once (not waiting for the app's step in flight).
    const settled = this.settled
    let id = 0
    act(() => {
      id = this.probe.open()
    })
    this.oracle.open(id, settled)
    if (!settled) this.waitingPushes.push(id)
    return id
  }

  /** The app (or the sheet's own button, Escape, the backdrop) closes sheet {@link id}. */
  close(id: number) {
    act(() => this.probe.close(id))
    this.oracle.sheets = this.oracle.sheets.filter((x) => x !== id)
  }

  /** The person's Back. The app's own steps in flight land first: a person isn't that fast. */
  pressBack() {
    if (!this.fake.queue.some((t) => t.user)) this.drain()
    if (this.fake.press(-1)) this.presses.push(this.oracle.sheets.at(-1))
  }

  /**
   * The person's Forward. Onto a retired sheet entry, the app steps back off it, so the screen
   * stays (one between two screens is only ever an older version's: this one retires them at the
   * top of history).
   */
  pressForward() {
    const onto = this.fake.queue.at(-1)?.target ?? this.fake.index
    const retired = this.state(onto + 1)?.ddSheet !== undefined
    if (this.fake.press(1)) this.presses.push(retired ? "stay" : "forward")
  }

  /** The history menu: straight to entry {@link target}, past any open sheet's entry. */
  jump(target: number) {
    const delta = target - this.fake.index
    let base = target
    while (this.state(base)?.ddSheet !== undefined) base -= 1
    const visit = this.screenEntries().findIndex((s) => s.index === base)
    // Open sheets' entries are in stacking order; one still waiting for its entry is on top.
    const live = new Set(openSheetEntryIds())
    const liveEntries = this.fake.entries.flatMap((entry, index) =>
      live.has(String((entry.state as State)?.ddSheet)) ? [index] : [],
    )
    const passed = this.oracle.sheets.filter((_, k) => (liveEntries[k] ?? Infinity) > target)
    if (this.fake.press(delta)) this.presses.push({ jump: visit, passed })
  }

  deliver() {
    const next = this.fake.queue[0]
    if (!next) return
    // Only those queued before it: an app step issued as it lands waits, as in a browser.
    const behind = this.fake.queue.length - 1
    act(() => {
      this.fake.deliver()
    })
    if (next.user) {
      this.superseded = false
      const shown = this.oracle.index
      const press = this.presses.shift()
      if (press === "stay") {
        // Forward onto a retired entry: nothing changes.
      } else if (press === "forward") this.oracle.forward()
      else if (typeof press === "object") {
        // Another visit shows with every sheet closed. Onto the shown visit's own entries, the
        // sheets whose entries it passed close (with any opened from them) and the screen stays.
        const restored = press.jump !== this.oracle.index
        if (restored) this.oracle.show(press.jump)
        else {
          const lowest = this.oracle.sheets.findIndex((id) => press.passed.includes(id))
          if (lowest !== -1) this.oracle.sheets.splice(lowest)
        }
        this.landedJump = { visit: press.jump, restored }
      } else this.oracle.back(press)
      // Another visit, shown once the app's step off a retired entry lands (a jump, or Back onto
      // an older version's sheet entry): until then the visit being left still shows.
      if (this.oracle.index !== shown && !this.settled && !this.restoring) {
        this.restoring = true
        this.restoringFrom = shown
      }
      // Traversals already queued behind the person's run right after it in a browser, before any
      // later tap could happen (an app step it made impossible does nothing then, not later).
      for (let left = behind; left > 0 && !this.settled; left -= 1) this.deliver()
    }
    if (this.settled) {
      this.restoring = false
      if (this.waitingPushes.some((id) => this.oracle.sheets.includes(id))) this.oracle.pushed()
      this.waitingPushes = []
    }
  }

  drain() {
    for (let i = 0; i < 100 && !this.settled; i += 1) this.deliver()
    expect(this.settled, "history never settled").toBe(true)
  }

  state(index = this.fake.index) {
    return this.fake.entries[index]?.state as State
  }

  screenEntries() {
    const screens: { index: number; state: State }[] = []
    this.fake.entries.forEach((entry, index) => {
      const state = entry.state as State
      if (state?.ddSheet === undefined) screens.push({ index, state })
    })
    return screens
  }

  /** The invariants, for a settled step. */
  check(where: string) {
    const { fake, probe, oracle } = this
    const at = (label: string) => `${where}: ${label}`
    expect(fake.violations, at("browser violations")).toEqual([])

    // The rendered app matches what the person did.
    expect(probe.store.screen, at("screen")).toBe(oracle.current.screen)
    expect(probe.store.boardTab, at("view")).toBe(oracle.current.tab)
    expect(probe.store.choreDraft?.title ?? null, at("shown draft")).toBe(oracle.liveDraft)
    expect(probe.sheets, at("open sheets")).toEqual(oracle.sheets)

    // The rendered screen and view match the current entry; the entry keeps the recorded draft.
    const current = this.state()
    expect(current?.ddScreen, at("current entry's screen")).toBe(probe.store.screen)
    expect(current?.ddView?.boardTab, at("current entry's view")).toBe(probe.store.boardTab)
    expect(current?.ddView?.choreDraft?.title ?? null, at("current entry's draft")).toBe(
      oracle.current.draft,
    )

    // Each visit is its own: screen entries have distinct owners, and a sheet's entry belongs to
    // the visit it was opened on (so a view is never written to another visit of that screen).
    const owners = new Set<string>()
    let owner: string | undefined
    fake.entries.forEach((entry, index) => {
      const state = entry.state as State
      // An older entry history hasn't reached yet carries no position, and no owner yet.
      const stamped = state?.ddPos !== undefined
      if (state?.ddSheet === undefined) {
        owner = state?.ddOwner
        if (!stamped) return
        expect(owner, at(`owner of screen entry at ${index}`)).toBeTruthy()
        expect(owners.has(owner!), at(`visit at ${index} is its own`)).toBe(false)
        owners.add(owner!)
      } else if (
        stamped &&
        typeof state.ddSheet === "string" &&
        !this.savedForms.has(state.ddOwner ?? "")
      ) {
        // (An older sheet entry, stamped as history reached it, belongs to no known visit.)
        expect(state.ddOwner, at(`sheet entry at ${index} belongs to its visit`)).toBe(owner)
      }
    })

    // Screen entries: none lost or added except by the person, each with its own view: the one
    // the store keeps for its visit, else its entry's (a visit's entry can't be rewritten while
    // history is elsewhere, as after a jump past it with a sheet open).
    const recorded = recordedViews()
    const screens = this.screenEntries().map(({ index, state }) => {
      const view = (state?.ddOwner && recorded.get(state.ddOwner)) || state?.ddView
      return {
        index,
        screen: state?.ddScreen,
        tab: view?.boardTab,
        draft: view?.choreDraft?.title ?? null,
      }
    })
    expect(
      screens.map((s) => s.screen),
      at("screen entries"),
    ).toEqual(oracle.screens.map((s) => s.screen))
    let base = fake.index
    while (this.state(base)?.ddSheet !== undefined) base -= 1
    const baseIndex = screens.findIndex((s) => s.index === base)
    expect(baseIndex, at("history is on the person's screen")).toBe(oracle.index)
    // A settled history-menu jump shows its visit as the person last recorded it. (One that stays
    // on the shown visit shows nothing anew: a draft cleared unrecorded stays cleared.)
    if (this.landedJump !== null) {
      const visit = oracle.screens[this.landedJump.visit]
      expect(baseIndex, at("a jump lands on its visit")).toBe(this.landedJump.visit)
      expect(probe.store.screen, at("a jump shows its visit's screen")).toBe(visit.screen)
      expect(probe.store.boardTab, at("a jump shows its visit's view")).toBe(visit.tab)
      if (this.landedJump.restored) {
        expect(probe.store.choreDraft?.title ?? null, at("a jump shows its visit's draft")).toBe(
          visit.draft,
        )
      }
      this.landedJump = null
    }
    screens.forEach((s, i) => {
      // With a sheet open, the screen's newest view is on the sheet's entry (checked above).
      if (i === baseIndex && oracle.sheets.length > 0) return
      expect(s.tab, at(`view on screen entry ${i}`)).toBe(oracle.screens[i].tab)
      expect(s.draft, at(`draft on screen entry ${i}`)).toBe(oracle.screens[i].draft)
    })

    // Between the person and the previous screen: an entry per open sheet, and none retired on
    // top. A retired entry can stay only under an open sheet's (history can't drop a middle
    // entry); Back reaching it is checked by checkBackClosesAll.
    if (oracle.sheets.length === 0) {
      expect(fake.index, at("no sheet entry above the screen")).toBe(base)
    } else {
      expect(fake.index - base, at("sheet entries above the screen")).toBeGreaterThanOrEqual(
        oracle.sheets.length,
      )
    }
  }

  /** Every open sheet closes with Back, top first, and the screen stays. */
  checkBackClosesAll(where: string) {
    while (this.oracle.sheets.length > 0) {
      const screen = this.probe.store.screen
      const top = this.oracle.sheets.at(-1)
      this.pressBack()
      this.drain()
      expect(this.probe.sheets, `${where}: Back closes the top sheet`).not.toContain(top)
      expect(this.probe.store.screen, `${where}: Back with a sheet keeps the screen`).toBe(screen)
      this.check(`${where}, Back closing sheets`)
    }
  }
}

let harness: Harness | null = null
function start(navigationApi = true, legacy?: Legacy) {
  harness = new Harness(navigationApi, legacy)
  return harness
}

beforeEach(() => {
  window.sessionStorage.clear()
  resetSheetHistory()
  nextSheetId = 1
})

afterEach(() => {
  harness?.dispose()
  harness = null
  resetSheetHistory()
})

describe("sheet history (F56)", () => {
  it("Back closes only the sheet, and the next Back leaves the screen", () => {
    const h = start()
    h.navigate("my-chores")
    h.open()
    h.check("sheet open")
    h.pressBack()
    h.drain()
    h.check("after Back")
    expect(h.probe.store.screen).toBe("my-chores")
    h.pressBack()
    h.drain()
    h.check("after second Back")
    expect(h.probe.store.screen).toBe("dashboard")
  })

  it("a sheet's own close leaves the screen and takes its entry off", () => {
    const h = start()
    h.navigate("my-chores")
    const id = h.open()
    h.close(id)
    h.drain()
    h.check("closed by its button")
    h.pressBack()
    h.drain()
    expect(h.probe.store.screen).toBe("dashboard")
  })

  it("Forward never reopens a closed sheet", () => {
    const h = start()
    h.navigate("my-chores")
    h.open()
    h.pressBack()
    h.drain()
    h.pressForward()
    h.drain()
    h.check("after Forward onto the retired entry")
    expect(h.probe.sheets).toEqual([])
    h.pressBack()
    h.drain()
    expect(h.probe.store.screen).toBe("dashboard")
  })

  it("two stacked sheets closing at once take both entries off", () => {
    const h = start()
    h.navigate("my-chores")
    const lower = h.open()
    const upper = h.open()
    h.close(lower)
    h.close(upper)
    h.drain()
    h.check("both closed")
  })

  it("a screen change from inside a sheet drops the sheet's entry first", () => {
    const h = start()
    h.navigate("my-chores")
    h.open()
    h.navigate("board")
    h.drain()
    h.check("navigated from a sheet")
    h.pressBack()
    h.drain()
    h.check("Back")
    expect(h.probe.store.screen).toBe("my-chores")
  })

  // A: the person's Back is queued just before the app closes the sheet itself.
  it("A: Back queued just before a sheet closes itself closes the sheet only", () => {
    const h = start()
    h.navigate("my-chores")
    const id = h.open()
    h.pressBack()
    h.close(id)
    h.drain()
    h.check("A settled")
    expect(h.probe.store.screen).toBe("my-chores")
    // My Chores' entry is intact: Back leaves it for Home, Forward returns to it.
    h.pressBack()
    h.drain()
    h.check("A, Back")
    expect(h.probe.store.screen).toBe("dashboard")
    h.pressForward()
    h.drain()
    h.check("A, Forward")
    expect(h.probe.store.screen).toBe("my-chores")
  })

  it("A, other order: the app closes the sheet, then Back while its step is in flight leaves the screen", () => {
    const h = start()
    h.navigate("my-chores")
    const id = h.open()
    h.close(id)
    h.pressBack()
    h.drain()
    h.check("closed, then Back")
    expect(h.probe.store.screen).toBe("dashboard")
  })

  // B: a sheet opened between a Forward onto a retired entry and the app's step back off it.
  it("B: a sheet opened mid-restore doesn't block showing the restored screen", () => {
    const h = start()
    h.navigate("my-chores")
    h.open()
    h.pressBack() // closes the sheet: its entry is retired, ahead of My Chores
    h.pressBack() // Home
    h.drain()
    expect(h.probe.store.screen).toBe("dashboard")

    // The history menu jumps from Home straight to the retired sheet entry.
    h.fake.press(2)
    act(() => {
      h.fake.deliver()
    })
    h.open() // on Home, while the app steps back off the retired entry
    h.drain()
    // History settled on My Chores, so My Chores shows, and Home's sheet went with Home.
    expect(h.probe.store.screen).toBe("my-chores")
    expect(h.probe.sheets).toEqual([])
    expect(h.state()?.ddScreen).toBe("my-chores")
    expect(h.state()?.ddSheet).toBeUndefined()
    expect(h.fake.violations).toEqual([])
  })

  // C: the lower sheet closes (a refresh removed its chore) while the sticker sheet stays open.
  it("C: Back closes a nested sheet left above a closed lower one, and the screen stays", () => {
    const h = start()
    h.navigate("my-chores")
    const lower = h.open()
    h.open() // the sticker sheet, from the lower one
    h.close(lower)
    h.drain()
    h.check("lower closed")
    h.pressBack()
    h.drain()
    h.check("C settled")
    expect(h.probe.sheets).toEqual([])
    expect(h.probe.store.screen).toBe("my-chores")
    h.pressBack()
    h.drain()
    expect(h.probe.store.screen).toBe("dashboard")
  })

  // D: a screen write queued behind a sheet's cleanup, then patched before it is written.
  it("D: a view change before a queued screen write lands is on that screen's entry", () => {
    const h = start()
    h.navigate("my-chores")
    const id = h.open()
    h.close(id) // the app's traversal off the sheet entry is now in flight
    h.navigate("board") // queued behind it
    h.patch("lists") // before the write lands
    h.drain()
    h.check("D settled")
    expect(h.state()?.ddView?.boardTab).toBe("lists")
    h.pressBack()
    h.drain()
    h.pressForward()
    h.drain()
    h.check("D, Back and Forward")
    expect(h.probe.store.boardTab).toBe("lists")
  })

  it("D: a later screen's patch never leaks into an earlier queued screen", () => {
    const h = start()
    const id = h.open()
    h.close(id)
    h.navigate("board")
    h.navigate("my-chores")
    h.patch("lists")
    h.drain()
    h.check("two queued screens")
    h.pressBack()
    h.drain()
    h.check("Back to the Board")
    expect(h.probe.store.boardTab).toBe("posts")
  })

  it("a view change with a sheet open is on the screen's entry once the sheet closes", () => {
    const h = start()
    h.navigate("board")
    h.open()
    h.patch("lists")
    h.pressBack()
    h.drain()
    h.check("sheet closed")
    h.navigate("progress")
    h.pressBack()
    h.drain()
    expect(h.probe.store.boardTab).toBe("lists")
  })

  it("a deferred view change on one visit of a screen never lands on another visit of it", () => {
    const h = start()
    h.navigate("board") // the first visit
    h.navigate("progress")
    h.navigate("board") // the second visit, a separate entry
    h.open()
    h.pressBack() // its sheet's entry is retired, ahead of the second visit
    h.drain()
    h.pressBack()
    h.drain()
    h.pressBack()
    h.drain()
    h.check("back on the first visit")
    expect(h.fake.index).toBe(1)

    // The history menu jumps to the retired sheet entry above the second visit. The app steps off
    // it to the second visit's entry; meanwhile the first visit, still shown, changes its tab.
    h.jump(4)
    h.deliver()
    expect(h.restoring).toBe(true)
    h.patch("lists")
    h.drain()
    h.check("second visit restored")
    expect(h.fake.index).toBe(3)
    expect(h.state()?.ddView?.boardTab).toBe("posts")
    expect(h.probe.store.boardTab).toBe("posts")
  })

  it("Back reopens the chore form with its draft after the form cleared it on the way out", () => {
    const h = start()
    h.navigate("board")
    h.patch("lists")
    h.startDraft("Bins")
    h.patch("posts") // a recorded change on the form keeps the draft on its entry
    h.clearDraft() // unrecorded: only what is shown loses it
    h.navigate("board")
    h.drain()
    h.check("left the form")
    // The entry the browser reaches on Back, not a copy taken before leaving.
    expect(h.state(2)?.ddView?.choreDraft?.title).toBe("Bins")
    h.pressBack()
    h.drain()
    h.check("Back to the form")
    expect(h.probe.store.screen).toBe("create-chore")
    expect(h.probe.store.choreDraft?.title).toBe("Bins")
    expect(h.probe.store.boardTab).toBe("posts")
  })

  it.each([true, false])("a saved form is gone: Back goes to before it (API: %s)", (api) => {
    const h = start(api)
    h.navigate("board")
    h.patch("lists")
    h.startDraft("Bins")
    h.clearDraft()
    h.finish("board")
    h.drain()
    h.check("saved")
    expect(h.probe.store.screen).toBe("board")
    expect(h.probe.store.boardTab).toBe("lists")
    // Forward doesn't bring the form back either.
    h.pressForward()
    h.drain()
    h.check("Forward")
    h.pressBack()
    h.drain()
    h.check("Back")
    expect(h.probe.store.screen).toBe("dashboard")
  })

  it("a form saved from a sheet on it, and opened elsewhere than it goes to", () => {
    const h = start()
    h.navigate("progress")
    h.startDraft("Bins")
    h.open()
    h.clearDraft()
    h.finish("board")
    h.drain()
    h.check("saved")
    expect(h.probe.store.screen).toBe("board")
    h.pressBack()
    h.drain()
    h.check("Back")
    expect(h.probe.store.screen).toBe("progress")
  })

  it("after a reload, Forward onto an earlier load's sheet entry steps off it", () => {
    const h = start()
    h.navigate("my-chores")
    h.open()
    h.pressBack() // the sheet's entry is retired, ahead of My Chores
    h.drain()
    h.pressBack()
    h.drain()
    h.reload()
    h.check("reloaded on Home")

    // An earlier load's screen entry is still a screen.
    h.pressForward()
    h.drain()
    h.check("Forward to My Chores")
    expect(h.probe.store.screen).toBe("my-chores")

    // Its retired sheet entry is stepped off, back to My Chores' own entry.
    h.pressForward()
    h.drain()
    h.check("Forward onto the earlier load's sheet entry")
    expect(h.fake.index).toBe(1)
    expect(h.probe.store.screen).toBe("my-chores")
    expect(h.probe.sheets).toEqual([])

    // One Back leaves My Chores.
    h.pressBack()
    h.drain()
    h.check("one Back")
    expect(h.probe.store.screen).toBe("dashboard")
  })

  it("a reload on a retired sheet entry's screen, then a jump onto that entry, steps off it", () => {
    const h = start()
    h.navigate("board")
    h.open()
    h.open()
    h.pressBack()
    h.pressBack()
    h.drain()
    h.reload()
    h.jump(3) // the earlier load's upper sheet entry, above another retired one
    h.drain()
    h.check("stepped off both")
    expect(h.fake.index).toBe(1)
    h.pressBack()
    h.drain()
    expect(h.probe.store.screen).toBe("dashboard")
  })

  it("an older screen entry, restored, keeps a change made on it", () => {
    const board = legacyScreen("board", "posts")
    const h = start(true, { states: [board, legacyScreen("dashboard", "posts")], index: 1 })
    h.check("loaded on an older history")
    h.pressBack()
    h.drain()
    h.check("Back to the older Board entry")
    expect(h.probe.store.screen).toBe("board")
    h.patch("lists")
    h.navigate("progress")
    h.drain()
    h.pressBack()
    h.drain()
    h.check("Back to the Board")
    expect(h.probe.store.boardTab).toBe("lists")
  })

  it("Forward onto an older, unstamped sheet entry steps off it", () => {
    const chores = legacyScreen("my-chores", "posts")
    const h = start(true, {
      states: [legacyScreen("dashboard", "posts"), chores, legacySheet(chores, 3)],
      index: 1,
    })
    h.pressForward()
    h.drain()
    h.check("Forward onto the older sheet entry")
    expect(h.fake.index).toBe(1)
    expect(h.probe.store.screen).toBe("my-chores")
    expect(h.probe.sheets).toEqual([])
    h.pressBack()
    h.drain()
    h.check("one Back")
    expect(h.probe.store.screen).toBe("dashboard")
  })

  it("Back onto an older, unstamped sheet entry steps off it to the screen below", () => {
    const board = legacyScreen("board", "lists")
    const h = start(true, {
      states: [
        board,
        legacySheet(board, 1),
        legacySheet(board, 2),
        legacyScreen("progress", "posts"),
      ],
      index: 3,
    })
    h.pressBack()
    h.drain()
    h.check("Back across two older sheet entries")
    expect(h.fake.index).toBe(0)
    expect(h.probe.store.screen).toBe("board")
    expect(h.probe.store.boardTab).toBe("lists")
  })

  it("Back past an open sheet onto an older, unstamped sheet entry steps off it", () => {
    const board = legacyScreen("board", "lists")
    const h = start(true, {
      states: [
        legacyScreen("dashboard", "posts"),
        board,
        legacySheet(board, 1),
        legacyScreen("my-chores", "posts"),
      ],
      index: 3,
    })
    h.open()
    h.drain()
    h.check("sheet open on My Chores")
    // The history menu's Back, two entries down: past the sheet's entry and My Chores' own, onto
    // the Board's older sheet entry. The sheet closes, and history steps off the retired entry.
    h.jump(2)
    h.drain()
    h.check("jumped onto the older sheet entry")
    expect(h.probe.sheets).toEqual([])
    expect(h.fake.index).toBe(1)
    expect(h.probe.store.screen).toBe("board")
    expect(h.probe.store.boardTab).toBe("lists")
    // History is on the Board's own entry, so one Back leaves the Board.
    h.pressBack()
    h.drain()
    h.check("one Back")
    expect(h.probe.store.screen).toBe("dashboard")
  })

  it("Forward onto an older, unstamped sheet entry while a sheet waits for its entry steps off it", () => {
    const board = legacyScreen("board", "posts")
    const h = start(true, {
      states: [board, legacySheet(board, 1), legacySheet(board, 2), legacySheet(board, 3)],
      index: 0,
    })
    // The history menu onto the Board's second older sheet entry: the app steps off it, one at a
    // time, and a sheet opened meanwhile waits for its entry.
    h.jump(2)
    h.deliver()
    const id = h.open()
    // The person's Forward, two entries on from where the app's step lands: onto an older sheet
    // entry again, with the sheet open. The move is spent on the sheet, and history steps off.
    // (Forward with a sheet open only happens like this: a sheet's entry ends Forward history, and
    // a sheet waits for one only while the app's own step is in flight.)
    expect(h.fake.press(2)).toBe(true)
    h.presses.push(id)
    h.drain()
    h.check("Forward onto the older sheet entry with a sheet open")
    expect(h.probe.sheets).toEqual([])
    expect(h.fake.index).toBe(0)
    expect(h.probe.store.screen).toBe("board")
  })

  it("the history menu onto an older screen entry with a sheet open shows that screen", () => {
    const h = start(false, {
      states: [legacyScreen("board", "lists"), legacyScreen("my-chores", "posts")],
      index: 1,
    })
    h.open()
    h.drain()
    h.check("sheet open on My Chores")
    h.jump(0) // past the sheet's entry and My Chores' own, onto the Board's older entry
    h.drain()
    h.check("jumped to the Board")
    expect(h.probe.sheets).toEqual([])
    expect(h.fake.index).toBe(0)
    expect(h.probe.store.screen).toBe("board")
    expect(h.probe.store.boardTab).toBe("lists")
    h.pressForward()
    h.drain()
    h.check("Forward to My Chores")
    expect(h.probe.store.screen).toBe("my-chores")
  })

  it("a view change made with a sheet open survives a jump past its screen, and a reload", () => {
    const h = start()
    h.navigate("board")
    h.open()
    h.drain()
    h.patch("lists") // only on the sheet's entry: a page can replace only the current entry
    h.jump(0)
    h.drain()
    h.check("jumped to Home past the Board")
    expect(h.probe.sheets).toEqual([])
    expect(h.probe.store.screen).toBe("dashboard")
    expect(h.state(1)?.ddView?.boardTab).toBe("posts") // the Board's own entry is behind
    h.reload()
    h.jump(1)
    h.drain()
    h.check("jumped back to the Board")
    expect(h.probe.store.boardTab).toBe("lists")
    expect(h.state()?.ddView?.boardTab).toBe("lists") // its entry caught up
  })

  it("a screen change made while a jump to the start of history is pending never lands", () => {
    const h = start(true, {
      states: [legacyScreen("board", "lists"), legacyScreen("my-chores", "posts")],
      index: 1,
    })
    h.open()
    h.drain()
    h.check("sheet open on My Chores")
    h.jump(0) // to the Board's older entry, at the start of history
    // Before it lands, the app moves to Progress: that write waits behind the app's step off the
    // sheet's entry, which runs off the start of history once the jump has landed.
    h.navigateWhileJumpPending("progress")
    h.drain()
    h.check("jumped to the Board")
    expect(h.fake.index).toBe(0)
    expect(h.probe.store.screen).toBe("board")
    expect(h.probe.store.boardTab).toBe("lists")
    // Forward history is still there: no stale write truncated it.
    expect(h.screenEntries().map((s) => s.state?.ddScreen)).toEqual(["board", "my-chores"])
    h.pressForward()
    h.drain()
    h.check("Forward to My Chores")
    expect(h.probe.store.screen).toBe("my-chores")
  })

  describe("randomized sequences", () => {
    const SEQUENCES = 300
    const STEPS = 40
    const totals = {
      sequences: 0,
      offHistory: 0,
      jumps: 0,
      reloads: 0,
      drafts: 0,
      jumpsWithSheet: 0,
      navigateDuringJump: 0,
      unstampedWithSheet: 0,
      withOlderHistory: 0,
      saved: 0,
    }

    afterAll(() => {
      // How many ran, and how often the person's Back raced the app's own step at the very start
      // of history (the app's step then runs off it; a browser does nothing there).
      console.log(`sheet history: ${totals.sequences} randomized sequences passed`, totals)
    })

    function runSequence(seed: number, navigationApi: boolean, saves = false) {
      window.sessionStorage.clear()
      resetSheetHistory()
      nextSheetId = 1
      const random = seededRandom(seed)
      // Choices added after seeds were pinned draw from their own stream, so the main one (and the
      // sequence a pinned seed replays) is unchanged unless such a choice is taken.
      const extra = seededRandom(seed ^ 0x5eed)
      const pick = <T,>(items: readonly T[]) => items[Math.floor(random() * items.length)]
      // Half the sequences start on history from before entries were stamped: screen entries with
      // no owner, and sheet entries with only a ddSheet marker, retired from the start.
      let legacy: Legacy | undefined
      if (random() < 0.5) {
        const states: State[] = []
        const screenIndexes: number[] = []
        const visits = 1 + Math.floor(random() * 4)
        for (let v = 0; v < visits; v += 1) {
          const screen = legacyScreen(pick(SCREENS), pick(["posts", "lists"] as const))
          screenIndexes.push(states.length)
          states.push(screen)
          const sheets = random() < 0.4 ? 1 + Math.floor(random() * 2) : 0
          for (let k = 0; k < sheets; k += 1) states.push(legacySheet(screen, 100 + states.length))
        }
        legacy = { states, index: pick(screenIndexes) }
        totals.withOlderHistory += 1
      }
      const h = start(navigationApi, legacy)
      const log: string[] = []
      const where = () =>
        `seed ${seed} (${navigationApi ? "Navigation API" : "fallback"}): ${log.join(", ")}`
      try {
        for (let step = 0; step < STEPS; step += 1) {
          if (h.restoring) {
            // A jump's restore is in flight: the earlier visit still shows and may change.
            if (random() < 0.5) {
              const tab = h.probe.store.boardTab === "posts" ? "lists" : "posts"
              log.push(`patch ${tab} (restoring)`)
              h.patch(tab)
            } else {
              log.push("deliver")
              h.deliver()
            }
          } else if (
            saves &&
            h.settled &&
            h.oracle.current.screen === "create-chore" &&
            h.oracle.index === h.oracle.screens.length - 1 &&
            extra() < 0.6
          ) {
            const screen = SCREENS[Math.floor(extra() * SCREENS.length)]
            log.push(`save to ${screen}`)
            totals.saved += 1
            h.finish(screen)
          } else if (!h.settled && random() < 0.4) {
            log.push("deliver")
            h.deliver()
          } else {
            // Traversals land within milliseconds, faster than a person taps. While the person's
            // own Back is in flight only the app acts (a refresh closing any sheet, a view change):
            // that is where Back races the app's own close (A). While only the app's own step is
            // in flight, the app may also open a sheet or redirect (B, D). The person's taps (the
            // close button, Back, Forward) wait until history is still.
            const personWaiting = h.fake.queue.some((t) => t.user)
            const action = personWaiting
              ? pick(["closeAny", "patch"] as const)
              : !h.settled
                ? pick(["closeAny", "patch", "open", "navigate"] as const)
                : pick([
                    "open",
                    "open",
                    "closeTop",
                    "closeAny",
                    "navigate",
                    "patch",
                    "back",
                    "back",
                    "forward",
                    "jump",
                    "draft",
                    "clearDraft",
                    "reload",
                  ] as const)
            const top = h.oracle.sheets.at(-1)
            if (action === "open" && h.oracle.sheets.length < 3) {
              log.push("open")
              h.open()
            } else if (action === "closeTop" && top !== undefined) {
              log.push("closeTop")
              h.close(top)
            } else if (action === "closeAny" && top !== undefined) {
              const id = pick(h.oracle.sheets)
              log.push(`appClose${id === top ? "Top" : "Lower"}`)
              h.close(id)
            } else if (action === "navigate") {
              const screen = pick(SCREENS)
              log.push(`navigate ${screen}`)
              h.navigate(screen)
            } else if (action === "patch") {
              const tab = h.probe.store.boardTab === "posts" ? "lists" : "posts"
              log.push(`patch ${tab}`)
              h.patch(tab)
            } else if (action === "back") {
              // Without the Navigation API, the person's Back can't be told from the app's own
              // traversal, so there it lands before anything else happens.
              log.push("back")
              h.pressBack()
              if (!navigationApi) h.drain()
            } else if (action === "forward" && h.oracle.sheets.length === 0) {
              log.push("forward")
              h.pressForward()
              if (!navigationApi) h.drain()
            } else if (
              action === "jump" &&
              h.oracle.sheets.length === 0 &&
              h.fake.entries.length > 1
            ) {
              // The history menu, onto any other entry: another visit of the same screen, or a
              // retired sheet entry (this load's or an earlier one's).
              let target = Math.floor(random() * (h.fake.entries.length - 1))
              if (target >= h.fake.index) target += 1
              log.push(`jump ${target}`)
              h.jump(target)
              if (!navigationApi) h.drain()
            } else if (action === "jump" && h.oracle.sheets.length > 0 && h.fake.index > 0) {
              // The history menu's Back with a sheet open (a view change made on it is only on the
              // sheet's entry yet): onto another of the visit's sheet entries, its screen's entry,
              // or any older one (another visit, an older unstamped sheet entry).
              let target = Math.floor(random() * h.fake.index)
              // Sometimes to the start of history, from another visit, and the app changes screen
              // before the jump lands (its entry write waits behind the app's step off the sheet's
              // entry, which the jump makes run off history). Only with the Navigation API: without
              // it, the person's jump can't be told from the app's own step then.
              let base = h.fake.index
              while (h.state(base)?.ddSheet !== undefined) base -= 1
              const navigateDuring = navigationApi && base > 0 && extra() < 0.25
              if (navigateDuring) target = 0
              log.push(`jump ${target} (sheet open)`)
              totals.jumpsWithSheet += 1
              if (isUnstampedSheet(h.state(target))) totals.unstampedWithSheet += 1
              h.jump(target)
              if (navigateDuring) {
                const screen = pick(SCREENS.filter((s) => s !== h.probe.store.screen))
                log.push(`navigate ${screen} (jump pending)`)
                totals.navigateDuringJump += 1
                h.navigateWhileJumpPending(screen)
              }
              if (!navigationApi) h.drain()
            } else if (action === "draft") {
              const title = `draft ${step}`
              log.push(title)
              h.startDraft(title)
            } else if (action === "clearDraft") {
              log.push("clearDraft")
              h.clearDraft()
            } else if (action === "reload" && h.oracle.sheets.length === 0) {
              log.push("reload")
              h.reload()
            }
          }
          if (h.settled) h.check(where())
        }
        h.drain()
        h.check(where())
        h.checkBackClosesAll(where())
        totals.sequences += 1
        totals.offHistory += h.fake.offHistory.length
        totals.jumps += log.filter((l) => l.startsWith("jump")).length
        totals.reloads += log.filter((l) => l === "reload").length
        totals.drafts += log.filter((l) => l.startsWith("draft")).length
        if (!navigationApi) expect(h.fake.offHistory, where()).toEqual([])
        // Only race A on the first entry: the app's step then runs off the start, never the end.
        for (const step of h.fake.offHistory)
          expect(step, where()).toMatch(/^app traversal -\d+ from \d+$/)
        expect(
          h.fake.offHistory.every((step) => {
            const [, delta, from] = step.match(/(-\d+) from (\d+)/)!
            return Number(from) + Number(delta) < 0
          }),
          where(),
        ).toBe(true)
      } finally {
        h.dispose()
        harness = null
      }
    }

    // Found by these sequences once history-menu jumps could pass open sheets: a jump onto an older
    // screen entry closed only the top sheet and kept the screen (10005), and a view change made
    // with a sheet open was lost when a jump went past its screen's entry (10199, 28, 8). And by a
    // 20,000-sequence sweep: the app closing sheets while such a jump was pending, onto an older
    // entry, sent a step that landed past the person's (3085), and a screen shown before that step
    // had landed took view changes meant for the visit being left (4904).
    // Since the app may also change screen while a jump to the start of history is pending, 28 and
    // 8 take that path too: the change's queued entry write must be dropped when the jump lands.
    it.each([
      [10005, false],
      [10199, false],
      [28, true],
      [8, true],
      [3085, true],
      [4904, true],
    ])("seed %i (Navigation API: %s)", (seed, navigationApi) => runSequence(seed, navigationApi))

    it(`${SEQUENCES} sequences with the Navigation API, popstates interleaved`, () => {
      for (let seed = 1; seed <= SEQUENCES; seed += 1) runSequence(seed, true)
    }, 120_000)

    it(`${SEQUENCES} sequences with forms that are saved`, () => {
      for (let seed = 1; seed <= SEQUENCES; seed += 1)
        runSequence(20_000 + seed, seed % 2 === 0, true)
    }, 120_000)

    it(`${SEQUENCES} sequences without the Navigation API`, () => {
      for (let seed = 1; seed <= SEQUENCES; seed += 1) runSequence(10_000 + seed, false)
    }, 120_000)
  })
})
