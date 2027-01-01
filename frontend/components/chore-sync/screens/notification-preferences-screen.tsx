"use client"

import { useCallback, useEffect, useRef, useState, type ReactNode } from "react"
import { Check, ChevronRight, CircleAlert, Clock, Smartphone } from "lucide-react"
import { ApiError } from "@/lib/auth/api"
import { useChoreSync } from "@/lib/chore-sync/store"
import { deviceTimeZone, formatClockTime, resolveTimeZone } from "@/lib/datetime"
import { useOptionalHouseholds } from "@/lib/household/household-context"
import {
  notificationApi,
  type NotificationPreferences,
  type NotificationStyle,
} from "@/lib/notifications/api"
import { removeBrowserPushSubscription } from "@/lib/notifications/push"
import { usePushSubscriptionHealth } from "@/lib/notifications/push-health"
import { useProgressEnabled } from "@/lib/progress/progress-context"
import { useUnsavedChangesWarning } from "@/lib/use-unsaved-changes-warning"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { InlineMessage, NoticeCard, BottomSheet, SubPage, type ResolvedTheme } from "../page-parts"
import styles from "../notifications/notifications.module.css"
import shared from "../page-parts.module.css"
import { useBackCloses } from "../use-back-closes"

type Toggle = {
  [K in keyof NotificationPreferences]: NotificationPreferences[K] extends boolean ? K : never
}[keyof NotificationPreferences]
type Setting = [key: Toggle, label: string, detail: string]

const hearAbout: Setting[] = [
  ["choreAssignedEnabled", "Chore assignments", "When a chore is assigned to you."],
  ["choreRemindersEnabled", "Chore reminders", "Get a reminder when chores are due."],
  ["overdueEnabled", "Overdue reminders", "Reminders for chores past their due time."],
  ["choreCompletionEnabled", "Chore updates", "Updates when household chores are completed."],
  ["householdUpdatesEnabled", "Household updates", "New housemates and other household activity."],
]
/** Only while the household has Progress on. */
const thanks: Setting = [
  "thanksEnabled",
  "Thanks",
  "One notification a day when housemates thank you.",
]
/** Progress's opt-in pushes; only while the household has Progress on. */
const progress: Setting[] = [
  ["weeklyRecapPushEnabled", "Monday recap", "A short summary of your week after it closes."],
  [
    "streakRiskPushEnabled",
    "Streak at risk",
    "A reminder on Saturday evening if your streak could break.",
  ],
]
const sounds: Setting[] = [
  ["funnyNotificationsEnabled", "Funny messages", "Add a lighthearted tone to notifications."],
  [
    "competitiveNotificationsEnabled",
    "Competitive notifications",
    "Allow notifications that compare household activity.",
  ],
]
const styleNames: Record<NotificationStyle, string> = {
  NORMAL: "Normal",
  FUNNY: "Funny",
  MOTIVATIONAL: "Motivational",
  COMPETITIVE: "Competitive",
  MINIMAL: "Minimal",
}
const notificationStyles = Object.keys(styleNames) as NotificationStyle[]

/** Quiet hours start at 10 PM and end at 8 AM until someone picks other times. */
const DEFAULT_QUIET_START = "22:00"
const DEFAULT_QUIET_END = "08:00"
const SAVED_MS = 3000
const SAVE_FAILED = "Couldn’t save your preferences. Check your connection and try again."

/** Notification preferences (Figma N3 and P1–P7), behind the gear on Notifications. */
export function NotificationPreferencesScreen({ theme = "light" }: { theme?: ResolvedTheme }) {
  const { navigate } = useChoreSync()
  // The zone quiet hours are judged in: the household's (the server falls back to it, as nobody
  // has a zone of their own yet), else this device's.
  const household = useOptionalHouseholds()?.activeHousehold ?? null
  const timeZone = resolveTimeZone(household?.timezone) ?? deviceTimeZone()
  const progressEnabled = useProgressEnabled()
  const {
    state: pushHealth,
    device,
    refresh: refreshPushHealth,
    restore: restorePush,
    repair: repairPush,
    cancelPendingSetup,
    setPushEnabled,
  } = usePushSubscriptionHealth()

  const [preferences, setPreferences] = useState<NotificationPreferences | null>(null)
  const [saved, setSaved] = useState<NotificationPreferences | null>(null)
  const [loadFailed, setLoadFailed] = useState(false)
  const [saveError, setSaveError] = useState("")
  const [busy, setBusy] = useState(false)
  const [justSaved, setJustSaved] = useState(false)
  const [pickingStyle, setPickingStyle] = useState(false)
  const [leaving, setLeaving] = useState(false)
  const loadSequence = useRef(0)
  const editSequence = useRef(0)

  const load = useCallback(async () => {
    const request = ++loadSequence.current
    const edits = editSequence.current
    try {
      const next = await notificationApi.preferences()
      if (request !== loadSequence.current || edits !== editSequence.current) return
      setPreferences(next)
      setSaved(next)
      setLoadFailed(false)
    } catch {
      if (request === loadSequence.current) setLoadFailed(true)
    }
  }, [])

  useRetryOnReturn(loadFailed, load)

  useEffect(() => {
    void load()
    return () => {
      loadSequence.current += 1
    }
  }, [load])

  useEffect(() => {
    if (!justSaved) return
    const timeout = window.setTimeout(() => setJustSaved(false), SAVED_MS)
    return () => window.clearTimeout(timeout)
  }, [justSaved])

  const dirty = Boolean(
    preferences && saved && JSON.stringify(preferences) !== JSON.stringify(saved),
  )
  const leave = () => navigate("notifications")
  useUnsavedChangesWarning(dirty)
  // The browser's Back with unsaved changes asks first, like the page's own.
  useBackCloses(dirty && !leaving, () => setLeaving(true))

  const update = (change: Partial<NotificationPreferences>) => {
    if (change.pushEnabled === false) cancelPendingSetup()
    editSequence.current += 1
    setPreferences((current) => current && { ...current, ...change })
    setJustSaved(false)
    setSaveError("")
  }

  /** Saves, first setting this browser up for push or taking it off. True when it worked. */
  const save = async () => {
    if (!preferences || busy) return false
    const edits = editSequence.current
    loadSequence.current += 1
    setBusy(true)
    setSaveError("")
    setJustSaved(false)
    try {
      if (preferences.pushEnabled !== (saved?.pushEnabled ?? false)) {
        if (preferences.pushEnabled) {
          if (!(await restorePush())) {
            setSaveError("Push notifications could not be enabled. Please try again.")
            return false
          }
        } else {
          const endpoint = await removeBrowserPushSubscription()
          if (endpoint) await notificationApi.unsubscribePush(endpoint)
        }
      }
      const updated = await notificationApi.updatePreferences(preferences)
      setSaved(updated)
      if (edits === editSequence.current) {
        setPreferences(updated)
        setJustSaved(true)
      }
      setPushEnabled(updated.pushEnabled)
      return true
    } catch (cause) {
      // The server's own words when it refused; anything else is the connection.
      setSaveError(
        cause instanceof ApiError && cause.kind === "validation" ? cause.message : SAVE_FAILED,
      )
      return false
    } finally {
      setBusy(false)
    }
  }

  const recoverPush = async () => {
    if (pushHealth.status !== "attention") {
      // Blocked before push was ever set up here.
      await refreshPushHealth(true)
    } else if (pushHealth.reason === "check-failed" || pushHealth.reason === "permission-denied") {
      await refreshPushHealth(true)
    } else if (pushHealth.reason === "vapid-key-mismatch") {
      if (await repairPush()) await load()
    } else {
      await restorePush()
    }
  }

  const page = (children: ReactNode) => (
    <SubPage
      eyebrow="NOTIFICATIONS"
      onBack={() => (dirty ? setLeaving(true) : leave())}
      subtitle="Choose what reaches you"
      theme={theme}
      title="Preferences"
    >
      {children}
    </SubPage>
  )

  if (!preferences) {
    return page(
      loadFailed ? (
        <NoticeCard
          icon={CircleAlert}
          onRetry={() => {
            setLoadFailed(false)
            void load()
          }}
          text="Check your connection and try again."
          title="Couldn’t load your preferences"
        />
      ) : (
        <PreferencesSkeleton />
      ),
    )
  }

  const quietStart = preferences.quietHoursStart ?? DEFAULT_QUIET_START
  const quietEnd = preferences.quietHoursEnd ?? DEFAULT_QUIET_END
  const quietInvalid = preferences.quietHoursEnabled && quietStart === quietEnd
  const canSave = dirty && !busy && !quietInvalid

  const attention = pushHealth.status === "attention" ? pushHealth.reason : null
  const unsupported = device.permission === "unsupported" || attention === "unsupported"
  const blocked =
    !unsupported &&
    preferences.pushEnabled &&
    (device.permission === "denied" || attention === "permission-denied")
  const pushOn = preferences.pushEnabled && !unsupported && !blocked
  const pushSavedOn = pushOn && saved?.pushEnabled === true
  const checking =
    pushSavedOn && (pushHealth.status === "loading" || pushHealth.status === "checking")

  const setting = ([key, label, detail]: Setting) => (
    <SettingToggle
      checked={preferences[key]}
      detail={detail}
      key={key}
      label={label}
      onChange={(on) => update({ [key]: on })}
    />
  )

  return (
    <>
      {page(
        <div className={styles.preferences}>
          <SettingsGroup title="This phone">
            <div>
              <SettingToggle
                checked={pushOn}
                checking={checking}
                detail="Get alerts when the app is closed."
                disabled={unsupported}
                label="Push notifications"
                onChange={(on) => update({ pushEnabled: on })}
              />
              {unsupported ? (
                <PushNote icon={Smartphone}>
                  This browser can’t get push notifications. On iPhone, add DirtyDuty to your Home
                  Screen and open it from there.
                </PushNote>
              ) : blocked ? (
                <PushNote action={{ label: "Check again", onClick: () => void recoverPush() }}>
                  Notifications are blocked for DirtyDuty. Allow them in your browser or phone
                  settings, then come back.
                </PushNote>
              ) : checking ? (
                <PushNote icon={Clock}>Checking this phone’s setup…</PushNote>
              ) : pushSavedOn && pushHealth.status === "healthy" ? (
                <PushNote icon={Check}>This phone is set up to get notifications.</PushNote>
              ) : pushSavedOn && attention === "check-failed" ? (
                <PushNote action={{ label: "Try again", onClick: () => void recoverPush() }}>
                  Couldn’t check this phone’s setup.
                </PushNote>
              ) : pushSavedOn && attention ? (
                <PushNote action={{ label: "Set up again", onClick: () => void recoverPush() }}>
                  This phone stopped getting notifications. Set it up again to keep getting
                  reminders.
                </PushNote>
              ) : null}
            </div>
            <div>
              <SettingToggle
                checked={preferences.quietHoursEnabled}
                detail="Hold pushes for a few hours, like overnight."
                label="Quiet hours"
                onChange={(on) =>
                  update(
                    on
                      ? {
                          quietHoursEnabled: true,
                          quietHoursStart: quietStart,
                          quietHoursEnd: quietEnd,
                        }
                      : { quietHoursEnabled: false },
                  )
                }
              />
              {preferences.quietHoursEnabled && (
                <div className={styles.settingExtra}>
                  <div className={styles.times}>
                    <TimeField
                      describedBy={quietInvalid ? "quiet-hours-error" : undefined}
                      label="From"
                      name="Quiet hours from"
                      onChange={(value) =>
                        update({ quietHoursStart: value || DEFAULT_QUIET_START })
                      }
                      value={quietStart}
                    />
                    <TimeField
                      describedBy={quietInvalid ? "quiet-hours-error" : undefined}
                      label="To"
                      name="Quiet hours to"
                      onChange={(value) => update({ quietHoursEnd: value || DEFAULT_QUIET_END })}
                      value={quietEnd}
                    />
                  </div>
                  {quietInvalid ? (
                    <p className={styles.invalid} id="quiet-hours-error" role="alert">
                      Quiet hours can’t start and end at the same time.
                    </p>
                  ) : (
                    <p className={shared.footnote}>
                      Notifications wait until the end of quiet hours. They still appear in the app
                      right away. Times are in your time zone ({timeZone}).
                    </p>
                  )}
                </div>
              )}
            </div>
          </SettingsGroup>
          <SettingsGroup title="What you hear about">
            {[...hearAbout, ...(progressEnabled ? [thanks] : [])].map(setting)}
          </SettingsGroup>
          {progressEnabled && (
            <SettingsGroup title="Progress">{progress.map(setting)}</SettingsGroup>
          )}
          <SettingsGroup title="How they sound">
            {sounds.map(setting)}
            <button
              aria-haspopup="dialog"
              className={styles.styleRow}
              onClick={() => setPickingStyle(true)}
              type="button"
            >
              <strong>Notification style</strong>
              {preferences.notificationStyleOverride
                ? styleNames[preferences.notificationStyleOverride]
                : "Household default"}
              <ChevronRight aria-hidden="true" size={16} strokeWidth={2.4} />
            </button>
          </SettingsGroup>
          <div className={styles.save}>
            {saveError && <InlineMessage>{saveError}</InlineMessage>}
            <button
              className={`${shared.primary} page-button`}
              disabled={!canSave}
              onClick={() => void save()}
              type="button"
            >
              {busy ? "Saving…" : "Save preferences"}
            </button>
            <div role="status">
              {justSaved && (
                <p className={styles.saved}>
                  <Check aria-hidden="true" size={15} strokeWidth={2.9} />
                  Preferences saved
                </p>
              )}
            </div>
          </div>
        </div>,
      )}
      {pickingStyle && (
        <BottomSheet
          eyebrow="NOTIFICATIONS"
          onClose={() => setPickingStyle(false)}
          theme={theme}
          title="Notification style"
        >
          <div aria-label="Notification style" className={shared.options} role="radiogroup">
            {[null, ...notificationStyles].map((style) => (
              <button
                aria-checked={preferences.notificationStyleOverride === style}
                className={shared.option}
                key={style ?? "default"}
                onClick={() => {
                  update({ notificationStyleOverride: style })
                  setPickingStyle(false)
                }}
                role="radio"
                type="button"
              >
                <span className={styles.settingText}>
                  <strong>{style ? styleNames[style] : "Household default"}</strong>
                  {!style && (
                    <span>
                      {styleNames[preferences.householdNotificationStyle]}, set in Household
                      settings
                    </span>
                  )}
                </span>
                <span aria-hidden="true" className={shared.mark}>
                  {preferences.notificationStyleOverride === style && (
                    <Check size={14} strokeWidth={3.1} />
                  )}
                </span>
              </button>
            ))}
          </div>
        </BottomSheet>
      )}
      {leaving && (
        <BottomSheet
          eyebrow="PREFERENCES"
          onClose={() => setLeaving(false)}
          text="You changed your notification preferences but haven’t saved them."
          theme={theme}
          title="Save your changes?"
        >
          <div className={styles.sheetActions}>
            <button className={shared.secondary} onClick={leave} type="button">
              Don’t save
            </button>
            <button
              className={shared.primary}
              disabled={busy || quietInvalid}
              onClick={async () => {
                if (await save()) leave()
                else setLeaving(false)
              }}
              type="button"
            >
              {busy ? "Saving…" : "Save"}
            </button>
          </div>
        </BottomSheet>
      )}
    </>
  )
}

function SettingsGroup({ title, children }: { title: string; children: ReactNode }) {
  return (
    <section aria-label={title} className={shared.group}>
      <div className={shared.groupHeading}>
        <h2>{title}</h2>
      </div>
      <div className={`${shared.card} ${styles.settings}`}>{children}</div>
    </section>
  )
}

function SettingToggle({
  label,
  detail,
  checked,
  checking = false,
  disabled = false,
  onChange,
}: {
  label: string
  detail: string
  checked: boolean
  checking?: boolean
  disabled?: boolean
  onChange: (on: boolean) => void
}) {
  return (
    <label className={styles.setting}>
      <span className={styles.settingText}>
        <strong>{label}</strong>
        <span>{detail}</span>
      </span>
      <input
        aria-description={detail}
        aria-label={label}
        checked={checked}
        className={styles.toggle}
        data-checking={checking || undefined}
        disabled={disabled}
        onChange={(event) => onChange(event.target.checked)}
        role="switch"
        type="checkbox"
      />
    </label>
  )
}

function PushNote({
  icon,
  action,
  children,
}: {
  /** Present when it is information, not a problem. */
  icon?: typeof Check
  action?: { label: string; onClick: () => void }
  children: ReactNode
}) {
  return (
    <div className={styles.settingExtra}>
      <InlineMessage action={action} icon={icon} tone={icon ? "info" : "error"}>
        {children}
      </InlineMessage>
    </div>
  )
}

function TimeField({
  label,
  name,
  value,
  describedBy,
  onChange,
}: {
  label: string
  name: string
  value: string
  /** The error's id when the time isn't allowed. */
  describedBy?: string
  onChange: (value: string) => void
}) {
  return (
    <label className={styles.time} data-invalid={describedBy ? "true" : undefined}>
      <span>{label}</span>
      <span>{formatClockTime(`2026-01-01T${value}:00Z`, "UTC")}</span>
      <Clock aria-hidden="true" size={18} strokeWidth={2.4} />
      <input
        aria-describedby={describedBy}
        aria-invalid={describedBy ? true : undefined}
        aria-label={name}
        onChange={(event) => onChange(event.target.value)}
        type="time"
        value={value}
      />
    </label>
  )
}

function PreferencesSkeleton() {
  return (
    <div aria-label="Loading preferences" className={styles.preferences} role="status">
      {[2, 5].map((rows) => (
        <div className={shared.group} key={rows}>
          <span className={shared.skeleton} style={{ width: 120, height: 18 }} />
          <div className={`${shared.card} ${styles.settings}`}>
            {Array.from({ length: rows }, (_, row) => (
              <div className={styles.skeletonSetting} key={row}>
                <span className={shared.skeletonLines}>
                  <span className={shared.skeleton} style={{ width: 130 + row * 9, height: 12 }} />
                  <span className={shared.skeleton} style={{ width: 200 - row * 8, height: 10 }} />
                </span>
                <span
                  className={shared.skeleton}
                  style={{ width: 42, height: 26, borderRadius: 13 }}
                />
              </div>
            ))}
          </div>
        </div>
      ))}
    </div>
  )
}
