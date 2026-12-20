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

/** What the person should see and have in history, from what they did. */
class Oracle {
  screens: { screen: string; tab: Tab }[] = [{ screen: "dashboard", tab: "posts" }]
  index = 0
  sheets: number[] = []

  get current() {
    return this.screens[this.index]
  }

  navigate(screen: string) {
    if (screen === this.current.screen) return
    this.screens.splice(this.index + 1)
    this.screens.push({ screen, tab: this.current.tab })
    this.index += 1
    this.sheets = []
  }

  /** A sheet's entry is a push: like any, it ends Forward history. */
  open(id: number) {
    this.screens.splice(this.index + 1)
    this.sheets.push(id)
  }

  /**
   * The person's Back as it lands: {@link pressedOn} is the sheet on top when they pressed. If the
   * app closed that sheet meanwhile, the Back is spent on it and nothing else changes.
   */
  back(pressedOn: number | undefined) {
    if (pressedOn !== undefined && !this.sheets.includes(pressedOn)) return
    if (this.sheets.length > 0) this.sheets.pop()
    else if (this.index > 0) this.index -= 1
  }

  forward() {
    if (this.sheets.length === 0 && this.index < this.screens.length - 1) this.index += 1
  }
}

type State = {
  ddScreen?: string
  ddSheet?: string
  ddView?: { boardTab?: Tab }
} | null

class Harness {
  fake: FakeHistory
  probe = {} as Probe
  oracle = new Oracle()
  /** The person's queued Back (the sheet on top then, if any) or Forward ("forward"), in order. */
  presses: (number | undefined | "forward")[] = []
  private uninstall: () => void

  constructor(navigationApi: boolean) {
    this.fake = new FakeHistory(navigationApi)
    this.uninstall = this.fake.install()
    // StrictMode, as in development: every sheet opens, closes and opens again at once.
    render(
      <StrictMode>
        <ChoreSyncProvider initialScreen="dashboard">
          <App probe={this.probe} />
        </ChoreSyncProvider>
      </StrictMode>,
    )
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
    this.oracle.current.tab = tab
  }

  open() {
    let id = 0
    act(() => {
      id = this.probe.open()
    })
    this.oracle.open(id)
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

  pressForward() {
    if (this.fake.press(1)) this.presses.push("forward")
  }

  deliver() {
    const next = this.fake.queue[0]
    if (!next) return
    act(() => {
      this.fake.deliver()
    })
    if (!next.user) return
    const press = this.presses.shift()
    if (press === "forward") this.oracle.forward()
    else this.oracle.back(press)
    // Traversals already queued behind the person's run right after it in a browser, before any
    // later tap could happen (an app step it made impossible does nothing then, not later).
    for (let behind = this.fake.queue.length; behind > 0 && !this.settled; behind -= 1) {
      this.deliver()
    }
  }

  drain() {
    for (let i = 0; i < 100 && !this.settled; i += 1) this.deliver()
    expect(this.settled, "history never settled").toBe(true)
  }

  state(index = this.fake.index) {
    return this.fake.entries[index].state as State
  }

  /** The invariants, for a settled step. */
  check(where: string) {
    const { fake, probe, oracle } = this
    const at = (label: string) => `${where}: ${label}`
    expect(fake.violations, at("browser violations")).toEqual([])

    // The rendered app matches what the person did.
    expect(probe.store.screen, at("screen")).toBe(oracle.current.screen)
    expect(probe.store.boardTab, at("view")).toBe(oracle.current.tab)
    expect(probe.sheets, at("open sheets")).toEqual(oracle.sheets)

    // The rendered screen and view match the current entry.
    const current = this.state()
    expect(current?.ddScreen, at("current entry's screen")).toBe(probe.store.screen)
    expect(current?.ddView?.boardTab, at("current entry's view")).toBe(probe.store.boardTab)

    // Screen entries: none lost or added except by the person, each with its own view.
    const screens: { index: number; screen?: string; tab?: Tab }[] = []
    fake.entries.forEach((entry, index) => {
      const state = entry.state as State
      if (state?.ddSheet === undefined) {
        screens.push({ index, screen: state?.ddScreen, tab: state?.ddView?.boardTab })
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
    screens.forEach((s, i) => {
      // With a sheet open, the screen's newest view is on the sheet's entry (checked above).
      if (i === baseIndex && oracle.sheets.length > 0) return
      expect(s.tab, at(`view on screen entry ${i}`)).toBe(oracle.screens[i].tab)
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
function start(navigationApi = true) {
  harness = new Harness(navigationApi)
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

  describe("randomized sequences", () => {
    const SEQUENCES = 300
    const STEPS = 40
    const totals = { sequences: 0, offHistory: 0 }

    afterAll(() => {
      // How many ran, and how often the person's Back raced the app's own step at the very start
      // of history (the app's step then runs off it; a browser does nothing there).
      console.log(`sheet history: ${totals.sequences} randomized sequences passed`, totals)
    })

    function runSequence(seed: number, navigationApi: boolean) {
      resetSheetHistory()
      nextSheetId = 1
      const h = start(navigationApi)
      const random = seededRandom(seed)
      const pick = <T,>(items: readonly T[]) => items[Math.floor(random() * items.length)]
      const log: string[] = []
      const where = () =>
        `seed ${seed} (${navigationApi ? "Navigation API" : "fallback"}): ${log.join(", ")}`
      try {
        for (let step = 0; step < STEPS; step += 1) {
          if (!h.settled && random() < 0.4) {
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
            }
          }
          if (h.settled) h.check(where())
        }
        h.drain()
        h.check(where())
        h.checkBackClosesAll(where())
        totals.sequences += 1
        totals.offHistory += h.fake.offHistory.length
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
