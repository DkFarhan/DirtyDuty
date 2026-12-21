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
import { FakeHistory, seededRandom } from "@/test/fake-history"
import { resetSheetHistory } from "./sheet-history"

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
type Visit = { screen: string; tab: Tab; draft: string | null }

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
    this.screens.push({ screen, tab: this.current.tab, draft: this.liveDraft })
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

/** A press: Back (the sheet on top then, if any), Forward, or a history-menu jump to a visit. */
type Press = number | undefined | "forward" | "stay" | { jump: number }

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
    act(() => this.probe.store.navigate(screen))
    this.oracle.navigate(screen)
  }

  patch(tab: Tab) {
    act(() => this.probe.store.setBoardTab(tab))
    if (!this.restoring) this.oracle.current.tab = tab
  }

  startDraft(title: string) {
    act(() => this.probe.store.startChoreDraft({ title, returnTo: "board" }))
    this.oracle.startDraft(title)
  }

  /** The form clears its draft on the way out, unrecorded, so Back reopens it. */
  clearDraft() {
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

  /** The history menu: straight to entry {@link target}, with no sheet open. */
  jump(target: number) {
    const delta = target - this.fake.index
    let base = target
    while (this.state(base)?.ddSheet !== undefined) base -= 1
    const visit = this.screenEntries().findIndex((s) => s.index === base)
    if (this.fake.press(delta)) this.presses.push({ jump: visit })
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
      const shown = this.oracle.index
      const press = this.presses.shift()
      if (press === "stay") {
        // Forward onto a retired entry: nothing changes.
      } else if (press === "forward") this.oracle.forward()
      else if (typeof press === "object") {
        // Onto the shown visit's own retired entry: the app steps off it, and nothing is shown anew.
        if (press.jump !== this.oracle.index) this.oracle.show(press.jump)
      } else this.oracle.back(press)
      // Another visit, shown once the app's step off a retired entry lands (a jump, or Back onto
      // an older version's sheet entry): until then the visit being left still shows.
      if (this.oracle.index !== shown && !this.settled) this.restoring = true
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
      } else if (stamped && typeof state.ddSheet === "string") {
        // (An older sheet entry, stamped as history reached it, belongs to no known visit.)
        expect(state.ddOwner, at(`sheet entry at ${index} belongs to its visit`)).toBe(owner)
      }
    })

    // Screen entries: none lost or added except by the person, each with its own view.
    const screens = this.screenEntries().map(({ index, state }) => ({
      index,
      screen: state?.ddScreen,
      tab: state?.ddView?.boardTab,
      draft: state?.ddView?.choreDraft?.title ?? null,
    }))
    expect(
      screens.map((s) => s.screen),
      at("screen entries"),
    ).toEqual(oracle.screens.map((s) => s.screen))
    let base = fake.index
    while (this.state(base)?.ddSheet !== undefined) base -= 1
    const baseIndex = screens.findIndex((s) => s.index === base)
    expect(baseIndex, at("history is on the person's screen")).toBe(oracle.index)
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

  describe("randomized sequences", () => {
    const SEQUENCES = 300
    const STEPS = 40
    const totals = {
      sequences: 0,
      offHistory: 0,
      jumps: 0,
      reloads: 0,
      drafts: 0,
      unstampedWithSheet: 0,
      withOlderHistory: 0,
    }

    afterAll(() => {
      // How many ran, and how often the person's Back raced the app's own step at the very start
      // of history (the app's step then runs off it; a browser does nothing there).
      console.log(`sheet history: ${totals.sequences} randomized sequences passed`, totals)
    })

    function runSequence(seed: number, navigationApi: boolean) {
      resetSheetHistory()
      nextSheetId = 1
      const random = seededRandom(seed)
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
      /** A history-menu jump made with a sheet open is in flight. */
      let sheetJump = false
      const where = () =>
        `seed ${seed} (${navigationApi ? "Navigation API" : "fallback"}): ${log.join(", ")}`
      try {
        for (let step = 0; step < STEPS; step += 1) {
          if (h.settled) sheetJump = false
          if (sheetJump) {
            log.push("deliver")
            h.deliver()
          } else if (h.restoring) {
            // A jump's restore is in flight: the earlier visit still shows and may change.
            if (random() < 0.5) {
              const tab = h.probe.store.boardTab === "posts" ? "lists" : "posts"
              log.push(`patch ${tab} (restoring)`)
              h.patch(tab)
            } else {
              log.push("deliver")
              h.deliver()
            }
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
            } else if (action === "jump" && h.oracle.sheets.length > 0) {
              // The history menu's Back with a sheet open, past the shown screen's entry, onto an
              // older, unstamped sheet entry (written before entries carried a position).
              // Only once the screen's entry holds the view shown, with no view change while the
              // jump is in flight: a change made with a sheet open is on the sheet's entry until
              // history settles back on the screen's, which this jump never does (a known limit).
              let base = h.fake.index
              while (h.state(base)?.ddSheet !== undefined) base -= 1
              const entryView = h.state(base)?.ddView
              const viewOnEntry =
                entryView?.boardTab === h.probe.store.boardTab &&
                (entryView?.choreDraft?.title ?? null) === h.oracle.current.draft
              const targets = h.fake.entries.flatMap((_, index) =>
                index < base && isUnstampedSheet(h.state(index)) ? [index] : [],
              )
              if (viewOnEntry && targets.length > 0) {
                const target = pick(targets)
                log.push(`jump ${target} (sheet open)`)
                totals.unstampedWithSheet += 1
                sheetJump = true
                h.jump(target)
                if (!navigationApi) h.drain()
              }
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

    it(`${SEQUENCES} sequences with the Navigation API, popstates interleaved`, () => {
      for (let seed = 1; seed <= SEQUENCES; seed += 1) runSequence(seed, true)
    }, 120_000)

    it(`${SEQUENCES} sequences without the Navigation API`, () => {
      for (let seed = 1; seed <= SEQUENCES; seed += 1) runSequence(10_000 + seed, false)
    }, 120_000)
  })
})
