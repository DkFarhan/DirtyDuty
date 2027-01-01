import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react"
import { ApiError } from "@/lib/auth/api"
import type { ActivityPage } from "@/lib/activity/api"
import type { LoadedActivity } from "@/lib/activity/visit"
import { mergeFirstPage } from "@/lib/merge-first-page"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"

type State = {
  /** The {@link key} this belongs to: anything else on screen is out of date. */
  key: string
  loaded: LoadedActivity | null
  failure: "failed" | "forbidden" | null
  older: "idle" | "loading" | "failed"
}

/**
 * A list of activity that loads page by page: its first page on opening, for each new
 * {@link key} (another search or filter) and when the app comes back; the next one when its end
 * comes into view. An answer to an earlier key is ignored.
 */
export function useActivityList({
  id,
  load,
  onFirstPage,
  initial = null,
}: {
  id: string
  load: (cursor?: string) => Promise<ActivityPage>
  onFirstPage?: (page: ActivityPage) => void
  /** What a return to the screen starts from. */
  initial?: LoadedActivity | null
}) {
  const [state, setState] = useState<State>({
    key: id,
    loaded: initial,
    failure: null,
    older: "idle",
  })
  const current = useRef(state)
  const idRef = useRef(id)
  const loadRef = useRef(load)
  const onFirstPageRef = useRef(onFirstPage)
  // Before the effects below, which read them.
  useLayoutEffect(() => {
    idRef.current = id
    loadRef.current = load
    onFirstPageRef.current = onFirstPage
  })
  const mounted = useRef(true)
  const firstPages = useRef(0)

  const store = useCallback((next: State) => {
    current.current = next
    setState(next)
  }, [])

  const fail = useCallback(
    (key: string, cause: unknown, older: boolean) => {
      const now = current.current
      if (cause instanceof ApiError && cause.kind === "forbidden") {
        // Whatever is on screen isn't theirs to see any more, nor is a refresh sent before this.
        firstPages.current += 1
        store({ key, loaded: null, failure: "forbidden", older: "idle" })
      } else if (older) {
        store({ ...now, older: "failed" })
      } else if (now.key !== key || !now.loaded) {
        store({ key, loaded: null, failure: "failed", older: "idle" })
      }
      // A failed refresh leaves the list on screen as it is.
    },
    [store],
  )

  const refresh = useCallback(async () => {
    const key = idRef.current
    const request = ++firstPages.current
    const outdated = () =>
      !mounted.current || key !== idRef.current || request !== firstPages.current
    try {
      const page = await loadRef.current()
      if (outdated()) return
      const now = current.current
      const kept = now.key === key ? now.loaded : null
      const first = { items: page.rows, nextCursor: page.nextCursor }
      const merged = kept
        ? mergeFirstPage({ items: kept.rows, nextCursor: kept.nextCursor }, first)
        : first
      store({
        key,
        loaded: { rows: merged.items, nextCursor: merged.nextCursor },
        failure: null,
        older: now.key === key ? now.older : "idle",
      })
      onFirstPageRef.current?.(page)
    } catch (cause) {
      if (!outdated()) fail(key, cause, false)
    }
  }, [fail, store])

  useEffect(() => {
    void refresh()
  }, [id, refresh])

  useEffect(() => {
    mounted.current = true
    const onForeground = () => {
      if (document.visibilityState === "visible") void refresh()
    }
    document.addEventListener("visibilitychange", onForeground)
    window.addEventListener("focus", onForeground)
    return () => {
      mounted.current = false
      document.removeEventListener("visibilitychange", onForeground)
      window.removeEventListener("focus", onForeground)
    }
  }, [refresh])

  const loadOlder = useCallback(async () => {
    const { key, loaded, older } = current.current
    const cursor = loaded?.nextCursor
    if (!cursor || older === "loading" || key !== idRef.current) return
    store({ ...current.current, older: "loading" })
    // The list may have moved on: other filters, or a refresh that started it again.
    const outdated = () =>
      !mounted.current ||
      key !== idRef.current ||
      current.current.key !== key ||
      current.current.loaded?.nextCursor !== cursor
    try {
      const page = await loadRef.current(cursor)
      if (outdated()) {
        if (mounted.current && current.current.key === key) {
          store({ ...current.current, older: "idle" })
        }
        return
      }
      const rows = current.current.loaded?.rows ?? []
      const known = new Set(rows.map((row) => row.id))
      store({
        ...current.current,
        loaded: {
          rows: [...rows, ...page.rows.filter((row) => !known.has(row.id))],
          nextCursor: page.nextCursor,
        },
        older: "idle",
      })
    } catch (cause) {
      if (mounted.current && key === idRef.current) fail(key, cause, true)
    }
  }, [fail, store])

  const shown = state.key === id ? state : null
  const nextCursor = shown?.loaded?.nextCursor ?? null
  const older = shown?.older ?? "idle"

  useRetryOnReturn(shown?.failure === "failed", refresh)
  useRetryOnReturn(older === "failed", loadOlder)

  // Observed again for each page, so one that doesn't fill the screen is followed by the next.
  const endRef = useRef<HTMLDivElement | null>(null)
  useEffect(() => {
    const end = endRef.current
    if (!end || !nextCursor || older === "failed" || typeof IntersectionObserver === "undefined") {
      return
    }
    const observer = new IntersectionObserver((entries) => {
      if (entries.some((entry) => entry.isIntersecting)) void loadOlder()
    })
    observer.observe(end)
    return () => observer.disconnect()
  }, [loadOlder, nextCursor, older])

  const retry = useCallback(() => {
    store({ key: idRef.current, loaded: null, failure: null, older: "idle" })
    void refresh()
  }, [refresh, store])

  return {
    loaded: shown?.loaded ?? null,
    failure: shown?.failure ?? null,
    older,
    endRef,
    loadOlder,
    retry,
  }
}
