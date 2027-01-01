"use client"

import { useCallback, useEffect, useMemo, useRef, useState, type ReactNode } from "react"
import {
  Archive,
  BellRing,
  ChevronDown,
  ChevronRight,
  ChevronUp,
  CirclePlus,
  RefreshCw,
  SlidersHorizontal,
  Sparkles,
  Tag,
  UsersRound,
} from "lucide-react"
import { useUnsavedChangesWarning } from "@/lib/use-unsaved-changes-warning"
import { ApiError } from "@/lib/auth/api"
import { useChoreSync } from "@/lib/chore-sync/store"
import {
  categoryIcon,
  choreApi,
  type AssignmentDTO,
  type Chore,
  type ChoreManagementOptions,
} from "@/lib/household/chores"
import {
  describeSuggestion,
  matchSuggestions,
  POPULAR_SUGGESTIONS,
  type ChoreSuggestion,
} from "@/lib/household/chore-suggestions"
import {
  EFFORTS,
  MAX_MINUTES,
  MAX_TITLE_LENGTH,
  PRIORITIES,
  allowsGroups,
  applySuggestion,
  buildQuickRequest,
  MAX_NOTES,
  initialQuickValues,
  moreLabel,
  oftenLabel,
  peopleEachTime,
  summaryParts,
  valuesFromChore,
  whoLabel,
  withField,
  withOften,
  withTitle,
  copyValues,
  hasDeadline,
  turnChipLabel,
  type QuickContext,
  type QuickError,
  type QuickValues,
} from "@/lib/household/chore-quick-form"
import { deadlineWords, timeAgo } from "@/lib/household/household-jobs"
import {
  NO_DEADLINE_REMINDERS,
  reminderLevel,
  reminderLevelLabel,
} from "@/lib/household/reminder-levels"
import { useHouseholds } from "@/lib/household/household-context"
import { householdChoreResource, useDataSync } from "@/lib/data-sync/data-sync-context"
import { useClearOnReconnect } from "@/lib/connection"
import { useAttemptOnReturn } from "@/lib/use-retry-on-return"
import { CategoryDialog } from "../category-dialog"
import { useDialogFocus } from "../use-dialog-focus"
import { CategorySheet } from "../chore-form/category-sheet"
import { Stepper } from "../chore-form/form-sheet"
import { StepsEditor } from "../chore-form/steps-editor"
import { RemindersSheet } from "../chore-form/reminders-sheet"
import { HowOftenSheet } from "../chore-form/how-often-sheet"
import { WhoSheet } from "../chore-form/who-sheet"
import { SUGGESTION_ICONS } from "../chore-form/suggestion-icons"
import {
  HouseholdLiveDesignHeader,
  type PreviewTheme,
} from "../redesign/household-secondary-design-preview"
import designStyles from "../redesign/household-secondary-design-preview.module.css"
import styles from "../chore-form/chore-form.module.css"

type Sheet = "often" | "who" | "category" | "reminders"

function minutesDown(minutes: number | null) {
  if (minutes === null || minutes <= 5) return null
  return minutes <= 60 ? minutes - 5 : minutes - 15
}

function minutesUp(minutes: number | null) {
  if (minutes === null) return 5
  return Math.min(MAX_MINUTES, minutes < 60 ? minutes + 5 : minutes + 15)
}

/** A 409 from an edit based on an older version of the chore (someone else saved since). */
function isEditConflict(cause: unknown) {
  if (!(cause instanceof ApiError) || cause.status !== 409) return false
  const details = cause.details
  return (
    details !== null &&
    typeof details === "object" &&
    "error" in details &&
    (details as { error: unknown }).error === "CHORE_EDIT_CONFLICT"
  )
}

/** The open occurrence the edit hero describes: whose turn, when it's due, when it was last done. */
function openOccurrence(
  dashboard: Awaited<ReturnType<typeof choreApi.dashboard>>,
  choreId: string,
) {
  const all = [
    ...(dashboard.householdJobs ?? []),
    ...(dashboard.overdue ?? []),
    ...(dashboard.today ?? []),
    ...(dashboard.thisWeek ?? []),
  ].filter((assignment) => assignment.choreId === choreId && assignment.status === "PENDING")
  const when = (assignment: AssignmentDTO) => assignment.dueAt ?? assignment.scheduledFor
  return all.sort((left, right) => when(left).localeCompare(when(right)))[0] ?? null
}

export function ChoreFormScreen({ theme = "light" }: { theme?: PreviewTheme }) {
  const {
    state,
    screen,
    navigate,
    finishForm,
    editingChoreId,
    editChoreStep,
    choreDraft,
    clearChoreDraft,
  } = useChoreSync()
  const { activeHousehold: household } = useHouseholds()
  const isEditing = screen === "edit-chore"
  /**
   * Edit chore without a chore (Back reached an entry whose chore was another user's): never a
   * blank form, which would create a chore in place of the edit.
   */
  const missingChore = isEditing && !editingChoreId
  const viewerId = state.currentUser.id
  const householdId = household?.id
  const timezone = household?.timezone ?? "UTC"
  const canManageCategories =
    household?.currentUserRole === "OWNER" || household?.currentUserRole === "ADMIN"

  const [options, setOptions] = useState<ChoreManagementOptions | null>(null)
  const [chore, setChore] = useState<Chore | null>(null)
  const [occurrence, setOccurrence] = useState<AssignmentDTO | null>(null)
  const [values, setValues] = useState<QuickValues | null>(null)
  const [savedValues, setSavedValues] = useState("")
  const [removedMembers, setRemovedMembers] = useState(0)
  /** A note under Who: too few people left on load, or a kind change that left one person. */
  const [whoNote, setWhoNote] = useState<string | null>(null)
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState<string | null>(null)
  const attempt = useAttemptOnReturn(loadError !== null)
  const [fieldError, setFieldError] = useState<QuickError | null>(null)
  const [saveError, setSaveError] = useState<string | null>(null)
  useClearOnReconnect(saveError, () => setSaveError(null))
  /** Someone else saved the chore after this form loaded: the edit is kept until Reload. */
  const [conflict, setConflict] = useState(false)
  /** Bumped by Reload to load the chore again. */
  const [reloads, setReloads] = useState(0)
  /** Reload after a conflict failed: the edit stays, with Retry. */
  const [reloadFailed, setReloadFailed] = useState(false)
  /**
   * The household and chore a conflict Reload (or Retry) was asked for, until that load ends. Only
   * that load keeps the form open on failure; any other load (another chore or household) shows
   * the usual error.
   */
  const conflictReloadTarget = useRef<string | null>(null)
  const loadTarget = `${householdId ?? ""}:${isEditing ? (editingChoreId ?? "") : ""}`
  const [saving, setSaving] = useState(false)
  const savingRef = useRef(false)
  const [sheet, setSheet] = useState<Sheet | null>(null)
  const [moreOpen, setMoreOpen] = useState(false)
  const [suggesting, setSuggesting] = useState(false)
  const [categoryDialogOpen, setCategoryDialogOpen] = useState(false)
  const [confirmDiscard, setConfirmDiscard] = useState(false)
  const [confirmArchive, setConfirmArchive] = useState(false)
  const [archiving, setArchiving] = useState(false)
  const [archiveError, setArchiveError] = useState<string | null>(null)
  useClearOnReconnect(archiveError, () => setArchiveError(null))
  const nameRef = useRef<HTMLInputElement | null>(null)
  const suggestionsRef = useRef<HTMLUListElement | null>(null)
  // A pointer went down on a suggestion: the next blur is the tap, not leaving the field.
  const pickingRef = useRef(false)
  const discardDialogRef = useRef<HTMLElement | null>(null)
  const archiveDialogRef = useRef<HTMLElement | null>(null)
  const { invalidate: invalidateChores } = useDataSync(
    householdId ? householdChoreResource(householdId) : "household:none:chores-and-assignments",
  )

  const members = useMemo(() => options?.activeMembers ?? [], [options])
  const categories = useMemo(() => options?.categories ?? [], [options])
  const defaultReminderMode = options?.defaultReminderMode
  const context: QuickContext = useMemo(
    () => ({ viewerId, members, timezone, defaultReminderMode }),
    [defaultReminderMode, members, timezone, viewerId],
  )
  const dirty = values !== null && savedValues !== "" && JSON.stringify(values) !== savedValues

  useDialogFocus(
    discardDialogRef,
    confirmDiscard,
    () => setConfirmDiscard(false),
    () => document.querySelector<HTMLElement>("[data-chore-form-cancel]"),
  )
  useDialogFocus(
    archiveDialogRef,
    confirmArchive,
    () => {
      if (!archiving) setConfirmArchive(false)
    },
    () => document.querySelector<HTMLElement>("[data-chore-form-archive]"),
  )

  useEffect(() => {
    if (missingChore) {
      setLoadError(null)
      setLoading(false)
      return
    }
    if (!householdId) {
      setLoadError("Your household could not be found. Return to Household and try again.")
      setLoading(false)
      return
    }
    let cancelled = false
    // Reload after a conflict: a failure keeps the form (and its edit) open with Retry.
    // Cleared when this load settles, not here, so a run that is cancelled and run again (Strict
    // Mode) still counts as the Reload.
    const reloading = conflictReloadTarget.current === loadTarget
    setLoading(true)
    setLoadError(null)
    const draft = isEditing ? null : choreDraft
    const load = async () => {
      try {
        const editing = isEditing && editingChoreId
        const copyOf = draft?.copyOf ?? null
        const [nextOptions, loaded, dashboard, original] = await Promise.all([
          choreApi.options(householdId),
          editing ? choreApi.get(householdId, editingChoreId) : Promise.resolve(null),
          // Only for the edit hero's turn, due and "last done" details; never blocks the form.
          editing ? choreApi.dashboard(householdId).catch(() => null) : Promise.resolve(null),
          copyOf ? choreApi.get(householdId, copyOf) : Promise.resolve(null),
        ])
        if (cancelled) return
        const loadContext = {
          viewerId,
          members: nextOptions.activeMembers,
          timezone,
          defaultReminderMode: nextOptions.defaultReminderMode,
        }
        let nextValues: QuickValues
        if (loaded) {
          const result = valuesFromChore(loaded, loadContext)
          nextValues = result.values
          setRemovedMembers(result.removedMembers)
          setWhoNote(
            result.shortfall
              ? `Needs ${result.shortfall.needed} people, only ${result.shortfall.left} left.`
              : null,
          )
          setChore(loaded)
          setOccurrence(dashboard ? openOccurrence(dashboard, loaded.id) : null)
        } else if (original) {
          // Duplicate: the same setup as a new chore; nothing is saved until Create.
          const result = copyValues(original, loadContext)
          nextValues = result.values
          setRemovedMembers(result.removedMembers)
          setWhoNote(null)
        } else {
          nextValues = initialQuickValues(loadContext)
          if (draft) {
            // Started from the Board (its title, and for an event a one-time date and time) or
            // a calendar day's "+" (Just once on that day, at the usual time).
            if (draft.title) {
              nextValues = withTitle(nextValues, draft.title, nextOptions.categories)
            }
            if (draft.once) {
              nextValues = withOften(nextValues, "ONCE", {
                startsOn: draft.once.date,
                dueTime: draft.once.time ?? nextValues.dueTime,
              })
            }
          }
        }
        setOptions(nextOptions)
        setValues(nextValues)
        setSavedValues(JSON.stringify(nextValues))
        conflictReloadTarget.current = null
        setConflict(false)
        setReloadFailed(false)
        setSaveError(null)
        // "Choose who" on a chore that needs someone opens straight on Who.
        if (loaded && editChoreStep === "who") setSheet("who")
      } catch (cause) {
        if (cancelled) return
        conflictReloadTarget.current = null
        if (reloading) {
          setReloadFailed(true)
        } else {
          setConflict(false)
          setReloadFailed(false)
          setLoadError(
            cause instanceof ApiError
              ? cause.message
              : "Unable to load chore options. Please try again.",
          )
        }
      } finally {
        if (!cancelled) setLoading(false)
      }
    }
    void load()
    return () => {
      cancelled = true
    }
    // The draft and the opening step are read once, when the form opens, so they aren't
    // dependencies; Reload (reloads) loads the chore again.
  }, [
    attempt,
    editingChoreId,
    householdId,
    isEditing,
    loadTarget,
    missingChore,
    reloads,
    timezone,
    viewerId,
  ])

  // "What needs doing?" gets focus when a new chore's form appears.
  const ready = values !== null
  useEffect(() => {
    if (ready && !isEditing) nameRef.current?.focus()
  }, [isEditing, ready])

  /** Back to where the form was opened from: the Board for a draft, the chore list otherwise. */
  const exit = useCallback(
    (saved = false) => {
      const returnTo = !isEditing ? choreDraft?.returnTo : undefined
      clearChoreDraft()
      if (saved) finishForm(returnTo ?? "admin", returnTo ? {} : { adminTab: "chores" })
      else if (returnTo) navigate(returnTo)
      else navigate("admin", "chores")
    },
    [choreDraft, clearChoreDraft, finishForm, isEditing, navigate],
  )

  useUnsavedChangesWarning(dirty)
  const leave = useCallback(() => {
    if (dirty) {
      setConfirmDiscard(true)
      return
    }
    exit()
  }, [dirty, exit])

  const update = (next: QuickValues) => {
    setValues(next)
    setFieldError(null)
    setSaveError(null)
  }

  const save = async () => {
    if (missingChore || !householdId || !values || savingRef.current) return
    const result = buildQuickRequest(values, { ...context, savedNotes: chore?.description })
    if ("error" in result) {
      setFieldError(result.error)
      if (result.error.field === "more") setMoreOpen(true)
      if (result.error.field === "title") nameRef.current?.focus()
      return
    }
    // A second tap while the first request is in flight does nothing.
    savingRef.current = true
    setSaving(true)
    setSaveError(null)
    try {
      if (isEditing && editingChoreId) {
        await choreApi.update(householdId, editingChoreId, {
          ...result.request,
          version: chore?.version ?? 0,
        })
      } else {
        await choreApi.create(householdId, result.request)
      }
      invalidateChores()
      exit(true)
    } catch (cause) {
      if (isEditConflict(cause)) {
        // Nothing was overwritten: the form stays open with this edit until Reload.
        setConflict(true)
        return
      }
      setSaveError(
        cause instanceof ApiError ? cause.message : "Unable to save this chore. Please try again.",
      )
    } finally {
      savingRef.current = false
      setSaving(false)
    }
  }

  const archive = async () => {
    if (missingChore || !householdId || !chore || archiving) return
    setArchiving(true)
    setArchiveError(null)
    try {
      await choreApi.archive(householdId, chore.id)
      invalidateChores()
      finishForm("admin", { adminTab: "chores" })
    } catch (cause) {
      setArchiveError(
        cause instanceof ApiError
          ? cause.message
          : "Unable to archive this chore. Please try again.",
      )
      setArchiving(false)
    }
  }

  const rowFocus = (row: Sheet) => () =>
    document.querySelector<HTMLElement>(`[data-chore-form-row="${row}"]`)

  // ------------------------------------------------------------------ hero
  const savedCategory = categories.find((category) => category.id === chore?.categoryId)
  // "Your turn", "Ben's turn", or "You and Ben · together" for people who do it together (F37).
  const turnLabel = occurrence
    ? turnChipLabel(occurrence.assignees, occurrence.turn ?? null, viewerId)
    : null
  const heroChips: ReactNode[] = []
  if (turnLabel) {
    heroChips.push(
      <span className={`${styles.heroChip} ${styles.heroChipAccent}`} key="turn">
        {turnLabel}
      </span>,
    )
  }
  if (occurrence?.dueAt) {
    heroChips.push(
      <span className={styles.heroChip} key="due">
        Due{" "}
        {deadlineWords(
          occurrence.dueAt,
          timezone,
          Date.now(),
          occurrence.kind,
          occurrence.dueTimeFromFlag,
        )}
      </span>,
    )
  }
  const lastDone = occurrence?.lastDone
  const heroDetails =
    isEditing && (heroChips.length > 0 || lastDone) ? (
      <>
        {heroChips.length > 0 && <div className={styles.heroChips}>{heroChips}</div>}
        {lastDone && (
          <p>
            Last done {timeAgo(lastDone.at)} by{" "}
            {lastDone.byUserId === viewerId ? "you" : lastDone.byDisplayName}
          </p>
        )}
      </>
    ) : undefined

  const header = (
    <HouseholdLiveDesignHeader
      eyebrow={isEditing ? "Household · Edit chore" : "Household · New chore"}
      heroDescription={
        isEditing
          ? heroDetails
            ? undefined
            : "Update the details together. Changes will apply to future turns."
          : "Choose the details now. You can adjust them as your home changes."
      }
      heroDetails={heroDetails}
      heroEyebrow={
        isEditing && chore
          ? (savedCategory?.name ?? "Chore")
          : isEditing
            ? "Keep the rhythm in sync"
            : "A small thing, shared"
      }
      heroIconNode={
        isEditing && savedCategory ? (
          <span className={styles.heroEmoji}>{categoryIcon(savedCategory.iconKey)}</span>
        ) : undefined
      }
      heroTitle={
        isEditing
          ? (chore?.title ?? "Shape the routine to fit your home.")
          : "Build a routine that feels fair."
      }
      household={household?.name ?? "Your household"}
      onBack={leave}
      title={isEditing ? "Edit a chore" : "Create a chore"}
    />
  )

  const rootClass = `flex min-h-screen flex-col ${designStyles.liveRoot} ${designStyles.choreForm} ${designStyles[theme]} ${styles.page}`

  if (missingChore || loading || loadError || !options || !values) {
    return (
      <div className={rootClass} data-theme={theme}>
        {header}
        {!missingChore && loading ? (
          <div aria-label="Loading chore form" className={designStyles.liveContent} role="status">
            {[0, 1, 2].map((item) => (
              <div className={`${styles.card} h-36 animate-pulse`} key={item} />
            ))}
          </div>
        ) : (
          <div className={designStyles.liveContent}>
            <p className={`${styles.card} ${styles.inputError}`} role="alert">
              {missingChore
                ? "This chore is no longer available. Go back to your chores."
                : loadError}
            </p>
            <button
              className={styles.secondaryButton}
              onClick={() => navigate("admin", "chores")}
              type="button"
            >
              Back to chores
            </button>
          </div>
        )}
      </div>
    )
  }

  // ------------------------------------------------------------------ name card
  const title = values.title
  const named = title.trim() !== ""
  const matches = !isEditing && suggesting && named ? matchSuggestions(title) : []
  const showSuggestions = matches.length > 0
  // When the press ends anywhere but on the suggestion (dragged off, released elsewhere or
  // cancelled), no click follows to clear the flag, so clear it here; otherwise the next real blur
  // would be ignored and the list would stay open. A release on the suggestion leaves it to the
  // click, so a blur that iOS sends after pointerup is still ignored.
  const endPickOnGestureEnd = (button: HTMLElement) => {
    const end = (event: PointerEvent) => {
      document.removeEventListener("pointerup", end)
      document.removeEventListener("pointercancel", end)
      const at =
        event.type === "pointerup" && typeof document.elementFromPoint === "function"
          ? document.elementFromPoint(event.clientX, event.clientY)
          : event.target
      if (event.type === "pointercancel" || !(at instanceof Node) || !button.contains(at)) {
        pickingRef.current = false
      }
    }
    document.addEventListener("pointerup", end)
    document.addEventListener("pointercancel", end)
  }
  const pick = (suggestion: ChoreSuggestion) => {
    pickingRef.current = false
    update(applySuggestion(values, suggestion, categories, context))
    setSuggesting(false)
    nameRef.current?.focus()
  }
  const titleError = fieldError?.field === "title" ? fieldError.message : null

  const nameCard = (
    <section aria-label="What needs doing" className={styles.card}>
      <label className={styles.fieldLabel} htmlFor="chore-name">
        What needs doing?
      </label>
      <input
        aria-describedby={titleError ? "chore-name-error" : undefined}
        aria-invalid={titleError ? true : undefined}
        autoComplete="off"
        className={styles.nameInput}
        id="chore-name"
        maxLength={MAX_TITLE_LENGTH}
        onBlur={(event) => {
          if (pickingRef.current) {
            pickingRef.current = false
            return
          }
          const next = event.relatedTarget
          if (!(next instanceof Node) || !suggestionsRef.current?.contains(next)) {
            setSuggesting(false)
          }
        }}
        onChange={(event) => {
          update(withTitle(values, event.target.value, categories))
          setSuggesting(true)
        }}
        onKeyDown={(event) => {
          if (event.key === "Enter" || event.key === "Escape") {
            if (showSuggestions) event.preventDefault()
            setSuggesting(false)
          }
        }}
        placeholder="e.g. Take out garbage"
        ref={nameRef}
        value={title}
      />
      {title.length >= MAX_TITLE_LENGTH - 20 && (
        <p className={styles.counter}>
          {title.length}/{MAX_TITLE_LENGTH}
        </p>
      )}
      {titleError && (
        <p className={styles.inputError} id="chore-name-error" role="alert">
          {titleError}
        </p>
      )}
      {!isEditing && !named && (
        <>
          <p className={styles.sectionLabel} id="chore-popular">
            Popular
          </p>
          <ul aria-labelledby="chore-popular" className={styles.chips}>
            {POPULAR_SUGGESTIONS.map((suggestion) => (
              <li key={suggestion.title}>
                <button className={styles.chip} onClick={() => pick(suggestion)} type="button">
                  <span aria-hidden="true">{SUGGESTION_ICONS[suggestion.icon](15)}</span>
                  {suggestion.title}
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
      {showSuggestions && (
        <>
          <p className={styles.sectionLabel} id="chore-suggestions">
            Suggestions
          </p>
          <ul
            aria-labelledby="chore-suggestions"
            className={styles.suggestions}
            ref={suggestionsRef}
          >
            {matches.map(({ suggestion, before, match, after }) => (
              <li key={suggestion.title}>
                <button
                  aria-label={`Use ${suggestion.title}: ${describeSuggestion(suggestion)}`}
                  className={styles.suggestion}
                  onClick={() => pick(suggestion)}
                  // iOS Safari doesn't focus a tapped button, so the input's blur sees no
                  // relatedTarget and hides the list before the click lands. Keeping focus in the
                  // input means no blur (and a blur that still comes is ignored once); keyboard
                  // and screen readers still use onClick.
                  onPointerDown={(event) => {
                    event.preventDefault()
                    pickingRef.current = true
                    endPickOnGestureEnd(event.currentTarget)
                  }}
                  type="button"
                >
                  <span aria-hidden="true" className={styles.tile}>
                    {SUGGESTION_ICONS[suggestion.icon](17)}
                  </span>
                  <span>
                    <span className={styles.suggestionTitle}>
                      {before}
                      <strong>{match}</strong>
                      {after}
                    </span>
                    <span className={styles.suggestionHint}>{describeSuggestion(suggestion)}</span>
                  </span>
                  <CirclePlus aria-hidden="true" size={20} />
                </button>
              </li>
            ))}
          </ul>
        </>
      )}
      {named && !showSuggestions && (
        <p aria-live="polite" className={styles.summary} data-testid="chore-summary">
          <Sparkles aria-hidden="true" size={15} />
          <span>
            {summaryParts(values, members, viewerId).map((part, index) =>
              part.strong ? <strong key={index}>{part.text}</strong> : part.text,
            )}
          </span>
        </p>
      )}
    </section>
  )

  // ------------------------------------------------------------------ settings rows
  const category = categories.find((candidate) => candidate.id === values.categoryId)
  const guessing = values.categorySource === "guess"
  const row = ({
    id,
    icon,
    label,
    hint,
    value,
    onClick,
    expanded,
    accent,
  }: {
    id: Sheet | "more"
    icon: ReactNode
    label: string
    hint?: string
    value: string
    onClick: () => void
    expanded?: boolean
    accent?: boolean
  }) => (
    <button
      aria-expanded={expanded}
      aria-haspopup={expanded === undefined ? "dialog" : undefined}
      className={styles.row}
      data-chore-form-row={id}
      onClick={onClick}
      type="button"
    >
      <span aria-hidden="true" className={styles.tile}>
        {icon}
      </span>
      <span className={`${styles.rowLabel} ${accent ? styles.rowLabelAccent : ""}`}>
        {label}
        {hint && <small>{hint}</small>}
      </span>
      <span className={styles.rowValue}>{value}</span>
      {expanded === undefined ? (
        <ChevronRight aria-hidden="true" size={18} />
      ) : expanded ? (
        <ChevronUp aria-hidden="true" size={18} />
      ) : (
        <ChevronDown aria-hidden="true" size={18} />
      )}
    </button>
  )
  const rowError = (field: QuickError["field"]) =>
    fieldError?.field === field ? (
      <p className={styles.error} role="alert">
        {fieldError.message}
      </p>
    ) : null

  const settingsCard = (
    <section aria-label="Chore settings" className={`${styles.card} ${styles.rows}`}>
      <div className={styles.rowWrap}>
        {row({
          id: "often",
          icon: <RefreshCw size={18} />,
          label: "How often",
          value: oftenLabel(values),
          onClick: () => setSheet("often"),
        })}
        {rowError("often")}
      </div>
      <div className={styles.rowWrap}>
        {row({
          id: "who",
          icon: <UsersRound size={18} />,
          label: "Who",
          value: whoLabel(values, members, viewerId),
          onClick: () => setSheet("who"),
        })}
        {rowError("who")}
        {whoNote && !fieldError && <p className={styles.note}>{whoNote}</p>}
        {removedMembers > 0 && !whoNote && !fieldError && (
          <p className={styles.note}>
            {removedMembers === 1
              ? "Someone who left the household was taken off this chore."
              : `${removedMembers} people who left the household were taken off this chore.`}
          </p>
        )}
      </div>
      <div className={styles.rowWrap}>
        {row({
          id: "category",
          icon: category ? categoryIcon(category.iconKey) : <Tag size={18} />,
          label: "Category",
          hint: category && guessing ? "From the name" : undefined,
          value: category ? category.name : guessing ? "From the name" : "None",
          onClick: () => setSheet("category"),
        })}
      </div>
      <div className={styles.rowWrap}>
        {row({
          id: "more",
          icon: <SlidersHorizontal size={18} />,
          label: "More options",
          value: moreLabel(values, isEditing),
          onClick: () => setMoreOpen((open) => !open),
          expanded: moreOpen,
          accent: true,
        })}
      </div>
    </section>
  )

  const effort = EFFORTS[values.difficulty - 1] ?? "Moderate"
  const moreCard = moreOpen && (
    <section aria-label="More options" className={`${styles.card} ${styles.more}`} id="chore-more">
      <div>
        <p className={styles.controlHeader} id="chore-priority">
          Priority
        </p>
        <div aria-labelledby="chore-priority" className={styles.segmented} role="group">
          {PRIORITIES.map((priority) => (
            <button
              aria-pressed={values.priority === priority.value}
              className={styles.segment}
              key={priority.value}
              onClick={() => update(withField(values, "priority", { priority: priority.value }))}
              type="button"
            >
              {priority.label}
            </button>
          ))}
        </div>
      </div>
      <div>
        <p className={styles.controlHeader} id="chore-effort">
          Effort <strong>{effort}</strong>
        </p>
        <div aria-labelledby="chore-effort" className={styles.effort} role="group">
          {EFFORTS.map((label, index) => (
            <button
              aria-label={`Effort ${index + 1}: ${label}`}
              aria-pressed={values.difficulty === index + 1}
              className={styles.effortStep}
              data-filled={index < values.difficulty}
              key={label}
              onClick={() => update(withField(values, "difficulty", { difficulty: index + 1 }))}
              type="button"
            >
              <span aria-hidden="true" />
            </button>
          ))}
        </div>
      </div>
      <div>
        <p className={styles.controlHeader}>Takes about</p>
        <Stepper
          canDecrease={values.estimatedMinutes !== null}
          canIncrease={values.estimatedMinutes === null || values.estimatedMinutes < MAX_MINUTES}
          display={values.estimatedMinutes === null ? "Not set" : String(values.estimatedMinutes)}
          label="Takes about"
          onDecrease={() =>
            update(
              withField(values, "minutes", {
                estimatedMinutes: minutesDown(values.estimatedMinutes),
              }),
            )
          }
          onIncrease={() =>
            update(
              withField(values, "minutes", {
                estimatedMinutes: minutesUp(values.estimatedMinutes),
              }),
            )
          }
          unit={values.estimatedMinutes === null ? undefined : "min"}
          value={values.estimatedMinutes}
        />
      </div>
      <label>
        <span className={styles.controlHeader}>Notes</span>
        <textarea
          className={styles.notes}
          onChange={(event) => update({ ...values, description: event.target.value })}
          placeholder="Anything helpful, like where the bags are"
          value={values.description}
        />
        {values.description.length >= MAX_NOTES - 100 && (
          <span className={styles.counter}>
            {values.description.length}/{MAX_NOTES}
          </span>
        )}
      </label>
      {/* "Ask for a quick check" is hidden (it has no workflow); requiresVerification is kept as it
          is saved, untouched. */}
      <div>
        {row({
          id: "reminders",
          icon: <BellRing size={18} />,
          label: "Reminders",
          hint: hasDeadline(values) ? undefined : "No deadline, so none are sent",
          value: reminderLevelLabel(values.reminderMode),
          onClick: () => setSheet("reminders"),
        })}
      </div>
      <StepsEditor onChange={update} values={values} />
      {rowError("more")}
    </section>
  )

  const createDisabled = !named || saving
  return (
    <div className={rootClass} data-theme={theme}>
      {header}
      <main
        className={`${designStyles.liveContent} ${styles.main} ${isEditing ? styles.mainEditing : ""}`}
      >
        {nameCard}
        {settingsCard}
        {moreCard}
        {isEditing && chore && (
          <button
            className={styles.archive}
            data-chore-form-archive
            onClick={() => {
              setArchiveError(null)
              setConfirmArchive(true)
            }}
            type="button"
          >
            <Archive aria-hidden="true" size={16} />
            Archive chore
          </button>
        )}
      </main>

      <div className={styles.footer}>
        <div className={styles.footerInner}>
          {conflict && (
            <div className={styles.footerConflict} role="alert">
              <p className={styles.footerError}>
                {reloadFailed
                  ? "Their changes couldn't be loaded. Check your connection and try again."
                  : "Someone else changed this chore. Reload to see their changes."}
              </p>
              <button
                className={styles.footerConflictAction}
                onClick={() => {
                  conflictReloadTarget.current = loadTarget
                  setReloads((count) => count + 1)
                }}
                type="button"
              >
                <RefreshCw aria-hidden="true" size={14} />
                {reloadFailed ? "Retry" : "Reload"}
              </button>
            </div>
          )}
          {saveError && (
            <p className={styles.footerError} role="alert">
              {saveError}
            </p>
          )}
          {isEditing && (
            <p className={styles.footerNote}>
              Changes apply to upcoming chores. Completed ones stay as they are.
            </p>
          )}
          <div className={styles.footerButtons}>
            <button
              className={styles.secondaryButton}
              data-chore-form-cancel
              onClick={leave}
              type="button"
            >
              Cancel
            </button>
            <button
              aria-disabled={createDisabled}
              className={styles.primaryButton}
              disabled={createDisabled}
              onClick={() => void save()}
              type="button"
            >
              {saving ? "Saving…" : isEditing ? "Save changes" : "Create chore"}
            </button>
          </div>
        </div>
      </div>

      {sheet === "reminders" && (
        <RemindersSheet
          level={reminderLevel(values.reminderMode)}
          note={hasDeadline(values) ? null : NO_DEADLINE_REMINDERS}
          onChange={(level) => update({ ...values, reminderMode: level })}
          onClose={() => setSheet(null)}
          returnFocusTo={rowFocus("reminders")}
          theme={theme}
        />
      )}
      {sheet === "often" && (
        <HowOftenSheet
          editing={isEditing}
          onChange={(next) => {
            if (
              !allowsGroups(next.often) &&
              peopleEachTime(values, members) > 1 &&
              peopleEachTime(next, members) === 1
            ) {
              setWhoNote(
                "This kind of chore is done by one person at a time, so Who changed to match.",
              )
            }
            update(next)
          }}
          onClose={() => setSheet(null)}
          returnFocusTo={rowFocus("often")}
          theme={theme}
          values={values}
        />
      )}
      {sheet === "who" && (
        <WhoSheet
          members={members}
          onChange={(next) => {
            setWhoNote(null)
            update(next)
          }}
          onClose={() => setSheet(null)}
          removedMembers={removedMembers}
          returnFocusTo={rowFocus("who")}
          theme={theme}
          values={values}
          viewerId={viewerId}
        />
      )}
      {sheet === "category" && (
        <CategorySheet
          canCreate={canManageCategories}
          categories={categories}
          onClose={() => setSheet(null)}
          onCreate={() => {
            setSheet(null)
            setCategoryDialogOpen(true)
          }}
          onSelect={(categoryId) => {
            update(withField(values, "category", { categoryId, categorySource: "set" }))
            setSheet(null)
          }}
          returnFocusTo={rowFocus("category")}
          selectedId={values.categoryId}
          theme={theme}
        />
      )}

      {categoryDialogOpen && householdId && (
        <CategoryDialog
          getFallbackFocus={rowFocus("category")}
          householdId={householdId}
          onCancel={() => setCategoryDialogOpen(false)}
          onSaved={(created) => {
            setOptions((current) =>
              current ? { ...current, categories: [...current.categories, created] } : current,
            )
            update(withField(values, "category", { categoryId: created.id, categorySource: "set" }))
            setCategoryDialogOpen(false)
            // Home, My Chores and the admin list read categories; let them refresh.
            invalidateChores()
          }}
        />
      )}

      {confirmDiscard && (
        <div className={styles.dialogBackdrop} role="presentation">
          <section
            aria-labelledby="discard-changes-title"
            aria-modal="true"
            className={styles.dialog}
            ref={discardDialogRef}
            role="dialog"
            tabIndex={-1}
          >
            <h2 id="discard-changes-title">Discard changes?</h2>
            <p>Your unsaved changes will be lost.</p>
            <div className={styles.dialogButtons}>
              <button
                className={styles.secondaryButton}
                onClick={() => setConfirmDiscard(false)}
                type="button"
              >
                Keep editing
              </button>
              <button className={styles.primaryButton} onClick={() => exit()} type="button">
                Discard
              </button>
            </div>
          </section>
        </div>
      )}

      {confirmArchive && chore && (
        <div className={styles.dialogBackdrop} role="presentation">
          <section
            aria-labelledby="archive-chore-title"
            aria-modal="true"
            className={styles.dialog}
            ref={archiveDialogRef}
            role="dialog"
            tabIndex={-1}
          >
            <h2 id="archive-chore-title">Archive chore?</h2>
            <p>“{chore.title}” will leave the active list. Its history will be preserved.</p>
            {archiveError && (
              <p className={styles.dialogError} role="alert">
                {archiveError}
              </p>
            )}
            <div className={styles.dialogButtons}>
              <button
                className={styles.secondaryButton}
                disabled={archiving}
                onClick={() => setConfirmArchive(false)}
                type="button"
              >
                Cancel
              </button>
              <button
                className={styles.dangerButton}
                disabled={archiving}
                onClick={() => void archive()}
                type="button"
              >
                {archiving ? "Archiving…" : "Archive"}
              </button>
            </div>
          </section>
        </div>
      )}
    </div>
  )
}
