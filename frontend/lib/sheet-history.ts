/**
 * Back (Android or the browser) with a sheet open closes only that sheet (F56).
 *
 * Opening a sheet adds a history entry on the same URL, so Back lands on the screen's own entry.
 * The store's popstate handler asks {@link handleSheetPop} first: it closes the top sheet and the
 * screen stays. A sheet closed any other way (its own buttons, Escape, the backdrop) takes its
 * entry back off with history.back(); that popstate is swallowed here, and a screen change pushed
 * meanwhile waits for it ({@link afterSheetHistory}), so history never ends up out of order.
 *
 * Sheets stack: a sheet opened from another (Who did it? from the chore sheet) is closed first.
 *
 * A sheet entry whose sheet is no longer open is retired. The app keeps taking retired entries off
 * the top of history once its pending pops land (two sheets closed at once leave two), and Forward
 * onto one (after Back closed its sheet) steps straight back off it, so no retired entry ever
 * stands between the user and the previous screen. When the user's own Back or Forward lands on
 * a retired entry, the screen of the entry the app steps on to is then shown, since the user did
 * move through history; the app's own cleanup pops only close sheets and never change the screen.
 *
 * A screen entry never carries a sheet marker ({@link withoutSheetMarker}): a reload with a sheet
 * open would otherwise copy the old marker onto later screen entries and get them taken off.
 */

type SheetEntry = { id: string; close: () => void }

const stack: SheetEntry[] = []
// Ids unique to this page load, so an entry left by an earlier load is never taken for a live one.
const loadId = Math.random().toString(36).slice(2, 10)
let nextId = 1
/** history.back() calls made for sheets closed by the app, whose popstate hasn't arrived yet. */
let pendingPops = 0
/** History writes waiting for those popstates (a sheet opened or a screen pushed meanwhile). */
let waiting: (() => void)[] = []
/** The pending pops step off a retired entry the user's Back or Forward reached (not cleanup). */
let restoreWhenSettled = false

function settled() {
  return pendingPops === 0
}

/** Runs {@link write} now, or once the app's own history.back() calls have landed. */
export function afterSheetHistory(write: () => void) {
  if (settled()) write()
  else waiting.push(write)
}

/** {@link state} without a sheet marker, for an entry that belongs to a screen. */
export function withoutSheetMarker(state: unknown): Record<string, unknown> {
  if (!state || typeof state !== "object") return {}
  const rest = { ...(state as Record<string, unknown>) }
  delete rest.ddSheet
  return rest
}

function sheetIdOf(state: unknown): string | undefined {
  const id = (state as { ddSheet?: unknown } | null)?.ddSheet
  return typeof id === "string" || typeof id === "number" ? String(id) : undefined
}

/** A sheet entry whose sheet is closed (by the app, by Back, or in an earlier page load). */
function isRetired(state: unknown) {
  const id = sheetIdOf(state)
  return id !== undefined && !stack.some((entry) => entry.id === id)
}

/** Takes the current entry off when it is retired and no pop is pending; true when it did. */
function dropRetired(state: unknown) {
  if (!settled() || !isRetired(state)) return false
  pendingPops += 1
  window.history.back()
  return true
}

function flushWaiting() {
  const queued = waiting
  waiting = []
  for (const write of queued) write()
}

/**
 * Registers an open sheet: adds its history entry and returns the function to call when it
 * closes. {@link close} is what Back does (the sheet's own close).
 */
export function openSheetEntry(close: () => void): () => void {
  if (typeof window === "undefined") return () => {}
  const entry: SheetEntry = { id: `${loadId}:${nextId++}`, close }
  stack.push(entry)
  afterSheetHistory(() => {
    // Still open (it may have closed before a pending pop landed): give it its entry.
    if (!stack.includes(entry)) return
    window.history.pushState(
      { ...window.history.state, ddSheet: entry.id },
      "",
      window.location.href,
    )
  })
  return () => {
    const index = stack.indexOf(entry)
    if (index === -1) return // closed by Back: its entry is already gone
    stack.splice(index, 1)
    // Its entry is now retired. Its push may still be waiting (it then never happens), a sheet
    // above it may still hold the top entry, or a pop may be pending: then it goes later, when
    // the entries above it have (see handleSheetPop).
    dropRetired(window.history.state)
  }
}

/**
 * For the app's popstate handler, with the destination entry's state: true when this popstate was
 * about a sheet (the app's own history.back(), Back closing the top sheet, or Forward onto a
 * retired sheet entry), so the screen must not change. False when the app should show the screen
 * of {@link state}: an ordinary Back or Forward, or the last step off a retired entry the user's
 * Back or Forward reached.
 */
export function handleSheetPop(state: unknown): boolean {
  if (pendingPops > 0) {
    pendingPops -= 1
    if (!settled()) return true
    // Landed on another retired entry (a lower sheet closed meanwhile): take that off too.
    if (dropRetired(state)) return true
    const restore = restoreWhenSettled && waiting.length === 0
    restoreWhenSettled = false
    flushWaiting()
    // Stepped off a retired entry the user reached: show where history now is. A screen change
    // the user made meanwhile (a waiting write) wins instead.
    return !restore
  }
  // Forward (or Back) onto a sheet entry whose sheet is gone: step back off it, to the screen's
  // own entry, so the next Back leaves the screen as it should, and then show that screen.
  if (dropRetired(state)) {
    restoreWhenSettled = true
    return true
  }
  const top = stack.pop()
  if (!top) return false
  top.close()
  return true
}

/** Tests only: forget every sheet and pending pop. */
export function resetSheetHistory() {
  stack.length = 0
  pendingPops = 0
  waiting = []
  restoreWhenSettled = false
}
