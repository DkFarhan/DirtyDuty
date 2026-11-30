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
  const { enabled, householdId, viewerId, viewerName, colorFor } = useProgress()
  const scope = enabled && householdId && viewerId ? `${viewerId}:${householdId}` : null
  const [overrides, setOverrides] = useState<{
    scope: string | null
    byKey: Map<string, ThanksSummary>
  }>({ scope: null, byKey: new Map() })
  const [errors, setErrors] = useState<Map<string, string>>(new Map())
  const [target, setTarget] = useState<ThanksTarget | null>(null)
  const [selected, setSelected] = useState<string>("")
  const [sent, setSent] = useState(false)
  const [today, setToday] = useState<{ scope: string; value: ThanksToday } | null>(null)
  const { revision } = useDataSync(
    householdId ? householdChoreResource(householdId) : "thanks:no-household",
  )
  const closeTimer = useRef<number | null>(null)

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

  useEffect(
    () => () => {
      if (closeTimer.current !== null) window.clearTimeout(closeTimer.current)
    },
    [],
  )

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

  const setOverride = useCallback(
    (key: string, value: ThanksSummary | null) => {
      setOverrides((previous) => {
        const next = new Map(previous.scope === scope ? previous.byKey : [])
        if (value) next.set(key, value)
        else next.delete(key)
        return { scope, byKey: next }
      })
    },
    [scope],
  )

  const open = useCallback((next: ThanksTarget) => {
    setTarget(next)
    setSelected(next.summary.stickers[0] ?? "")
    setSent(false)
  }, [])

  const close = useCallback(() => {
    setTarget(null)
    setSent(false)
  }, [])

  const send = useCallback(() => {
    if (!target || !householdId || !viewerId || !selected || sent) return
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
    setOverride(key, withViewerThanks(summary, viewer, selected))
    closeTimer.current = window.setTimeout(close, prefersReducedMotion() ? FADE_MS : POP_MS)
    thanksApi
      .send(householdId, summary, selected)
      .then((confirmed) => setOverride(key, confirmed))
      .catch((error: unknown) => {
        setOverride(key, null)
        setErrors((previous) =>
          new Map(previous).set(
            key,
            error instanceof Error && error.message
              ? error.message
              : "Couldn’t send your thanks. Try again.",
          ),
        )
      })
  }, [close, householdId, selected, sent, setOverride, target, viewerId, viewerName])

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
