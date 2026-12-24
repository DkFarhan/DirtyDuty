"use client"

import { useEffect, useLayoutEffect, useRef, useState } from "react"
import { ChevronDown, CircleAlert, Lock, Search, X } from "lucide-react"
import { activityApi, type ActivityRow } from "@/lib/activity/api"
import {
  dateChip,
  hasPickedFilters,
  isNarrowed,
  MAX_SEARCH,
  NO_FILTERS,
  personChip,
  SEARCH_PAUSE_MS,
  toQuery,
  typeChip,
  type ActivityFilters,
} from "@/lib/activity/filters"
import { useChoreSync } from "@/lib/chore-sync/store"
import { deviceTimeZone, resolveTimeZone, todayIn } from "@/lib/datetime"
import { useHouseholds } from "@/lib/household/household-context"
import { ActivityDays, ActivityEnd, ActivitySkeleton } from "../activity/activity-list"
import { DetailsSheet } from "../activity/details-sheet"
import { DateSheet, PersonSheet, TypeSheet } from "../activity/filter-sheets"
import { scrollerOf } from "../activity/scroll"
import { useActivityList } from "../activity/use-activity-list"
import { NoticeCard, SkeletonRow, SubPage, type ResolvedTheme } from "../page-parts"
import shared from "../page-parts.module.css"
import styles from "../activity/activity.module.css"

/**
 * Activity (Figma A2–A14): everything that happened in the household, for its owner and admins. The
 * server decides that on every page, so a role that changes meanwhile closes it (A10).
 */
export function ActivityScreen({ theme = "light" }: { theme?: ResolvedTheme }) {
  const { activeHousehold, households, refresh } = useHouseholds()
  const household = activeHousehold ?? households[0]
  // Another household starts afresh.
  return household ? (
    <HouseholdActivity
      householdId={household.id}
      key={household.id}
      name={household.name}
      onForbidden={refresh}
      theme={theme}
      timeZone={resolveTimeZone(household.timezone) ?? deviceTimeZone()}
    />
  ) : null
}

function HouseholdActivity({
  householdId,
  name,
  timeZone,
  theme,
  onForbidden,
}: {
  householdId: string
  /** Reads the person's households again: their role changed, or they were removed. */
  onForbidden: () => Promise<unknown>
  name: string
  timeZone: string
  theme: ResolvedTheme
}) {
  const { state, navigate, openChoreHistory, keepActivity, keptActivity } = useChoreSync()
  // As it was left, when a chore's history was opened from it.
  const [kept] = useState(() => {
    const visit = keptActivity()
    return visit?.householdId === householdId ? visit : null
  })
  const [filters, setFilters] = useState<ActivityFilters>(kept?.filters ?? NO_FILTERS)
  /** What the search box says; the filters take it once typing pauses. */
  const [typed, setTyped] = useState(kept?.typed ?? filters.search)
  const [opened, setOpened] = useState<string[]>(kept?.opened ?? [])
  const [sheet, setSheet] = useState<"person" | "type" | "date" | null>(null)
  const [details, setDetails] = useState<ActivityRow | null>(null)
  const today = todayIn(timeZone)
  const query = toQuery(filters, today)

  const { loaded, failure, older, endRef, loadOlder, retry } = useActivityList({
    id: JSON.stringify(query),
    initial: kept?.loaded,
    load: (cursor) => activityApi.page(householdId, query, cursor),
  })

  const forbidden = failure === "forbidden"
  useEffect(() => {
    if (!forbidden) return
    keepActivity(null)
    void onForbidden().catch(() => undefined)
  }, [forbidden, keepActivity, onForbidden])

  useEffect(() => {
    if (typed === filters.search) return
    const timer = window.setTimeout(
      () => setFilters((current) => ({ ...current, search: typed })),
      SEARCH_PAUSE_MS,
    )
    return () => window.clearTimeout(timer)
  }, [filters.search, typed])

  // Kept for coming back from a chore's history. The store drops it when Activity is left.
  const topRef = useRef<HTMLDivElement | null>(null)
  useLayoutEffect(() => {
    scrollerOf(topRef.current).scrollTop = kept?.scrollTop ?? 0
  }, [kept])

  const clearAll = () => {
    setTyped("")
    setFilters(NO_FILTERS)
  }
  const pick = (picked: Partial<ActivityFilters>) => {
    setFilters((current) => ({ ...current, ...picked }))
    setSheet(null)
  }

  const page = (children: React.ReactNode) => (
    <SubPage
      eyebrow="HOUSEHOLD"
      onBack={() => navigate("household")}
      subtitle={`Everything that happens in ${name}`}
      theme={theme}
      title="Activity"
    >
      {children}
    </SubPage>
  )

  if (forbidden) {
    return page(
      <NoticeCard
        action={{ label: "Back to Household", onClick: () => navigate("household") }}
        icon={Lock}
        text="Your role changed, so household activity isn’t available to you. You can still open any chore’s history."
        title="Only owners and admins can see this"
      />,
    )
  }

  const narrowed = isNarrowed(filters)
  const search = filters.search.trim()
  const rows = loaded?.rows ?? []
  // Nothing has happened yet beyond the household itself.
  const brandNew =
    !narrowed &&
    rows.every((row) => row.events.every((event) => event.type === "HOUSEHOLD_CREATED"))

  return page(
    <>
      <div className={styles.find} ref={topRef}>
        <div className={styles.search} data-filled={typed ? "true" : undefined}>
          <Search aria-hidden="true" size={18} strokeWidth={2.1} />
          <input
            aria-label="Search activity"
            autoComplete="off"
            enterKeyHint="search"
            maxLength={MAX_SEARCH}
            onChange={(event) => setTyped(event.target.value)}
            placeholder="Search chores, people or posts"
            type="search"
            value={typed}
          />
          {typed && (
            <button
              aria-label="Clear search"
              onClick={() => {
                setTyped("")
                pick({ search: "" })
              }}
              type="button"
            >
              <X aria-hidden="true" size={16} strokeWidth={2.6} />
            </button>
          )}
        </div>
        <div aria-label="Filters" className={styles.chips} role="group">
          <Chip
            label={personChip(filters.people)}
            name="Person"
            onClear={() => pick({ people: [] })}
            onOpen={() => setSheet("person")}
            picked={filters.people.length > 0}
          />
          <Chip
            label={typeChip(filters.categories)}
            name="Type"
            onClear={() => pick({ categories: [] })}
            onOpen={() => setSheet("type")}
            picked={filters.categories.length > 0}
          />
          <Chip
            label={dateChip(filters.date)}
            name="Date"
            onClear={() => pick({ date: null })}
            onOpen={() => setSheet("date")}
            picked={filters.date !== null}
          />
        </div>
      </div>

      {!loaded &&
        !failure &&
        (narrowed ? (
          <div aria-label="Searching activity" className={shared.card} role="status">
            <SkeletonRow lines={[170, 100]} />
          </div>
        ) : (
          <ActivitySkeleton label="Loading activity" />
        ))}
      {failure === "failed" && (
        <NoticeCard
          icon={CircleAlert}
          onRetry={retry}
          text="Check your connection and try again."
          title="Couldn’t load activity"
        />
      )}
      {loaded && narrowed && rows.length > 0 && (
        <div className={styles.results}>
          <p role="status">
            {rows.length}
            {loaded.nextCursor ? "+" : ""} {rows.length === 1 ? "result" : "results"}
          </p>
          <button onClick={clearAll} type="button">
            Clear all
          </button>
        </div>
      )}
      {loaded && narrowed && rows.length === 0 && (
        <div role="status">
          {search ? (
            <NoticeCard
              action={{
                label: "Clear search",
                onClick: () => (setTyped(""), pick({ search: "" })),
              }}
              icon={Search}
              text={
                hasPickedFilters(filters)
                  ? `Nothing matches “${search}” with these filters. Try a shorter word.`
                  : `Nothing matches “${search}” in the last 12 months. Try a shorter word.`
              }
              title="Nothing found"
            />
          ) : (
            <NoticeCard
              action={{ label: "Clear filters", onClick: clearAll }}
              icon={Search}
              text="No activity matches these filters."
              title="Nothing found"
            />
          )}
        </div>
      )}
      {loaded && (
        <>
          <ActivityDays
            onOpen={setDetails}
            onToggle={(id) =>
              setOpened((current) =>
                current.includes(id) ? current.filter((each) => each !== id) : [...current, id],
              )
            }
            opened={opened}
            rows={rows}
            scope="household"
            search={search}
            timeZone={timeZone}
            today={today}
          />
          <ActivityEnd
            endRef={endRef}
            nextCursor={loaded.nextCursor}
            older={older}
            onRetry={() => void loadOlder()}
          />
          {!narrowed && !loaded.nextCursor && (
            <p className={shared.footnote}>
              {brandNew
                ? "Everything your household does will show up here."
                : "Kept for 12 months. Nobody can edit or delete it."}
            </p>
          )}
        </>
      )}

      {sheet === "person" && (
        <PersonSheet
          householdId={householdId}
          onApply={(people) => pick({ people })}
          onClose={() => setSheet(null)}
          picked={filters.people}
          theme={theme}
          viewerId={state.currentUser.id}
        />
      )}
      {sheet === "type" && (
        <TypeSheet
          onApply={(categories) => pick({ categories })}
          onClose={() => setSheet(null)}
          picked={filters.categories}
          theme={theme}
        />
      )}
      {sheet === "date" && (
        <DateSheet
          onApply={(date) => pick({ date })}
          onClose={() => setSheet(null)}
          picked={filters.date}
          theme={theme}
          today={today}
        />
      )}
      {details && (
        <DetailsSheet
          onClose={() => setDetails(null)}
          onOpenHistory={(chore) => {
            keepActivity({
              householdId,
              filters,
              typed,
              loaded,
              opened,
              scrollTop: scrollerOf(topRef.current).scrollTop,
            })
            openChoreHistory(chore, "activity")
          }}
          row={details}
          theme={theme}
          timeZone={timeZone}
        />
      )}
    </>,
  )
}

/** A filter: opens its sheet; once something is picked, X clears it. */
function Chip({
  name,
  label,
  picked,
  onOpen,
  onClear,
}: {
  name: string
  label: string
  picked: boolean
  onOpen: () => void
  onClear: () => void
}) {
  return (
    <div className={styles.chip} data-picked={picked || undefined}>
      <button
        aria-haspopup="dialog"
        aria-label={picked ? `${name}: ${label}` : name}
        onClick={onOpen}
        type="button"
      >
        <span>{label}</span>
        {!picked && <ChevronDown aria-hidden="true" size={17} strokeWidth={2.6} />}
      </button>
      {picked && (
        <button aria-label={`Clear ${name.toLowerCase()} filter`} onClick={onClear} type="button">
          <X aria-hidden="true" size={17} strokeWidth={2.8} />
        </button>
      )}
    </div>
  )
}
