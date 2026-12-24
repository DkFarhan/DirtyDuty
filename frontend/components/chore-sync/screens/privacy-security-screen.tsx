"use client"

import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import { createPortal } from "react-dom"
import { AlertTriangle, MonitorSmartphone } from "lucide-react"
import { ApiError, apiUrl } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { useHouseholds } from "@/lib/household/household-context"
import type { Household } from "@/lib/household/api"
import { removeBrowserPushSubscription } from "@/lib/notifications/push"
import { PasswordInput } from "@/components/ui/password-input"
import { useDialogFocus } from "../use-dialog-focus"
import { getLegalDocumentUrl } from "@/lib/chore-sync/legal-navigation"
import type { Theme } from "@/components/theme/theme-provider"
import { ProfileDestinationHeader, ProfileDestinationView } from "./profile-screen-view"
import profileStyles from "./profile-screen-view.module.css"

type OwnedHousehold = Pick<Household, "id" | "name">

function PrivacyAsset({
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

export function PrivacySecurityScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const {
    navigate,
    redirect,
    resetUserData,
    beginAccountDeletion,
    clearAccountDeletion,
    pendingAccountDeletionUserId,
  } = useChoreSync()
  const { user, logout, changePassword, signOutOtherDevices, deleteAccount, features } = useAuth()
  const { households, refresh, selectHousehold } = useHouseholds()
  const [signOutBusy, setSignOutBusy] = useState(false)
  const [othersOpen, setOthersOpen] = useState(false)
  const [othersBusy, setOthersBusy] = useState(false)
  const [othersError, setOthersError] = useState("")
  const [othersDone, setOthersDone] = useState(false)
  const othersDialogRef = useRef<HTMLElement>(null)
  const othersButtonRef = useRef<HTMLButtonElement>(null)
  const [passwordBusy, setPasswordBusy] = useState(false)
  const [deleteBusy, setDeleteBusy] = useState(false)
  const [error, setError] = useState("")
  const [reauthMessage, setReauthMessage] = useState("")
  const [passwordForm, setPasswordForm] = useState({
    currentPassword: "",
    newPassword: "",
    confirmPassword: "",
  })
  const [deleteStage, setDeleteStage] = useState<1 | 2 | null>(null)
  const [deleteAcknowledged, setDeleteAcknowledged] = useState(false)
  const [deleteForm, setDeleteForm] = useState({ password: "", email: "" })
  const [confirmationOpen, setConfirmationOpen] = useState(false)
  const deleteBusyRef = useRef(false)
  const confirmationDialogRef = useRef<HTMLElement>(null)
  const reviewButtonRef = useRef<HTMLButtonElement>(null)
  const [serverOwnedHouseholds, setServerOwnedHouseholds] = useState<OwnedHousehold[] | null>(null)
  const [ownershipStatus, setOwnershipStatus] = useState<"idle" | "loading" | "loaded" | "error">(
    "idle",
  )
  const activeOwnedHouseholds = useMemo(
    () => households.filter((household) => household.currentUserRole === "OWNER"),
    [households],
  )
  const ownedHouseholds = serverOwnedHouseholds ?? activeOwnedHouseholds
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
  useDialogFocus(
    othersDialogRef,
    othersOpen,
    () => {
      if (!othersBusy) setOthersOpen(false)
    },
    () => othersButtonRef.current,
  )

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

  const reauthenticateWithGoogle = () => {
    window.location.assign(apiUrl("/api/auth/google/reauthenticate?returnTo=privacy-security"))
  }

  const signOut = async () => {
    if (signOutBusy) return
    setSignOutBusy(true)
    setError("")
    try {
      await logout()
      resetUserData()
      clearAccountDeletion()
      redirect("login")
    } catch (cause) {
      setError(cause instanceof ApiError ? cause.message : "Unable to sign out. Please try again.")
    } finally {
      setSignOutBusy(false)
    }
  }

  const handleSignOutOthers = async () => {
    if (othersBusy) return
    setOthersBusy(true)
    setOthersError("")
    try {
      await signOutOtherDevices()
      setOthersDone(true)
      setOthersOpen(false)
    } catch (cause) {
      setOthersError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to sign out your other devices. Please try again.",
      )
    } finally {
      setOthersBusy(false)
    }
  }

  const handlePasswordChange = async (event: React.FormEvent<HTMLFormElement>) => {
    event.preventDefault()
    if (passwordBusy) return

    if (passwordForm.newPassword.length < 12 || passwordForm.newPassword.length > 128) {
      setError("Password must be between 12 and 128 characters.")
      return
    }
    if (passwordForm.newPassword === passwordForm.currentPassword) {
      setError("New password must be different from your current password.")
      return
    }
    if (passwordForm.newPassword !== passwordForm.confirmPassword) {
      setError("New passwords do not match.")
      return
    }

    setPasswordBusy(true)
    setError("")
    try {
      await changePassword(passwordForm.currentPassword, passwordForm.newPassword)
      setPasswordForm({ currentPassword: "", newPassword: "", confirmPassword: "" })
      resetUserData()
      redirect("login")
    } catch (cause) {
      setError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to update your password. Please try again.",
      )
    } finally {
      setPasswordBusy(false)
    }
  }

  const openDeleteFlow = useCallback(async () => {
    setError("")
    setDeleteAcknowledged(false)
    setDeleteForm({ password: "", email: "" })
    setConfirmationOpen(false)
    setDeleteStage(1)
    setServerOwnedHouseholds(null)
    setOwnershipStatus("loading")
    try {
      const latestHouseholds = await refresh()
      setServerOwnedHouseholds(
        latestHouseholds
          .filter((household) => household.currentUserRole === "OWNER")
          .map(({ id, name }) => ({ id, name })),
      )
      setOwnershipStatus("loaded")
    } catch {
      setOwnershipStatus("error")
      setError("Unable to refresh household ownership. Please try again.")
    }
  }, [refresh])

  useEffect(() => {
    if (user && pendingAccountDeletionUserId === user.userId) {
      void openDeleteFlow()
    }
  }, [openDeleteFlow, pendingAccountDeletionUserId, user])

  const closeDeleteFlow = () => {
    if (deleteBusy) return
    setConfirmationOpen(false)
    setDeleteStage(null)
    setDeleteAcknowledged(false)
    setDeleteForm({ password: "", email: "" })
    setError("")
    setServerOwnedHouseholds(null)
    setOwnershipStatus("idle")
    clearAccountDeletion()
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
        setServerOwnedHouseholds(ownedHouseholdsFromError(cause))
        setOwnershipStatus("loading")
        setDeleteStage(1)
        try {
          const latestHouseholds = await refresh()
          setServerOwnedHouseholds(
            latestHouseholds
              .filter((household) => household.currentUserRole === "OWNER")
              .map(({ id, name }) => ({ id, name })),
          )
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

  const manageHousehold = (
    household: OwnedHousehold,
    screen: "household" | "household-settings",
  ) => {
    selectHousehold(household.id)
    setConfirmationOpen(false)
    setDeleteStage(null)
    if (user) beginAccountDeletion(user.userId)
    navigate(screen)
  }

  return (
    <ProfileDestinationView destination="privacy-security" theme={theme}>
      {
        <ProfileDestinationHeader
          eyebrow="ACCOUNT CONTROL"
          title="Privacy & security"
          back={() => navigate(households.length > 0 ? "profile" : "welcome")}
          theme={theme}
        />
      }
      <main className={profileStyles.privacyMain}>
        {
          <div className={profileStyles.privacySectionIntro}>
            <p>IDENTITY &amp; ACCESS</p>
            <h2 id="account-security-heading">Account security</h2>
          </div>
        }
        {reauthMessage && (
          <p role="status" className={profileStyles.uiStatus}>
            {reauthMessage}
          </p>
        )}
        <section
          aria-labelledby={"account-security-heading"}
          className={profileStyles.privacyAccountCard}
        >
          {
            <>
              <div className={profileStyles.privacyAccountSummary}>
                <span className={profileStyles.privacyLockTile}>
                  <PrivacyAsset
                    className={profileStyles.privacyLockIcon}
                    name="lock"
                    theme={theme}
                  />
                </span>
                <div>
                  <p className={profileStyles.privacyAccountLabel}>SIGNED IN AS</p>
                  <p className={profileStyles.privacyAccountEmail}>{user?.email ?? "—"}</p>
                </div>
              </div>
              <div aria-hidden="true" className={profileStyles.privacyDivider} />
              <button
                className={profileStyles.privacySignOut}
                disabled={signOutBusy}
                onClick={() => void signOut()}
                type="button"
              >
                <PrivacyAsset
                  className={profileStyles.privacyActionIcon}
                  name="sign-out"
                  theme={theme}
                />
                <span>{signOutBusy ? "Signing out…" : "Sign out of this account"}</span>
                <PrivacyAsset
                  className={profileStyles.privacyChevron}
                  name="chevron"
                  theme={theme}
                />
              </button>
              <div aria-hidden="true" className={profileStyles.privacyDivider} />
              <button
                className={profileStyles.privacySignOut}
                onClick={() => {
                  setOthersError("")
                  setOthersDone(false)
                  setOthersOpen(true)
                }}
                ref={othersButtonRef}
                type="button"
              >
                <MonitorSmartphone aria-hidden="true" className={profileStyles.privacyActionIcon} />
                <span>Sign out other devices</span>
                <PrivacyAsset
                  className={profileStyles.privacyChevron}
                  name="chevron"
                  theme={theme}
                />
              </button>
              {othersDone && (
                <div className="pt-5">
                  <p role="status" className={profileStyles.uiStatus}>
                    Your other devices are signed out. This one stays signed in.
                  </p>
                </div>
              )}
            </>
          }
          {!hasPassword && hasGoogle && features.google && (
            <button
              className={`${profileStyles.uiSecondary} ${profileStyles.uiWide} mt-3`}
              onClick={reauthenticateWithGoogle}
              type="button"
            >
              Reauthenticate with Google
            </button>
          )}
        </section>

        {
          <div className={profileStyles.privacySectionIntro}>
            <p>YOUR RIGHTS</p>
            <h2 id="legal-documents-heading">Legal documents</h2>
          </div>
        }
        <section
          aria-labelledby="legal-documents-heading"
          className={profileStyles.privacyLegalCard}
        >
          <div className={profileStyles.privacyLegalRows}>
            <a
              className={profileStyles.privacyLegalLink}
              href={getLegalDocumentUrl("/terms", "privacy-security")}
            >
              Terms of service
              {
                <PrivacyAsset
                  className={profileStyles.privacyChevron}
                  name="chevron"
                  theme={theme}
                />
              }
            </a>
            <a
              className={profileStyles.privacyLegalLink}
              href={getLegalDocumentUrl("/privacy", "privacy-security")}
            >
              Privacy policy
              {
                <PrivacyAsset
                  className={profileStyles.privacyChevron}
                  name="chevron"
                  theme={theme}
                />
              }
            </a>
          </div>
        </section>

        {
          <div className={profileStyles.privacySectionIntro}>
            <p>SIGN-IN</p>
            <h2 id="password-sign-in-heading">Password &amp; sign-in</h2>
          </div>
        }
        <form
          aria-labelledby={"password-sign-in-heading"}
          className={profileStyles.uiPanel}
          onSubmit={(event) => void handlePasswordChange(event)}
        >
          {hasPassword ? (
            <>
              <p className={profileStyles.uiText}>
                Use your current password to set a new one. Changing it signs you out everywhere,
                including this&nbsp;session.
              </p>

              <div className="mt-3 space-y-3">
                <label className={profileStyles.uiLabel}>
                  Current password
                  <PasswordInput
                    autoComplete="current-password"
                    className={profileStyles.uiInput}
                    toggleClassName={profileStyles.uiToggle}
                    id="change-current-password"
                    name="currentPassword"
                    onChange={(event) =>
                      setPasswordForm((current) => ({
                        ...current,
                        currentPassword: event.target.value,
                      }))
                    }
                    required
                    value={passwordForm.currentPassword}
                  />
                </label>
                <label className={profileStyles.uiLabel}>
                  New password
                  <PasswordInput
                    autoComplete="new-password"
                    className={profileStyles.uiInput}
                    toggleClassName={profileStyles.uiToggle}
                    id="change-new-password"
                    maxLength={128}
                    name="newPassword"
                    onChange={(event) =>
                      setPasswordForm((current) => ({
                        ...current,
                        newPassword: event.target.value,
                      }))
                    }
                    required
                    value={passwordForm.newPassword}
                  />
                </label>
                <label className={profileStyles.uiLabel}>
                  Confirm new password
                  <PasswordInput
                    autoComplete="new-password"
                    className={profileStyles.uiInput}
                    toggleClassName={profileStyles.uiToggle}
                    id="change-confirm-password"
                    maxLength={128}
                    name="confirmPassword"
                    onChange={(event) =>
                      setPasswordForm((current) => ({
                        ...current,
                        confirmPassword: event.target.value,
                      }))
                    }
                    required
                    value={passwordForm.confirmPassword}
                  />
                </label>
              </div>

              {error && deleteStage === null && (
                <p role="alert" className={profileStyles.uiError}>
                  {error}
                </p>
              )}
              <button
                className={`${profileStyles.uiPrimary} ${profileStyles.uiWide} mt-4`}
                disabled={passwordBusy}
                type="submit"
              >
                {passwordBusy ? "Updating…" : "Change password"}
              </button>
            </>
          ) : (
            <div className="mt-3">
              <p className={profileStyles.uiText}>
                This account uses Google to sign in and doesn&apos;t have a local password yet.
              </p>
              {features.passwordReset && (
                <button
                  className={`${profileStyles.uiPrimary} mt-3`}
                  onClick={() => navigate("forgot-password")}
                  type="button"
                >
                  Set a password by email
                </button>
              )}
              {hasGoogle && features.google && (
                <button
                  className={`${profileStyles.uiSecondary} ${profileStyles.uiWide} mt-3`}
                  onClick={reauthenticateWithGoogle}
                  type="button"
                >
                  Reauthenticate with Google
                </button>
              )}
            </div>
          )}
        </form>

        {
          <div className={profileStyles.privacyDataIntro}>
            <p>PERSONAL DATA</p>
            <h2 id="personal-data-heading">Your data, your choice</h2>
            <p className={profileStyles.privacyDataDescription}>
              Deleting your account removes sign-in and notification data. Shared household history
              needed by other members remains.
            </p>
          </div>
        }
        <section
          data-expanded={deleteStage !== null}
          aria-labelledby={"personal-data-heading"}
          className={profileStyles.privacyDataCard}
        >
          {deleteStage === null && (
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
                        <div className="mt-2 flex flex-wrap gap-2">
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
                      </li>
                    ))}
                  </ul>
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
                <button
                  className={profileStyles.uiSecondary}
                  onClick={closeDeleteFlow}
                  type="button"
                >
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
                  className={`${profileStyles.uiSecondary} ${profileStyles.uiWide} mt-3`}
                  onClick={reauthenticateWithGoogle}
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
                  {deleteBusy ? "Deleting…" : "Review account deletion"}
                </button>
              </div>
            </form>
          )}
        </section>
        {
          <p className={profileStyles.privacyDataHelper}>
            If you own a household, you&apos;ll pass it on or delete it first.
          </p>
        }
      </main>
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
      {othersOpen &&
        createPortal(
          <div
            className={`${profileStyles.uiTheme} ${theme === "light" ? profileStyles.uiLight : ""} ${profileStyles.uiDialogBackdrop}`}
          >
            <section
              aria-describedby="sign-out-others-description"
              aria-labelledby="sign-out-others-title"
              aria-modal="true"
              className={profileStyles.uiDialog}
              ref={othersDialogRef}
              role="dialog"
              tabIndex={-1}
            >
              <h2 className={profileStyles.uiTitle} id="sign-out-others-title">
                Sign out other devices?
              </h2>
              <p className={profileStyles.uiText} id="sign-out-others-description">
                Every other phone, tablet and browser will need to sign in again. This device stays
                signed in.
              </p>
              {othersError && (
                <p role="alert" className={profileStyles.uiError}>
                  {othersError}
                </p>
              )}
              <div className={profileStyles.uiDialogActions}>
                <button
                  className={profileStyles.uiSecondary}
                  disabled={othersBusy}
                  onClick={() => setOthersOpen(false)}
                  type="button"
                >
                  Cancel
                </button>
                <button
                  aria-busy={othersBusy}
                  className={profileStyles.uiPrimary}
                  disabled={othersBusy}
                  onClick={() => void handleSignOutOthers()}
                  type="button"
                >
                  {othersBusy ? "Signing out…" : "Sign out others"}
                </button>
              </div>
            </section>
          </div>,
          document.body,
        )}
    </ProfileDestinationView>
  )
}
