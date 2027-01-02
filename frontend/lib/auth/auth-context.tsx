"use client"

import { createContext, useCallback, useContext, useEffect, useMemo, useState } from "react"
import { linkUser } from "@/lib/analytics"
import { notificationApi } from "@/lib/notifications/api"
import { removeBrowserPushSubscription } from "@/lib/notifications/push"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { rememberAgeRefusal } from "./age-refusal"
import {
  ApiError,
  ageRefusal,
  api,
  clearCsrfToken,
  currentAuthGeneration,
  getCsrfToken,
  setReviewDueHandler,
  setSessionEndedHandler,
} from "./api"
import { forgetLastSignIn, readLastSignIn, rememberLastSignIn } from "./last-sign-in"

export type AuthUser = {
  userId: string
  displayName: string
  email: string
  emailVerified: boolean
  hasPassword: boolean
  authProviders: string[]
  /** The review screen is due; every household API is refused until it is done. */
  legalAcceptanceRequired: boolean
  /** The review screen also asks when they were born. */
  ageConfirmationRequired?: boolean
  /** They answered under 13: the account is locked, and deleted after 30 days. */
  ageRefused?: boolean
  /** A Google account that has never accepted any version of the terms. */
  signUpUnfinished?: boolean
  /** Only while the review screen is due: what stands in the way of deleting the account. */
  ownedHouseholds?: { id: string; name: string }[]
  displayNamePersonalizationPending: boolean
  /** Owner-only Insights (C2): a verified email on the server's admin list. */
  insightsAdmin?: boolean
}

export type AuthFeatures = {
  google: boolean
  passwordReset: boolean
  emailVerification: boolean
}

/** Sent once and never kept: not in storage, a URL or analytics. */
export type BirthMonth = { month: number; year: number }

type RegisterInput = {
  displayName: string
  email: string
  password: string
  termsAccepted: true
  privacyPolicyAcknowledged: true
  bornIn: BirthMonth
}

export type EmailVerificationStatus = {
  email: string
  emailVerified: boolean
  codeExpiresAt: string | null
  resendAvailableAt: string | null
  deliveryState: "SENT" | "FAILED" | "NONE" | "PENDING"
}

type AuthContextValue = {
  user: AuthUser | null
  isAuthenticated: boolean
  isLoading: boolean
  authError: string | null
  authNotice: string | null
  emailVerificationStatus: EmailVerificationStatus | null
  features: AuthFeatures
  dismissAuthNotice: () => void
  register: (input: RegisterInput) => Promise<AuthUser>
  refreshEmailVerificationStatus: () => Promise<EmailVerificationStatus>
  verifyEmail: (code: string) => Promise<AuthUser>
  resendVerificationCode: () => Promise<EmailVerificationStatus>
  correctVerificationEmail: (email: string, password: string) => Promise<void>
  completeEmailVerificationRecovery: (input: {
    email: string
    code: string
    newPassword: string
  }) => Promise<AuthUser>
  completeLegalAcceptance: (bornIn?: BirthMonth) => Promise<void>
  login: (email: string, password: string) => Promise<AuthUser>
  logout: () => Promise<void>
  changePassword: (currentPassword: string, newPassword: string) => Promise<void>
  signOutOtherDevices: () => Promise<void>
  deleteAccount: (password: string, confirmation: string) => Promise<void>
  requestPasswordReset: (email: string) => Promise<void>
  confirmPasswordReset: (token: string, newPassword: string) => Promise<void>
  completeGoogleLink: (password: string) => Promise<void>
  refreshUser: () => Promise<AuthUser | null>
  completeDisplayNamePersonalization: (displayName: string) => void
}

const AuthContext = createContext<AuthContextValue | null>(null)

/** The server answered, but the session couldn't be confirmed. */
const AUTH_SESSION_ERROR = "Unable to verify your session. Please try again."
/**
 * No answer at all (offline), or only from the proxy in front of a server that is down or
 * restarting: shown under "Can't reach DirtyDuty".
 */
export const AUTH_OFFLINE_ERROR = "Check your connection and try again."

function sessionErrorFor(error: unknown) {
  const status = error instanceof ApiError ? error.status : null
  const unreachable = status !== null && ((status >= 502 && status <= 504) || status >= 520)
  return unreachable || (error instanceof ApiError && error.kind === "network")
    ? AUTH_OFFLINE_ERROR
    : AUTH_SESSION_ERROR
}

/**
 * How they signed in, as far as an answered session check can tell: just back from Google, or
 * signed in with only one way to do it. `null` is no session. Runs on every check, so a retry
 * counts too: the Google return is read once, and the rest never replaces a remembered value.
 */
function rememberRestoredSignIn(user: AuthUser | null) {
  const hasGoogle = user?.authProviders.includes("GOOGLE") === true
  const url = new URL(window.location.href)
  if (url.searchParams.get("auth") === "google-success") {
    if (hasGoogle) rememberLastSignIn("google")
    // Read once: a later reload is not another Google sign-in.
    url.searchParams.delete("auth")
    window.history.replaceState(window.history.state, "", `${url.pathname}${url.search}${url.hash}`)
  }
  if (user && user.hasPassword !== hasGoogle && readLastSignIn() === null) {
    rememberLastSignIn(hasGoogle ? "google" : "email")
  }
}

export function AuthProvider({ children }: { children: React.ReactNode }) {
  const [user, setUser] = useState<AuthUser | null>(null)
  const [isLoading, setIsLoading] = useState(true)
  const [authError, setAuthError] = useState<string | null>(null)
  const [authNotice, setAuthNotice] = useState<string | null>(null)
  const [emailVerificationStatus, setEmailVerificationStatus] =
    useState<EmailVerificationStatus | null>(null)
  const [features, setFeatures] = useState<AuthFeatures>({
    google: false,
    passwordReset: false,
    emailVerification: false,
  })

  const refreshUser = async () => {
    const generation = currentAuthGeneration()
    try {
      const currentUser = await api.get<AuthUser>("/api/auth/me")
      // Signed out, or in again, while this was on its way: it describes the session before that.
      if (generation !== currentAuthGeneration()) return null
      rememberRestoredSignIn(currentUser)
      setUser(currentUser)
      if (currentUser.emailVerified) setEmailVerificationStatus(null)
      setAuthError(null)
      return currentUser
    } catch (error) {
      if (error instanceof ApiError && error.status === 401) {
        // A late answer from before a newer sign-in or sign-out says nothing about this session.
        if (generation !== currentAuthGeneration()) return null
        rememberRestoredSignIn(null)
        setUser(null)
        setEmailVerificationStatus(null)
        setAuthError(null)
        return null
      }
      setAuthError(sessionErrorFor(error))
      throw error
    }
  }

  // The app can't open until this works, so it doesn't wait for a tap.
  useRetryOnReturn(authError !== null, refreshUser, true)

  const completeDisplayNamePersonalization = useCallback((displayName: string) => {
    setUser((current) =>
      current ? { ...current, displayName, displayNamePersonalizationPending: false } : current,
    )
  }, [])

  // Any API call answered 401 means the session is gone (expired, or signed out by a password
  // change elsewhere): back to sign-in, as when /me finds no session.
  useEffect(() => {
    setSessionEndedHandler(() => {
      setUser(null)
      setEmailVerificationStatus(null)
      setAuthError(null)
    })
    return () => setSessionEndedHandler(null)
  }, [])

  // The policies changed while the app was open: show the review screen, without a reload.
  const reviewDue = user?.legalAcceptanceRequired === true
  useEffect(() => {
    if (reviewDue) return
    let asking = false
    setReviewDueHandler(() => {
      // A screen's calls are all refused at once; one answer is enough.
      if (asking) return
      asking = true
      void refreshUser()
        .catch(() => undefined)
        .finally(() => (asking = false))
    })
    return () => setReviewDueHandler(null)
  }, [reviewDue])

  // Usage analytics: once signed in (password, sign-up or back from Google), this browser's earlier
  // anonymous steps are linked to the person, once. Fire-and-forget.
  const signedInUserId = user?.userId
  useEffect(() => {
    if (signedInUserId) linkUser()
  }, [signedInUserId])

  useEffect(() => {
    Promise.allSettled([refreshUser(), api.get<AuthFeatures>("/api/auth/providers")]).then(
      ([userResult, featuresResult]) => {
        if (userResult.status === "rejected") {
          setAuthError(sessionErrorFor(userResult.reason))
        }
        if (featuresResult.status === "fulfilled") {
          setFeatures(featuresResult.value)
        } else {
          console.warn(
            "Unable to load authentication features; email verification is required until the server confirms otherwise.",
            featuresResult.reason,
          )
          setFeatures({ google: false, passwordReset: false, emailVerification: true })
        }
        setIsLoading(false)
      },
    )
  }, [])

  const register = async (input: RegisterInput) => {
    try {
      await api.post<AuthUser>("/api/auth/register", input)
    } catch (cause) {
      if (ageRefusal(cause)) {
        rememberAgeRefusal()
        forgetLastSignIn()
      }
      throw cause
    }
    clearCsrfToken()
    await getCsrfToken()
    const authenticatedUser = await refreshUser()
    if (!authenticatedUser) throw new Error("Unable to verify your session. Please try again.")
    rememberLastSignIn("email")
    setAuthNotice(null)
    return authenticatedUser
  }

  const refreshEmailVerificationStatus = async () => {
    const status = await api.get<EmailVerificationStatus>("/api/auth/email-verification/status")
    setEmailVerificationStatus(status)
    return status
  }

  const verifyEmail = async (code: string) => {
    await api.post<void>("/api/auth/email-verification/verify", { code })
    const authenticatedUser = await refreshUser()
    if (!authenticatedUser) throw new Error("Unable to verify your session. Please try again.")
    setEmailVerificationStatus(null)
    return authenticatedUser
  }

  const resendVerificationCode = async () => {
    const status = await api.post<EmailVerificationStatus>("/api/auth/email-verification/resend")
    setEmailVerificationStatus(status)
    return status
  }

  const correctVerificationEmail = async (email: string, password: string) => {
    await api.post<void>("/api/auth/email-verification/correct-email", { email, password })
    setUser(null)
    setEmailVerificationStatus(null)
    clearCsrfToken()
    setAuthNotice("Your email was updated. Sign in with your new email to continue.")
  }

  const completeEmailVerificationRecovery = async (input: {
    email: string
    code: string
    newPassword: string
  }) => {
    const recoveredUser = await api.post<AuthUser>(
      "/api/auth/email-verification/recovery/complete",
      input,
    )
    clearCsrfToken()
    await getCsrfToken()
    rememberLastSignIn("email")
    setUser(recoveredUser)
    setEmailVerificationStatus(null)
    setAuthNotice(null)
    return recoveredUser
  }

  /** With when they were born while {@link AuthUser.ageConfirmationRequired}. */
  const completeLegalAcceptance = async (bornIn?: BirthMonth) => {
    const generation = currentAuthGeneration()
    try {
      await api.post("/api/auth/legal-acceptance", {
        // Whose answer this is: the server saves nothing if someone else is signed in by now.
        userId: user?.userId,
        termsAccepted: true,
        privacyPolicyAcknowledged: true,
        ...(bornIn ? { bornIn } : {}),
      })
    } catch (cause) {
      const refusal = ageRefusal(cause)
      if (refusal === "not-allowed") rememberAgeRefusal()
      // A late answer from before a newer sign-in or sign-out says nothing about this session.
      if (generation !== currentAuthGeneration()) return
      if (refusal === "not-allowed") {
        // The new account is gone, and its session with it.
        forgetLastSignIn()
        setUser(null)
        setEmailVerificationStatus(null)
        clearCsrfToken()
      } else if (refusal === "locked") {
        setUser((current) => (current ? { ...current, ageRefused: true } : current))
      } else if (cause instanceof ApiError && cause.kind === "conflict") {
        // Another account signed in, in another tab: show that one's review.
        await refreshUser().catch(() => null)
      }
      throw cause
    }
    await refreshUser()
  }

  const login = async (email: string, password: string) => {
    await api.post<void>("/api/auth/login", { email, password })
    clearCsrfToken()
    await getCsrfToken()
    const authenticatedUser = await refreshUser()
    if (!authenticatedUser) throw new Error("Unable to verify your session. Please try again.")
    rememberLastSignIn("email")
    setAuthNotice(null)
    return authenticatedUser
  }

  const logout = async () => {
    try {
      if (typeof window !== "undefined") {
        const endpoint = await removeBrowserPushSubscription()
        if (endpoint) {
          try {
            await notificationApi.unsubscribePush(endpoint)
          } catch (error) {
            console.warn("Ignoring browser push cleanup failure during logout.", error)
          }
        }
      }
    } catch (error) {
      console.warn("Ignoring browser push cleanup failure during logout.", error)
    }

    await api.post<void>("/api/auth/logout")
    setUser(null)
    setEmailVerificationStatus(null)
    clearCsrfToken()
  }

  const changePassword = async (currentPassword: string, newPassword: string) => {
    await api.post<void>("/api/auth/change-password", { currentPassword, newPassword })
    setUser(null)
    setEmailVerificationStatus(null)
    clearCsrfToken()
    setAuthNotice("Password changed successfully. Please sign in again.")
  }

  /** Only this device stays signed in. */
  const signOutOtherDevices = async () => {
    await api.post<void>("/api/auth/sign-out-others")
  }

  const deleteAccount = async (password: string, email: string) => {
    await api.post<void>("/api/auth/delete-account", { password, email })
    forgetLastSignIn()
    setUser(null)
    setEmailVerificationStatus(null)
    clearCsrfToken()
    setAuthNotice("Your account has been permanently deleted.")
  }

  const requestPasswordReset = async (email: string) => {
    await api.post<void>("/api/auth/password-reset/request", { email })
  }

  const confirmPasswordReset = async (token: string, newPassword: string) => {
    await api.post<void>("/api/auth/password-reset/confirm", { token, newPassword })
  }

  const completeGoogleLink = async (password: string) => {
    await api.post<void>("/api/auth/google/link", { password })
    clearCsrfToken()
    await getCsrfToken()
    const authenticatedUser = await refreshUser()
    if (!authenticatedUser) throw new Error("Unable to verify your session. Please try again.")
    rememberLastSignIn("google")
  }

  const dismissAuthNotice = () => setAuthNotice(null)

  const value = useMemo(
    () => ({
      user,
      isAuthenticated: user !== null,
      isLoading,
      authError,
      authNotice,
      emailVerificationStatus,
      features,
      dismissAuthNotice,
      register,
      refreshEmailVerificationStatus,
      verifyEmail,
      resendVerificationCode,
      correctVerificationEmail,
      completeEmailVerificationRecovery,
      completeLegalAcceptance,
      login,
      logout,
      changePassword,
      signOutOtherDevices,
      deleteAccount,
      requestPasswordReset,
      confirmPasswordReset,
      completeGoogleLink,
      refreshUser,
      completeDisplayNamePersonalization,
    }),
    [
      authError,
      authNotice,
      completeDisplayNamePersonalization,
      emailVerificationStatus,
      features,
      isLoading,
      user,
    ],
  )

  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>
}

export function useAuth() {
  const context = useContext(AuthContext)
  if (!context) throw new Error("useAuth must be used within an AuthProvider")
  return context
}
