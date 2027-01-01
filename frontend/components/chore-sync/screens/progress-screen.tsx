"use client"

import { useCallback, useEffect, useMemo, useRef, useState } from "react"
import type { Theme } from "@/components/theme/theme-provider"
import { HousemateCard } from "@/components/progress/housemate-card"
import { InviteHousemateDialog } from "../invite-housemate-dialog"
import { ProgressScreenView, type ProgressTab } from "@/components/progress/progress-screen-view"
import { useChoreSync } from "@/lib/chore-sync/store"
import {
  progressApi,
  type ProgressHousehold,
  type ProgressHousemate,
  type ProgressTrophyCase,
  type ProgressWalls,
} from "@/lib/progress/api"
import { readSeen, writeSeen, type SeenValues } from "@/lib/progress/last-seen"
import { useProgress } from "@/lib/progress/progress-context"
import { prefersReducedMotion } from "@/lib/progress/motion"
import {
  currentQuests,
  QUESTS_ANCHOR,
  QUESTS_SCROLL_EVENT,
  takeQuestsScroll,
  type LoadedQuests,
} from "@/lib/progress/quests"
import { houseCard, levelCard, ringProgress, type RankedMember } from "@/lib/progress/view-model"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"

/** The rise-in plays on the first open of the Progress tab per app session. */
let openedThisSession = false

export function ProgressScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const { navigate, redirect, openTrophyCase } = useChoreSync()
  const progress = useProgress()
  const { status, me, dataRevision, householdId, viewerId, refresh } = progress
  const activeHousehold = progress.household
  const canInvite =
    activeHousehold?.currentUserRole === "OWNER" || activeHousehold?.currentUserRole === "ADMIN"
  const [inviteOpen, setInviteOpen] = useState(false)
  // Kept with the household it was loaded for: after a switch the old standings are never shown.
  const [loadedHousehold, setLoadedHousehold] = useState<{
    householdId: string
    data: ProgressHousehold
  } | null>(null)
  const [failedHouseholdId, setFailedHouseholdId] = useState<string | null>(null)
  const household =
    loadedHousehold && loadedHousehold.householdId === householdId ? loadedHousehold.data : null
  const householdError = failedHouseholdId !== null && failedHouseholdId === householdId
  // Last-seen values for this user and household (re-read when either changes).
  const seen = useMemo<SeenValues>(() => readSeen(viewerId, householdId), [viewerId, householdId])
  const [animateEntrance] = useState(() => !openedThisSession)
  const sequence = useRef(0)
  // The trophy row: optional, so a failure just leaves it out.
  const [trophy, setTrophy] = useState<{ householdId: string; data: ProgressTrophyCase } | null>(
    null,
  )
  // The monthly walls: optional too, so a failure just leaves them out.
  const [walls, setWalls] = useState<{ householdId: string; data: ProgressWalls } | null>(null)
  // The weekly quests: optional, so a failure (or Progress off) just leaves the card out.
  const [quests, setQuests] = useState<LoadedQuests | null>(null)
  // Bumped when the nudge or the quest toast asks for the Quests card while this tab is open.
  const [scrollTick, setScrollTick] = useState(0)
  // Always opens on "This week" (a fresh mount each visit); switching adds no history entry.
  const [tab, setTab] = useState<ProgressTab>("week")
  const [housemate, setHousemate] = useState<{
    member: RankedMember
    data: ProgressHousemate | null
    failed: boolean
  } | null>(null)
  const housemateRequest = useRef(0)

  // A household switch closes the card, drops any pending housemate response and goes back to
  // "This week".
  useEffect(() => {
    housemateRequest.current += 1
    setHousemate(null)
    setTab("week")
  }, [householdId])

  useEffect(() => {
    openedThisSession = true
  }, [])

  // Progress switched off (or never on) for this household: back to Home.
  useEffect(() => {
    // Replaces the entry, so a reload restoring this screen adds no history entry.
    if (status === "disabled") redirect("dashboard")
  }, [redirect, status])

  const loadHousehold = useCallback(() => {
    if (!householdId) return
    const request = ++sequence.current
    progressApi
      .household(householdId)
      .then((result) => {
        if (request !== sequence.current) return
        setLoadedHousehold({ householdId, data: result })
        setFailedHouseholdId(null)
      })
      .catch(() => {
        if (request !== sequence.current) return
        setFailedHouseholdId(householdId)
      })
  }, [householdId])

  // On opening, then again with each /me that isn't just this tab opening: on focus and after a
  // chore is completed. The same for the trophy row, the walls and the quests below.
  useEffect(() => {
    if (status === "enabled") loadHousehold()
  }, [loadHousehold, dataRevision, status])

  useEffect(() => {
    if (status !== "enabled" || !householdId) return
    let current = true
    progressApi
      .trophyCase(householdId)
      .then((data) => {
        if (current) setTrophy({ householdId, data })
      })
      .catch(() => undefined)
    return () => {
      current = false
    }
  }, [householdId, dataRevision, status])

  useEffect(() => {
    if (status !== "enabled" || !householdId) return
    let current = true
    progressApi
      .walls(householdId)
      .then((data) => {
        if (current) setWalls({ householdId, data })
      })
      .catch(() => undefined)
    return () => {
      current = false
    }
  }, [householdId, dataRevision, status])

  useEffect(() => {
    if (status !== "enabled" || !householdId) return
    let current = true
    progressApi
      .quests(householdId)
      .then((data) => {
        if (current) setQuests({ householdId, data })
      })
      .catch(() => undefined)
    return () => {
      current = false
    }
  }, [householdId, dataRevision, status])

  useEffect(() => {
    const onRequest = () => {
      // The Quests card lives on "This week".
      setTab("week")
      setScrollTick((tick) => tick + 1)
    }
    window.addEventListener(QUESTS_SCROLL_EVENT, onRequest)
    return () => window.removeEventListener(QUESTS_SCROLL_EVENT, onRequest)
  }, [])

  // Only this household's quests for the week /me shows: hidden until a matching response arrives.
  const questsShown = currentQuests(quests, householdId, me?.thisWeek.weekStart)
  const ready = Boolean(me && household)
  // Opened from the nudge or the toast: scroll to the Quests card once it is on screen.
  useEffect(() => {
    if (!questsShown || !ready) return
    const frame = window.requestAnimationFrame(() => {
      const card = document.getElementById(QUESTS_ANCHOR)
      if (card && takeQuestsScroll()) {
        card.scrollIntoView({
          behavior: prefersReducedMotion() ? "auto" : "smooth",
          block: "start",
        })
      }
    })
    return () => window.cancelAnimationFrame(frame)
  }, [questsShown, ready, scrollTick, tab])

  const loadHousemate = useCallback(
    (member: RankedMember) => {
      if (!householdId) return
      const request = ++housemateRequest.current
      setHousemate({ member, data: null, failed: false })
      progressApi
        .housemate(householdId, member.userId)
        .then((data) => {
          if (request === housemateRequest.current) setHousemate({ member, data, failed: false })
        })
        .catch(() => {
          if (request === housemateRequest.current)
            setHousemate({ member, data: null, failed: true })
        })
    },
    [householdId],
  )

  useRetryOnReturn(housemate?.failed === true, () => housemate && loadHousemate(housemate.member))
  useRetryOnReturn(householdError, loadHousehold)

  // Remember what was shown, so next time the fills start from here.
  useEffect(() => {
    if (!me) return
    writeSeen(viewerId, householdId, {
      ring: ringProgress(me.thisWeek.counted, me.thisWeek.done),
      level: levelCard(me).fraction,
      points: me.totalPoints,
      ...(household ? { house: houseCard(household).fraction } : {}),
    })
  }, [household, householdId, me, viewerId])

  const state =
    status === "error" || (householdError && !household)
      ? "error"
      : me && household
        ? "ready"
        : "loading"

  return (
    <>
      <ProgressScreenView
        animateEntrance={animateEntrance}
        colorFor={progress.colorFor}
        household={household}
        householdName={progress.householdName}
        me={me}
        onNavigate={navigate}
        onOpenProfile={progress.openProfile}
        onRetry={() => {
          setFailedHouseholdId(null)
          refresh()
          loadHousehold()
        }}
        seen={seen}
        state={state}
        theme={theme}
        timeZone={progress.timeZone}
        viewerId={viewerId}
        viewerName={progress.viewerName}
        onOpenMember={loadHousemate}
        onOpenTrophyCase={() => openTrophyCase("medals")}
        trophy={trophy && trophy.householdId === householdId ? trophy.data : null}
        walls={walls && walls.householdId === householdId ? walls.data : null}
        quests={questsShown}
        onOpenHallOfFame={() => navigate("hall-of-fame")}
        onInvite={canInvite ? () => setInviteOpen(true) : undefined}
        onTabChange={setTab}
        tab={tab}
      />
      {activeHousehold && canInvite && (
        <InviteHousemateDialog
          // A household switch remounts it: a code generated for the last one never shows here.
          key={activeHousehold.id}
          household={activeHousehold}
          onOpenChange={setInviteOpen}
          open={inviteOpen}
          theme={theme}
        />
      )}
      {housemate && (
        <HousemateCard
          face={housemate.member.face}
          housemate={housemate.data}
          name={housemate.member.name}
          onClose={() => {
            housemateRequest.current++
            setHousemate(null)
          }}
          onRetry={() => loadHousemate(housemate.member)}
          state={housemate.data ? "ready" : housemate.failed ? "error" : "loading"}
          theme={theme}
        />
      )}
    </>
  )
}
