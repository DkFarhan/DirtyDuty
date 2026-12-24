import { useEffect, useState } from "react"
import {
  householdBoardResource,
  householdChoreResource,
  useDataSync,
} from "@/lib/data-sync/data-sync-context"
import { deviceTimeZone } from "@/lib/datetime"
import { activityApi } from "./api"
import { rowWording, sentenceText } from "./wording"

const NOTHING_TO_SHOW = "See everything that happens"

/**
 * The household's latest event in one line, for the Activity tile: undefined while it first loads.
 * Read again after chores, the board or (through {@link change}) anything else here changes, and
 * when the app comes back. Reads nothing unless {@link enabled}: only owners and admins may.
 */
export function useLatestActivity(
  household: { id: string; timezone: string } | undefined,
  enabled: boolean,
  change: unknown,
): string | undefined {
  const id = household?.id ?? "none"
  const timeZone = household?.timezone ?? deviceTimeZone()
  const chores = useDataSync(householdChoreResource(id)).revision
  const board = useDataSync(householdBoardResource(id)).revision
  const [latest, setLatest] = useState<{ id: string; text: string } | null>(null)

  useEffect(() => {
    if (!enabled || id === "none") return
    let request = 0
    let left = false
    const load = async () => {
      const mine = ++request
      const text = await activityApi
        .latest(id)
        .then(({ rows: [row] }) =>
          row ? sentenceText(rowWording(row, timeZone, "household").sentence) : NOTHING_TO_SHOW,
        )
        .catch(() => NOTHING_TO_SHOW)
      if (!left && mine === request) setLatest({ id, text })
    }
    const onForeground = () => {
      if (document.visibilityState === "visible") void load()
    }
    void load()
    document.addEventListener("visibilitychange", onForeground)
    window.addEventListener("focus", onForeground)
    return () => {
      left = true
      document.removeEventListener("visibilitychange", onForeground)
      window.removeEventListener("focus", onForeground)
    }
  }, [board, change, chores, enabled, id, timeZone])

  return latest?.id === id ? latest.text : undefined
}
