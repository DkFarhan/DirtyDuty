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
import { useClearOnReconnect } from "@/lib/connection"

/** How long "Undo" stays next to an item that was just marked bought. */
export const UNDO_MS = 5000
/** How often others' changes to the selected list are fetched while it is on screen. */
export const ITEMS_REFRESH_MS = 10_000
/** And those to the lists themselves. */
export const LISTS_REFRESH_MS = 30_000
/** How long an item that was added again stays highlighted. */
const HIGHLIGHT_MS = 2400

/** How long a change may stay without an answer before the server is asked whether it has it. */
export const ANSWER_MS = 15_000

export type ItemFeedback = { itemId: string | null; message: string }

type Detail = { listId: string; items: BoardListItem[]; boughtToday: BoardListItem[] }

const NOT_SAVED = "That didn't go through. Please try again."
const failure = (cause: unknown, fallback = NOT_SAVED) =>
  cause instanceof ApiError ? cause.message : fallback

/** No answer came in time. It may still be on its way, and is of no use any more. */
class NoAnswer extends Error {}
const answered = <T>(request: Promise<T>) => {
  let timer = 0
  const tooLong = new Promise<never>((_, reject) => {
    timer = window.setTimeout(() => reject(new NoAnswer(NOT_SAVED)), ANSWER_MS)
  })
  return Promise.race([request, tooLong]).finally(() => window.clearTimeout(timer))
}

const sameName = (one: string, other: string) =>
  one.trim().toLocaleLowerCase() === other.trim().toLocaleLowerCase()

const openItem = ({ items }: BoardListItems, itemId: string) =>
  items.find((item) => item.id === itemId)

type Change<T> = {
  listId: string
  send: () => Promise<T>
  /** What its answer does to the screen. */
  show: (answer: T) => void
  /** The change was refused or its fate is unknown: takes back what was shown already. */
  failed?: (cause: unknown) => void
}
/** Asks for a list, or for the lists, shows the answer and says whether the change is in it. */
type Check = (signal: AbortSignal) => Promise<boolean>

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
  options: {
    viewerId: string | null
    active: boolean
    requestedListId: string | null
    onChanged: () => void
  },
) {
  const { viewerId, active, requestedListId, onChanged } = options
  const [lists, setLists] = useState<BoardList[] | null>(null)
  const [status, setStatus] = useState<"loading" | "error" | "loaded">("loading")
  const [error, setError] = useState<string | null>(null)
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [detail, setDetail] = useState<Detail | null>(null)
  const [recent, setRecent] = useState<string[]>([])
  const [busyIds, setBusyIds] = useState<string[]>([])
  const [feedback, setFeedback] = useState<ItemFeedback | null>(null)
  useClearOnReconnect(feedback?.message, () => setFeedback(null))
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
  const showCounts = useCallback(({ list: now }: BoardListItems) => {
    setLists((current) =>
      unlessSame(current, current?.map((list) => (list.id === now.id ? now : list)) ?? current),
    )
  }, [])
  const showItems = useCallback(
    (listId: string, loaded: BoardListItems) => {
      setFeedback((current) => (current === loadFailure.current ? null : current))
      const next = { listId, items: loaded.items, boughtToday: loaded.boughtToday }
      setDetail((current) => unlessSame<Detail | null>(current, next))
      showCounts(loaded)
    },
    [showCounts],
  )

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
      // At once, for an answer that comes before the screen is drawn again.
      selectedNow.current = listId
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

  /**
   * Sends a change and shows its answer. Without one in {@link ANSWER_MS} it asks the server what
   * it has and shows that instead: null when the change is in it, an error when it isn't. An answer
   * that comes later still is dropped; the next refresh shows what it did.
   */
  const save = useCallback(
    async <T>({ listId, send, show, failed }: Change<T>, check: Check): Promise<T | null> => {
      try {
        return await own.during(listId, async () => {
          try {
            const answer = await answered(send())
            show(answer)
            return answer
          } catch (cause) {
            if (!(cause instanceof NoAnswer)) failed?.(cause)
            throw cause
          }
        })
      } catch (cause) {
        if (!(cause instanceof NoAnswer)) throw cause
        // Counts as loading, so no refresh asks the same meanwhile.
        const load = startLoading()
        let isIn: boolean
        try {
          isIn = await check(load.signal)
        } catch (unknown) {
          failed?.(unknown)
          throw unknown
        } finally {
          load.stop()
        }
        if (isIn) return null
        throw cause
      }
    },
    [own, startLoading],
  )

  const inItems = useCallback(
    (listId: string, isIn: (loaded: BoardListItems) => boolean): Check =>
      async (signal) => {
        const loaded = await own.ask(
          listId,
          () => true,
          () => answered(boardListApi.items(householdId ?? "", listId, signal)),
        )
        if (!loaded) return false
        // Another list may have been opened meanwhile: then only this one's count changes.
        if (selectedNow.current === listId) showItems(listId, loaded)
        else showCounts(loaded)
        return isIn(loaded)
      },
    [householdId, own, showCounts, showItems],
  )

  const inLists = useCallback(
    (isIn: (loaded: BoardList[]) => boolean): Check =>
      async (signal) => {
        const loaded = await own.ask(
          ALL_LISTS,
          () => true,
          () => answered(boardListApi.lists(householdId ?? "", signal)),
        )
        if (!loaded) return false
        setLists(loaded.lists)
        return isIn(loaded.lists)
      },
    [householdId, own],
  )

  const run = useCallback(
    async (
      itemId: string,
      action: () => Promise<BoardListItem | null>,
      isIn: (loaded: BoardListItems) => boolean,
    ) => {
      if (!householdId || busyIds.includes(itemId)) return
      const before = find(itemId)
      setBusyIds((ids) => [...ids, itemId])
      setFeedback((current) => (current?.itemId === itemId ? null : current))
      try {
        const listId = before?.listId ?? selectedId ?? ALL_LISTS
        await save(
          {
            listId,
            send: action,
            show: (after) => place(before, after),
            failed: (cause) => {
              if (cause instanceof ApiError && cause.status === 404) place(before, null)
            },
          },
          inItems(listId, isIn),
        )
        changed.current()
      } catch (cause) {
        setFeedback({ itemId, message: failure(cause) })
      } finally {
        setBusyIds((ids) => ids.filter((id) => id !== itemId))
      }
    },
    [busyIds, find, householdId, inItems, place, save, selectedId],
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
        let found: BoardListItem | undefined
        const result = await save(
          {
            listId: selectedId,
            send: () => boardListApi.add(householdId, selectedId, input),
            show: (added) => {
              // Someone else may have added it a moment ago: then it isn't on screen yet. Or the
              // reader, twice in a row: then it is there since this one was sent. While the items
              // still load, nobody knows whether the list's count has it: the load, asked again
              // after this, says so.
              const now = detailNow.current?.listId === selectedId ? detailNow.current : null
              const shown = now?.items.find((item) => item.id === added.item.id)
              if (now || !added.existing) place(shown ?? null, added.item)
            },
          },
          inItems(selectedId, (loaded) => {
            found = loaded.items.find((item) => sameName(item.name, input.name))
            return found !== undefined
          }),
        )
        const item = result?.item ?? found!
        if (result?.existing) {
          highlight(item.id)
        } else {
          setRecent((names) => [item.name, ...names.filter((name) => !sameName(name, item.name))])
          changed.current()
        }
        return true
      } catch (cause) {
        setFeedback({ itemId: null, message: failure(cause) })
        return false
      }
    },
    [highlight, householdId, inItems, place, save, selectedId],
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
        const confirmed = await save(
          {
            listId: before.listId,
            send: () => boardListApi.buy(householdId, itemId),
            show: (bought) => place(optimistic, bought),
            failed: () => place(optimistic, before),
          },
          inItems(before.listId, (loaded) => !loaded.items.some((item) => item.id === itemId)),
        )
        if (confirmed) setUndo((current) => (current?.id === itemId ? confirmed : current))
        changed.current()
      } catch (cause) {
        setUndo((current) => (current?.id === itemId ? null : current))
        setFeedback({ itemId, message: failure(cause) })
      } finally {
        setBusyIds((ids) => ids.filter((id) => id !== itemId))
      }
    },
    [busyIds, find, householdId, inItems, place, save],
  )

  const undoBuy = useCallback(async () => {
    const item = undo
    if (!householdId || !item) return
    setUndo(null)
    if (undoTimer.current !== null) window.clearTimeout(undoTimer.current)
    await run(
      item.id,
      () => boardListApi.unbuy(householdId, item.id),
      (loaded) => !loaded.boughtToday.some((bought) => bought.id === item.id),
    )
  }, [householdId, run, undo])

  const createList = useCallback(
    async (name: string) => {
      if (!householdId) return null
      let found: BoardList | undefined
      const created = await save(
        {
          listId: ALL_LISTS,
          send: () => boardListApi.create(householdId, name.trim()),
          show: (list) => {
            setLists((current) => [...(current ?? []), list])
            select(list.id)
          },
        },
        inLists((loaded) => {
          found = loaded.find((list) => sameName(list.name, name))
          if (found) select(found.id)
          return found !== undefined
        }),
      )
      return created ?? found ?? null
    },
    [householdId, inLists, save, select],
  )

  const renameList = useCallback(
    async (listId: string, name: string) => {
      if (!householdId) return
      await save(
        {
          listId,
          send: () => boardListApi.rename(householdId, listId, name.trim()),
          show: (renamed) =>
            setLists(
              (current) => current?.map((list) => (list.id === listId ? renamed : list)) ?? null,
            ),
        },
        inLists((loaded) => loaded.some((l) => l.id === listId && l.name === name.trim())),
      )
    },
    [householdId, inLists, save],
  )

  const archiveList = useCallback(
    async (listId: string) => {
      if (!householdId) return
      const without = (from: BoardList[]) => {
        const remaining = from.filter((list) => list.id !== listId)
        setLists(remaining)
        const next = chooseList(remaining, null, null)
        if (next) select(next.id)
      }
      await save(
        {
          listId,
          send: () => boardListApi.archive(householdId, listId),
          show: () => without(lists ?? []),
        },
        inLists((loaded) => {
          if (loaded.some((list) => list.id === listId)) return false
          without(loaded)
          return true
        }),
      )
      changed.current()
    },
    [householdId, inLists, lists, save, select],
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
    claim: (itemId: string) =>
      run(
        itemId,
        () => boardListApi.claim(id, itemId),
        (loaded) => {
          const claimant = openItem(loaded, itemId)?.claimedByUserId
          return claimant != null && claimant === viewerId
        },
      ),
    release: (itemId: string) =>
      run(
        itemId,
        () => boardListApi.release(id, itemId),
        (loaded) => openItem(loaded, itemId)?.claimedByUserId == null,
      ),
    neededToday: (itemId: string, on: boolean) =>
      run(
        itemId,
        () => boardListApi.neededToday(id, itemId, on),
        (loaded) => openItem(loaded, itemId)?.neededToday === on,
      ),
    editItem: (itemId: string, input: BoardListItemInput) =>
      run(
        itemId,
        () => boardListApi.update(id, itemId, input),
        (loaded) => {
          const item = openItem(loaded, itemId)
          return item?.name === input.name && item.note === input.note
        },
      ),
    deleteItem: (itemId: string) =>
      run(
        itemId,
        async () => {
          await boardListApi.remove(id, itemId)
          return null
        },
        (loaded) =>
          !openItem(loaded, itemId) && !loaded.boughtToday.some((item) => item.id === itemId),
      ),
    createList,
    renameList,
    archiveList,
    clearFeedback: () => setFeedback(null),
  }
}

export type BoardListsState = ReturnType<typeof useBoardLists>
