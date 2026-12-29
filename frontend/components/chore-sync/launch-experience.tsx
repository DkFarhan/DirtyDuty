"use client"

import { useEffect, useState } from "react"
import { trackVisit } from "@/lib/analytics"
import { useAuth } from "@/lib/auth/auth-context"
import { useHouseholds } from "@/lib/household/household-context"
import styles from "./launch-experience.module.css"
import { launchTiming } from "./launch-timing"
import { appScreens, entryScreens } from "./screen-files"
import { isWaitingForScreen, useWaitingForScreen } from "./screen-slot"
import { useLoadScreensQuietly } from "./use-load-screens-quietly"

/**
 * An ink-coloured splash layer: the dark ink on the light canvas, the dark logo's pale ink on the
 * dark one. Only the copy for the applied theme is shown.
 */
function SplashLayer({ className, name }: { className: string; name: string }) {
  return (
    <>
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        alt=""
        className={`${className} ${styles.onLight}`}
        src={`/brand/dirtyduty-splash-${name}.svg`}
      />
      {/* eslint-disable-next-line @next/next/no-img-element */}
      <img
        alt=""
        className={`${className} ${styles.onDark}`}
        src={`/brand/dirtyduty-splash-${name}-on-dark.svg`}
      />
    </>
  )
}

function LaunchSplash({ exiting = false }: { exiting?: boolean }) {
  return (
    <div
      aria-label="Starting DirtyDuty"
      className={`${styles.splash} ${exiting ? styles.exiting : ""}`}
      role="status"
    >
      <div aria-hidden="true" className={styles.referenceStage}>
        <div className={styles.logoContainer}>
          {/* Keep the exported SVG layers unoptimized so their Figma geometry remains exact. */}
          <SplashLayer className={`${styles.markLayer} ${styles.darkMark}`} name="mark-dark" />
          {/* eslint-disable-next-line @next/next/no-img-element */}
          <img
            alt=""
            className={`${styles.markLayer} ${styles.greenMark}`}
            src="/brand/dirtyduty-splash-mark-green.svg"
          />
        </div>
        {/* The status label already announces the brand; these artwork images are decorative. */}
        <SplashLayer className={styles.wordmark} name="wordmark" />
        <SplashLayer className={styles.tagline} name="tagline" />
      </div>
    </div>
  )
}

export function LaunchExperience({
  children,
  isReady,
}: {
  children: React.ReactNode
  isReady: boolean
}) {
  const [minimumDurationElapsed, setMinimumDurationElapsed] = useState(false)
  const [isExiting, setIsExiting] = useState(false)
  const [isComplete, setIsComplete] = useState(false)

  useEffect(() => {
    const timeout = window.setTimeout(
      () => setMinimumDurationElapsed(true),
      launchTiming.minimumSplashMs,
    )
    return () => window.clearTimeout(timeout)
  }, [])

  useEffect(() => {
    if (!isReady || !minimumDurationElapsed || isExiting || isComplete) return
    // Asked now: whether the screen's file is still on its way came up in this same render.
    if (isWaitingForScreen()) return
    setIsExiting(true)
  }, [isComplete, isExiting, isReady, minimumDurationElapsed])

  useEffect(() => {
    if (!isExiting || isComplete) return
    const timeout = window.setTimeout(() => setIsComplete(true), launchTiming.splashExitMs)
    return () => window.clearTimeout(timeout)
  }, [isComplete, isExiting])

  return (
    <>
      <div
        aria-hidden={!isComplete}
        className={isComplete ? undefined : styles.concealedApp}
        inert={!isComplete}
      >
        {children}
      </div>
      {!isComplete && <LaunchSplash exiting={isExiting} />}
    </>
  )
}

export function AppLaunchGate({ children }: { children: React.ReactNode }) {
  const { user, isAuthenticated, isLoading } = useAuth()
  const { status } = useHouseholds()
  // The review screen comes before any household is asked for.
  const householdStatus = user?.legalAcceptanceRequired ? "empty" : status
  const waitingForScreen = useWaitingForScreen()
  const signInKnown = !isLoading && (!isAuthenticated || householdStatus !== "loading")
  const isReady = signInKnown && !waitingForScreen
  // Usage analytics: a signed-out visitor reached the app (at most once a day, fire-and-forget).
  const signedOutVisit = !isLoading && !isAuthenticated
  useEffect(() => {
    if (signedOutVisit) trackVisit()
  }, [signedOutVisit])

  useLoadScreensQuietly(isAuthenticated ? appScreens : entryScreens, isReady)

  return <LaunchExperience isReady={isReady}>{children}</LaunchExperience>
}
