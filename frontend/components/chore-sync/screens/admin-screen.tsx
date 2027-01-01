"use client"

import { useCallback, useEffect, useLayoutEffect, useRef, useState } from "react"
import { MoreHorizontal, Plus } from "lucide-react"
import { useChoreSync } from "@/lib/chore-sync/store"
import { ApiError } from "@/lib/auth/api"
import {
  categoryIcon,
  DEFAULT_CATEGORY_ICON,
  choreApi,
  type Chore,
  type ChoreManagementOptions,
} from "@/lib/household/chores"
import { useHouseholds } from "@/lib/household/household-context"
import { householdChoreResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import { Button } from "@/components/ui/button"
import { cn } from "@/lib/utils"
import { describeChoreSchedule } from "@/lib/household/recurrence"
import { choreWhoSummary } from "@/lib/household/chore-quick-form"
import { useClearOnReconnect } from "@/lib/connection"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { whatToDo } from "@/lib/what-to-do"
import { useDialogFocus } from "../use-dialog-focus"
import {
  HouseholdLiveDesignHeader,
  HouseholdLiveDesignSectionHeading,
  type PreviewTheme,
} from "../redesign/household-secondary-design-preview"
import designStyles from "../redesign/household-secondary-design-preview.module.css"

export function AdminScreen({
  initialTab = "chores",
  theme = "light",
}: {
  initialTab?: "members" | "chores"
  theme?: PreviewTheme
}) {
  void initialTab
  const { navigate, editChore, startChoreDraft, openChoreHistory } = useChoreSync()
  const { activeHousehold: household } = useHouseholds()
  const [chores, setChores] = useState<Chore[]>([])
  const [choreState, setChoreState] = useState<"loading" | "loaded" | "error">("loading")
  const [choreError, setChoreError] = useState<string | null>(null)
  const [refreshError, setRefreshError] = useState<string | null>(null)
  const [actionError, setActionError] = useState<string | null>(null)
  useClearOnReconnect(actionError, () => setActionError(null))
  const [busyChoreId, setBusyChoreId] = useState<string | null>(null)
  const [openMenuId, setOpenMenuId] = useState<string | null>(null)
  const [openMenuPlacement, setOpenMenuPlacement] = useState<"above" | "below">("below")
  const openMenuRef = useRef<HTMLDivElement | null>(null)
  const [archiveChore, setArchiveChore] = useState<Chore | null>(null)
  const archiveDialogRef = useRef<HTMLElement | null>(null)
  const [managementOptions, setManagementOptions] = useState<ChoreManagementOptions | null>(null)
  const requestSequence = useRef(0)
  const loadedHouseholdId = useRef<string | null>(null)
  const busyChores = useRef(new Set<string>())
  const choreResource = household
    ? householdChoreResource(household.id)
    : "household:none:chores-and-assignments"
  const { revision, invalidate } = useDataSync(choreResource)
  useDialogFocus(
    archiveDialogRef,
    archiveChore !== null,
    () => setArchiveChore(null),
    () => {
      if (!archiveChore) return null
      return (
        Array.from(document.querySelectorAll<HTMLButtonElement>("[data-archive-trigger]")).find(
          (button) => button.dataset.archiveTrigger === archiveChore.id,
        ) ?? null
      )
    },
  )

  // Before paint, so the menu never shows on one side and jumps to the other. It opens upward only
  // when it doesn't fit below and there is more room above.
  useLayoutEffect(() => {
    const menu = openMenuRef.current
    const button = menu?.parentElement?.querySelector("[data-archive-trigger]")
    if (!menu || !button) return
    const { top, bottom } = button.getBoundingClientRect()
    const below = window.innerHeight - bottom
    // 18px: the gap under the button, and some air at the screen's edge.
    const needed = menu.offsetHeight + 18
    setOpenMenuPlacement(needed > below && top > below ? "above" : "below")
    if (needed <= Math.max(below, top)) return
    // It fits on neither side (a phone on its side): the page moves until all of it shows.
    const frame = requestAnimationFrame(() => menu.scrollIntoView?.({ block: "nearest" }))
    return () => cancelAnimationFrame(frame)
  }, [openMenuId])

  const loadChores = useCallback(async () => {
    if (!household) {
      requestSequence.current += 1
      setChores([])
      setManagementOptions(null)
      loadedHouseholdId.current = null
      setChoreState("error")
      setChoreError("Your household could not be found.")
      return
    }
    const requestId = ++requestSequence.current
    const hasCurrentData = loadedHouseholdId.current === household.id
    if (!hasCurrentData) setChoreState("loading")
    try {
      const [nextChores, nextOptions] = await Promise.all([
        choreApi.list(household.id),
        choreApi.options(household.id),
      ])
      if (requestId !== requestSequence.current) return
      setChores(nextChores)
      setManagementOptions(nextOptions)
      loadedHouseholdId.current = household.id
      setChoreError(null)
      setRefreshError(null)
      setChoreState("loaded")
    } catch (cause) {
      if (requestId !== requestSequence.current) return
      const message =
        cause instanceof ApiError ? cause.message : "Unable to load chores. Please try again."
      if (hasCurrentData) {
        setRefreshError(
          cause instanceof ApiError ? cause.message : "Unable to refresh chores. Please try again.",
        )
        return
      }
      setChoreError(message)
      setChoreState("error")
    }
  }, [household])

  useEffect(() => {
    void loadChores()
    return () => {
      requestSequence.current += 1
    }
  }, [loadChores, revision])

  useRetryOnReturn(choreState === "error" || refreshError !== null, loadChores)

  const runLifecycleAction = async (chore: Chore, action: "pause" | "activate" | "archive") => {
    if (!household) return
    const operationKey = `${household.id}:${chore.id}`
    if (busyChores.current.has(operationKey)) return
    busyChores.current.add(operationKey)
    setBusyChoreId(operationKey)
    setActionError(null)
    try {
      const updated =
        action === "pause"
          ? await choreApi.pause(household.id, chore.id)
          : action === "activate"
            ? await choreApi.activate(household.id, chore.id)
            : await choreApi.archive(household.id, chore.id)
      if (loadedHouseholdId.current === household.id) {
        setChores((current) => current.map((item) => (item.id === updated.id ? updated : item)))
      }
      setOpenMenuId(null)
      setArchiveChore(null)
      invalidate()
    } catch (cause) {
      if (loadedHouseholdId.current === household.id) {
        setActionError(
          cause instanceof ApiError
            ? cause.message
            : "Unable to update this chore. Please try again.",
        )
      }
    } finally {
      busyChores.current.delete(operationKey)
      setBusyChoreId((current) => (current === operationKey ? null : current))
    }
  }

  const formatTime = (time: string | null | undefined) => {
    if (!time) return null
    const [rawHour, minutes] = time.split(":")
    const hour = Number(rawHour)
    if (!Number.isInteger(hour) || hour < 0 || hour > 23) return time
    return `${hour % 12 || 12}:${minutes} ${hour < 12 ? "AM" : "PM"}`
  }

  const activeHouseholdId = household?.id ?? null
  const visibleChores = chores.filter((chore) => chore.archivedAt === null)
  const visibleChoreState =
    loadedHouseholdId.current === activeHouseholdId || choreState === "error"
      ? choreState
      : "loading"
  // A chore that needs someone has no one to do it, so it isn't counted as Active (its card says
  // "Needs someone", not "Active").
  const activeChoreCount = visibleChores.filter(
    (chore) => chore.active && chore.schedule?.needsSomeone !== true,
  ).length
  const pausedChoreCount = visibleChores.filter((chore) => !chore.active).length
  const choreCountLabel = `${visibleChores.length} ${visibleChores.length === 1 ? "chore" : "chores"}`
  // Paused shows only when something is paused (F35: no "Paused 0 · Ready when you are").
  const showPaused = visibleChoreState === "loaded" && pausedChoreCount > 0

  return (
    <div
      className={`flex min-h-screen flex-col ${`${designStyles.liveRoot} ${designStyles[theme]} ${designStyles.adminPage}`}`}
    >
      {
        <HouseholdLiveDesignHeader
          action={
            <button
              className={designStyles.primaryButton}
              onClick={() => navigate("create-chore")}
              type="button"
            >
              <Plus aria-hidden="true" size={17} /> Create chore
            </button>
          }
          eyebrow="Household"
          heroDescription="Keep chores clear, shared, and easy to adjust."
          heroEyebrow="A rhythm that works"
          heroIcon="repeat"
          heroTitle={
            <>
              Make room for
              <br />a smoother week.
            </>
          }
          household={household?.name ?? "Your household"}
          onBack={() => navigate("household")}
          title="Manage chores"
        />
      }

      <main aria-label="Manage chores" className={designStyles.liveContent}>
        {
          <>
            <div className={designStyles.summaryGrid} data-cards={showPaused ? 3 : 2}>
              <article className={designStyles.summaryCard}>
                <span>Active</span>
                <strong>{visibleChoreState === "loaded" ? activeChoreCount : "—"}</strong>
                <small>Scheduled now</small>
              </article>
              {showPaused && (
                <article className={designStyles.summaryCard}>
                  <span>Paused</span>
                  <strong>{pausedChoreCount}</strong>
                  <small>Paused chores</small>
                </article>
              )}
              <article className={designStyles.summaryCard}>
                <span>Household</span>
                <strong>
                  {visibleChoreState === "loaded"
                    ? (managementOptions?.activeMembers.length ?? "—")
                    : "—"}
                </strong>
                <small>People in the rotation</small>
              </article>
            </div>
            <HouseholdLiveDesignSectionHeading
              detail={visibleChoreState === "loaded" ? choreCountLabel : "Chores"}
              eyebrow="The shared rhythm"
              title="Household chores"
            />
          </>
        }
        <div className={designStyles.choreList}>
          {(actionError || (visibleChoreState === "loaded" && refreshError)) && (
            <div
              className={`flex items-center gap-3 rounded-xl px-3 py-2 text-sm ${designStyles.errorNotice}`}
            >
              <p role="alert" className="flex-1">
                {actionError ?? refreshError}
              </p>
              {visibleChoreState === "loaded" && refreshError && (
                <button
                  className="shrink-0 font-bold underline"
                  onClick={() => void loadChores()}
                  type="button"
                >
                  Retry
                </button>
              )}
            </div>
          )}
          {visibleChoreState === "loading" && (
            <div aria-label="Loading chores" className={designStyles.choreList} role="status">
              {[0, 1, 2].map((item) => (
                <div className={`${designStyles.choreCard} ${designStyles.skeleton}`} key={item} />
              ))}
            </div>
          )}
          {visibleChoreState === "error" && (
            <div className={designStyles.emptyCard}>
              {<p className={designStyles.eyebrow}>A momentary pause</p>}
              {<h3>Chores didn’t load.</h3>}
              <p role="alert" className="text-sm">
                {choreError && whatToDo(choreError)}
              </p>
              <Button
                className={designStyles.secondaryButton}
                onClick={() => void loadChores()}
                type="button"
                variant="outline"
              >
                Try again
              </Button>
            </div>
          )}
          {visibleChoreState === "loaded" && visibleChores.length === 0 && (
            <div className={designStyles.emptyCard}>
              {
                <>
                  <span aria-hidden="true" className={designStyles.emptyGlyph}>
                    <Plus size={24} />
                  </span>
                  <p className={designStyles.eyebrow}>A fresh start</p>
                  <h3>No shared chores yet.</h3>
                </>
              }
              <p className="mt-1 text-sm">Create your first chore and keep the household moving.</p>
              <Button
                className={designStyles.primaryButton}
                onClick={() => navigate("create-chore")}
                type="button"
              >
                Create chore
              </Button>
            </div>
          )}
          {visibleChoreState === "loaded" &&
            visibleChores.map((chore) => {
              const category = chore.categoryId
                ? managementOptions?.categories.find((item) => item.id === chore.categoryId)
                : undefined
              const categoryLabel = category?.name
              // Everyone who did it has left: it waits for someone to be chosen.
              const needsSomeone = chore.schedule?.needsSomeone === true
              // Who does it, in the chore form's words; a group lists everyone (F34, F35).
              const assignment =
                needsSomeone || !chore.schedule
                  ? null
                  : choreWhoSummary(chore.schedule, managementOptions?.activeMembers ?? [])
              const scheduleDescription = chore.schedule
                ? [
                    chore.schedule.recurrenceRule ||
                    (chore.schedule.kind ?? "CALENDAR") !== "CALENDAR"
                      ? describeChoreSchedule(chore.schedule)
                      : null,
                    // "When needed" already says "by 8:00 PM" when it has a deadline.
                    chore.schedule.kind === "AS_NEEDED" ? null : formatTime(chore.schedule.dueTime),
                  ]
                    .filter(Boolean)
                    .join(" · ")
                : ""
              const categoryScheduleParts = [categoryLabel, scheduleDescription].filter(
                (value): value is string => Boolean(value),
              )
              const choreDetails = [
                assignment,
                Number.isFinite(chore.difficulty) ? `Effort ${chore.difficulty}/5` : null,
                chore.estimatedMinutes ? `~${chore.estimatedMinutes} min` : null,
              ]
                .filter(Boolean)
                .join(" · ")
              return (
                <article
                  className={cn(
                    designStyles.choreCard,
                    openMenuId === chore.id && designStyles.choreCardMenuOpen,
                  )}
                  key={chore.id}
                >
                  <div className={"contents"}>
                    <span aria-hidden="true" className={designStyles.choreIcon}>
                      {/* No category: the General category's icon, the picker's default. */}
                      {categoryIcon(category ? category.iconKey : DEFAULT_CATEGORY_ICON)}
                    </span>
                    <div className={`min-w-0 flex-1 ${designStyles.choreInfo}`}>
                      <div
                        className={`flex flex-wrap items-center gap-x-2 gap-y-1 ${
                          designStyles.choreTitleLine
                        }`}
                      >
                        <h3 className="min-w-0 break-words leading-snug">{chore.title}</h3>
                        <span
                          className={`${designStyles.statusPill} ${
                            needsSomeone
                              ? designStyles.needsSomeonePill
                              : chore.active
                                ? designStyles.activePill
                                : designStyles.pausedPill
                          }`}
                        >
                          {needsSomeone ? "Needs someone" : chore.active ? "Active" : "Paused"}
                        </span>
                      </div>
                      {(categoryScheduleParts.length > 0 || false) && (
                        <p className={`mt-1.5 text-xs ${designStyles.metaLine}`}>
                          {
                            <>
                              {categoryScheduleParts[0]}
                              {categoryScheduleParts.length > 1 && (
                                <>
                                  {" "}
                                  <span>·</span> {categoryScheduleParts.slice(1).join(" · ")}
                                </>
                              )}
                            </>
                          }
                        </p>
                      )}
                      {choreDetails && (
                        <p className={`mt-1 text-xs leading-relaxed ${designStyles.metaLine}`}>
                          {choreDetails}
                        </p>
                      )}
                      {needsSomeone && (
                        <button
                          className={designStyles.chooseWhoButton}
                          onClick={() => editChore(chore.id, "who")}
                          type="button"
                        >
                          Choose who
                        </button>
                      )}
                    </div>
                    <button
                      aria-expanded={openMenuId === chore.id}
                      aria-label={`Actions for ${chore.title}`}
                      data-archive-trigger={chore.id}
                      className={designStyles.moreButton}
                      onClick={() => setOpenMenuId(openMenuId === chore.id ? null : chore.id)}
                      type="button"
                    >
                      <MoreHorizontal aria-hidden="true" className="h-5 w-5" />
                    </button>
                  </div>
                  {openMenuId === chore.id && (
                    <div
                      className={cn(
                        designStyles.actionMenu,
                        openMenuPlacement === "above" && designStyles.actionMenuAbove,
                      )}
                      ref={openMenuRef}
                    >
                      <button onClick={() => editChore(chore.id)} type="button">
                        Edit
                      </button>
                      <button
                        onClick={() => {
                          setOpenMenuId(null)
                          startChoreDraft({ title: "", copyOf: chore.id, returnTo: "admin" })
                        }}
                        type="button"
                      >
                        Duplicate chore
                      </button>
                      <button
                        onClick={() =>
                          void runLifecycleAction(chore, chore.active ? "pause" : "activate")
                        }
                        disabled={busyChoreId === `${household?.id}:${chore.id}`}
                        type="button"
                      >
                        {busyChoreId === `${household?.id}:${chore.id}`
                          ? chore.active
                            ? "Pausing…"
                            : "Activating…"
                          : chore.active
                            ? "Pause"
                            : "Activate"}
                      </button>
                      <button
                        onClick={() =>
                          openChoreHistory({ id: chore.id, title: chore.title }, "admin")
                        }
                        type="button"
                      >
                        History
                      </button>
                      <button
                        className={designStyles.menuDanger}
                        onClick={() => {
                          setArchiveChore(chore)
                          setOpenMenuId(null)
                        }}
                        type="button"
                      >
                        Archive
                      </button>
                    </div>
                  )}
                </article>
              )
            })}
        </div>
      </main>

      {archiveChore && (
        <div
          className={`fixed inset-0 z-50 flex items-center justify-center p-4 ${designStyles.dialogScrim}`}
        >
          <section
            aria-labelledby="archive-chore-title"
            aria-modal="true"
            className={`w-full max-w-sm rounded-2xl p-5 ${designStyles.compactDialog}`}
            role="dialog"
            ref={archiveDialogRef}
            tabIndex={-1}
          >
            <h2 className="text-lg" id="archive-chore-title">
              Archive chore?
            </h2>
            <p className="mt-2 text-sm">
              “{archiveChore.title}” will leave the active list. Its history will be preserved.
            </p>
            <div className="mt-5 flex gap-2">
              <Button
                className={`flex-1 rounded-xl ${designStyles.toneSecondary}`}
                onClick={() => setArchiveChore(null)}
                type="button"
                variant="outline"
              >
                Cancel
              </Button>
              <Button
                className={`flex-1 rounded-xl ${designStyles.toneDanger}`}
                onClick={() => void runLifecycleAction(archiveChore, "archive")}
                disabled={busyChoreId === `${household?.id}:${archiveChore.id}`}
                type="button"
              >
                {busyChoreId === `${household?.id}:${archiveChore.id}` ? "Archiving…" : "Archive"}
              </Button>
            </div>
          </section>
        </div>
      )}
    </div>
  )
}
