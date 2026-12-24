"use client"

import { useEffect, useLayoutEffect, useRef, useState } from "react"
import { CircleAlert, Clock } from "lucide-react"
import { activityApi, type ActivityChore, type ActivityRow } from "@/lib/activity/api"
import { useChoreSync, type HistoryChore } from "@/lib/chore-sync/store"
import { deviceTimeZone, resolveTimeZone, todayIn } from "@/lib/datetime"
import { useHouseholds } from "@/lib/household/household-context"
import { describeChoreSchedule } from "@/lib/household/recurrence"
import { ActivityDays, ActivityEnd, ActivitySkeleton } from "../activity/activity-list"
import { DetailsSheet } from "../activity/details-sheet"
import { scrollerOf } from "../activity/scroll"
import { useActivityList } from "../activity/use-activity-list"
import { NoticeCard, SubPage, type ResolvedTheme } from "../page-parts"
import shared from "../page-parts.module.css"

/** One chore's own history (Figma H1–H5), for anyone in the household. */
export function ChoreHistoryScreen({ theme = "light" }: { theme?: ResolvedTheme }) {
  const { historyChore, redirect } = useChoreSync()
  const { activeHousehold, households } = useHouseholds()
  const household = activeHousehold ?? households[0]
  useEffect(() => {
    if (!historyChore) redirect("dashboard")
  }, [historyChore, redirect])
  return historyChore && household ? (
    <History
      chore={historyChore}
      householdId={household.id}
      key={`${household.id}:${historyChore.id}`}
      theme={theme}
      timeZone={resolveTimeZone(household.timezone) ?? deviceTimeZone()}
    />
  ) : null
}

function repeatWords(chore: ActivityChore) {
  if (chore.archived) return "Archived"
  return chore.kind || chore.recurrenceRule ? describeChoreSchedule(chore) : undefined
}

function History({
  chore,
  householdId,
  timeZone,
  theme,
}: {
  chore: HistoryChore
  householdId: string
  timeZone: string
  theme: ResolvedTheme
}) {
  const { navigate, historyReturn } = useChoreSync()
  const [current, setCurrent] = useState<ActivityChore | null>(null)
  const [opened, setOpened] = useState<string[]>([])
  const [details, setDetails] = useState<ActivityRow | null>(null)
  const today = todayIn(timeZone)
  const { loaded, failure, older, endRef, loadOlder, retry } = useActivityList({
    id: chore.id,
    load: (cursor) => activityApi.choreHistory(householdId, chore.id, cursor),
    onFirstPage: (page) => setCurrent(page.chore),
  })
  // Not theirs to see any more: they may have been removed from the household.
  const { refresh } = useHouseholds()
  const forbidden = failure === "forbidden"
  useEffect(() => {
    if (forbidden) void refresh().catch(() => undefined)
  }, [forbidden, refresh])
  const topRef = useRef<HTMLDivElement | null>(null)
  useLayoutEffect(() => {
    scrollerOf(topRef.current).scrollTop = 0
  }, [])

  return (
    <div ref={topRef} style={{ display: "contents" }}>
      <SubPage
        eyebrow="CHORE HISTORY"
        onBack={() => navigate(historyReturn)}
        subtitle={current ? repeatWords(current) : loaded || failure ? undefined : "Loading…"}
        theme={theme}
        title={current?.title ?? chore.title}
      >
        {!loaded && !failure && <ActivitySkeleton label="Loading this chore’s history" rows={4} />}
        {failure && (
          <NoticeCard
            icon={CircleAlert}
            onRetry={retry}
            text="Check your connection and try again."
            title="Couldn’t load this chore’s history"
          />
        )}
        {loaded && loaded.rows.length === 0 && (
          <NoticeCard
            icon={Clock}
            text="Changes and completions from now on will show up here."
            title="No history yet"
          />
        )}
        {loaded && loaded.rows.length > 0 && (
          <>
            <ActivityDays
              onOpen={setDetails}
              onToggle={(id) =>
                setOpened((now) =>
                  now.includes(id) ? now.filter((each) => each !== id) : [...now, id],
                )
              }
              opened={opened}
              rows={loaded.rows}
              scope="chore"
              timeZone={timeZone}
              today={today}
            />
            <ActivityEnd
              endRef={endRef}
              nextCursor={loaded.nextCursor}
              older={older}
              onRetry={() => void loadOlder()}
            />
            {!loaded.nextCursor && <p className={shared.footnote}>Shows the last 12 months.</p>}
          </>
        )}
      </SubPage>
      {details && (
        <DetailsSheet
          onClose={() => setDetails(null)}
          row={details}
          theme={theme}
          timeZone={timeZone}
        />
      )}
    </div>
  )
}
