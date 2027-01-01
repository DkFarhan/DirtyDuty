/**
 * Back (Android or the browser) with a sheet open closes only that sheet (F56).
 *
 * Opening a sheet adds a history entry on the same URL, so Back lands on the screen's own entry.
 * The store's popstate handler asks {@link handleSheetPop} first: it closes the top sheet and the
 * screen stays. A sheet closed any other way (its own buttons, Escape, the backdrop) leaves a
 * retired entry, which the app takes back off with a history traversal of its own.
 *
 * The module keeps an explicit model of the entries this page wrote instead of guessing from
 * history.state at close time. Every entry it writes carries its position (ddPos), its identity
 * (ddEntry) and the screen visit it belongs to (ddOwner: a screen entry's own key, shared by the
 * sheet entries pushed on it), so each popstate says exactly where history now is, and the store
 * writes a visit's view only to that visit's entries. Positions compare only within a line
 * (ddLine): one starts at the tab's first entry of the app, or where the model re-bases on an entry
 * with no position. An earlier load's entries of the line (after a reload) are placed in the model
 * as history reaches them. Entries from before this scheme (no position) are stamped as history
 * reaches them: a screen entry as its own visit; a sheet entry (only a ddSheet marker) stays a
 * retired sheet entry, stepped off like any, and the app's step off it is placed where it was
 * aimed. From that model:
 *
 * - `anchor` is where the person logically is; the app keeps history on {@link topLive}(anchor),
 *   the highest entry at or below it that is a screen or a still-open sheet. Retired sheet entries
 *   are stepped over with one `history.go(delta)`, so none ever stands between the person and the
 *   previous screen.
 * - App traversals are counted in `flights`, one at a time (see {@link steer}). History writes (a sheet's entry, a screen's entry)
 *   wait while any is in flight ({@link afterSheetHistory}), because a traversal runs relative to
 *   wherever history is when it executes.
 * - A popstate is the person's when the Navigation API says it was user initiated; without that
 *   API the oldest app traversal is assumed to land first. The person's moves are read against the
 *   model: Back that exits an open sheet's entry closes that sheet (and any opened from it), Back
 *   that exits only retired entries changes nothing on screen (it raced the app's own cleanup), and
 *   Back or Forward across a screen entry is a screen change, shown once history settles. A
 *   history-menu jump with sheets open is read the same way: onto another visit's entry (placed or
 *   not), every sheet closes and that entry's screen shows; onto the shown visit's own entries, only
 *   the sheets whose entries it passed close. A visit's entry can be left behind by a view change
 *   made with a sheet open (only the current entry can be rewritten): the store keeps each visit's
 *   latest view itself (lib/chore-sync/visit-views.ts) and restores with that.
 * - A screen write first drops the open sheets' entries (the screen is changing under them), and
 *   a screen change by the person's Back or Forward drops screen writes still queued from before it.
 *
 * A screen entry never carries a sheet marker ({@link withoutSheetMarker}): a reload with a sheet
 * open would otherwise copy the old marker onto later screen entries.
 *
 * Known limit: traversals are relative, so when the person's Back (or a history-menu jump to the
 * start) races the app's own step on the very first entry of the tab, that step runs off the start
 * of history (a browser ignores it, or leaves the page if one came before). Browsers without the
 * Navigation API can't tell the person's Back from the app's step at all, so there such races
 * resolve as if the app's step landed first.
 * A retired sheet entry between two screens (only ever an older version's: this one retires them at
 * the top) turns Forward back, as any retired entry does; Back and the history menu pass it.
 * lib/sheet-history.test.tsx drives all of this through a fake History (test/fake-history.ts).
 */

type Sheet = {
  id: string
  close: () => void
  /** Position of its history entry; null until pushed, or once its entry was given up. */
  pos: number | null
  /** The screen changed under it: it no longer has (or gets) an entry. */
  detached: boolean
}

/** A history entry this page wrote, by its key: a screen's, or a sheet's (by id). */
type Entry = { key: string; sheet?: string }

type Op = {
  kind: "screen" | "sheet" | "other"
  status: "queued" | "done" | "dropped"
  run: () => void
}

/** The state keys holding an entry's position in this page's history, and its identity. */
const POS = "ddPos"
const KEY = "ddEntry"
/**
 * The state key naming the screen entry an entry belongs to: a screen entry's own key, inherited by
 * the sheet entries pushed on it. Writes meant for one visit of a screen go only to entries of
 * that visit, never to another visit of the same screen.
 */
const OWNER = "ddOwner"
/**
 * The state key naming the line of positions an entry's ddPos belongs to, as `<id>@<start>`.
 * Positions are comparable only within one line. A line starts at the tab's first entry of the
 * app (position 0), or where the model re-based on an entry with no position (written before
 * entries carried one), whose real distance from the others is unknown. Entries the model writes
 * join its current line.
 */
const LINE = "ddLine"
/** The line of entries stamped with a position before entries named their line. */
const BASE_LINE = "base@0"

const stack: Sheet[] = []
// Ids unique to this page load, so an entry left by an earlier load is never taken for a live one.
const loadId = Math.random().toString(36).slice(2, 10)
let nextId = 1
let nextKey = 1

function newKey() {
  return `${loadId}:e${nextKey++}`
}

let initialized = false
const entries = new Map<number, Entry>()
/**
 * The lowest entry the model places (the screen below an adopted retired sheet entry, at least):
 * the app never steers below it.
 */
let docMin = 0
/**
 * The model's line of positions (see {@link LINE}). Its start is the lowest position history is
 * known to hold: an earlier load's entries of the line may sit between it and {@link docMin}
 * after a reload, and only a traversal below it is taken to run off history.
 */
let line = BASE_LINE

function lineOf(state: unknown): string | undefined {
  if (posOf(state) === null) return undefined
  const value = (state as Record<string, unknown> | null)?.[LINE]
  return typeof value === "string" ? value : BASE_LINE
}

/** The current entry's index in the tab's history, from the Navigation API; null without it. */
function currentIndex(): number | null {
  const navigation = (window as unknown as { navigation?: { currentEntry?: { index?: unknown } } })
    .navigation
  const index = navigation?.currentEntry?.index
  return typeof index === "number" && index >= 0 ? index : null
}

function lineStart(of: string) {
  return Number(of.slice(of.lastIndexOf("@") + 1)) || 0
}
/**
 * The app is stepping off an unstamped retired sheet entry (one written before entries carried a
 * position): its step lands on an entry the model can't place either. {@link fromKey} is the
 * shown visit's key then, and {@link moved} whether the person moved onto that entry.
 */
let legacyStep: { fromKey: string | undefined; moved: boolean } | null = null
/**
 * Where the app's steps last written off as impossible were aimed (below the line's start): one
 * that lands after all (on an older entry below the line) is placed there.
 */
let strays: number[] = []
/** Where history is (the last popstate's or write's entry); null when unknown. */
let actual: number | null = null
/** Where the person logically is; history is kept on topLive(anchor). */
let anchor = 0
/** The screen entry the shown screen belongs to; null while its write is queued. */
let screenPos: number | null = null
/**
 * The key of the screen entry the person's move left (its screenPos was dropped), while no other
 * screen was written since: history settling back on that very entry shows nothing new.
 */
let leftKey: string | undefined
/** Deltas of app traversals whose popstate hasn't arrived, oldest first. */
let flights: number[] = []
let queue: Op[] = []
/** A person's Back or Forward moved history since it last settled. */
let moved = false
/** From the Navigation API's navigate event: was the coming popstate user initiated. */
let navigateUser: boolean | null = null
let navigationTarget: EventTarget | null = null

function posOf(state: unknown): number | null {
  const value = (state as Record<string, unknown> | null)?.[POS]
  return typeof value === "number" && Number.isInteger(value) ? value : null
}

function keyOf(state: unknown): string | undefined {
  const value = (state as Record<string, unknown> | null)?.[KEY]
  return typeof value === "string" ? value : undefined
}

function ownerOf(state: unknown): string | undefined {
  const value = (state as Record<string, unknown> | null)?.[OWNER]
  return typeof value === "string" ? value : undefined
}

/**
 * The screen visit {@link state}'s entry belongs to (its owner key), or null for an entry this
 * page can't place. The store binds a view to its visit with it.
 */
export function entryOwner(state: unknown): string | null {
  return ownerOf(state) ?? null
}

function sheetIdOf(state: unknown): string | undefined {
  const id = (state as { ddSheet?: unknown } | null)?.ddSheet
  return typeof id === "string" || typeof id === "number" ? String(id) : undefined
}

function onNavigate(event: Event) {
  const e = event as Event & { navigationType?: string; userInitiated?: boolean }
  if (e.navigationType === "traverse") navigateUser = Boolean(e.userInitiated)
}

function listenToNavigation() {
  const navigation = (window as unknown as { navigation?: EventTarget }).navigation
  if (navigation === navigationTarget) return
  navigationTarget?.removeEventListener("navigate", onNavigate)
  navigationTarget =
    navigation && typeof navigation.addEventListener === "function" ? navigation : null
  navigationTarget?.addEventListener("navigate", onNavigate)
}

/** Takes the current entry as the base of the model, stamping it with a position if it has none. */
function adoptCurrent(fallbackPos: number) {
  const state = window.history.state
  const sheet = sheetIdOf(state)
  let pos = posOf(state)
  let key = keyOf(state)
  const owner = ownerOf(state)
  const named = (state as Record<string, unknown> | null)?.[LINE] !== undefined
  // An entry with no position starts a line of its own, whose start is the tab's first entry when
  // the Navigation API gives the entry's index (else, conservatively, the entry itself). A stamped
  // entry keeps its line.
  line = pos === null ? `${newKey()}@${fallbackPos - (currentIndex() ?? 0)}` : lineOf(state)!
  // A screen entry owns itself; a sheet entry's owner is the screen it was pushed on.
  if (pos === null || key === undefined || !named || (sheet === undefined && owner === undefined)) {
    pos ??= fallbackPos
    key ??= newKey()
    const stamp: Record<string, unknown> = { [POS]: pos, [KEY]: key, [LINE]: line }
    if (sheet === undefined && owner === undefined) stamp[OWNER] = key
    window.history.replaceState({ ...(state ?? {}), ...stamp }, "")
  }
  entries.clear()
  // A sheet entry keeps its sheet, open or not: one whose sheet is gone (an earlier load's) is
  // retired, and the entry below it (not written by this page) counts as where to step off to.
  entries.set(pos, sheet !== undefined ? { key, sheet } : { key })
  docMin = sheet !== undefined ? pos - 1 : pos
  actual = pos
  anchor = pos
  return pos
}

function ensureInit() {
  if (initialized || typeof window === "undefined") return
  initialized = true
  listenToNavigation()
  screenPos = baseOf(adoptCurrent(0))
  steer()
}

/**
 * Starts the model from the current entry (the store calls it once its own entry is written, on
 * mount). Idempotent apart from re-reading the current entry. Traversals already in flight (a
 * sheet closed as an earlier provider unmounted) are kept: they still land, and are the app's.
 */
export function initSheetHistory() {
  if (typeof window === "undefined") return
  initialized = true
  listenToNavigation()
  screenPos = baseOf(adoptCurrent(posOf(window.history.state) ?? 0))
  steer()
}

function maxPos() {
  let max = docMin
  for (const pos of entries.keys()) if (pos > max) max = pos
  return max
}

function isLive(pos: number) {
  const entry = entries.get(pos)
  if (!entry?.sheet) return true // a screen's entry, or one this page didn't write
  return stack.some((s) => s.id === entry.sheet && s.pos === pos && !s.detached)
}

/** The highest entry at or below {@link pos} that a person should stand on. */
function topLive(pos: number) {
  let p = pos
  while (p > docMin && !isLive(p)) p -= 1
  return p
}

/** The screen entry {@link pos} belongs to. */
function baseOf(pos: number) {
  let p = pos
  while (p > docMin && entries.get(p)?.sheet !== undefined) p -= 1
  return p
}

function settled() {
  return flights.length === 0
}

/**
 * Moves history onto topLive(anchor), once no app traversal is in flight: Chromium resolves a
 * traversal against the entry it is already heading to, and drops one issued while another of the
 * page's own is pending (history.go(-1) then go(+1) ends one entry back). So one step at a time.
 */
function steer() {
  if (!settled() || actual === null) return
  const target = topLive(anchor)
  if (target === actual) return
  flights.push(target - actual)
  window.history.go(target - actual)
}

function flush() {
  while (settled() && queue.length > 0) {
    const op = queue.shift()!
    if (op.status !== "queued") continue
    op.status = "done"
    op.run()
  }
}

function schedule(op: Op) {
  if (settled()) {
    op.status = "done"
    op.run()
  } else {
    queue.push(op)
  }
  return op
}

/** A fresh position for a history write on top of the current entry. */
function pushPos() {
  if (actual === null) adoptCurrent(maxPos() + 1000)
  const pos = actual! + 1
  for (const p of [...entries.keys()]) if (p >= pos) entries.delete(p)
  return pos
}

/** Runs {@link write} now, or once the app's own history traversals have landed. */
export function afterSheetHistory(write: () => void) {
  if (typeof window === "undefined") return
  ensureInit()
  schedule({ kind: "other", status: "queued", run: write })
}

/** {@link state} without a sheet marker, for an entry that belongs to a screen. */
export function withoutSheetMarker(state: unknown): Record<string, unknown> {
  if (!state || typeof state !== "object") return {}
  const rest = { ...(state as Record<string, unknown>) }
  if (rest.ddSheet !== undefined) {
    // It becomes a screen's entry (a reload with a sheet open): not the sheet's screen's visit.
    delete rest.ddSheet
    delete rest[KEY]
    delete rest[OWNER]
  }
  return rest
}

/**
 * A queued or written screen entry: {@link pending} while it still waits to be written, and the
 * {@link owner} key its visit's entries carry (known at once, so the visit can be named early).
 */
export type ScreenWrite = { pending: () => boolean; owner: string | null }

/**
 * Writes a screen's history entry (push or replace), with the state {@link build} returns when the
 * write happens: a screen change queued behind the app's own traversals still lands in order, and
 * with what its screen shows by then. The open sheets' entries are dropped first: the screen is
 * changing under them. For a push, {@link leave} may first rewrite the entry being left (with
 * the view it was left with: one changed while a sheet was open is only on the sheet's entry).
 */
export function writeScreenEntry(
  mode: "push" | "replace",
  build: () => Record<string, unknown>,
  url?: () => string | undefined,
  leave?: (state: unknown) => Record<string, unknown> | null,
): ScreenWrite {
  if (typeof window === "undefined") return { pending: () => false, owner: null }
  ensureInit()
  // A new visit (a replace too: another screen's, or another record's, in that entry).
  const key = newKey()
  for (const sheet of stack) {
    sheet.detached = true
    sheet.pos = null
  }
  screenPos = null
  leftKey = undefined
  steer()
  const op = schedule({
    kind: "screen",
    status: "queued",
    run: () => {
      const left = mode === "push" ? leave?.(window.history.state) : null
      if (left) window.history.replaceState(left, "")
      const pos = mode === "push" ? pushPos() : (actual ?? adoptCurrent(maxPos() + 1000))
      const state = {
        ...withoutSheetMarker(window.history.state),
        ...build(),
        [POS]: pos,
        [KEY]: key,
        [OWNER]: key,
        [LINE]: line,
      }
      entries.set(pos, { key })
      const address = url?.()
      if (mode === "push") window.history.pushState(state, "", address)
      else window.history.replaceState(state, "", address)
      actual = anchor = screenPos = pos
    },
  })
  return { pending: () => op.status === "queued", owner: key }
}

/** The sheet marker of a saved form's entry: no sheet has this id, so the entry is a retired one. */
const SAVED_FORM = "saved-form"

/**
 * Takes the shown screen's entry out of the history, for a form that was saved: the app steps to
 * the entry below it, {@link owner}'s, which is shown already. Forward onto it steps back off it, as with the entry
 * of a closed sheet.
 */
export function retireScreenEntry(owner: string) {
  if (typeof window === "undefined") return
  ensureInit()
  for (const sheet of stack) {
    sheet.detached = true
    sheet.pos = null
  }
  screenPos = null
  leftKey = undefined
  steer()
  schedule({
    kind: "screen",
    status: "queued",
    run: () => {
      const pos = actual ?? adoptCurrent(maxPos() + 1000)
      const key = keyOf(window.history.state) ?? newKey()
      window.history.replaceState(
        {
          ...window.history.state,
          ddSheet: SAVED_FORM,
          [POS]: pos,
          [KEY]: key,
          [OWNER]: owner,
          [LINE]: line,
        },
        "",
      )
      entries.set(pos, { key, sheet: SAVED_FORM })
      docMin = Math.min(docMin, pos - 1)
      anchor = pos
      screenPos = baseOf(pos)
      steer()
    },
  })
}

/** True when no app traversal is in flight and no history write waits. */
export function sheetHistorySettled() {
  return settled() && queue.length === 0
}

/**
 * Registers an open sheet: adds its history entry and returns the function to call when it
 * closes. {@link close} is what Back does (the sheet's own close).
 */
export function openSheetEntry(close: () => void): () => void {
  if (typeof window === "undefined") return () => {}
  ensureInit()
  const sheet: Sheet = { id: `${loadId}:${nextId++}`, close, pos: null, detached: false }
  stack.push(sheet)
  schedule({
    kind: "sheet",
    status: "queued",
    run: () => {
      // Still open and on its screen (it may have closed before a pending traversal landed).
      if (!stack.includes(sheet) || sheet.detached) return
      const pos = pushPos()
      const key = newKey()
      entries.set(pos, { key, sheet: sheet.id })
      window.history.pushState(
        { ...window.history.state, ddSheet: sheet.id, [POS]: pos, [KEY]: key, [LINE]: line },
        "",
        window.location.href,
      )
      sheet.pos = pos
      actual = anchor = pos
    },
  })
  return () => {
    const index = stack.indexOf(sheet)
    if (index === -1) return // closed by Back: nothing more to do
    stack.splice(index, 1)
    // Its entry is retired now; history steps off it once nothing above it is open.
    steer()
  }
}

/** Closes stack[from..] top first. */
function closeFrom(from: number) {
  const closing = stack.splice(from)
  for (let i = closing.length - 1; i >= 0; i -= 1) closing[i].close()
}

/** A screen change by the person's own Back or Forward: what was queued for the old one goes. */
function leaveScreen() {
  for (const op of queue) if (op.kind !== "other") op.status = "dropped"
  queue = queue.filter((op) => op.status === "queued")
  for (const sheet of stack) {
    sheet.detached = true
    sheet.pos = null
  }
  if (screenPos !== null) leftKey = entries.get(screenPos)?.key
  screenPos = null
}

/** The person moved history from {@link before} to {@link landed}. */
function personMoved(landed: number, before: number) {
  moved = true
  // Measured from where they logically were: history may be off it (overshot below by a race).
  const target = topLive(anchor)
  const shift = before < target ? target - before : 0
  const to = landed + shift
  const from = before + shift
  if (to === from) return
  const lo = Math.min(to, from)
  const hi = Math.max(to, from)
  let crossesScreen = false
  for (let p = lo + 1; p <= hi; p += 1) {
    if (entries.get(p)?.sheet === undefined) crossesScreen = true
  }
  if (to < from) {
    // Back: sheets whose entries it exited close, with any opened from them.
    const lowest = stack.findIndex((s) => s.pos !== null && s.pos > to)
    if (lowest !== -1) {
      closeFrom(lowest)
      anchor = to
      if (crossesScreen) leaveScreen()
      return
    }
    if (crossesScreen) {
      if (stack.length > 0) {
        // A sheet without an entry yet is on top: Back closes it, and the screen stays.
        closeFrom(stack.length - 1)
        return
      }
      anchor = to
      leaveScreen()
      return
    }
    // It only exited retired entries (it raced the app's own cleanup): nothing changes on screen.
    anchor = to
    return
  }
  // Forward never reopens a sheet: onto a retired entry it steps back off it.
  anchor = to
  if (crossesScreen) leaveScreen()
}

/** Projects the app traversals still in flight from {@link from}; drops any that would be no-ops. */
function dropImpossibleFlights(from: number) {
  let p = from
  const top = maxPos()
  strays = []
  flights = flights.filter((delta) => {
    const next = p + delta
    if (next < Math.min(lineStart(line), docMin) || next > top) {
      strays.push(next)
      return false
    }
    p = next
    return true
  })
}

/**
 * For the app's popstate handler, with the destination entry's state: true when the screen must
 * stay (a sheet closed, or the app's own traversal), false when the app should show the screen of
 * {@link state} (history settled on another screen's entry after the person's Back or Forward).
 */
export function handleSheetPop(state: unknown): boolean {
  ensureInit()
  let landed = posOf(state)
  // The Navigation API says whose traversal this is; without it, the oldest app traversal is taken
  // to land first. (An app traversal can also arrive after it was written off as impossible, when a
  // push since made it possible: the app then steers back.)
  const user = navigateUser ?? flights.length === 0
  navigateUser = null
  const before = actual
  const stray = !user && flights.length === 0 ? strays.shift() : undefined
  const flight = !user && flights.length > 0 ? flights.shift() : undefined
  const aimed = stray ?? (flight !== undefined && before !== null ? before + flight : undefined)
  if (aimed !== undefined && (landed === null || lineOf(state) !== line)) {
    // The app's own step (or one written off as running below the line, landing after all) landed
    // on an entry the line doesn't hold (written before entries carried a position): it is where
    // the step was aimed.
    // It keeps its identity and visit, if it has them (an entry of another line).
    const sheet = sheetIdOf(state)
    const key = keyOf(state) ?? newKey()
    const stamp: Record<string, unknown> = { [POS]: aimed, [KEY]: key, [LINE]: line }
    if (sheet === undefined && ownerOf(state) === undefined) stamp[OWNER] = key
    state = { ...(state as Record<string, unknown> | null), ...stamp }
    window.history.replaceState(state, "")
    entries.set(aimed, sheet !== undefined ? { key, sheet } : { key })
    docMin = Math.min(docMin, sheet !== undefined ? aimed - 1 : aimed)
    landed = aimed
  }
  actual = landed
  // The app's step off an unstamped retired sheet entry, landing (a move of the person's cancels it).
  const legacyLanding = user ? null : legacyStep
  legacyStep = null

  const key = keyOf(state)
  if (
    landed !== null &&
    key !== undefined &&
    before !== null &&
    legacyLanding === null &&
    lineOf(state) === line &&
    !entries.has(landed)
  ) {
    // An earlier load's entry of the model's line, outside the model (below the entry the page
    // reloaded on, or ahead of it): place it. One of another line can't be placed: re-base on it. A sheet entry's sheet went with that load, so it is retired and stepped off
    // like any, to the entry below it. A screen entry written before entries named their visit
    // becomes its own visit (history is on it, so it can be stamped).
    const sheet = sheetIdOf(state)
    entries.set(landed, sheet !== undefined ? { key, sheet } : { key })
    docMin = Math.min(docMin, sheet !== undefined ? landed - 1 : landed)
    if (sheet === undefined && ownerOf(state) === undefined) {
      window.history.replaceState({ ...(state as Record<string, unknown>), [OWNER]: key }, "")
    }
  }
  if (
    landed === null ||
    entries.get(landed)?.key !== key ||
    (before === null && user) ||
    legacyLanding !== null
  ) {
    // An entry this page can't place (unstamped, or not the one the model holds there): take it as
    // the new base (stamped, a screen entry as its own visit) and fall back to the simple rule.
    const fromKey = screenPos !== null ? entries.get(screenPos)?.key : undefined
    if (landed !== null && entries.get(landed)?.key === key && lineOf(state) === line) {
      // The app's step off an older sheet entry, placed in the line: keep the model.
      actual = anchor = landed
    } else adoptCurrent(maxPos() + 1000)
    if (user) {
      // The person's move onto an entry outside the model leaves the shown visit: screen and sheet
      // writes queued for it are superseded, whether or not an app step can still land (one run
      // now would push over Forward history, onto a screen that isn't shown).
      for (const op of queue) if (op.kind !== "other") op.status = "dropped"
      queue = queue.filter((op) => op.status === "queued")
      // App steps sent while the move was pending (a sheet closing) run from where it landed: one
      // that ran off history there does nothing, and never lands.
      dropImpossibleFlights(actual!)
    }
    if (user && !settled()) {
      // The others still land, from here: they were aimed at entries the person has left, so the
      // move left the shown visit with its sheets. Once they land (placed as the app's own steps),
      // history is steered back onto this entry (or off it, if retired), and its screen shows
      // when history settles, as after any move of the person's.
      closeFrom(0)
      screenPos = null
      leftKey = fromKey
      moved = true
      return true
    }
    const onRetired = actual !== null && entries.get(actual)?.sheet !== undefined
    if (user && stack.length > 0) {
      if (!onRetired) {
        // Onto a screen entry the model can't place: another visit's (the shown visit's own entry
        // and its sheets' are all placed), so the move passed every open sheet's entry and the
        // shown screen's (a history-menu jump with a sheet open). As with no sheet open, those
        // sheets close and that entry's screen shows: history can't be steered back, as the model
        // re-based on it. (One-step Back off a sheet's entry lands on its screen's, placed.)
        closeFrom(0)
        flush()
        screenPos = actual
        return false
      }
      // Onto an unstamped sheet entry: an older one, never this page's, so the move exited every
      // open sheet's entry (on top of history) and those sheets close, as Back past them does (the
      // top one at least: a sheet still waiting for its entry). The entry is retired, so history
      // steps off it below rather than staying on it.
      const lowest = stack.findIndex((s) => s.pos !== null)
      closeFrom(lowest === -1 ? stack.length - 1 : lowest)
    }
    if (onRetired) {
      // An unstamped sheet entry (written before entries carried a position): its sheet is gone,
      // so it is retired and stepped off, to the entry below it, like any.
      legacyStep = {
        fromKey: legacyLanding?.fromKey ?? fromKey,
        moved: user || (legacyLanding?.moved ?? false),
      }
      steer()
      return true
    }
    if (legacyLanding !== null) {
      // Stepped off it: the entry below is shown, unless it is the visit already showing or a
      // screen change waits to be written.
      const restore =
        legacyLanding.moved &&
        keyOf(window.history.state) !== legacyLanding.fromKey &&
        !queue.some((op) => op.kind === "screen" && op.status === "queued")
      screenPos = actual
      flush()
      return !restore
    }
    flush()
    if (!user) return true
    screenPos = actual
    return false
  }

  if (user && before !== null) {
    personMoved(landed, before)
    dropImpossibleFlights(landed)
  }
  steer()
  if (!settled()) return true

  let restore = false
  if (moved) {
    moved = false
    const base = baseOf(landed)
    if (!queue.some((op) => op.kind === "screen" && op.status === "queued") && base !== screenPos) {
      // Back on the entry it left (across entries the model couldn't place): the same visit.
      restore = screenPos !== null || leftKey === undefined || entries.get(base)?.key !== leftKey
      screenPos = base
    }
  }
  flush()
  return !restore
}

/** Tests only: the ids (as their entries' ddSheet) of open sheets that have an entry. */
export function openSheetEntryIds() {
  return stack.filter((s) => s.pos !== null && !s.detached).map((s) => s.id)
}

/** Tests only: forget every sheet, the model and anything pending. */
export function resetSheetHistory() {
  stack.length = 0
  entries.clear()
  flights = []
  queue = []
  moved = false
  legacyStep = null
  leftKey = undefined
  strays = []
  line = BASE_LINE
  navigateUser = null
  navigationTarget?.removeEventListener("navigate", onNavigate)
  navigationTarget = null
  initialized = false
  actual = null
  anchor = 0
  screenPos = null
  docMin = 0
}
