"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { createPortal } from "react-dom"
import { AlertTriangle } from "lucide-react"
import { ApiError, apiUrl } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import type { Household } from "@/lib/household/api"
import { removeBrowserPushSubscription } from "@/lib/notifications/push"
import { PasswordInput } from "@/components/ui/password-input"
import type { Theme } from "@/components/theme/theme-provider"
import { useClearOnReconnect } from "@/lib/connection"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { getSupportEmail } from "./support-message"
import { useDialogFocus } from "./use-dialog-focus"
import profileStyles from "./screens/profile-screen-view.module.css"

export type OwnedHousehold = Pick<Household, "id" | "name">

/** Where confirming with Google leads back to. */
type ReauthReturnScreen = "privacy-security" | "legal-acceptance"

export function confirmWithGoogle(returnTo: ReauthReturnScreen) {
  window.location.assign(apiUrl(`/api/auth/google/reauthenticate?returnTo=${returnTo}`))
}

/** How confirming with Google went, once back in the app; empty otherwise. */
export function useGoogleReauthMessage() {
  const [message, setMessage] = useState("")
  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    const authResult = params.get("auth")
    if (authResult === "google-error") {
      setMessage("Google verification was not completed. Please try again.")
    } else if (authResult === "google-reauthenticated") {
      setMessage("Google verification succeeded. Retry the action you were performing.")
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
  return message
}

export function PrivacyAsset({
  name,
  theme,
  className,
}: {
  name: "lock" | "sign-out" | "chevron" | "delete" | "delete-chevron"
  theme: Exclude<Theme, "system">
  className: string
}) {
  return (
    // eslint-disable-next-line @next/next/no-img-element
    <img
      alt=""
      aria-hidden="true"
      className={className}
      src={`/profile-redesign/icons/privacy-${name}-${theme}.svg`}
    />
  )
}

function normalizeEmail(email: string) {
  return email.trim().toLowerCase()
}

function ownedHouseholdsFromError(error: ApiError): OwnedHousehold[] {
  if (!error.details || typeof error.details !== "object" || !("ownedHouseholds" in error.details))
    return []
  const households = error.details.ownedHouseholds
  if (!Array.isArray(households)) return []
  return households.filter(
    (item): item is OwnedHousehold =>
      typeof item === "object" &&
      item !== null &&
      "id" in item &&
      typeof item.id === "string" &&
      "name" in item &&
      typeof item.name === "string",
  )
}

/** For someone who can't open their household until they accept the terms (or at all). */
function SupportHelp() {
  const supportEmail = getSupportEmail()
  return (
    <p className={profileStyles.uiNote}>
      To transfer or delete a household without continuing,{" "}
      {supportEmail ? (
        <>
          write to{" "}
          <a className="font-bold underline underline-offset-2" href={`mailto:${supportEmail}`}>
            {supportEmail}
          </a>
        </>
      ) : (
        "contact support"
      )}
      .
    </p>
  )
}

/**
 * Deleting your own account: what it means, the households you must hand on first, then your email
 * (and password, or Google) and a last question. On Privacy & Security, and before someone has
 * accepted the terms.
 */
export function AccountDeletion({
  theme,
  knownHouseholds,
  checkOwnership,
  onManageHousehold,
  reauthReturnTo,
  resume,
  onClose,
}: {
  theme: Exclude<Theme, "system">
  /** The households they own as last loaded, until {@link checkOwnership} answers. */
  knownHouseholds: OwnedHousehold[]
  /** The households they own now. */
  checkOwnership: () => Promise<OwnedHousehold[]>
  /** Missing where households can't be opened: they are pointed to support instead. */
  onManageHousehold?: (
    household: OwnedHousehold,
    screen: "household" | "household-settings",
  ) => void
  reauthReturnTo: ReauthReturnScreen
  /** Open at once, e.g. back from handing on a household. */
  resume: boolean
  /** With this, the flow has no button of its own: whoever opened it closes it. */
  onClose?: () => void
}) {
  const { redirect, resetUserData, clearAccountDeletion } = useChoreSync()
  const { user, deleteAccount, features } = useAuth()
  const [deleteBusy, setDeleteBusy] = useState(false)
  const [error, setError] = useState("")
  useClearOnReconnect(error, () => setError(""))
  const [deleteStage, setDeleteStage] = useState<1 | 2 | null>(null)
  const [deleteAcknowledged, setDeleteAcknowledged] = useState(false)
  const [deleteForm, setDeleteForm] = useState({ password: "", email: "" })
  const [confirmationOpen, setConfirmationOpen] = useState(false)
  const deleteBusyRef = useRef(false)
  const confirmationDialogRef = useRef<HTMLElement>(null)
  const reviewButtonRef = useRef<HTMLButtonElement>(null)
  const [checkedHouseholds, setCheckedHouseholds] = useState<OwnedHousehold[] | null>(null)
  const ownedHouseholds = checkedHouseholds ?? knownHouseholds
  const [ownershipStatus, setOwnershipStatus] = useState<"idle" | "loading" | "loaded" | "error">(
    "idle",
  )
  const hasPassword = user?.hasPassword ?? true
  const hasGoogle = user?.authProviders?.includes("GOOGLE") ?? false
  const emailConfirmationMatches = Boolean(
    user?.email && normalizeEmail(deleteForm.email) === normalizeEmail(user.email),
  )

  useDialogFocus(
    confirmationDialogRef,
    confirmationOpen,
    () => {
      if (!deleteBusy) setConfirmationOpen(false)
    },
    () => reviewButtonRef.current,
  )

  const openDeleteFlow = useCallback(async () => {
    setError("")
    setDeleteAcknowledged(false)
    setDeleteForm({ password: "", email: "" })
    setConfirmationOpen(false)
    setDeleteStage(1)
    setCheckedHouseholds(null)
    setOwnershipStatus("loading")
    try {
      setCheckedHouseholds(await checkOwnership())
      setOwnershipStatus("loaded")
    } catch {
      setOwnershipStatus("error")
      setError("Unable to refresh household ownership. Please try again.")
    }
  }, [checkOwnership])

  useRetryOnReturn(ownershipStatus === "error" && deleteStage === 1, openDeleteFlow)

  useEffect(() => {
    if (resume) void openDeleteFlow()
  }, [openDeleteFlow, resume])

  const closeDeleteFlow = () => {
    if (deleteBusy) return
    setConfirmationOpen(false)
    setDeleteStage(null)
    setDeleteAcknowledged(false)
    setDeleteForm({ password: "", email: "" })
    setError("")
    setCheckedHouseholds(null)
    setOwnershipStatus("idle")
    clearAccountDeletion()
    onClose?.()
  }

  const manageHousehold = (
    household: OwnedHousehold,
    screen: "household" | "household-settings",
  ) => {
    setConfirmationOpen(false)
    setDeleteStage(null)
    onManageHousehold?.(household, screen)
  }

  const moveToConfirmation = () => {
    if (!deleteAcknowledged) return
    setError("")
    setDeleteStage(2)
  }

  const validateDeleteConfirmation = () => {
    if (!deleteAcknowledged) {
      setError("Acknowledge that account deletion is permanent before continuing.")
      return false
    }
    if (!user || !emailConfirmationMatches) {
      setError("Enter the full email address for this account.")
      return false
    }
    if (hasPassword && !deleteForm.password) {
      setError("Enter your current password.")
      return false
    }
    if (ownershipStatus !== "loaded") {
      setError("Check household ownership before deleting your account.")
      return false
    }
    if (ownedHouseholds.length > 0) {
      setError("You still own households.")
      return false
    }
    return true
  }

  const reviewAccountDeletion = (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (deleteBusy || !user || !validateDeleteConfirmation()) return
    setError("")
    setConfirmationOpen(true)
  }

  const handleDeleteAccount = async () => {
    if (deleteBusyRef.current || !confirmationOpen || !user || !validateDeleteConfirmation()) return

    deleteBusyRef.current = true
    setDeleteBusy(true)
    setError("")
    try {
      await deleteAccount(deleteForm.password, normalizeEmail(deleteForm.email))
      await removeBrowserPushSubscription().catch((cause: unknown) => {
        console.warn(
          "Unable to remove the browser push subscription after account deletion.",
          cause,
        )
      })
      resetUserData()
      clearAccountDeletion()
      setDeleteStage(null)
      setConfirmationOpen(false)
      redirect("login")
    } catch (cause) {
      if (cause instanceof ApiError && cause.status === 409) {
        setConfirmationOpen(false)
        setCheckedHouseholds(ownedHouseholdsFromError(cause))
        setOwnershipStatus("loading")
        setDeleteStage(1)
        try {
          setCheckedHouseholds(await checkOwnership())
          setOwnershipStatus("loaded")
          setError("You still own households.")
        } catch {
          setOwnershipStatus("error")
          setError("Unable to refresh household ownership. Please try again.")
        }
      } else {
        setError(
          cause instanceof ApiError
            ? cause.message
            : "Unable to delete your account. Please try again.",
        )
      }
    } finally {
      deleteBusyRef.current = false
      setDeleteBusy(false)
    }
  }

  return (
    <>
      <section
        data-expanded={deleteStage !== null}
        aria-labelledby={"personal-data-heading"}
        className={profileStyles.privacyDataCard}
      >
        {deleteStage === null && !onClose && (
          <button
            className={profileStyles.privacyDeleteAction}
            onClick={() => void openDeleteFlow()}
            type="button"
          >
            {
              <span className={profileStyles.privacyDeleteIconTile}>
                <PrivacyAsset
                  className={profileStyles.privacyDeleteIcon}
                  name="delete"
                  theme={theme}
                />
              </span>
            }
            <span className={profileStyles.privacyDeleteCopy}>
              <span>{deleteBusy ? "Deleting…" : "Delete account"}</span>
              {<small>Permanent · requires confirmation</small>}
            </span>
            {
              <PrivacyAsset
                className={profileStyles.privacyChevron}
                name="delete-chevron"
                theme={theme}
              />
            }
          </button>
        )}

        {deleteStage === 1 && (
          <div
            aria-labelledby="delete-account-title"
            className={profileStyles.uiInset}
            role="region"
          >
            <h3 className={profileStyles.uiTitle} id="delete-account-title">
              Before you continue
            </h3>
            <p className={profileStyles.uiText}>
              Deleting your account permanently removes your account access and personal account
              data. This cannot be undone.
            </p>

            {ownedHouseholds.length > 0 && (
              <div className={profileStyles.uiInset}>
                <h4 className={profileStyles.uiLabel}>You still own households.</h4>
                <p className={profileStyles.uiNote}>
                  Transfer ownership or delete each household before deleting your account.
                  Household deletion resolves ownership only; it does not delete your account.
                  Household history needed by other members remains available to them.
                </p>
                <ul className="mt-3 space-y-3">
                  {ownedHouseholds.map((household) => (
                    <li className={profileStyles.uiPanel} key={household.id}>
                      <p className={profileStyles.uiLabel}>{household.name}</p>
                      {onManageHousehold && (
                        <div className="page-buttons mt-2 flex flex-wrap gap-2">
                          <button
                            className={profileStyles.uiSecondary}
                            onClick={() => manageHousehold(household, "household")}
                            type="button"
                          >
                            Transfer ownership
                          </button>
                          <button
                            className={profileStyles.uiSecondary}
                            onClick={() => manageHousehold(household, "household-settings")}
                            type="button"
                          >
                            Delete household
                          </button>
                        </div>
                      )}
                    </li>
                  ))}
                </ul>
                {!onManageHousehold && <SupportHelp />}
              </div>
            )}
            {ownershipStatus === "loaded" && ownedHouseholds.length === 0 && (
              <label className={profileStyles.uiCheckRow}>
                <input
                  checked={deleteAcknowledged}
                  className={profileStyles.uiCheckbox}
                  onChange={(event) => setDeleteAcknowledged(event.target.checked)}
                  type="checkbox"
                />
                <span>I understand that deleting my account is permanent.</span>
              </label>
            )}
            {error && (
              <div className="mt-3">
                <p role="alert" className={profileStyles.uiError}>
                  {error}
                </p>
                {ownershipStatus === "error" && (
                  <button
                    className={profileStyles.uiLink}
                    onClick={() => void openDeleteFlow()}
                    type="button"
                  >
                    Retry household check
                  </button>
                )}
              </div>
            )}
            <div className={profileStyles.uiRow}>
              <button className={profileStyles.uiSecondary} onClick={closeDeleteFlow} type="button">
                Cancel
              </button>
              {ownedHouseholds.length === 0 && (
                <button
                  className={profileStyles.uiPrimary}
                  disabled={!deleteAcknowledged || ownershipStatus !== "loaded"}
                  onClick={moveToConfirmation}
                  type="button"
                >
                  {ownershipStatus === "loading" ? "Checking households…" : "Continue"}
                </button>
              )}
            </div>
          </div>
        )}

        {deleteStage === 2 && (
          <form className={profileStyles.uiInset} onSubmit={reviewAccountDeletion}>
            <h3 className={profileStyles.uiTitle}>Confirm account deletion</h3>
            <p className={profileStyles.uiText}>
              Enter your account email
              {hasPassword ? " and current password" : ""} to permanently delete the account.
            </p>
            <label className={`${profileStyles.uiLabel} mt-3`}>
              Account email
              <input
                autoComplete="email"
                className={profileStyles.uiInput}
                onChange={(event) =>
                  setDeleteForm((current) => ({ ...current, email: event.target.value }))
                }
                required
                type="email"
                value={deleteForm.email}
              />
            </label>
            {deleteForm.email && !emailConfirmationMatches && (
              <p className={profileStyles.uiError}>
                Enter the complete email address for this account. Capitalization does not matter.
              </p>
            )}
            {!user?.hasPassword && hasGoogle && features.google && (
              <button
                className={`${profileStyles.uiSecondary} ${profileStyles.uiWide} page-button mt-3`}
                onClick={() => confirmWithGoogle(reauthReturnTo)}
                type="button"
              >
                Reauthenticate with Google, then retry
              </button>
            )}
            {hasPassword && (
              <label className={`${profileStyles.uiLabel} mt-3`}>
                Current password
                <PasswordInput
                  autoComplete="current-password"
                  className={profileStyles.uiInput}
                  id="delete-account-password"
                  toggleClassName={profileStyles.uiToggle}
                  name="password"
                  onChange={(event) =>
                    setDeleteForm((current) => ({ ...current, password: event.target.value }))
                  }
                  required
                  value={deleteForm.password}
                />
              </label>
            )}
            {error && !confirmationOpen && (
              <p role="alert" className={profileStyles.uiError}>
                {error}
              </p>
            )}
            <div className={profileStyles.uiRow}>
              <button
                className={profileStyles.uiSecondary}
                disabled={deleteBusy}
                onClick={closeDeleteFlow}
                type="button"
              >
                Cancel
              </button>
              <button
                ref={reviewButtonRef}
                className={profileStyles.uiDestructive}
                disabled={
                  deleteBusy ||
                  ownershipStatus !== "loaded" ||
                  !deleteAcknowledged ||
                  !emailConfirmationMatches ||
                  (hasPassword && !deleteForm.password) ||
                  ownedHouseholds.length > 0
                }
                type="submit"
              >
                {deleteBusy ? "Deleting…" : "Delete account"}
              </button>
            </div>
          </form>
        )}
      </section>
      {confirmationOpen &&
        createPortal(
          <div
            className={`${profileStyles.uiTheme} ${theme === "light" ? profileStyles.uiLight : ""} ${profileStyles.uiDialogBackdrop}`}
          >
            <section
              aria-describedby="account-deletion-dialog-description"
              aria-labelledby="account-deletion-dialog-title"
              aria-modal="true"
              className={profileStyles.uiDialog}
              ref={confirmationDialogRef}
              role="dialog"
              tabIndex={-1}
            >
              <div className="flex items-start gap-3">
                <span className={profileStyles.uiDialogIcon}>
                  <AlertTriangle aria-hidden="true" className="h-5 w-5" />
                </span>
                <div>
                  <h2 className={profileStyles.uiTitle} id="account-deletion-dialog-title">
                    Permanently delete your account?
                  </h2>
                  <p className={profileStyles.uiText} id="account-deletion-dialog-description">
                    Your account will be permanently deleted and you will be signed out. This action
                    cannot be undone.
                  </p>
                </div>
              </div>
              {error && (
                <p role="alert" className={profileStyles.uiError}>
                  {error}
                </p>
              )}
              <div className={profileStyles.uiDialogActions}>
                <button
                  className={profileStyles.uiSecondary}
                  disabled={deleteBusy}
                  onClick={() => setConfirmationOpen(false)}
                  type="button"
                >
                  Cancel
                </button>
                <button
                  aria-busy={deleteBusy}
                  className={profileStyles.uiDestructive}
                  disabled={deleteBusy}
                  onClick={() => void handleDeleteAccount()}
                  type="button"
                >
                  {deleteBusy ? "Deleting account…" : "Permanently delete account"}
                </button>
              </div>
            </section>
          </div>,
          document.body,
        )}
    </>
  )
}
