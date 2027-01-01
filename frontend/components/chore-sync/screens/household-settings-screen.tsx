"use client"

import { formatLongDate, formatTimeZoneName } from "@/lib/datetime"
import { useCallback, useEffect, useRef, useState } from "react"
import { Bell, ChevronRight, LockKeyhole } from "lucide-react"
import { ApiError } from "@/lib/auth/api"
import { useChoreSync } from "@/lib/chore-sync/store"
import { apiUrl } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { householdApi, type HouseholdSettings } from "@/lib/household/api"
import { useHouseholds } from "@/lib/household/household-context"
import { notificationApi, type NotificationStyle } from "@/lib/notifications/api"
import { PasswordInput } from "@/components/ui/password-input"
import {
  reminderLevel,
  reminderLevelLabel,
  type ReminderLevel,
} from "@/lib/household/reminder-levels"
import { WallOfShameSetting } from "@/components/progress/wall-of-shame-setting"
import { useProgress } from "@/lib/progress/progress-context"
import { useClearOnReconnect } from "@/lib/connection"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { RemindersSheet } from "../chore-form/reminders-sheet"
import { CategoryManager } from "../category-manager"
import { useDialogFocus } from "../use-dialog-focus"
import {
  HouseholdLiveDesignHeader,
  type PreviewTheme,
} from "../redesign/household-secondary-design-preview"
import designStyles from "../redesign/household-secondary-design-preview.module.css"

const notificationStyles: Array<[NotificationStyle, string]> = [
  ["NORMAL", "Normal"],
  ["FUNNY", "Funny"],
  ["MOTIVATIONAL", "Motivational"],
  ["COMPETITIVE", "Competitive"],
  ["MINIMAL", "Minimal"],
]

function isNotificationStyle(value: string): value is NotificationStyle {
  return notificationStyles.some(([style]) => style === value)
}

export function HouseholdSettingsScreen({ theme = "light" }: { theme?: PreviewTheme }) {
  const { navigate, pendingAccountDeletionUserId, clearAccountDeletion } = useChoreSync()
  const { user, features } = useAuth()
  const { households, activeHousehold, refresh, updateHousehold, removeHousehold } = useHouseholds()
  const household = activeHousehold ?? households[0]
  const householdId = household?.id
  // Settings are kept with the household they were loaded for, so one household's settings are
  // never shown, or saved over, under another (as the Progress tab keeps its trophy data).
  const [loadedSettings, setLoadedSettings] = useState<{
    householdId: string
    settings: HouseholdSettings
  } | null>(null)
  const [name, setName] = useState("")
  const [description, setDescription] = useState("")
  const [status, setStatus] = useState<"loading" | "loaded" | "error">("loading")
  const [settingsErrorHouseholdId, setSettingsErrorHouseholdId] = useState<string | null>(null)
  const [error, setError] = useState("")
  useClearOnReconnect(error, () => setError(""))
  const [reauthMessage, setReauthMessage] = useState("")
  const [saved, setSaved] = useState(false)
  const [busy, setBusy] = useState(false)
  const [notificationStyle, setNotificationStyle] = useState<NotificationStyle>("NORMAL")
  const [styleSaved, setStyleSaved] = useState(false)
  const [styleError, setStyleError] = useState("")
  useClearOnReconnect(styleError, () => setStyleError(""))
  const [remindersOpen, setRemindersOpen] = useState(false)
  const [remindersBusy, setRemindersBusy] = useState(false)
  const [remindersSaved, setRemindersSaved] = useState(false)
  const [remindersError, setRemindersError] = useState("")
  useClearOnReconnect(remindersError, () => setRemindersError(""))
  const [wallBusy, setWallBusy] = useState(false)
  const [wallError, setWallError] = useState("")
  useClearOnReconnect(wallError, () => setWallError(""))
  const { colorFor } = useProgress()
  // The household whose settings are installed in loadedSettings, read synchronously by saves.
  const settingsHouseholdIdRef = useRef<string | null>(null)
  // Orders loads within one household (a newer load or a save wins over an older load); the
  // household checks against activeHouseholdIdRef are the primary guard across households.
  const settingsRequestSequence = useRef(0)
  // The household on screen now: loads and saves only install results for it.
  const activeHouseholdIdRef = useRef(householdId)
  const notificationStyleDrafts = useRef(new Map<string, NotificationStyle>())
  const [deleteOpen, setDeleteOpen] = useState(false)
  const [deleteStage, setDeleteStage] = useState<1 | 2 | 3>(1)
  const [deleteConsent, setDeleteConsent] = useState({ one: false, two: false, three: false })
  const [deleteName, setDeleteName] = useState("")
  const [deletePassword, setDeletePassword] = useState("")
  const [deleteBusy, setDeleteBusy] = useState(false)
  const [deleteError, setDeleteError] = useState("")
  useClearOnReconnect(deleteError, () => setDeleteError(""))
  const deleteDialogRef = useRef<HTMLElement | null>(null)
  const hasPassword = user?.hasPassword ?? true
  const hasGoogle = user?.authProviders?.includes("GOOGLE") ?? false
  const continuingAccountDeletion = pendingAccountDeletionUserId === user?.userId

  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    const authResult = params.get("auth")
    if (authResult === "google-error") {
      setReauthMessage("Google verification was not completed. Please try again.")
    } else if (authResult === "google-reauthenticated") {
      setReauthMessage("Google verification succeeded. Retry the action you were performing.")
    }
    if (authResult) {
      params.delete("auth")
      const query = params.toString()
      window.history.replaceState(
        window.history.state,
        "",
        query ? `${window.location.pathname}?${query}` : window.location.pathname,
      )
    }
  }, [])

  // Only the active household's settings; anything else reads as not loaded yet.
  const settings =
    loadedSettings && loadedSettings.householdId === householdId ? loadedSettings.settings : null
  const canEdit = settings?.currentUserRole === "OWNER"
  const canEditNotificationStyle =
    settings?.currentUserRole === "OWNER" || settings?.currentUserRole === "ADMIN"
  const canManageCategories =
    settings?.currentUserRole === "OWNER" || settings?.currentUserRole === "ADMIN"
  // The Wall of Shame card is for owners and admins only: members never see the toggle.
  const canChangeWallOfShame =
    settings?.currentUserRole === "OWNER" || settings?.currentUserRole === "ADMIN"

  const loadSettings = useCallback(async () => {
    if (!householdId) {
      setError("Your household could not be found.")
      setStatus("error")
      return
    }
    const requestId = ++settingsRequestSequence.current
    const hasCurrentData = settingsHouseholdIdRef.current === householdId
    // Primary guard: the household is no longer on screen. Then: a newer load or a save for it.
    const stale = () =>
      activeHouseholdIdRef.current !== householdId || requestId !== settingsRequestSequence.current
    setSettingsErrorHouseholdId(null)
    if (!hasCurrentData) setStatus("loading")
    setError("")
    try {
      const result = await householdApi.settings(householdId)
      if (stale()) return
      settingsHouseholdIdRef.current = householdId
      setSettingsErrorHouseholdId(null)
      setLoadedSettings({ householdId, settings: result })
      if (!hasCurrentData) {
        setName(result.name)
        setDescription(result.description ?? "")
      }
      setNotificationStyle(
        notificationStyleDrafts.current.get(householdId) ?? result.notificationStyle ?? "NORMAL",
      )
      setStatus("loaded")
    } catch (cause) {
      if (stale()) return
      setError(
        cause instanceof ApiError
          ? cause.message
          : hasCurrentData
            ? "Unable to refresh household settings. Please try again."
            : "Unable to load household settings. Please try again.",
      )
      setSettingsErrorHouseholdId(householdId)
      if (!hasCurrentData) setStatus("error")
    }
  }, [householdId])

  useEffect(() => {
    activeHouseholdIdRef.current = householdId
  }, [householdId])

  useRetryOnReturn(status === "error" || settingsErrorHouseholdId !== null, loadSettings)

  useEffect(() => {
    void loadSettings()
    return () => {
      settingsRequestSequence.current += 1
    }
  }, [loadSettings])

  /**
   * Applies a save's result for {@code savedHouseholdId}; {@code update} merges only the fields
   * that save owns. Nothing happens when another household is
   * on screen now: a save never installs, or invalidates, across households. Otherwise older loads
   * for it are dropped (they were read before the save), and the result is merged into its
   * installed settings, or, when they aren't installed (that dropped load was the only one), a
   * fresh load runs so the screen never sticks on loading.
   */
  const applySaved = (
    savedHouseholdId: string,
    update: (current: HouseholdSettings) => HouseholdSettings,
  ) => {
    if (activeHouseholdIdRef.current !== savedHouseholdId) return
    settingsRequestSequence.current += 1
    if (settingsHouseholdIdRef.current === savedHouseholdId) {
      setLoadedSettings((current) =>
        current && current.householdId === savedHouseholdId
          ? { householdId: savedHouseholdId, settings: update(current.settings) }
          : current,
      )
    } else {
      void loadSettings()
    }
  }

  const save = async () => {
    if (!household || busy) return
    const savedHouseholdId = household.id
    setBusy(true)
    setSaved(false)
    setError("")
    try {
      const updated = await householdApi.updateSettings(savedHouseholdId, {
        name: name.trim(),
        description: description.trim() || null,
        timezone: settings?.timezone ?? "",
      })
      if (activeHouseholdIdRef.current === savedHouseholdId) {
        // Only the fields this save owns: a Wall of Shame or reminder save that finished while
        // this one was in flight keeps its value, whatever this response says about it.
        applySaved(savedHouseholdId, (current) => ({
          ...current,
          name: updated.name,
          description: updated.description,
          timezone: updated.timezone,
        }))
        setName(updated.name)
        setDescription(updated.description ?? "")
      }
      setSaved(true)
      updateHousehold(updated)
    } catch (cause) {
      setError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to save household settings. Please try again.",
      )
    } finally {
      setBusy(false)
    }
  }

  const saveNotificationStyle = async () => {
    if (!household || busy) return
    const savedHouseholdId = household.id
    const styleToSave = notificationStyle
    setBusy(true)
    setStyleError("")
    setStyleSaved(false)
    try {
      await notificationApi.setHouseholdStyle(savedHouseholdId, styleToSave)
      notificationStyleDrafts.current.delete(savedHouseholdId)
      setStyleSaved(true)
      // Reload only while the saved household is on screen: after a switch, this reload (and its
      // sequence bump) would be the old household's and would drop the new one's load.
      if (activeHouseholdIdRef.current === savedHouseholdId) {
        // The server holds the new style now: make it the baseline first, so a refresh that
        // fails can't leave Save comparing against the old one.
        applySaved(savedHouseholdId, (current) => ({ ...current, notificationStyle: styleToSave }))
        await loadSettings()
      }
    } catch (cause) {
      setStyleError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to save the household notification style.",
      )
    } finally {
      setBusy(false)
    }
  }

  /** The Wall of Shame (owners and admins): saved as soon as it is toggled. */
  const saveWallOfShame = async (enabled: boolean) => {
    if (!household || wallBusy) return
    const savedHouseholdId = household.id
    setWallBusy(true)
    setWallError("")
    try {
      const updated = await householdApi.updateWallOfShame(savedHouseholdId, enabled)
      applySaved(savedHouseholdId, (current) => ({
        ...current,
        wallOfShameEnabled: updated.wallOfShameEnabled,
      }))
    } catch (cause) {
      setWallError(
        cause instanceof ApiError ? cause.message : "Unable to change the Wall of Shame.",
      )
    } finally {
      setWallBusy(false)
    }
  }

  /** Reminders for new chores (E13): saved as soon as the sheet's Done is pressed. */
  const saveReminders = async (level: ReminderLevel) => {
    if (!household || remindersBusy || level === reminderLevel(settings?.defaultReminderMode))
      return
    const savedHouseholdId = household.id
    setRemindersBusy(true)
    setRemindersError("")
    setRemindersSaved(false)
    try {
      const updated = await householdApi.updateReminders(savedHouseholdId, level)
      applySaved(savedHouseholdId, (current) => ({
        ...current,
        defaultReminderMode: updated.defaultReminderMode,
      }))
      setRemindersSaved(true)
    } catch (cause) {
      setRemindersError(
        cause instanceof ApiError ? cause.message : "Unable to save reminders for new chores.",
      )
    } finally {
      setRemindersBusy(false)
    }
  }

  const resetDeleteFlow = () => {
    setDeleteOpen(false)
    setDeleteStage(1)
    setDeleteConsent({ one: false, two: false, three: false })
    setDeleteName("")
    setDeletePassword("")
    setDeleteError("")
    setDeleteBusy(false)
  }

  const closeDeleteDialog = () => {
    if (deleteBusy) return
    resetDeleteFlow()
    if (continuingAccountDeletion) clearAccountDeletion()
  }

  useDialogFocus(deleteDialogRef, deleteOpen && Boolean(household), closeDeleteDialog, () =>
    document.querySelector<HTMLElement>("[data-household-delete-trigger]"),
  )

  const submitDeleteHousehold = async () => {
    if (!household || !settings) return
    if (
      deleteName.trim() !== household.name ||
      (hasPassword && deletePassword.trim().length === 0)
    ) {
      setDeleteError(
        hasPassword
          ? "Use the exact household name and your current password to continue."
          : "Use the exact household name to continue.",
      )
      return
    }
    setDeleteBusy(true)
    setDeleteError("")
    try {
      await householdApi.deleteHousehold(household.id, {
        householdName: household.name,
        password: deletePassword,
      })
      const remaining = removeHousehold(household.id)
      resetDeleteFlow()
      if (continuingAccountDeletion) {
        navigate("privacy-security")
      } else {
        navigate(remaining.length ? "dashboard" : "welcome")
        void refresh().catch(() => undefined)
      }
    } catch (cause) {
      setDeleteError(cause instanceof ApiError ? cause.message : "Unable to delete this household.")
    } finally {
      setDeleteBusy(false)
    }
  }

  const canContinueDelete =
    deleteConsent.one &&
    deleteConsent.two &&
    deleteConsent.three &&
    deleteName.trim() === (household?.name ?? "") &&
    (!hasPassword || deletePassword.trim().length > 0)
  // Save stays off until a field actually differs from what's saved.
  const detailsChanged =
    settings !== null &&
    (name.trim() !== settings.name || description.trim() !== (settings.description ?? "").trim())
  const styleChanged = settings !== null && notificationStyle !== settings.notificationStyle
  const visibleStatus = !householdId
    ? status
    : settings
      ? "loaded"
      : settingsErrorHouseholdId === householdId
        ? "error"
        : "loading"

  return (
    <div
      className={`min-h-screen pb-8 ${designStyles.liveRoot} ${designStyles.settingsScreen} ${designStyles[theme]}`}
    >
      {
        <HouseholdLiveDesignHeader
          eyebrow="Household · Your home"
          heroDescription={"The details and defaults that shape your shared\u00a0space."}
          heroEyebrow="A home, together"
          heroIcon="house"
          heroTitle={
            <>
              Make it feel
              <br />
              like yours.
            </>
          }
          household={settings?.name ?? household?.name ?? "Your household"}
          onBack={() => {
            if (continuingAccountDeletion) clearAccountDeletion()
            navigate("household")
          }}
          title="Household settings"
        />
      }
      <main className={`${designStyles.liveContent} pt-4`}>
        {reauthMessage && (
          <p role="status" className={`rounded-xl p-3 text-sm ${designStyles.statusNotice}`}>
            {reauthMessage}
          </p>
        )}
        {visibleStatus === "loading" && (
          <div
            aria-label="Loading household settings"
            className={`h-48 animate-pulse rounded-2xl shadow-sm ${designStyles.statePanel}`}
            role="status"
          />
        )}
        {visibleStatus === "error" && (
          <div className={`rounded-2xl p-5 text-center shadow-sm ${designStyles.statePanel}`}>
            <p role="alert" className="text-sm">
              {error}
            </p>
            <button
              className={`mt-3 rounded-xl px-4 py-2 text-sm font-bold ${designStyles.toneSecondary}`}
              onClick={() => void loadSettings()}
              type="button"
            >
              Try again
            </button>
          </div>
        )}
        {visibleStatus === "loaded" && settings && (
          <>
            <section className={designStyles.settingsCard}>
              <div className={designStyles.cardHeading}>
                <div>
                  <p className={designStyles.eyebrow}>{"Your household"}</p>
                  <h2 className={undefined}>{settings.name}</h2>
                </div>
                <span className={designStyles.rolePill}>{settings.currentUserRole}</span>
              </div>

              <label className={designStyles.fieldLabel}>
                Household name
                <input
                  aria-label="Household name"
                  className={undefined}
                  disabled={!canEdit}
                  maxLength={120}
                  onChange={(event) => {
                    setName(event.target.value)
                    setSaved(false)
                  }}
                  value={name}
                />
              </label>

              <label className={designStyles.fieldLabel}>
                {"A little about this home"} <span className={undefined}>{"Optional"}</span>
                <textarea
                  aria-label="Household description"
                  className={undefined}
                  disabled={!canEdit}
                  maxLength={2000}
                  onChange={(event) => {
                    setDescription(event.target.value)
                    setSaved(false)
                  }}
                  value={description}
                />
              </label>

              <div className={designStyles.detailGrid}>
                <div className={undefined}>
                  {
                    <>
                      <span>TIMEZONE</span>
                      <strong>{formatTimeZoneName(settings.timezone)}</strong>
                    </>
                  }
                </div>
                <div className={undefined}>
                  {
                    <>
                      <span>STARTED</span>
                      <strong>{formatLongDate(settings.createdAt, settings.timezone)}</strong>
                    </>
                  }
                </div>
              </div>

              {canEdit ? (
                <button
                  className={`${designStyles.primaryButton} page-button`}
                  disabled={busy || !detailsChanged || name.trim().length < 2}
                  onClick={() => void save()}
                  type="button"
                >
                  {busy ? "Saving…" : "Save household details"}
                </button>
              ) : (
                <p className={designStyles.permissionNote}>
                  Only the household owner can edit these details.
                </p>
              )}
              {saved && (
                <p role="status" className={designStyles.liveStatus}>
                  Household settings saved.
                </p>
              )}
              {error && (
                <p role="alert" className={designStyles.liveError}>
                  {error}
                </p>
              )}
            </section>

            <section className={designStyles.settingsCard}>
              <div className={designStyles.cardHeading}>
                <div>
                  <p className={designStyles.eyebrow}>{"A shared default"}</p>
                  <h2 className={undefined}>{"Notifications"}</h2>
                </div>
                {<Bell aria-hidden="true" className={designStyles.headingIcon} size={20} />}
              </div>

              <label className={designStyles.fieldLabel}>
                {"Household notification style"}
                <select
                  aria-label="Default notification style"
                  className={undefined}
                  disabled={!canEditNotificationStyle || busy}
                  onChange={(event) => {
                    if (isNotificationStyle(event.target.value)) {
                      if (householdId) {
                        notificationStyleDrafts.current.set(householdId, event.target.value)
                      }
                      setNotificationStyle(event.target.value)
                      setStyleSaved(false)
                      setStyleError("")
                    }
                  }}
                  value={notificationStyle}
                >
                  {notificationStyles.map(([style, label]) => (
                    <option key={style} value={style}>
                      {label}
                    </option>
                  ))}
                </select>
              </label>
              <p className={designStyles.helperText}>
                {
                  "This is the shared household default. Each member can choose a personal style in their own notification settings."
                }
              </p>
              {canEditNotificationStyle && (
                <button
                  className={`${designStyles.secondaryButton} page-button`}
                  disabled={busy || !styleChanged}
                  onClick={() => void saveNotificationStyle()}
                  type="button"
                >
                  {"Save default style"}
                </button>
              )}
              {styleSaved && (
                <p role="status" className={designStyles.liveStatus}>
                  Default style saved.
                </p>
              )}
              {styleError && (
                <p role="alert" className={designStyles.liveError}>
                  {styleError}
                </p>
              )}

              <div className={designStyles.fieldLabel}>
                {"Reminders for new chores"}
                <button
                  aria-label={`Reminders for new chores: ${reminderLevelLabel(settings.defaultReminderMode)}`}
                  className={designStyles.choiceButton}
                  data-settings-reminders
                  disabled={!canEditNotificationStyle || remindersBusy}
                  onClick={() => {
                    setRemindersSaved(false)
                    setRemindersError("")
                    setRemindersOpen(true)
                  }}
                  type="button"
                >
                  <span>{reminderLevelLabel(settings.defaultReminderMode)}</span>
                  {canEditNotificationStyle && <ChevronRight aria-hidden="true" size={16} />}
                </button>
              </div>
              <p className={designStyles.helperText}>
                {"Changes apply to chores you make from now on."}
              </p>
              {remindersSaved && (
                <p role="status" className={designStyles.liveStatus}>
                  Reminders for new chores saved.
                </p>
              )}
              {remindersError && (
                <p role="alert" className={designStyles.liveError}>
                  {remindersError}
                </p>
              )}
            </section>

            {canChangeWallOfShame && settings.progressEnabled && (
              <WallOfShameSetting
                busy={wallBusy}
                colorFor={colorFor}
                enabled={settings.wallOfShameEnabled ?? false}
                error={wallError}
                onChange={(enabled) => void saveWallOfShame(enabled)}
              />
            )}

            {canManageCategories && householdId && <CategoryManager householdId={householdId} />}

            {canEdit && (
              <section className={designStyles.dangerZone}>
                {
                  <div className={designStyles.cardHeading}>
                    <div>
                      <p className={designStyles.dangerEyebrow}>Irreversible</p>
                      <h2>Delete household</h2>
                    </div>
                    <LockKeyhole aria-hidden="true" size={20} />
                  </div>
                }
                <p className={undefined}>
                  {
                    "Deleting removes this household and its data for everyone. If you only want to stop managing the home, transfer ownership\u00a0instead."
                  }
                </p>
                {continuingAccountDeletion && (
                  <p className={designStyles.helperText}>
                    This does not delete your account. After the household is deleted, you will
                    return to Account &amp; Privacy to continue.
                  </p>
                )}
                <button
                  data-household-delete-trigger
                  className={`${designStyles.dangerOutline} page-button`}
                  onClick={() => setDeleteOpen(true)}
                  type="button"
                >
                  {"Review deletion steps"}
                </button>
              </section>
            )}
          </>
        )}
        {error && visibleStatus === "loaded" && (
          <div
            className={`flex items-center gap-3 rounded-xl px-3 py-2 text-sm ${designStyles.errorNotice}`}
          >
            <p role="alert" className="flex-1">
              {error}
            </p>
            <button
              className="shrink-0 font-bold underline"
              onClick={() => void loadSettings()}
              type="button"
            >
              Retry
            </button>
          </div>
        )}
      </main>

      {deleteOpen && household && (
        <div
          className={`fixed inset-0 z-50 flex items-center justify-center p-4 ${designStyles.dialogScrim}`}
        >
          <section
            aria-labelledby="household-delete-dialog-title"
            aria-modal="true"
            className={designStyles.deletionDialog}
            role="dialog"
            ref={deleteDialogRef}
            tabIndex={-1}
          >
            {deleteStage === 1 && (
              <>
                <h2 id="household-delete-dialog-title">Delete {household.name}?</h2>
                <p className="mt-2 text-sm">
                  If you only want to stop managing this household, you can transfer ownership
                  instead.
                </p>
                <div className="mt-5 flex flex-col gap-2">
                  <button
                    className={designStyles.dialogNeutralAction}
                    onClick={() => navigate("household")}
                    type="button"
                  >
                    Transfer ownership
                  </button>
                  <button
                    className={`${designStyles.dangerButton} ${designStyles.deletionAction} w-full`}
                    onClick={() => setDeleteStage(2)}
                    type="button"
                  >
                    Continue to deletion
                  </button>
                  <button
                    className={designStyles.dialogCancelAction}
                    onClick={() => {
                      closeDeleteDialog()
                    }}
                    type="button"
                  >
                    Cancel
                  </button>
                </div>
              </>
            )}
            {deleteStage === 2 && (
              <>
                <h2 id="household-delete-dialog-title">Delete {household.name}?</h2>
                <p className="mt-2 text-sm">
                  This action permanently removes the household and its scoped data.
                </p>
                <div className="mt-4 space-y-2 text-sm">
                  <label className="flex items-start gap-2">
                    <input
                      checked={deleteConsent.one}
                      className="mt-1"
                      onChange={(event) =>
                        setDeleteConsent((state) => ({ ...state, one: event.target.checked }))
                      }
                      type="checkbox"
                    />{" "}
                    <span>All members will lose access.</span>
                  </label>
                  <label className="flex items-start gap-2">
                    <input
                      checked={deleteConsent.two}
                      className="mt-1"
                      onChange={(event) =>
                        setDeleteConsent((state) => ({ ...state, two: event.target.checked }))
                      }
                      type="checkbox"
                    />{" "}
                    <span>Household data and history will be permanently deleted.</span>
                  </label>
                  <label className="flex items-start gap-2">
                    <input
                      checked={deleteConsent.three}
                      className="mt-1"
                      onChange={(event) =>
                        setDeleteConsent((state) => ({ ...state, three: event.target.checked }))
                      }
                      type="checkbox"
                    />{" "}
                    <span>I understand this cannot be undone.</span>
                  </label>
                </div>
                <div className="mt-5 flex gap-2">
                  <button
                    className={`${designStyles.dialogNeutralAction} flex-1`}
                    onClick={() => setDeleteStage(1)}
                    type="button"
                  >
                    Back
                  </button>
                  <button
                    className={`${designStyles.dangerButton} ${designStyles.deletionAction} flex-1`}
                    disabled={!deleteConsent.one || !deleteConsent.two || !deleteConsent.three}
                    onClick={() => setDeleteStage(3)}
                    type="button"
                  >
                    Continue
                  </button>
                </div>
              </>
            )}
            {deleteStage === 3 && (
              <>
                <h2 id="household-delete-dialog-title">Permanently delete {household.name}</h2>
                <div className="mt-4 space-y-3">
                  <label className="block text-sm font-medium">
                    Type “{household.name}” to confirm
                    <input
                      autoFocus
                      className={`${designStyles.dialogInput} mt-2 w-full rounded-xl border px-3 py-2 text-sm outline-none`}
                      onChange={(event) => setDeleteName(event.target.value)}
                      placeholder={household.name}
                      type="text"
                      value={deleteName}
                    />
                  </label>
                  {hasPassword ? (
                    <label className="block text-sm font-medium">
                      Password
                      <PasswordInput
                        autoComplete="current-password"
                        className={`${designStyles.dialogInput} mt-2 w-full rounded-xl border px-3 py-2 text-sm outline-none`}
                        id="delete-household-password"
                        name="password"
                        onChange={(event) => setDeletePassword(event.target.value)}
                        placeholder="Current password"
                        toggleClassName={designStyles.dialogToggle}
                        value={deletePassword}
                      />
                    </label>
                  ) : (
                    <div>
                      <p className="text-sm">
                        This Google-only account needs recent verification before deletion.
                      </p>
                      {hasGoogle && features.google && (
                        <button
                          className={`mt-3 min-h-11 w-full rounded-xl px-3 py-2 text-sm font-bold ${designStyles.toneAccentOutline}`}
                          onClick={() =>
                            window.location.assign(
                              apiUrl("/api/auth/google/reauthenticate?returnTo=household-settings"),
                            )
                          }
                          type="button"
                        >
                          Reauthenticate with Google, then retry
                        </button>
                      )}
                    </div>
                  )}
                </div>
                {deleteError && (
                  <p role="alert" className="mt-3 text-sm">
                    {deleteError}
                  </p>
                )}
                <div className="mt-5 flex gap-2">
                  <button
                    className={`${designStyles.dialogNeutralAction} flex-1`}
                    onClick={() => setDeleteStage(2)}
                    type="button"
                  >
                    Back
                  </button>
                  <button
                    className={`${designStyles.dangerButton} ${designStyles.deletionAction} flex-1`}
                    disabled={deleteBusy || !canContinueDelete}
                    onClick={() => void submitDeleteHousehold()}
                    type="button"
                  >
                    {deleteBusy ? "Deleting…" : `Permanently delete ${household.name}`}
                  </button>
                </div>
              </>
            )}
          </section>
        </div>
      )}
      {remindersOpen && settings && (
        <RemindersSheet
          intro="The level a new chore starts with. Each chore can still have its own."
          level={reminderLevel(settings.defaultReminderMode)}
          onChange={(level) => void saveReminders(level)}
          onClose={() => setRemindersOpen(false)}
          returnFocusTo={() => document.querySelector<HTMLElement>("[data-settings-reminders]")}
          theme={theme}
          title="Reminders for new chores"
        />
      )}
    </div>
  )
}
