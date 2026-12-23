"use client"

import { deviceTimeZone, formatDateTime, resolveTimeZone } from "@/lib/datetime"
import { useOptionalHouseholds } from "@/lib/household/household-context"
import { useProgressEnabled } from "@/lib/progress/progress-context"
import { focusRequestOnHome } from "@/lib/household/requests"
import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { ApiError } from "@/lib/auth/api"
import {
  notificationApi,
  type Notification,
  type NotificationPreferences,
  type NotificationStyle,
} from "@/lib/notifications/api"
import { removeBrowserPushSubscription } from "@/lib/notifications/push"
import { usePushSubscriptionHealth } from "@/lib/notifications/push-health"
import { useChoreSync } from "@/lib/chore-sync/store"
import { notificationResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import { SettingsRow } from "../primitives"
import type { Theme } from "@/components/theme/theme-provider"
import { ProfileDestinationHeader, ProfileDestinationView } from "./profile-screen-view"
import profileStyles from "./profile-screen-view.module.css"

/** Notifications aren't tied to a household, so delivery times are in the device's zone. */
function dateLabel(value: string) {
  return formatDateTime(value)
}

const preferenceLabels: Array<
  [
    keyof Pick<
      NotificationPreferences,
      | "choreAssignedEnabled"
      | "choreRemindersEnabled"
      | "overdueEnabled"
      | "choreCompletionEnabled"
      | "householdUpdatesEnabled"
      | "funnyNotificationsEnabled"
      | "competitiveNotificationsEnabled"
      | "thanksEnabled"
    >,
    string,
    string,
  ]
> = [
  ["choreAssignedEnabled", "Chore assignments", "When a chore is assigned to you."],
  ["choreRemindersEnabled", "Chore reminders", "Get a reminder when chores are due."],
  ["overdueEnabled", "Overdue reminders", "Reminders for chores past their due time."],
  ["choreCompletionEnabled", "Chore updates", "Updates when household chores are completed."],
  ["householdUpdatesEnabled", "Household updates", "New housemates and other household activity."],
  // Progress phase 7; shown only while the household has Progress on.
  ["thanksEnabled", "Thanks", "One notification a day when housemates thank you."],
  ["funnyNotificationsEnabled", "Funny messages", "Add a lighthearted tone to notifications."],
  [
    "competitiveNotificationsEnabled",
    "Competitive notifications",
    "Allow notifications that compare household activity.",
  ],
]
/** Progress's opt-in pushes (both off until switched on); shown only while Progress is on. */
const progressLabels: Array<
  [
    keyof Pick<NotificationPreferences, "weeklyRecapPushEnabled" | "streakRiskPushEnabled">,
    string,
    string,
  ]
> = [
  ["weeklyRecapPushEnabled", "Monday recap", "A short summary of your week after it closes."],
  [
    "streakRiskPushEnabled",
    "Streak at risk",
    "A reminder on Saturday evening if your streak could break.",
  ],
]
const notificationStyles: Array<[NotificationStyle, string]> = [
  ["NORMAL", "Normal"],
  ["FUNNY", "Funny"],
  ["MOTIVATIONAL", "Motivational"],
  ["COMPETITIVE", "Competitive"],
  ["MINIMAL", "Minimal"],
]

/** Quiet hours start at 10 PM and end at 8 AM until someone picks other times. */
const DEFAULT_QUIET_START = "22:00"
const DEFAULT_QUIET_END = "08:00"

export function NotificationsScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const { returnFromNotifications, openBoardPost, openBoardLists, navigate } = useChoreSync()
  // The zone quiet hours are judged in: the household's (the server falls back to it, as nobody
  // has a zone of their own yet), else this device's.
  const activeHousehold = useOptionalHouseholds()?.activeHousehold ?? null
  const quietHoursZone = resolveTimeZone(activeHousehold?.timezone) ?? deviceTimeZone()
  const progressEnabled = useProgressEnabled()
  const {
    state: pushHealth,
    refresh: refreshPushHealth,
    restore: restorePush,
    repair: repairPush,
    cancelPendingSetup,
    setPushEnabled,
  } = usePushSubscriptionHealth()
  const [items, setItems] = useState<Notification[]>([])
  const [unreadCount, setUnreadCount] = useState(0)
  const [status, setStatus] = useState<"loading" | "loaded" | "error">("loading")
  const [error, setError] = useState("")
  const [actionError, setActionError] = useState("")
  const [busyIds, setBusyIds] = useState<Set<string>>(() => new Set())
  const [markAllBusy, setMarkAllBusy] = useState(false)
  const [preferences, setPreferences] = useState<NotificationPreferences | null>(null)
  const [savedPreferences, setSavedPreferences] = useState<NotificationPreferences | null>(null)
  const [preferencesError, setPreferencesError] = useState("")
  const [preferencesBusy, setPreferencesBusy] = useState(false)
  const [preferencesSaved, setPreferencesSaved] = useState(false)
  const itemsRef = useRef<Notification[]>([])
  const unreadCountRef = useRef(0)
  const hasLoadedRef = useRef(false)
  const requestSequence = useRef(0)
  const preferencesRequestSequence = useRef(0)
  const preferencesEditSequence = useRef(0)
  const pendingReads = useRef(
    new Map<
      string,
      { previousReadAt: string | null; optimisticReadAt: string; serverConfirmed: boolean }
    >(),
  )
  const pendingReadAll = useRef(
    new Map<string, { previousReadAt: string | null; optimisticReadAt: string }>(),
  )
  const pendingReadAllCount = useRef<number | null>(null)
  const {
    revision: notificationRevision,
    invalidate: invalidateNotifications,
    claim,
    release,
  } = useDataSync(notificationResource)

  const load = useCallback(async () => {
    const requestId = ++requestSequence.current
    const hasLoaded = hasLoadedRef.current
    if (!hasLoaded) setStatus("loading")
    try {
      const [notifications, unread] = await Promise.all([
        notificationApi.list(),
        notificationApi.unreadCount(),
      ])
      if (requestId !== requestSequence.current) return
      const nextItems = notifications.map((notification) => {
        const pending = pendingReads.current.get(notification.id)
        if (pending && notification.readAt) {
          pending.serverConfirmed = true
          return notification
        }
        if (pending) {
          return { ...notification, readAt: pending.optimisticReadAt }
        }
        const pendingAll = pendingReadAll.current.get(notification.id)
        if (pendingAll && !notification.readAt) {
          return { ...notification, readAt: pendingAll.optimisticReadAt }
        }
        return notification
      })
      const pendingUnread = [...pendingReads.current.keys()].filter((id) =>
        notifications.some((notification) => notification.id === id && !notification.readAt),
      ).length
      const nextUnreadCount = pendingReadAll.current.size
        ? 0
        : Math.max(0, unread.count - pendingUnread)
      itemsRef.current = nextItems
      unreadCountRef.current = nextUnreadCount
      setItems(nextItems)
      setUnreadCount(nextUnreadCount)
      setError("")
      hasLoadedRef.current = true
      setStatus("loaded")
    } catch (cause) {
      if (requestId !== requestSequence.current) return
      setError(
        cause instanceof ApiError
          ? cause.message
          : hasLoaded
            ? "Unable to refresh notifications. Please try again."
            : "Unable to load notifications. Please try again.",
      )
      if (!hasLoaded) setStatus("error")
    }
  }, [])

  const loadPreferences = useCallback(async () => {
    const requestId = ++preferencesRequestSequence.current
    const editSequence = preferencesEditSequence.current
    setPreferencesError("")
    try {
      const nextPreferences = await notificationApi.preferences()
      if (
        requestId !== preferencesRequestSequence.current ||
        editSequence !== preferencesEditSequence.current
      ) {
        return
      }
      setPreferences(nextPreferences)
      setSavedPreferences(nextPreferences)
    } catch (cause) {
      if (requestId !== preferencesRequestSequence.current) return
      setPreferencesError(
        cause instanceof ApiError ? cause.message : "Unable to load notification preferences.",
      )
    }
  }, [])

  useEffect(() => {
    void load()
    return () => {
      requestSequence.current += 1
    }
  }, [load, notificationRevision])

  useEffect(() => {
    void loadPreferences()
    return () => {
      preferencesRequestSequence.current += 1
    }
  }, [loadPreferences])

  const markRead = async (notification: Notification) => {
    if (
      notification.readAt ||
      markAllBusy ||
      pendingReadAll.current.size > 0 ||
      pendingReads.current.has(notification.id) ||
      !claim(notification.id)
    ) {
      return
    }
    const current = itemsRef.current.find((item) => item.id === notification.id)
    if (!current || current.readAt) {
      release(notification.id)
      return
    }
    const optimisticReadAt = new Date().toISOString()
    pendingReads.current.set(notification.id, {
      previousReadAt: current.readAt,
      optimisticReadAt,
      serverConfirmed: false,
    })
    requestSequence.current += 1
    itemsRef.current = itemsRef.current.map((item) =>
      item.id === notification.id ? { ...item, readAt: optimisticReadAt } : item,
    )
    unreadCountRef.current = Math.max(0, unreadCountRef.current - 1)
    setItems(itemsRef.current)
    setUnreadCount(unreadCountRef.current)
    setBusyIds((currentIds) => new Set(currentIds).add(notification.id))
    setActionError("")
    try {
      await notificationApi.markRead(notification.id)
      pendingReads.current.delete(notification.id)
      invalidateNotifications()
    } catch (cause) {
      requestSequence.current += 1
      const pending = pendingReads.current.get(notification.id)
      if (pending && !pending.serverConfirmed) {
        itemsRef.current = itemsRef.current.map((item) =>
          item.id === notification.id && item.readAt === pending.optimisticReadAt
            ? { ...item, readAt: pending.previousReadAt }
            : item,
        )
        unreadCountRef.current += 1
        setItems(itemsRef.current)
        setUnreadCount(unreadCountRef.current)
      }
      pendingReads.current.delete(notification.id)
      setActionError(
        cause instanceof ApiError ? cause.message : "Unable to mark this notification as read.",
      )
      invalidateNotifications()
    } finally {
      release(notification.id)
      setBusyIds((currentIds) => {
        const next = new Set(currentIds)
        next.delete(notification.id)
        return next
      })
    }
  }

  const markAllRead = async () => {
    if (
      !unreadCountRef.current ||
      busyIds.size > 0 ||
      pendingReads.current.size > 0 ||
      markAllBusy ||
      !claim("read-all")
    ) {
      return
    }
    const optimisticReadAt = new Date().toISOString()
    pendingReadAllCount.current = unreadCountRef.current
    const unreadItems = itemsRef.current.filter((item) => !item.readAt)
    pendingReadAll.current = new Map(
      unreadItems.map((item) => [item.id, { previousReadAt: item.readAt, optimisticReadAt }]),
    )
    requestSequence.current += 1
    itemsRef.current = itemsRef.current.map((item) =>
      item.readAt ? item : { ...item, readAt: optimisticReadAt },
    )
    unreadCountRef.current = 0
    setItems(itemsRef.current)
    setUnreadCount(0)
    setMarkAllBusy(true)
    setActionError("")
    try {
      await notificationApi.markAllRead()
      pendingReadAll.current.clear()
      pendingReadAllCount.current = null
      invalidateNotifications()
    } catch (cause) {
      requestSequence.current += 1
      itemsRef.current = itemsRef.current.map((item) => {
        const pending = pendingReadAll.current.get(item.id)
        return pending && item.readAt === pending.optimisticReadAt
          ? { ...item, readAt: pending.previousReadAt }
          : item
      })
      unreadCountRef.current =
        pendingReadAllCount.current ?? itemsRef.current.filter((item) => !item.readAt).length
      setItems(itemsRef.current)
      setUnreadCount(unreadCountRef.current)
      pendingReadAll.current.clear()
      pendingReadAllCount.current = null
      setActionError(
        cause instanceof ApiError ? cause.message : "Unable to mark notifications as read.",
      )
      invalidateNotifications()
    } finally {
      release("read-all")
      setMarkAllBusy(false)
    }
  }

  const savePreferences = async () => {
    if (!preferences || preferencesBusy) return
    const previousPushState = savedPreferences?.pushEnabled ?? false
    const editSequence = preferencesEditSequence.current
    preferencesRequestSequence.current += 1
    setPreferencesBusy(true)
    setPreferencesError("")
    setPreferencesSaved(false)
    try {
      if (preferences.pushEnabled !== previousPushState) {
        if (preferences.pushEnabled) {
          const restored = await restorePush()
          if (!restored) {
            throw new Error("Push notifications could not be enabled. Please try again.")
          }
        } else {
          const endpoint = await removeBrowserPushSubscription()
          if (endpoint) {
            try {
              await notificationApi.unsubscribePush(endpoint)
            } catch (cause) {
              throw new Error(
                cause instanceof ApiError
                  ? cause.message
                  : "Push notifications could not be disabled. Please try again.",
                { cause },
              )
            }
          }
        }
      }

      const updated = await notificationApi.updatePreferences(preferences)
      setSavedPreferences(updated)
      if (editSequence === preferencesEditSequence.current) {
        setPreferences(updated)
        setPreferencesSaved(true)
      }
      setPushEnabled(updated.pushEnabled)
    } catch (cause) {
      setPreferencesError(
        cause instanceof ApiError
          ? cause.message
          : cause instanceof Error
            ? cause.message
            : "Unable to save notification preferences.",
      )
    } finally {
      setPreferencesBusy(false)
    }
  }

  const recoverPush = async () => {
    if (pushHealth.status !== "attention") return
    if (pushHealth.reason === "check-failed" || pushHealth.reason === "permission-denied") {
      await refreshPushHealth(true)
    } else if (pushHealth.reason === "vapid-key-mismatch") {
      if (await repairPush()) await loadPreferences()
    } else {
      await restorePush()
    }
  }

  const quietHoursInvalid = Boolean(
    preferences?.quietHoursEnabled &&
    preferences.quietHoursStart &&
    preferences.quietHoursStart === preferences.quietHoursEnd,
  )
  const updatePreference = <K extends keyof NotificationPreferences>(
    key: K,
    value: NotificationPreferences[K],
  ) => {
    if (key === "pushEnabled" && value === false) cancelPendingSetup()
    preferencesEditSequence.current += 1
    setPreferences((current) => (current ? { ...current, [key]: value } : current))
    setPreferencesSaved(false)
  }

  const hasPreferencesChanges = useMemo(() => {
    if (!preferences || !savedPreferences) return false
    return JSON.stringify(preferences) !== JSON.stringify(savedPreferences)
  }, [preferences, savedPreferences])

  return (
    <ProfileDestinationView destination="notifications" theme={theme}>
      {
        <ProfileDestinationHeader
          eyebrow="STAY IN THE LOOP"
          title="Notifications"
          subtitle={unreadCount ? `${unreadCount} unread` : "You're all caught up"}
          back={returnFromNotifications}
          theme={theme}
          action={
            unreadCount > 0 ? (
              <button
                className={profileStyles.notificationsReadAll}
                disabled={markAllBusy || busyIds.size > 0}
                onClick={() => void markAllRead()}
                type="button"
              >
                Read all
              </button>
            ) : undefined
          }
        />
      }
      <main className={profileStyles.notificationsMain}>
        {
          <div className={profileStyles.notificationsIntro}>
            <p>HOUSEHOLD UPDATES</p>
            <h2>Your activity</h2>
          </div>
        }
        {(actionError || (status === "loaded" && error)) && (
          <div className={`${profileStyles.uiPanel} flex items-center gap-3`}>
            <p className={`${profileStyles.uiError} flex-1`} role="alert">
              {actionError || error}
            </p>
            {status === "loaded" && error && (
              <button
                className={`${profileStyles.uiLink} shrink-0`}
                onClick={() => void load()}
                type="button"
              >
                Retry
              </button>
            )}
          </div>
        )}
        {status === "loading" && (
          <div
            aria-label="Loading notifications"
            className={`${profileStyles.uiPanel} h-44 animate-pulse`}
            role="status"
          />
        )}
        {status === "error" && (
          <div className={`${profileStyles.uiPanel} text-center`}>
            <p role="alert" className={profileStyles.uiError}>
              {error}
            </p>
            <button
              className={`${profileStyles.uiSecondary} mt-3`}
              onClick={() => void load()}
              type="button"
            >
              Try again
            </button>
          </div>
        )}
        {status === "loaded" && items.length === 0 && (
          <div className={`${profileStyles.uiPanel} px-5 py-9 text-center`}>
            <div className="mb-2 text-3xl" aria-hidden="true">
              🔔
            </div>
            <h2 className={profileStyles.uiTitle}>No notifications yet</h2>
            <p className={profileStyles.uiText}>Household updates will show up here.</p>
          </div>
        )}
        {status === "loaded" && items.length > 0 && (
          <section aria-label="Your notifications" className="flex flex-col gap-2">
            {items.map((item) => {
              const read = Boolean(item.readAt)
              return (
                <article
                  key={item.id}
                  className={profileStyles.notificationCard}
                  data-read={read ? "true" : "false"}
                >
                  <div className={profileStyles.notificationCardContent}>
                    <span
                      aria-hidden="true"
                      className={profileStyles.notificationStatus}
                      data-read={read ? "true" : "false"}
                    />
                    <div className="min-w-0 flex-1">
                      <div className="flex flex-wrap items-center gap-2">
                        <h2 className={profileStyles.notificationTitle}>{item.title}</h2>
                        {!read && <span className={"sr-only"}>Unread</span>}
                      </div>
                      <p className={profileStyles.notificationMessage}>{item.message}</p>
                      <p className={profileStyles.notificationTimestamp}>
                        {dateLabel(item.deliveredAt ?? item.sentAt ?? item.createdAt)}
                      </p>
                      {item.referenceType === "BOARD_POST" && item.referenceId && (
                        <button
                          aria-label={`Open post: ${item.title}`}
                          className={profileStyles.notificationMarkRead}
                          onClick={() => {
                            if (!read) void markRead(item)
                            openBoardPost(item.referenceId!, "notifications")
                          }}
                          type="button"
                        >
                          Open post
                        </button>
                      )}
                      {item.referenceType === "CHORE_REQUEST" && item.referenceId && (
                        <button
                          aria-label={`Open request: ${item.title}`}
                          className={profileStyles.notificationMarkRead}
                          onClick={() => {
                            if (!read) void markRead(item)
                            focusRequestOnHome(item.referenceId!)
                            navigate("dashboard")
                          }}
                          type="button"
                        >
                          Open request
                        </button>
                      )}
                      {item.type === "CHORE_DONE_WITH_YOU" && (
                        <button
                          aria-label={`Open My Chores: ${item.title}`}
                          className={profileStyles.notificationMarkRead}
                          onClick={() => {
                            if (!read) void markRead(item)
                            navigate("my-chores")
                          }}
                          type="button"
                        >
                          Open My Chores
                        </button>
                      )}
                      {item.referenceType === "BOARD_LIST" && item.referenceId && (
                        <button
                          aria-label={`Open list: ${item.title}`}
                          className={profileStyles.notificationMarkRead}
                          onClick={() => {
                            if (!read) void markRead(item)
                            openBoardLists(item.referenceId)
                          }}
                          type="button"
                        >
                          Open list
                        </button>
                      )}
                      {!read && (
                        <button
                          aria-label={`Mark as read: ${item.title}`}
                          className={profileStyles.notificationMarkRead}
                          disabled={busyIds.has(item.id) || markAllBusy}
                          onClick={() => void markRead(item)}
                          type="button"
                        >
                          {busyIds.has(item.id) ? "Marking read…" : "Mark as read"}
                        </button>
                      )}
                    </div>
                  </div>
                </article>
              )
            })}
          </section>
        )}

        <section className={profileStyles.uiPanel}>
          <h2 className={profileStyles.uiTitle}>Notification preferences</h2>
          <p className={profileStyles.uiText}>Choose which household notifications you receive.</p>
          {!preferences && (
            <div className="mt-3">
              {preferencesError ? (
                <>
                  <p role="alert" className={profileStyles.uiError}>
                    {preferencesError}
                  </p>
                  <button
                    className={profileStyles.uiLink}
                    onClick={() => void loadPreferences()}
                    type="button"
                  >
                    Try again
                  </button>
                </>
              ) : (
                <p className={profileStyles.uiNote}>Loading preferences…</p>
              )}
            </div>
          )}
          {preferences && (
            <div className="mt-4">
              <label
                className={`${profileStyles.uiLabel} ${profileStyles.uiDivider} flex flex-col gap-2 pb-4`}
              >
                <span>Notification style</span>
                <select
                  aria-label="Notification style"
                  className={profileStyles.uiInput}
                  onChange={(event) =>
                    updatePreference(
                      "notificationStyleOverride",
                      notificationStyles.find(([style]) => style === event.target.value)?.[0] ??
                        null,
                    )
                  }
                  value={preferences.notificationStyleOverride ?? ""}
                >
                  <option value="">
                    Use household default ({preferences.householdNotificationStyle.toLowerCase()})
                  </option>
                  {notificationStyles.map(([value, label]) => (
                    <option key={value} value={value}>
                      {label}
                    </option>
                  ))}
                </select>
              </label>
              <p className={profileStyles.uiSettingsGroup}>Household activity</p>
              {preferenceLabels
                .slice(0, 6)
                .filter(([key]) => key !== "thanksEnabled" || progressEnabled)
                .map(([key, label, detail]) => (
                  <SettingsRow description={detail} key={key} label={label}>
                    <input
                      aria-label={label}
                      checked={preferences[key]}
                      className={profileStyles.uiCheckbox}
                      onChange={(event) => updatePreference(key, event.target.checked)}
                      type="checkbox"
                    />
                  </SettingsRow>
                ))}
              {progressEnabled && (
                <>
                  <p className={profileStyles.uiSettingsGroup}>Progress</p>
                  {progressLabels.map(([key, label, detail]) => (
                    <SettingsRow description={detail} key={key} label={label}>
                      <input
                        aria-label={label}
                        checked={preferences[key]}
                        className={profileStyles.uiCheckbox}
                        onChange={(event) => updatePreference(key, event.target.checked)}
                        type="checkbox"
                      />
                    </SettingsRow>
                  ))}
                </>
              )}
              <p className={profileStyles.uiSettingsGroup}>Message preferences</p>
              {preferenceLabels.slice(6).map(([key, label, detail]) => (
                <SettingsRow description={detail} key={key} label={label}>
                  <input
                    aria-label={label}
                    checked={preferences[key]}
                    className={profileStyles.uiCheckbox}
                    onChange={(event) => updatePreference(key, event.target.checked)}
                    type="checkbox"
                  />
                </SettingsRow>
              ))}
              <SettingsRow
                description="Enable push notifications for this browser."
                label="Push notifications"
              >
                <input
                  aria-label="Push notifications"
                  checked={preferences.pushEnabled}
                  className={profileStyles.uiCheckbox}
                  onChange={(event) => updatePreference("pushEnabled", event.target.checked)}
                  type="checkbox"
                />
              </SettingsRow>
              {preferences.pushEnabled &&
                savedPreferences?.pushEnabled &&
                pushHealth.status !== "disabled" && (
                  <div
                    className={`${profileStyles.uiDivider} px-1 py-3 text-xs text-[var(--ui-muted)]`}
                  >
                    {(pushHealth.status === "loading" || pushHealth.status === "checking") && (
                      <p>Checking this browser’s push setup…</p>
                    )}
                    {pushHealth.status === "healthy" && (
                      <p role="status" className="text-[var(--ui-accent)]">
                        This browser’s push subscription is synchronized.
                      </p>
                    )}
                    {pushHealth.status === "attention" && (
                      <>
                        <p role={pushHealth.reason === "check-failed" ? "alert" : undefined}>
                          {pushHealth.message}
                        </p>
                        {pushHealth.reason !== "unsupported" && (
                          <button
                            className={profileStyles.uiLink}
                            onClick={() => void recoverPush()}
                            type="button"
                          >
                            {pushHealth.reason === "sync-required"
                              ? "Sync this browser"
                              : pushHealth.reason === "check-failed"
                                ? "Retry push check"
                                : pushHealth.reason === "permission-denied"
                                  ? "Check permission again"
                                  : pushHealth.reason === "vapid-key-mismatch"
                                    ? "Repair push notifications"
                                    : "Restore push notifications"}
                          </button>
                        )}
                      </>
                    )}
                  </div>
                )}
              <SettingsRow
                description="Hold pushes for a few hours, like overnight."
                label="Quiet hours"
              >
                <input
                  aria-label="Quiet hours"
                  checked={preferences.quietHoursEnabled}
                  className={profileStyles.uiCheckbox}
                  onChange={(event) => {
                    const on = event.target.checked
                    updatePreference("quietHoursEnabled", on)
                    // First time on: 10 PM to 8 AM.
                    if (on && !preferences.quietHoursStart) {
                      updatePreference("quietHoursStart", DEFAULT_QUIET_START)
                    }
                    if (on && !preferences.quietHoursEnd) {
                      updatePreference("quietHoursEnd", DEFAULT_QUIET_END)
                    }
                  }}
                  type="checkbox"
                />
              </SettingsRow>
              {preferences.quietHoursEnabled && (
                <div className={`${profileStyles.uiDivider} py-3`}>
                  <div className="grid grid-cols-2 gap-3">
                    <label className={profileStyles.uiLabel}>
                      From
                      <input
                        aria-label="Quiet hours from"
                        className={profileStyles.uiInput}
                        onChange={(event) =>
                          updatePreference(
                            "quietHoursStart",
                            event.target.value || DEFAULT_QUIET_START,
                          )
                        }
                        type="time"
                        value={preferences.quietHoursStart ?? DEFAULT_QUIET_START}
                      />
                    </label>
                    <label className={profileStyles.uiLabel}>
                      To
                      <input
                        aria-label="Quiet hours to"
                        className={profileStyles.uiInput}
                        onChange={(event) =>
                          updatePreference("quietHoursEnd", event.target.value || DEFAULT_QUIET_END)
                        }
                        type="time"
                        value={preferences.quietHoursEnd ?? DEFAULT_QUIET_END}
                      />
                    </label>
                  </div>
                  <p className={profileStyles.uiNote}>
                    Times are in your time zone ({quietHoursZone}).
                  </p>
                  <p className={profileStyles.uiNote}>
                    Notifications wait until the end of quiet hours. They still appear in the app
                    right away.
                  </p>
                  {quietHoursInvalid && (
                    <p className={profileStyles.uiError} role="alert">
                      Quiet hours can&apos;t start and end at the same time.
                    </p>
                  )}
                </div>
              )}
              <button
                className={`${profileStyles.uiPrimary} ${profileStyles.uiWide} mt-3`}
                disabled={preferencesBusy || !hasPreferencesChanges || quietHoursInvalid}
                onClick={() => void savePreferences()}
                type="button"
              >
                {preferencesBusy ? "Saving…" : "Save preferences"}
              </button>
              {preferencesSaved && (
                <p role="status" className={`${profileStyles.uiNote} text-center`}>
                  Preferences saved.
                </p>
              )}
              {preferencesError && (
                <p role="alert" className={profileStyles.uiError}>
                  {preferencesError}
                </p>
              )}
            </div>
          )}
        </section>
      </main>
    </ProfileDestinationView>
  )
}
