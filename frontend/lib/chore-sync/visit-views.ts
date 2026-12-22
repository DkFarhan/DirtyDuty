/**
 * The latest recorded view of each screen visit, by the visit's owner key (see
 * lib/sheet-history.ts), for the store's Back and Forward.
 *
 * A visit's own history entry can fall behind: a view change made while a sheet is open is
 * written only to the sheet's entry (a page can replace only the current entry), and a
 * history-menu jump past the screen's entry never lands there to catch up. Restoring a visit
 * prefers the view kept here over its entry's. Kept in memory and mirrored to sessionStorage, so
 * it survives a reload of the tab. Bounded: a visit not touched while {@link MAX_VISITS} others
 * were drops out (a browser keeps about 50 entries per tab), and its entry's view is used again.
 */
export const VISIT_VIEWS_KEY = "dd:visitViews"
const MAX_VISITS = 100

export type RecordedView<V> = { view: V; uid: string | null }

export type VisitViews<V> = {
  get: (owner: string) => RecordedView<V> | undefined
  set: (owner: string, recorded: RecordedView<V>) => void
  delete: (owner: string) => void
}

function load<V>(): Map<string, RecordedView<V>> {
  const map = new Map<string, RecordedView<V>>()
  try {
    const raw = window.sessionStorage.getItem(VISIT_VIEWS_KEY)
    const items: unknown = raw ? JSON.parse(raw) : []
    if (!Array.isArray(items)) return map
    for (const item of items) {
      if (!Array.isArray(item) || typeof item[0] !== "string") continue
      const value = item[1] as { view?: unknown; uid?: unknown } | null
      if (!value || typeof value.view !== "object" || value.view === null) continue
      const uid = typeof value.uid === "string" ? value.uid : null
      map.set(item[0], { view: value.view as V, uid })
    }
  } catch {
    // Storage unavailable or unreadable: start empty (entries' own views still apply).
  }
  return map
}

/** The visit views, read from sessionStorage (call it on mount, in the browser). */
export function createVisitViews<V>(): VisitViews<V> {
  const map = typeof window === "undefined" ? new Map<string, RecordedView<V>>() : load<V>()

  const save = () => {
    try {
      window.sessionStorage.setItem(VISIT_VIEWS_KEY, JSON.stringify([...map]))
    } catch {
      // Storage full or unavailable: the in-memory map still serves this load.
    }
  }

  return {
    get(owner) {
      const recorded = map.get(owner)
      if (recorded) {
        // Most recently used last, so the bound drops the longest untouched visit.
        map.delete(owner)
        map.set(owner, recorded)
      }
      return recorded
    },
    set(owner, recorded) {
      map.delete(owner)
      map.set(owner, recorded)
      while (map.size > MAX_VISITS) map.delete(map.keys().next().value!)
      save()
    },
    delete(owner) {
      if (map.delete(owner)) save()
    },
  }
}
