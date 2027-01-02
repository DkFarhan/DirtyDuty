"use client"

import { useCallback, useMemo, useRef, useState } from "react"
import { createPortal } from "react-dom"
import { MonitorSmartphone } from "lucide-react"
import { ApiError } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { useHouseholds } from "@/lib/household/household-context"
import { PasswordInput } from "@/components/ui/password-input"
import {
  AccountDeletion,
  confirmWithGoogle,
  PrivacyAsset,
  useGoogleReauthMessage,
  type OwnedHousehold,
} from "../account-deletion"
import { useDialogFocus } from "../use-dialog-focus"
import { getLegalDocumentUrl } from "@/lib/chore-sync/legal-navigation"
import type { Theme } from "@/components/theme/theme-provider"
import { useClearOnReconnect } from "@/lib/connection"
import { confirmPushAgain } from "@/lib/notifications/push-health"
import { ProfileDestinationHeader, ProfileDestinationView } from "./profile-screen-view"
import profileStyles from "./profile-screen-view.module.css"

export function PrivacySecurityScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const {
    navigate,
    redirect,
    resetUserData,
    beginAccountDeletion,
    clearAccountDeletion,
    pendingAccountDeletionUserId,
  } = useChoreSync()
  const { user, logout, changePassword, signOutOtherDevices, features } = useAuth()
  const { households, refresh, selectHousehold } = useHouseholds()
  const [signOutBusy, setSignOutBusy] = useState(false)
  const [othersOpen, setOthersOpen] = useState(false)
  const [othersBusy, setOthersBusy] = useState(false)
  const [othersError, setOthersError] = useState("")
  const [othersDone, setOthersDone] = useState(false)
  const othersDialogRef = useRef<HTMLElement>(null)
  const othersButtonRef = useRef<HTMLButtonElement>(null)
  const [passwordBusy, setPasswordBusy] = useState(false)
  const [error, setError] = useState("")
  useClearOnReconnect(error, () => setError(""))
  useClearOnReconnect(othersError, () => setOthersError(""))
  const reauthMessage = useGoogleReauthMessage()
  const [passwordForm, setPasswordForm] = useState({
    currentPassword: "",
    newPassword: "",
    confirmPassword: "",
  })
  const hasPassword = user?.hasPassword ?? true
  const hasGoogle = user?.authProviders?.includes("GOOGLE") ?? false

  useDialogFocus(
    othersDialogRef,
    othersOpen,
    () => {
      if (!othersBusy) setOthersOpen(false)
    },
    () => othersButtonRef.current,
  )

  const reauthenticateWithGoogle = () => confirmWithGoogle("privacy-security")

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
      confirmPushAgain()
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

  const ownedHouseholds = useMemo(
    () => households.filter((household) => household.currentUserRole === "OWNER"),
    [households],
  )
  const checkOwnership = useCallback(
    async () =>
      (await refresh())
        .filter((household) => household.currentUserRole === "OWNER")
        .map(({ id, name }) => ({ id, name })),
    [refresh],
  )

  const manageHousehold = (
    household: OwnedHousehold,
    screen: "household" | "household-settings",
  ) => {
    selectHousehold(household.id)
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
              className={`${profileStyles.uiSecondary} ${profileStyles.uiWide} page-button mt-3`}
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

              {error && (
                <p role="alert" className={profileStyles.uiError}>
                  {error}
                </p>
              )}
              <button
                className={`${profileStyles.uiPrimary} ${profileStyles.uiWide} page-button mt-4`}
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
              <div className="page-buttons">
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
        <AccountDeletion
          checkOwnership={checkOwnership}
          knownHouseholds={ownedHouseholds}
          onManageHousehold={manageHousehold}
          reauthReturnTo="privacy-security"
          resume={Boolean(user && pendingAccountDeletionUserId === user.userId)}
          theme={theme}
        />
        {
          <p className={profileStyles.privacyDataHelper}>
            If you own a household, you&apos;ll pass it on or delete it first.
          </p>
        }
      </main>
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
