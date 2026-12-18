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
 */

type SheetEntry = { id: number; close: () => void }

const stack: SheetEntry[] = []
let nextId = 1
/** history.back() calls made for sheets closed by the app, whose popstate hasn't arrived yet. */
let pendingPops = 0
/** History writes waiting for those popstates (a sheet opened or a screen pushed meanwhile). */
let waiting: (() => void)[] = []

function settled() {
  return pendingPops === 0
}

/** Runs {@link write} now, or once the app's own history.back() calls have landed. */
export function afterSheetHistory(write: () => void) {
  if (settled()) write()
  else waiting.push(write)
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
  const entry: SheetEntry = { id: nextId++, close }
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
    // Its push may still be waiting (it then never happens): only a pushed entry is taken back.
    if (window.history.state?.ddSheet === entry.id) {
      pendingPops += 1
      window.history.back()
    }
  }
}

/**
 * For the app's popstate handler: true when this popstate was about a sheet (the app's own
 * history.back(), or Back closing the top sheet), so the screen must not change.
 */
export function handleSheetPop(): boolean {
  if (pendingPops > 0) {
    pendingPops -= 1
    if (settled()) flushWaiting()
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
}
