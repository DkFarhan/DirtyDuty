/**
 * The last ring, level and house values a viewer saw, per user and household, so fills animate
 * from there instead of from zero. Browser storage only (a per-viewer convenience): every access is
 * guarded, and a missing value means "animate from 0".
 */
export type SeenValues = {
  /** Weekly ring fill, 0–1. */
  ring?: number
  /** Level bar fill, 0–1, and the points total. */
  level?: number
  points?: number
  /** House week bar fill, 0–1. */
  house?: number
}

function key(userId: string, householdId: string) {
  return `dirtyduty-progress-seen:${userId}:${householdId}`
}

export function readSeen(userId: string | null, householdId: string | null): SeenValues {
  if (!userId || !householdId) return {}
  try {
    const raw = window.localStorage.getItem(key(userId, householdId))
    const parsed: unknown = raw ? JSON.parse(raw) : null
    return parsed && typeof parsed === "object" ? (parsed as SeenValues) : {}
  } catch {
    return {}
  }
}

export function writeSeen(
  userId: string | null,
  householdId: string | null,
  values: SeenValues,
): void {
  if (!userId || !householdId) return
  try {
    const merged = { ...readSeen(userId, householdId), ...values }
    window.localStorage.setItem(key(userId, householdId), JSON.stringify(merged))
  } catch {
    // Private mode or blocked storage: fills simply start from 0 next time.
  }
}
