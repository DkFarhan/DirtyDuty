"use client"

import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react"
import { ApiError } from "@/lib/auth/api"
import {
  boardListApi,
  type BoardList,
  type BoardListItem,
  type BoardListItemInput,
  type BoardListItems,
} from "@/lib/board/api"
import {
  chooseList,
  rememberListId,
  rememberedListId,
  sortOpenItems,
  withItemCounts,
} from "@/lib/board/list-view"
import { ALL_LISTS, createOwnChanges } from "@/lib/board/own-changes"
import { GIVE_UP_MS, useForegroundRefresh, type RefreshResult } from "@/lib/use-foreground-refresh"

/** How long "Undo" stays next to an item that was just marked bought. */
export const UNDO_MS = 5000
/** How often others' changes to the selected list are fetched while it is on screen. */
export const ITEMS_REFRESH_MS = 10_000
/** And those to the lists themselves. */
export const LISTS_REFRESH_MS = 30_000
/** How long an item that was added again stays highlighted. */
const HIGHLIGHT_MS = 2400

export type ItemFeedback = { itemId: string | null; message: string }

type Detail = { listId: string; items: BoardListItem[]; boughtToday: BoardListItem[] }

const failure = (cause: unknown, fallback = "That didn't go through. Please try again.") =>
  cause instanceof ApiError ? cause.message : fallback

/** What is on screen stays the same object when the server says the same, so nothing redraws. */
const unlessSame = <T>(current: T, next: T) =>
  JSON.stringify(current) === JSON.stringify(next) ? current : next

/**
 * The Board's Lists tab: the active lists, the selected one's items, and household names for
 * suggestions. Every change is sent to the server; buying shows at once with an Undo, and the
 * board (To buy, Home's Shopping row) is refreshed after each change through {@link onChanged}.
 * Others' changes come by themselves while the tab is on screen; no answer that may be older than
 * the reader's own change is shown.
 */
export function useBoardLists(
  householdId: string | null,
  options: { active: boolean; requestedListId: string | null; onChanged: () => void },
) {
  const { active, requestedListId, onChanged } = options
  const [lists, setLists] = useState<BoardList[] | null>(null)
  const [status, setStatus] = useState<"loading" | "error" | "loaded">("loading")
  const [error, setError] = useState<string | null>(null)
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [detail, setDetail] = useState<Detail | null>(null)
  const [recent, setRecent] = useState<string[]>([])
  const [busyIds, setBusyIds] = useState<string[]>([])
  const [feedback, setFeedback] = useState<ItemFeedback | null>(null)
  const [highlightId, setHighlightId] = useState<string | null>(null)
  const [undo, setUndo] = useState<BoardListItem | null>(null)
  const [attempt, setAttempt] = useState(0)
  const undoTimer = useRef<number | null>(null)
  const highlightTimer = useRef<number | null>(null)
  const [own] = useState(createOwnChanges)
  const listsAt = useRef(0)
  /** First loads on their way: a refresh would only ask the same again. */
  const loading = useRef(0)
  /** Counts one, until it has its answer, isn't wanted any more or has taken too long. */
  const startLoading = useCallback(() => {
    const requests = new AbortController()
    let done = false
    loading.current += 1
    const end = () => {
      if (done) return
      done = true
      loading.current -= 1
      window.clearTimeout(timer)
    }
    const stop = () => {
      requests.abort()
      end()
    }
    const timer = window.setTimeout(stop, GIVE_UP_MS)
    return { signal: requests.signal, end, stop }
  }, [])
  const selectedNow = useRef(selectedId)
  const detailNow = useRef(detail)
  useLayoutEffect(() => {
    selectedNow.current = selectedId
    detailNow.current = detail
  }, [detail, selectedId])
  const changed = useRef(onChanged)
  useEffect(() => {
    changed.current = onChanged
  }, [onChanged])

  const loadFailure = useRef<ItemFeedback | null>(null)
  const showItems = useCallback((listId: string, loaded: BoardListItems) => {
    setFeedback((current) => (current === loadFailure.current ? null : current))
    const next = { listId, items: loaded.items, boughtToday: loaded.boughtToday }
    setDetail((current) => unlessSame<Detail | null>(current, next))
    setLists((current) =>
      unlessSame(
        current,
        current?.map((list) => (list.id === loaded.list.id ? loaded.list : list)) ?? current,
      ),
    )
  }, [])

  // The lists (creating Shopping on first use) and the household's names for suggestions.
  useEffect(() => {
    if (!householdId || !active) return
    let cancelled = false
    const load = startLoading()
    Promise.all([
      own.ask(
        ALL_LISTS,
        () => !cancelled,
        () => boardListApi.lists(householdId, load.signal),
      ),
      boardListApi.recentNames(householdId, load.signal),
    ])
      .then(([loaded, names]) => {
        if (cancelled || !loaded) return
        listsAt.current = Date.now()
        setLists((current) => unlessSame<BoardList[] | null>(current, loaded.lists))
        setRecent(names)
        setSelectedId(
          (current) =>
            chooseList(loaded.lists, requestedListId ?? current, rememberedListId(householdId))
              ?.id ?? null,
        )
        setStatus("loaded")
        setError(null)
      })
      .catch((cause: unknown) => {
        if (cancelled) return
        setError(failure(cause, "Lists are unavailable right now. Please try again."))
        setStatus((current) => (current === "loaded" ? current : "error"))
      })
      .finally(load.end)
    return () => {
      cancelled = true
      load.stop()
    }
  }, [active, attempt, householdId, own, requestedListId, startLoading])

  // The selected list's items.
  useEffect(() => {
    if (!householdId || !active || !selectedId) return
    let cancelled = false
    const load = startLoading()
    own
      .ask(
        selectedId,
        () => !cancelled,
        () => boardListApi.items(householdId, selectedId, load.signal),
      )
      .then((loaded) => {
        if (loaded) showItems(selectedId, loaded)
      })
      .catch((cause: unknown) => {
        if (cancelled) return
        if (cause instanceof ApiError && cause.status === 404) {
          // Archived by someone else: back to the lists.
          setAttempt((value) => value + 1)
          return
        }
        loadFailure.current = { itemId: null, message: failure(cause) }
        setFeedback(loadFailure.current)
      })
      .finally(load.end)
    return () => {
      cancelled = true
      load.stop()
    }
  }, [active, householdId, own, selectedId, showItems, startLoading])

  // Others' changes. A failure shows nothing and changes nothing.
  const refresh = async (
    wanted: () => boolean,
    returned: boolean,
    signal: AbortSignal,
  ): Promise<RefreshResult> => {
    if (!householdId || loading.current > 0) return "done"
    /** False when another list is chosen now: its items load by themselves. */
    const refreshLists = async () => {
      const loaded = await own.ask(ALL_LISTS, wanted, () => boardListApi.lists(householdId, signal))
      if (!loaded) return false
      listsAt.current = Date.now()
      setLists((current) => unlessSame<BoardList[] | null>(current, loaded.lists))
      const current = selectedNow.current
      const next =
        chooseList(loaded.lists, current ?? requestedListId, rememberedListId(householdId))?.id ??
        null
      setSelectedId(next)
      setStatus("loaded")
      setError(null)
      return next === current
    }
    const refreshItems = async (listId: string) => {
      const stillSelected = () => wanted() && selectedNow.current === listId
      try {
        const loaded = await own.ask(listId, stillSelected, () =>
          boardListApi.items(householdId, listId, signal),
        )
        if (loaded) showItems(listId, loaded)
      } catch (cause) {
        // Archived by someone else: the lists say where to go.
        if (!(cause instanceof ApiError && cause.status === 404)) throw cause
        await refreshLists()
      }
    }
    try {
      const listsDue = returned || Date.now() - listsAt.current >= LISTS_REFRESH_MS
      if ((listsDue || !selectedNow.current) && !(await refreshLists())) return "done"
      if (selectedNow.current) await refreshItems(selectedNow.current)
      return "done"
    } catch (cause) {
      const refused =
        cause instanceof ApiError &&
        (cause.kind === "unauthenticated" || cause.kind === "forbidden")
      return refused ? "refused" : "failed"
    }
  }
  useForegroundRefresh({
    active: active && householdId !== null,
    everyMs: ITEMS_REFRESH_MS,
    refresh,
  })

  useEffect(
    () => () => {
      if (undoTimer.current !== null) window.clearTimeout(undoTimer.current)
      if (highlightTimer.current !== null) window.clearTimeout(highlightTimer.current)
    },
    [],
  )

  const select = useCallback(
    (listId: string) => {
      if (!householdId) return
      rememberListId(householdId, listId)
      setSelectedId(listId)
      setFeedback(null)
      setUndo(null)
    },
    [householdId],
  )

  /** Puts one item in place (open, bought today, or gone when null) and updates the counts. */
  const place = useCallback((before: BoardListItem | null, after: BoardListItem | null) => {
    const id = after?.id ?? before?.id
    const listId = after?.listId ?? before?.listId
    const placed = (current: Detail | null) => {
      // Another list may have been opened while this one's change was on its way.
      if (!current || current.listId !== listId) return current
      const open = current.items.filter((item) => item.id !== id && item.id !== before?.id)
      const bought = current.boughtToday.filter((item) => item.id !== id && item.id !== before?.id)
      if (after && !after.boughtAt) open.push(after)
      if (after?.boughtAt) bought.unshift(after)
      return { ...current, items: sortOpenItems(open), boughtToday: bought }
    }
    // At once, for an answer that comes before the screen is drawn again.
    detailNow.current = placed(detailNow.current)
    setDetail(placed)
    setLists(
      (current) =>
        current?.map((list) => (list.id === listId ? withItemCounts(list, before, after) : list)) ??
        current,
    )
  }, [])

  const find = useCallback(
    (itemId: string) =>
      detail?.items.find((item) => item.id === itemId) ??
      detail?.boughtToday.find((item) => item.id === itemId) ??
      null,
    [detail],
  )

  const run = useCallback(
    async (itemId: string, action: () => Promise<BoardListItem | null>) => {
      if (!householdId || busyIds.includes(itemId)) return
      const before = find(itemId)
      setBusyIds((ids) => [...ids, itemId])
      setFeedback((current) => (current?.itemId === itemId ? null : current))
      try {
        await own.during(before?.listId ?? selectedId ?? ALL_LISTS, async () => {
          try {
            place(before, await action())
          } catch (cause) {
            if (cause instanceof ApiError && cause.status === 404) place(before, null)
            throw cause
          }
        })
        changed.current()
      } catch (cause) {
        setFeedback({ itemId, message: failure(cause) })
      } finally {
        setBusyIds((ids) => ids.filter((id) => id !== itemId))
      }
    },
    [busyIds, find, householdId, own, place, selectedId],
  )

  const highlight = useCallback((itemId: string) => {
    if (highlightTimer.current !== null) window.clearTimeout(highlightTimer.current)
    setHighlightId(itemId)
    highlightTimer.current = window.setTimeout(() => setHighlightId(null), HIGHLIGHT_MS)
  }, [])

  /** Adds an item; a name already open on the list highlights that item instead. */
  const addItem = useCallback(
    async (input: BoardListItemInput) => {
      if (!householdId || !selectedId) return false
      setFeedback(null)
      try {
        const result = await own.during(selectedId, async () => {
          const added = await boardListApi.add(householdId, selectedId, input)
          // Someone else may have added it a moment ago: then it isn't on screen yet. Or the reader,
          // twice in a row: then it is there since this one was sent. While the items still load,
          // nobody knows whether the list's count has it: the load, asked again after this, says so.
          const now = detailNow.current?.listId === selectedId ? detailNow.current : null
          const shown = now?.items.find((item) => item.id === added.item.id)
          if (now || !added.existing) place(shown ?? null, added.item)
          return added
        })
        if (result.existing) {
          highlight(result.item.id)
        } else {
          setRecent((names) => [
            result.item.name,
            ...names.filter(
              (name) => name.toLocaleLowerCase() !== result.item.name.toLocaleLowerCase(),
            ),
          ])
          changed.current()
        }
        return true
      } catch (cause) {
        setFeedback({ itemId: null, message: failure(cause) })
        return false
      }
    },
    [highlight, householdId, own, place, selectedId],
  )

  /** Marks it bought at once, with Undo for {@link UNDO_MS}. */
  const buy = useCallback(
    async (itemId: string) => {
      const before = find(itemId)
      if (!householdId || !before || before.boughtAt || busyIds.includes(itemId)) return
      const optimistic: BoardListItem = {
        ...before,
        boughtAt: new Date().toISOString(),
        neededToday: false,
      }
      place(before, optimistic)
      setUndo(optimistic)
      if (undoTimer.current !== null) window.clearTimeout(undoTimer.current)
      undoTimer.current = window.setTimeout(() => setUndo(null), UNDO_MS)
      setBusyIds((ids) => [...ids, itemId])
      try {
        const confirmed = await own.during(before.listId, async () => {
          try {
            const bought = await boardListApi.buy(householdId, itemId)
            place(optimistic, bought)
            return bought
          } catch (cause) {
            place(optimistic, before)
            throw cause
          }
        })
        setUndo((current) => (current?.id === itemId ? confirmed : current))
        changed.current()
      } catch (cause) {
        setUndo((current) => (current?.id === itemId ? null : current))
        setFeedback({ itemId, message: failure(cause) })
      } finally {
        setBusyIds((ids) => ids.filter((id) => id !== itemId))
      }
    },
    [busyIds, find, householdId, own, place],
  )

  const undoBuy = useCallback(async () => {
    const item = undo
    if (!householdId || !item) return
    setUndo(null)
    if (undoTimer.current !== null) window.clearTimeout(undoTimer.current)
    await run(item.id, async () => {
      const restored = await boardListApi.unbuy(householdId, item.id)
      // Undo of a name added again meanwhile keeps the open one and removes the bought copy.
      if (restored.id !== item.id) place(item, null)
      return restored
    })
  }, [householdId, place, run, undo])

  const createList = useCallback(
    async (name: string) => {
      if (!householdId) return null
      return own.during(ALL_LISTS, async () => {
        const created = await boardListApi.create(householdId, name.trim())
        setLists((current) => [...(current ?? []), created])
        select(created.id)
        return created
      })
    },
    [householdId, own, select],
  )

  const renameList = useCallback(
    async (listId: string, name: string) => {
      if (!householdId) return
      await own.during(listId, async () => {
        const renamed = await boardListApi.rename(householdId, listId, name.trim())
        setLists((current) => current?.map((list) => (list.id === listId ? renamed : list)) ?? null)
      })
    },
    [householdId, own],
  )

  const archiveList = useCallback(
    async (listId: string) => {
      if (!householdId) return
      await own.during(listId, async () => {
        await boardListApi.archive(householdId, listId)
        const remaining = (lists ?? []).filter((list) => list.id !== listId)
        setLists(remaining)
        const next = chooseList(remaining, null, null)
        if (next) select(next.id)
      })
      changed.current()
    },
    [householdId, lists, own, select],
  )

  const id = householdId ?? ""
  return {
    lists,
    status,
    error,
    selectedId,
    selected: lists?.find((list) => list.id === selectedId) ?? null,
    items: detail?.listId === selectedId ? detail.items : null,
    boughtToday: detail?.listId === selectedId ? detail.boughtToday : [],
    recent,
    busyIds,
    feedback,
    highlightId,
    undo,
    retry: () => setAttempt((value) => value + 1),
    select,
    addItem,
    buy,
    undoBuy,
    claim: (itemId: string) => run(itemId, () => boardListApi.claim(id, itemId)),
    release: (itemId: string) => run(itemId, () => boardListApi.release(id, itemId)),
    neededToday: (itemId: string, on: boolean) =>
      run(itemId, () => boardListApi.neededToday(id, itemId, on)),
    editItem: (itemId: string, input: BoardListItemInput) =>
      run(itemId, () => boardListApi.update(id, itemId, input)),
    deleteItem: (itemId: string) =>
      run(itemId, async () => {
        await boardListApi.remove(id, itemId)
        return null
      }),
    createList,
    renameList,
    archiveList,
    clearFeedback: () => setFeedback(null),
  }
}

export type BoardListsState = ReturnType<typeof useBoardLists>
