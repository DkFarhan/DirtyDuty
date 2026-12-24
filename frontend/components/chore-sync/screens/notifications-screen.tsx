"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { Bell, Check, CircleAlert } from "lucide-react"
import { useChoreSync } from "@/lib/chore-sync/store"
import { notificationResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import { deviceTimeZone, resolveTimeZone } from "@/lib/datetime"
import { useOptionalHouseholds } from "@/lib/household/household-context"
import { focusRequestOnHome } from "@/lib/household/requests"
import {
  notificationApi,
  type Notification,
  type NotificationPage,
  type WaitingRequest,
} from "@/lib/notifications/api"
import { CategoryIcon } from "../category-icon"
import { goneMessage, notificationKind, REQUEST_CLOSED } from "../notifications/notification-kinds"
import { groupByDay, mergeFirstPage, rowTime } from "../notifications/notification-list"
import {
  InlineMessage,
  NoticeCard,
  NotificationsPage,
  type ResolvedTheme,
} from "../notifications/notification-parts"
import styles from "../notifications/notifications.module.css"

/** Requests shown before "Show all". */
const WAITING_SHOWN = 2
const TOAST_MS = 4500

type Loaded = {
  items: Notification[]
  nextCursor: string | null
  waiting: WaitingRequest[]
  newCount: number
  /** How many of those this visit has marked as read. */
  readCount: number
  /** When this visit marked things as read: rows read at one of these keep their dot. */
  readTimes: number[]
}

function requests(count: number) {
  return `${count} ${count === 1 ? "request" : "requests"}`
}

/**
 * Notifications (Figma N1–N9): open requests first, then everything else by day. Opening it reads
 * everything there was, so the counts elsewhere clear, but the dots stay until the screen is left.
 */
export function NotificationsScreen({ theme = "light" }: { theme?: ResolvedTheme }) {
  const { returnFromNotifications, openBoardPost, openBoardLists, navigate } = useChoreSync()
  const households = useOptionalHouseholds()
  const timeZone = resolveTimeZone(households?.activeHousehold?.timezone) ?? deviceTimeZone()
  const { invalidate: refreshCounts } = useDataSync(notificationResource)

  const [loaded, setLoaded] = useState<Loaded | null>(null)
  const [failed, setFailed] = useState(false)
  const [older, setOlder] = useState<"idle" | "loading" | "failed">("idle")
  const [showAllWaiting, setShowAllWaiting] = useState(false)
  const [toast, setToast] = useState<{ text: string } | null>(null)
  const loadedRef = useRef<Loaded | null>(null)
  const mounted = useRef(true)
  const refreshing = useRef<Promise<Loaded | null> | null>(null)
  const loadingOlder = useRef(false)
  const opening = useRef(false)

  const store = useCallback((next: Loaded) => {
    loadedRef.current = next
    setLoaded(next)
  }, [])

  const markRead = useCallback(
    async (page: NotificationPage) => {
      if (!page.readUpTo || !(page.newCount || page.waiting?.length)) return
      try {
        const { readAt } = await notificationApi.readUpTo(page.readUpTo)
        const current = loadedRef.current
        if (current) {
          store({
            ...current,
            readCount: current.readCount + (page.newCount ?? 0),
            readTimes: [...current.readTimes, Date.parse(readAt)],
          })
        }
        refreshCounts()
      } catch {
        // The counts stay, and the next open or refresh tries again.
      }
    },
    [refreshCounts, store],
  )

  /** Reads the first page (on open, and when the app comes back). One at a time. */
  const refresh = useCallback(() => {
    refreshing.current ??= (async () => {
      try {
        const page = await notificationApi.page()
        if (!mounted.current) return null
        const current = loadedRef.current
        const readCount = current?.readCount ?? 0
        const merged = current ? mergeFirstPage(current, page) : page
        const next: Loaded = {
          items: merged.items,
          nextCursor: merged.nextCursor,
          waiting: page.waiting ?? [],
          // What this visit already read, plus what is still unread.
          newCount: readCount + (page.newCount ?? 0),
          readCount,
          readTimes: current?.readTimes ?? [],
        }
        store(next)
        setFailed(false)
        await markRead(page)
        return next
      } catch {
        // A list already on screen stays as it is.
        if (mounted.current && !loadedRef.current) setFailed(true)
        return null
      } finally {
        refreshing.current = null
      }
    })()
    return refreshing.current
  }, [markRead, store])

  useEffect(() => {
    mounted.current = true
    void refresh()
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
    const cursor = loadedRef.current?.nextCursor
    if (!cursor || loadingOlder.current) return
    loadingOlder.current = true
    setOlder("loading")
    try {
      const page = await notificationApi.page(cursor)
      const current = loadedRef.current
      // A refresh may have started the list again meanwhile: this page no longer follows it.
      if (mounted.current && current?.nextCursor === cursor) {
        const known = new Set(current.items.map((item) => item.id))
        store({
          ...current,
          items: [...current.items, ...page.items.filter((item) => !known.has(item.id))],
          nextCursor: page.nextCursor,
        })
      }
      setOlder("idle")
    } catch {
      setOlder("failed")
    } finally {
      loadingOlder.current = false
    }
  }, [store])

  // Reaching the end of what's loaded loads the next page. Observed again for each page, so one
  // that doesn't fill the screen is followed by the next.
  const endRef = useRef<HTMLDivElement | null>(null)
  const nextCursor = loaded?.nextCursor ?? null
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

  useEffect(() => {
    if (!toast) return
    const timeout = window.setTimeout(() => setToast(null), TOAST_MS)
    return () => window.clearTimeout(timeout)
  }, [toast])

  /** Runs one opening tap at a time: a second tap while checking the first does nothing. */
  const once = async (open: () => Promise<void>) => {
    if (opening.current) return
    opening.current = true
    try {
      await open()
    } finally {
      opening.current = false
    }
  }

  const openRow = (item: Notification) =>
    once(async () => {
      const gone = goneMessage(item)
      if (gone) {
        // Offline or failing, open it anyway: the screen it leads to says what's wrong.
        const { available } = await notificationApi
          .target(item.id)
          .catch(() => ({ available: true }))
        if (!mounted.current) return
        if (!available) {
          setToast({ text: gone })
          return
        }
      }
      const { opens } = notificationKind(item.type)
      if (opens === "board-post" && item.referenceId) {
        openBoardPost(item.referenceId, "notifications")
      } else if (opens === "board-post" || opens === "board-list") {
        openBoardLists(item.referenceId)
      } else if (opens === "request") {
        if (item.referenceId) focusRequestOnHome(item.referenceId)
        navigate("dashboard")
      } else {
        navigate(opens)
      }
    })

  const openRequest = (request: WaitingRequest) =>
    once(async () => {
      // Someone may have answered it since the list loaded.
      await refreshing.current
      const latest = await refresh()
      if (!mounted.current) return
      if (latest && !latest.waiting.some((waiting) => waiting.id === request.id)) {
        setToast({ text: REQUEST_CLOSED })
        return
      }
      households?.selectHousehold(request.householdId)
      focusRequestOnHome(request.id)
      navigate("dashboard")
    })

  const isNew = (item: Notification) =>
    !item.readAt || loaded?.readTimes.includes(Date.parse(item.readAt))

  const waiting = loaded?.waiting ?? []
  const subtitle = loaded
    ? loaded.newCount > 0
      ? `${loaded.newCount} new`
      : waiting.length > 0 && loaded.items.length === 0
        ? `${requests(waiting.length)} waiting`
        : "You’re all caught up"
    : failed
      ? undefined
      : "Loading…"

  return (
    <NotificationsPage
      action={
        <button
          aria-label="Notification preferences"
          className={styles.tile}
          onClick={() => navigate("notification-preferences")}
          type="button"
        >
          <GearIcon />
        </button>
      }
      eyebrow="STAY IN THE LOOP"
      onBack={returnFromNotifications}
      subtitle={subtitle}
      theme={theme}
      title="Notifications"
    >
      {!loaded && !failed && <ListSkeleton />}
      {!loaded && failed && (
        <NoticeCard
          icon={CircleAlert}
          onRetry={() => {
            setFailed(false)
            void refresh()
          }}
          text="Check your connection and try again."
          title="Couldn’t load notifications"
        />
      )}
      {waiting.length > 0 && (
        <section aria-labelledby="waiting-heading" className={styles.group}>
          <div className={styles.groupHeading}>
            <h2 id="waiting-heading">Waiting for you</h2>
            <p>{requests(waiting.length)}</p>
          </div>
          {(showAllWaiting ? waiting : waiting.slice(0, WAITING_SHOWN)).map((request) => (
            <article className={styles.request} key={request.id}>
              <div className={styles.requestText}>
                <CategoryIcon name="who" />
                <div className={styles.rowText}>
                  <h3>{request.title}</h3>
                  <p>{request.message}</p>
                </div>
              </div>
              <button
                aria-label={`Open request: ${request.title}. ${request.message}`}
                className={styles.primary}
                onClick={() => void openRequest(request)}
                type="button"
              >
                Open request
              </button>
            </article>
          ))}
          {!showAllWaiting && waiting.length > WAITING_SHOWN && (
            <button className={styles.link} onClick={() => setShowAllWaiting(true)} type="button">
              Show all {requests(waiting.length)}
            </button>
          )}
        </section>
      )}
      {loaded && loaded.items.length === 0 && !loaded.nextCursor && (
        <NoticeCard
          {...(waiting.length > 0
            ? {
                icon: Check,
                title: "Nothing else new",
                text: "Reminders and updates from your household show up here.",
              }
            : {
                icon: Bell,
                roomy: true,
                title: "Nothing new",
                text: "Reminders, requests and updates from your household show up here.",
              })}
        />
      )}
      {loaded &&
        groupByDay(loaded.items, timeZone).map((group) => (
          <section aria-label={group.label} className={styles.group} key={group.label}>
            <div className={styles.groupHeading}>
              <h2>{group.label}</h2>
            </div>
            <ul className={styles.card}>
              {group.items.map((item) => {
                const time = rowTime(item, group.label, timeZone)
                const fresh = isNew(item)
                return (
                  <li key={item.id}>
                    <button
                      className={styles.row}
                      data-new={fresh || undefined}
                      onClick={() => void openRow(item)}
                      type="button"
                    >
                      <CategoryIcon name={notificationKind(item.type).icon} />
                      <span className={styles.rowText}>
                        {fresh && <span className="sr-only">New. </span>}
                        <strong>
                          {item.title}
                          <Stop after={item.title} />
                        </strong>
                        <span>
                          {item.message}
                          <Stop after={item.message} />
                        </span>
                      </span>
                      <span className={styles.meta}>
                        <span>
                          {time}
                          <span className="sr-only">
                            {group.label === "Earlier" ? "." : `, ${group.label}.`}
                          </span>
                        </span>
                        {fresh && <span className={styles.dot} />}
                      </span>
                    </button>
                  </li>
                )
              })}
            </ul>
          </section>
        ))}
      {loaded?.nextCursor && older !== "failed" && (
        <div
          aria-label={older === "loading" ? "Loading older notifications" : undefined}
          className={styles.card}
          ref={endRef}
          role={older === "loading" ? "status" : undefined}
        >
          <SkeletonRow lines={[150, 210]} />
        </div>
      )}
      {loaded?.nextCursor && older === "failed" && (
        <InlineMessage action={{ label: "Try again", onClick: () => void loadOlder() }}>
          Couldn’t load older notifications.
        </InlineMessage>
      )}
      {loaded && loaded.items.length > 0 && !loaded.nextCursor && (
        <p className={styles.footnote}>Notifications are deleted after 30 days.</p>
      )}
      <div aria-live="polite" className={styles.toastArea} role="status">
        {toast && (
          <p className={styles.toast}>
            <CircleAlert aria-hidden="true" size={20} strokeWidth={2.16} />
            {toast.text}
          </p>
        )}
      </div>
    </NotificationsPage>
  )
}

/** Ends a title or message for a screen reader, so it pauses before the next part. */
function Stop({ after }: { after: string }) {
  return /[.!?…]$/.test(after.trim()) ? null : <span className="sr-only">. </span>
}

function ListSkeleton() {
  return (
    <div aria-label="Loading notifications" className={styles.group} role="status">
      <span className={styles.skeleton} style={{ width: 90, height: 18 }} />
      <div className={styles.card}>
        {[
          [150, 210],
          [190, 150],
          [120, 200],
          [170, 180],
          [140, 190],
        ].map((lines) => (
          <SkeletonRow key={lines.join("-")} lines={lines} />
        ))}
      </div>
    </div>
  )
}

function SkeletonRow({ lines: [title, message] }: { lines: number[] }) {
  return (
    <div className={styles.skeletonRow}>
      <span className={styles.skeleton} style={{ width: 38, height: 38, borderRadius: 13 }} />
      <span className={styles.skeletonLines}>
        <span className={styles.skeleton} style={{ width: title, height: 12 }} />
        <span className={styles.skeleton} style={{ width: message, height: 10 }} />
      </span>
    </div>
  )
}

function GearIcon() {
  return (
    <svg
      aria-hidden="true"
      fill="none"
      height="22"
      stroke="currentColor"
      strokeLinecap="round"
      strokeLinejoin="round"
      strokeWidth="2.084"
      viewBox="0 0 22 22"
      width="22"
    >
      <circle cx="11" cy="11" r="2.75" />
      <path d="M9.16664 1.83334H12.8333L13.3833 4.125L15.5833 5.5L17.7833 4.58334L20.075 7.79167L18.5166 9.625L18.3333 11.9167L20.075 13.75L17.7833 16.9583L15.5833 16.0417L13.3833 17.4167L12.8333 19.25H9.16664L8.61664 17.4167L6.41664 16.0417L4.21664 16.9583L1.92497 13.75L3.48331 11.9167L3.29997 9.625L1.92497 7.79167L4.21664 4.58334L6.41664 5.5L8.61664 4.125L9.16664 1.83334Z" />
    </svg>
  )
}
