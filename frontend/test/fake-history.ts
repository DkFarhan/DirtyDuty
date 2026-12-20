/**
 * A fake window.history for driving sheet history (F56) deterministically. Writes (pushState,
 * replaceState) apply at once, as in a browser; traversals (back, forward, go, and the person's
 * own Back and Forward) wait in one FIFO queue until the test delivers them, then fire popstate.
 * As in Chromium, a traversal is resolved when it is issued, against the target of the one already
 * pending (or the current entry), and one that would run off history is dropped right then. With
 * {@link navigationApi}, a Navigation API `navigate` event saying whether the traversal was user
 * initiated comes first (in Chromium the person's Back is user initiated and the page's history.go
 * is not, even inside a key press), and `navigation.currentEntry.index` gives the entry's index.
 */
type Entry = { state: unknown; url: string }
type Traversal = { delta: number; target: number; user: boolean }

export class FakeHistory {
  entries: Entry[]
  index = 0
  queue: Traversal[] = []
  /**
   * Things the app must never do: a reload, or a traversal while one of its own is still pending
   * (Chromium resolves it against the pending one's target, and may drop it).
   */
  violations: string[] = []
  /**
   * App traversals that ran off either end of history (a browser does nothing there, or leaves the
   * page). Only the person's Back racing the app's own step can cause one: see the test.
   */
  offHistory: string[] = []
  scrollRestoration: ScrollRestoration = "auto"
  private navigation: EventTarget | null

  constructor(navigationApi: boolean) {
    this.entries = [{ state: null, url: window.location.href }]
    this.navigation = navigationApi ? new EventTarget() : null
    // navigation.currentEntry.index: the current entry's index in the tab's history.
    if (this.navigation) {
      Object.defineProperty(this.navigation, "currentEntry", {
        get: () => ({ index: this.index }),
      })
    }
  }

  get state() {
    return structuredClone(this.entries[this.index].state)
  }

  get length() {
    return this.entries.length
  }

  pushState(state: unknown, _title: string, url?: string | URL | null) {
    this.entries.splice(this.index + 1)
    this.entries.push({ state: structuredClone(state), url: String(url ?? this.current.url) })
    this.index += 1
  }

  replaceState(state: unknown, _title: string, url?: string | URL | null) {
    this.entries[this.index] = {
      state: structuredClone(state),
      url: String(url ?? this.current.url),
    }
  }

  back() {
    this.go(-1)
  }

  forward() {
    this.go(1)
  }

  go(delta = 0) {
    if (delta === 0) {
      this.violations.push("the app reloaded the page")
      return
    }
    if (this.queue.some((t) => !t.user)) {
      this.violations.push(`app traversal ${delta} sent while another of its own was pending`)
    }
    this.enqueue(delta, false)
  }

  /** The person's own Back (-1), Forward (+1) or a menu jump; false when it goes nowhere. */
  press(delta: number) {
    return this.enqueue(delta, true)
  }

  private enqueue(delta: number, user: boolean) {
    const from = this.queue.at(-1)?.target ?? this.index
    const target = from + delta
    if (target < 0 || target >= this.entries.length) {
      // A browser does nothing (or leaves the page) and fires no popstate.
      if (!user) this.offHistory.push(`app traversal ${delta} from ${from}`)
      return false
    }
    this.queue.push({ delta, target, user })
    return true
  }

  /** Delivers the oldest queued traversal; false when none was queued. */
  deliver() {
    const next = this.queue.shift()
    if (!next) return false
    this.index = next.target
    if (this.navigation) {
      const event = Object.assign(new Event("navigate"), {
        navigationType: "traverse",
        userInitiated: next.user,
      })
      this.navigation.dispatchEvent(event)
    }
    window.dispatchEvent(new PopStateEvent("popstate", { state: this.state }))
    return true
  }

  private get current() {
    return this.entries[this.index]
  }

  /** Puts this fake (and its Navigation API stub) on window; returns the undo. */
  install() {
    Object.defineProperty(window, "history", { configurable: true, value: this })
    Object.defineProperty(window, "navigation", {
      configurable: true,
      value: this.navigation ?? undefined,
    })
    return () => {
      delete (window as unknown as Record<string, unknown>).history
      delete (window as unknown as Record<string, unknown>).navigation
    }
  }
}

/** A small seeded PRNG (mulberry32), so randomized sequences replay exactly. */
export function seededRandom(seed: number) {
  let a = seed >>> 0
  return () => {
    a = (a + 0x6d2b79f5) >>> 0
    let t = a
    t = Math.imul(t ^ (t >>> 15), t | 1)
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61)
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}
