"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { ApiError } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useChoreSync } from "@/lib/chore-sync/store"
import { notificationApi } from "@/lib/notifications/api"
import { profileApi, type Profile } from "@/lib/profile/api"
import { awayApi, awayRowValue, type AwayPeriod } from "@/lib/household/away"
import { useHouseholds } from "@/lib/household/household-context"
import { notificationResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import type { Theme } from "@/components/theme/theme-provider"
import { useProgressEnabled } from "@/lib/progress/progress-context"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { ProfileScreenView } from "./profile-screen-view"

export function ProfileScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const { state, navigate, redirect, openNotifications, openAwayMode, lastMainTab } = useChoreSync()
  const progressEnabled = useProgressEnabled()
  const { activeHousehold } = useHouseholds()
  const [away, setAway] = useState<{ period: AwayPeriod | null } | null>(null)
  const { logout, user } = useAuth()
  const [profile, setProfile] = useState<Profile | null>(null)
  const [unreadCount, setUnreadCount] = useState(0)
  const [isSubmitting, setIsSubmitting] = useState(false)
  const [error, setError] = useState("")
  const [notificationError, setNotificationError] = useState("")
  const notificationRequestSequence = useRef(0)
  const { revision: notificationRevision } = useDataSync(notificationResource)

  const loadProfile = useCallback(async () => {
    setError("")
    try {
      const result = await profileApi.get()
      setProfile(result)
    } catch (cause) {
      setError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to load your profile. Please try again.",
      )
    }
  }, [])

  const loadNotificationCount = useCallback(async () => {
    const requestId = ++notificationRequestSequence.current
    try {
      const result = await notificationApi.unreadCount()
      if (requestId !== notificationRequestSequence.current) return
      setUnreadCount(result.count)
      setNotificationError("")
    } catch (cause) {
      if (requestId !== notificationRequestSequence.current) return
      setNotificationError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to refresh notification count. Please try again.",
      )
    }
  }, [])

  useEffect(() => {
    void loadProfile()
  }, [loadProfile])
  useEffect(() => {
    if (!activeHousehold || !state.currentUser.id) return
    let live = true
    awayApi
      .status(activeHousehold.id, state.currentUser.id)
      .then((result) => {
        if (live) setAway({ period: result.period })
      })
      .catch(() => {
        // The row still opens Away mode, which shows its own error.
        if (live) setAway({ period: null })
      })
    return () => {
      live = false
    }
  }, [activeHousehold, state.currentUser.id])
  useEffect(() => {
    void loadNotificationCount()
    return () => {
      notificationRequestSequence.current += 1
    }
  }, [loadNotificationCount, notificationRevision])

  useRetryOnReturn(error !== "", loadProfile)
  useRetryOnReturn(notificationError !== "", loadNotificationCount)

  const handleLogout = async () => {
    if (isSubmitting) return
    setError("")
    setIsSubmitting(true)
    try {
      await logout()
      redirect("login")
    } catch (cause) {
      setError(cause instanceof ApiError ? cause.message : "Unable to sign out. Please try again.")
    } finally {
      setIsSubmitting(false)
    }
  }

  const initials =
    profile?.displayName?.trim().slice(0, 1).toUpperCase() || state.currentUser.avatar
  return (
    <ProfileScreenView
      error={error}
      initials={initials}
      isSubmitting={isSubmitting}
      notificationError={notificationError}
      onEdit={() => navigate("edit-profile")}
      onNavigate={(destination) => navigate(destination)}
      onNotifications={() => openNotifications("profile")}
      onPrimaryNavigate={navigate}
      onRetryNotifications={() => void loadNotificationCount()}
      onRetryProfile={() => void loadProfile()}
      onSignOut={() => void handleLogout()}
      profile={profile}
      theme={theme}
      unreadCount={unreadCount}
      awayOn={Boolean(away?.period)}
      awayValue={activeHousehold ? (away ? awayRowValue(away.period) : "") : null}
      onAway={() => openAwayMode(null, "profile")}
      onBack={progressEnabled ? () => navigate(lastMainTab) : undefined}
      showInsights={user?.insightsAdmin === true}
    />
  )
}
