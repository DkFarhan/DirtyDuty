import type { Screen } from "./types"

/** A screen, the record it shows and whose it is, kept across one reload of this tab. */
export type ReloadVisit<View> = { screen: Screen; view: View; uid: string | null }

const VISIT_KEY = "dirtyduty-reload-visit"
/** The screens already reloaded for, until their file has loaded: never a loop. */
const TRIED_KEY = "dirtyduty-reloaded-for"

function read(key: string): unknown {
  try {
    return JSON.parse(window.sessionStorage.getItem(key) ?? "null")
  } catch {
    return null
  }
}

function tried(): Screen[] {
  const value = read(TRIED_KEY)
  return Array.isArray(value) ? value : []
}

/** False if this screen was reloaded for already, or if that can't be remembered. */
export function keepForReload<View>(visit: ReloadVisit<View>) {
  if (tried().includes(visit.screen)) return false
  try {
    window.sessionStorage.setItem(TRIED_KEY, JSON.stringify([...tried(), visit.screen]))
    if (!tried().includes(visit.screen)) return false
    keepVisit(visit)
    return true
  } catch {
    return false
  }
}

/** For a reload the person asked for: as often as they like. */
export function keepVisit<View>(visit: ReloadVisit<View>) {
  try {
    window.sessionStorage.setItem(VISIT_KEY, JSON.stringify(visit))
  } catch {
    // The reload starts where an ordinary one does.
  }
}

/** The visit kept by {@link keepForReload}, once. */
export function takeReloadVisit<View>(): ReloadVisit<View> | null {
  const visit = read(VISIT_KEY) as ReloadVisit<View> | null
  if (!visit) return null
  window.sessionStorage.removeItem(VISIT_KEY)
  return typeof visit.screen === "string" && visit.view ? visit : null
}

/** This screen's file is there: a later deploy may reload for it again. */
export function screenOpened(screen: Screen) {
  const left = tried()
  if (!left.includes(screen)) return
  window.sessionStorage.setItem(TRIED_KEY, JSON.stringify(left.filter((name) => name !== screen)))
}
