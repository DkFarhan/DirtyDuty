"use client"

import { useProgress } from "@/lib/progress/progress-context"
import { useProgressStories } from "@/lib/progress/stories-context"
import { faceFor, initialOf } from "@/lib/progress/view-model"
import { RecapStories } from "./recap-stories"
import { WelcomeFlow } from "./welcome-flow"

/** Mounted once in the app shell: the Welcome or the Monday recap, when one is due. */
export function ProgressStoryLayer() {
  const { current, finishWelcome, closeRecap } = useProgressStories()
  const { viewerId, viewerName, colorFor, householdName, timeZone } = useProgress()
  if (!current) return null
  if (current.kind === "welcome") {
    return (
      <WelcomeFlow
        face={faceFor(viewerId ? colorFor(viewerId) : null)}
        initial={initialOf(viewerName || "?")}
        onFinish={finishWelcome}
        welcome={current.welcome}
      />
    )
  }
  return (
    <RecapStories
      colorFor={colorFor}
      householdName={householdName}
      onClose={closeRecap}
      recap={current.recap}
      timeZone={timeZone}
      viewerId={viewerId}
    />
  )
}
