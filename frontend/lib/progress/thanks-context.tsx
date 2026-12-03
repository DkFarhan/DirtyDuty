"use client"

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react"
import { StickerSheet } from "@/components/progress/thanks/sticker-sheet"
import { householdChoreResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import { haptic, prefersReducedMotion } from "./motion"
import { useProgress } from "./progress-context"
import {
  thanksApi,
  type ThanksPerson,
  type ThanksSummary,
  type ThanksToday,
  withViewerThanks,
} from "./thanks"
import { faceFor } from "./view-model"

/** What a card passes when its Thanks button is tapped. */
export type ThanksTarget = {
  summary: ThanksSummary
  /** "Washroom, done today on time". */
  detail: string
}

type ThanksContextValue = {
  viewerId: string | null
  /** The summary to show: the viewer's optimistic or confirmed send, until the server catches up. */
  resolve: (summary: ThanksSummary | null | undefined) => ThanksSummary | null
  open: (target: ThanksTarget) => void
  /** A send that failed, by source, for the card to say so. */
  errorFor: (summary: ThanksSummary) => string | null
  today: ThanksToday | null
}

const NONE: ThanksContextValue = {
  viewerId: null,
  resolve: (summary) => summary ?? null,
  open: () => {},
  errorFor: () => null,
  today: null,
}

const ThanksContext = createContext<ThanksContextValue>(NONE)

/** Thanks state for cards; without a provider (tests, previews) cards show the server's summary. */
export function useThanks() {
  return useContext(ThanksContext)
}

/** A fixed value for previews and tests. */
export function StaticThanksProvider({
  value,
  children,
}: {
  value: Partial<ThanksContextValue>
  children: React.ReactNode
}) {
  const merged = useMemo(() => ({ ...NONE, ...value }), [value])
  return <ThanksContext.Provider value={merged}>{children}</ThanksContext.Provider>
}

const keyOf = (summary: Pick<ThanksSummary, "sourceType" | "sourceId">) =>
  `${summary.sourceType}:${summary.sourceId}`

/** How long the sticker pops before the sheet goes (reduced motion: the fade only). */
const POP_MS = 420
const FADE_MS = 160

/**
 * Sends thanks with an optimistic card update (rolled back on error), owns the sticker sheet, and
 * loads today's received thanks for Home. Does nothing while Progress is off.
 */
export function ThanksProvider({
  theme,
  children,
}: {
  theme: "light" | "dark"
  children: React.ReactNode
}) {
  const { enabled, householdId, viewerId, viewerName, colorFor, refresh } = useProgress()
  const scope = enabled && householdId && viewerId ? `${viewerId}:${householdId}` : null
  const [overrides, setOverrides] = useState<{
    scope: string | null
    byKey: Map<string, ThanksSummary>
  }>({ scope: null, byKey: new Map() })
  const [errors, setErrors] = useState<Map<string, string>>(new Map())
  // The open sheet, with the scope it was opened in: a different scope (another household, or
  // Progress switched off, which makes it null) invalidates it, so it closes and can't send.
  const [opened, setOpened] = useState<{ scope: string; target: ThanksTarget } | null>(null)
  const target = scope && opened?.scope === scope ? opened.target : null
  const [selected, setSelected] = useState<string>("")
  const [sent, setSent] = useState(false)
  const [today, setToday] = useState<{ scope: string; value: ThanksToday } | null>(null)
  const { revision } = useDataSync(
    householdId ? householdChoreResource(householdId) : "thanks:no-household",
  )
  const closeTimer = useRef<number | null>(null)
  // The latest override each send wrote, by scope and source: a failed send only rolls back and
  // reports while its own write is still the latest one.
  const latestWrite = useRef(new Map<string, ThanksSummary>())
  // The scope as of the last render, for writes that land after it changed.
  const currentScope = useRef(scope)
  useEffect(() => {
    currentScope.current = scope
  }, [scope])

  const clearCloseTimer = useCallback(() => {
    if (closeTimer.current !== null) window.clearTimeout(closeTimer.current)
    closeTimer.current = null
  }, [])

  useEffect(() => {
    if (!scope || !householdId) return
    let cancelled = false
    thanksApi
      .today(householdId)
      .then((value) => {
        if (!cancelled) setToday({ scope, value })
      })
      .catch(() => {
        // The card is optional; a failed load just leaves it out.
      })
    return () => {
      cancelled = true
    }
  }, [scope, householdId, revision])

  useEffect(() => clearCloseTimer, [clearCloseTimer])

  const byKey = overrides.scope === scope ? overrides.byKey : null
  const resolve = useCallback(
    (summary: ThanksSummary | null | undefined) => {
      if (!summary) return null
      const override = byKey?.get(keyOf(summary))
      // Once the server's own summary has the viewer's thanks, it is the fresher one.
      if (!override || summary.viewerThanked) return summary
      return override
    },
    [byKey],
  )

  /**
   * Writes one override for {@code writeScope} (the scope the send started in). A write that lands
   * after the scope changed to another one is dropped, so a late response can't wipe the current
   * scope's overrides.
   */
  const setOverride = useCallback(
    (key: string, value: ThanksSummary | null, writeScope: string | null) => {
      setOverrides((previous) => {
        const now = currentScope.current
        if (writeScope && now && writeScope !== now) return previous
        const next = new Map(previous.scope === writeScope ? previous.byKey : [])
        if (value) next.set(key, value)
        else next.delete(key)
        return { scope: writeScope, byKey: next }
      })
    },
    [],
  )

  /**
   * Undoes a failed send's optimistic write, only while that exact write is still the stored
   * value: a newer optimistic or confirmed override for the same source stays.
   */
  const rollbackOverride = useCallback(
    (key: string, optimistic: ThanksSummary, writeScope: string | null) => {
      setOverrides((previous) => {
        if (previous.scope !== writeScope || previous.byKey.get(key) !== optimistic) {
          return previous
        }
        const next = new Map(previous.byKey)
        next.delete(key)
        return { scope: previous.scope, byKey: next }
      })
    },
    [],
  )

  const open = useCallback(
    (next: ThanksTarget) => {
      if (!scope) return
      // A previous sheet's close timer must not dismiss this one.
      clearCloseTimer()
      setOpened({ scope, target: next })
      setSelected(next.summary.stickers[0] ?? "")
      setSent(false)
    },
    [clearCloseTimer, scope],
  )

  const close = useCallback(() => {
    clearCloseTimer()
    setOpened(null)
    setSent(false)
  }, [clearCloseTimer])

  const send = useCallback(() => {
    if (!scope || !target || !householdId || !viewerId || !selected || sent) return
    const sendScope = scope
    const summary = target.summary
    const key = keyOf(summary)
    const viewer: ThanksPerson = { userId: viewerId, displayName: viewerName, avatarUrl: null }
    haptic("light")
    setSent(true)
    setErrors((previous) => {
      const next = new Map(previous)
      next.delete(key)
      return next
    })
    // This object is the send's identity: the rollback only removes it, never a later write.
    const optimistic = withViewerThanks(summary, viewer, selected)
    const writeId = `${sendScope}|${key}`
    latestWrite.current.set(writeId, optimistic)
    setOverride(key, optimistic, sendScope)
    clearCloseTimer()
    closeTimer.current = window.setTimeout(close, prefersReducedMotion() ? FADE_MS : POP_MS)
    thanksApi
      .send(householdId, summary, selected)
      .then((confirmed) => {
        if (latestWrite.current.get(writeId) === optimistic) {
          latestWrite.current.set(writeId, confirmed)
        }
        setOverride(key, confirmed, sendScope)
        // A thanks can finish a quest: reload Progress (/me, and the Quests card and Home nudge
        // that follow it).
        refresh()
      })
      .catch((error: unknown) => {
        // Superseded by a newer send for the same source: no rollback and no error beside it.
        if (latestWrite.current.get(writeId) !== optimistic) return
        latestWrite.current.delete(writeId)
        rollbackOverride(key, optimistic, sendScope)
        setErrors((previous) =>
          new Map(previous).set(
            key,
            error instanceof Error && error.message
              ? error.message
              : "Couldn’t send your thanks. Try again.",
          ),
        )
      })
  }, [
    clearCloseTimer,
    close,
    householdId,
    refresh,
    rollbackOverride,
    scope,
    selected,
    sent,
    setOverride,
    target,
    viewerId,
    viewerName,
  ])

  const value = useMemo<ThanksContextValue>(
    () => ({
      viewerId: scope ? viewerId : null,
      resolve,
      open: scope ? open : () => {},
      errorFor: (summary) => errors.get(keyOf(summary)) ?? null,
      today: today && today.scope === scope ? today.value : null,
    }),
    [errors, open, resolve, scope, today, viewerId],
  )

  const recipient = target?.summary.recipient
  return (
    <ThanksContext.Provider value={value}>
      {children}
      {target && recipient && (
        <StickerSheet
          detail={target.detail}
          face={faceFor(colorFor(recipient.userId))}
          onClose={close}
          onSelect={setSelected}
          onSend={send}
          recipientName={recipient.displayName}
          selected={selected}
          sent={sent}
          setName={target.summary.setName}
          stickers={target.summary.stickers}
          theme={theme}
        />
      )}
    </ThanksContext.Provider>
  )
}
