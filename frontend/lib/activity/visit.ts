import type { ActivityRow } from "./api"
import type { ActivityFilters } from "./filters"

/** What was loaded for one set of filters. */
export type LoadedActivity = { rows: ActivityRow[]; nextCursor: string | null }

/** Activity as it was left to open a chore's history, so coming back finds it the same. */
export type ActivityVisit = {
  householdId: string
  filters: ActivityFilters
  /** The search box, which can be ahead of the filters. */
  typed: string
  loaded: LoadedActivity | null
  /** Groups showing all their events, by row. */
  opened: string[]
  scrollTop: number
}
