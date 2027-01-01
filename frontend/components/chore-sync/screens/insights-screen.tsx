"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { ApiError } from "@/lib/auth/api"
import { formatDateTime } from "@/lib/datetime"
import { useChoreSync } from "@/lib/chore-sync/store"
import {
  insightsApi,
  type HelpVotes,
  type CspSummary,
  type InsightsFunnel,
  type InsightsMethod,
  type InsightsPath,
  type InsightsStep,
  type InsightsWindow,
} from "@/lib/insights/api"
import { helpAnswer } from "@/lib/help/answers"
import type { Theme } from "@/components/theme/theme-provider"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { ProfileDestinationHeader, ProfileDestinationView } from "./profile-screen-view"
import styles from "./insights-screen.module.css"

const WINDOWS: { value: InsightsWindow; label: string }[] = [
  { value: 7, label: "7 days" },
  { value: 30, label: "30 days" },
  { value: 90, label: "90 days" },
]
const METHODS: { value: InsightsMethod; label: string }[] = [
  { value: "ALL", label: "All" },
  { value: "EMAIL", label: "Email" },
  { value: "GOOGLE", label: "Google" },
]
const PATHS: { value: InsightsPath; label: string }[] = [
  { value: "ALL", label: "All" },
  { value: "CREATED", label: "Created" },
  { value: "JOINED", label: "Joined" },
]

const STEP_LABELS: Record<string, string> = {
  visit: "Visited",
  auth_start: "Started sign-up",
  account_created: "Account created",
  email_verified: "Email verified",
  first_household: "In a household",
  first_chore_setup: "First chore set up",
  first_completion: "First chore done",
  has_housemate: "Has a housemate",
  returned_week: "Came back after a week",
}

/** "~2 days", "~3 hours", "~5 min", "under a minute". */
export function formatMedian(seconds: number | null): string | null {
  if (seconds === null) return null
  if (seconds < 60) return "under a minute"
  if (seconds < 3600) return `~${Math.round(seconds / 60)} min`
  if (seconds < 86400) {
    const hours = Math.round(seconds / 3600)
    return `~${hours} ${hours === 1 ? "hour" : "hours"}`
  }
  const days = Math.round(seconds / 86400)
  return `~${days} ${days === 1 ? "day" : "days"}`
}

/** "−25% from previous"; null when there's nothing to compare with. */
export function formatChange(share: number | null): string | null {
  if (share === null) return null
  const change = Math.round((share - 1) * 100)
  if (change === 0) return "No drop from previous"
  return change < 0 ? `−${-change}% from previous` : `+${change}% from previous`
}

function percent(share: number | null) {
  return share === null ? "—" : `${Math.round(share * 100)}%`
}

function Segmented<T extends string | number>({
  label,
  options,
  value,
  onChange,
}: {
  label: string
  options: { value: T; label: string }[]
  value: T
  onChange: (value: T) => void
}) {
  return (
    <div className={styles.control}>
      <p className={styles.controlLabel}>{label}</p>
      <div
        aria-label={label}
        className={styles.segmented}
        role="group"
        style={{ ["--segments" as string]: options.length }}
      >
        {options.map((option) => (
          <button
            aria-pressed={option.value === value}
            className={styles.segment}
            key={String(option.value)}
            onClick={() => onChange(option.value)}
            type="button"
          >
            {option.label}
          </button>
        ))}
      </div>
    </div>
  )
}

function StepRow({ step, quiet = false }: { step: InsightsStep; quiet?: boolean }) {
  const label = STEP_LABELS[step.key] ?? step.key
  const change = formatChange(step.pctOfPrevious)
  const median = formatMedian(step.medianSecondsFromPrevious)
  // Bars are the share of accounts created (step 3); the before-sign-up steps use browsers.
  const share = quiet ? step.pctOfVisited : step.pctOfAccount
  const width = share === null ? 0 : Math.max(0, Math.min(1, share)) * 100
  return (
    <li className={quiet ? `${styles.step} ${styles.quiet}` : styles.step}>
      <div className={styles.stepTop}>
        <span className={styles.stepLabel}>{label}</span>
        <span className={styles.stepCount}>{step.count}</span>
      </div>
      <div aria-hidden="true" className={styles.bar}>
        <span className={styles.barFill} style={{ width: `${width}%` }} />
      </div>
      <p className={styles.stepMeta}>
        {[
          change,
          median && `${median} from previous step`,
          !quiet && step.key !== "account_created" && `${percent(step.pctOfAccount)} of sign-ups`,
        ]
          .filter(Boolean)
          .join(" · ") || " "}
      </p>
    </li>
  )
}

/** Browser-reported CSP violations: what enforcing the policy would block today. */
export function SecurityCard({ csp }: { csp: CspSummary }) {
  const since = formatDateTime(csp.since)
  return (
    <section aria-labelledby="insights-security" className={styles.card}>
      <h2 className={styles.sectionTitle} id="insights-security">
        Security
      </h2>
      <p className={styles.sectionNote}>
        {csp.reportOnly
          ? "The Content-Security-Policy runs in report-only mode: nothing is blocked yet. "
          : ""}
        Violations browsers reported since {since}.
      </p>
      {csp.violations.length === 0 ? (
        <p className={styles.sectionNote}>No violations reported.</p>
      ) : (
        <ul aria-label="CSP violations" className={styles.sectionNote}>
          {csp.violations.slice(0, 10).map((violation) => (
            <li key={`${violation.directive} ${violation.blockedHost} ${violation.documentPath}`}>
              {violation.directive} · {violation.blockedHost} · {violation.documentPath} ·{" "}
              {violation.count}×
            </li>
          ))}
        </ul>
      )}
      {csp.dropped > 0 && (
        <p className={styles.sectionNote}>{csp.dropped} more reports didn&apos;t fit the list.</p>
      )}
    </section>
  )
}

/** "Was this helpful?" per answer, most No first (the server's order). */
export function HelpAnswersCard({ help }: { help: HelpVotes }) {
  // Anyone can send a name; only real answers are shown.
  const answers = help.answers.flatMap((votes) => {
    const answer = helpAnswer(votes.answer)
    return answer ? [{ ...votes, question: answer.question }] : []
  })
  return (
    <section aria-labelledby="insights-help" className={styles.card}>
      <h2 className={styles.sectionTitle} id="insights-help">
        Help answers
      </h2>
      <p className={styles.sectionNote}>
        “Was this helpful?” over the last {help.days} days, most No first.
      </p>
      {answers.length === 0 ? (
        <p className={styles.helpEmpty}>No votes yet.</p>
      ) : (
        <ul className={styles.steps}>
          {answers.map((votes) => {
            const reasons = [
              votes.unclear > 0 && `${votes.unclear} unclear`,
              votes.wrong > 0 && `${votes.wrong} wrong`,
              votes.notIt > 0 && `${votes.notIt} not what they looked for`,
            ].filter(Boolean)
            return (
              <li className={styles.step} key={votes.answer}>
                <div className={styles.stepTop}>
                  <span className={styles.stepLabel}>{votes.question}</span>
                  <span className={styles.helpCounts}>
                    {votes.no} No · {votes.yes} Yes
                  </span>
                </div>
                {reasons.length > 0 && <p className={styles.stepMeta}>{reasons.join(" · ")}</p>}
              </li>
            )
          })}
        </ul>
      )}
    </section>
  )
}

export function InsightsView({
  csp = null,
  help = null,
  funnel,
  status,
  error,
  days,
  method,
  path,
  onDays,
  onMethod,
  onPath,
  onRetry,
}: {
  funnel: InsightsFunnel | null
  status: "loading" | "ready" | "error"
  error: string
  days: InsightsWindow
  method: InsightsMethod
  path: InsightsPath
  onDays: (value: InsightsWindow) => void
  onMethod: (value: InsightsMethod) => void
  onPath: (value: InsightsPath) => void
  onRetry: () => void
  csp?: CspSummary | null
  help?: HelpVotes | null
}) {
  const empty =
    funnel !== null &&
    funnel.steps.every((step) => step.count === 0) &&
    funnel.beforeSignUp.every((step) => step.count === 0)
  const signUps = funnel?.daily.reduce((total, day) => total + day.signUps, 0) ?? 0
  const activeDays = funnel?.daily ?? []
  const averageActive =
    activeDays.length === 0
      ? 0
      : activeDays.reduce((total, day) => total + day.activeUsers, 0) / activeDays.length
  const activeToday = activeDays.at(-1)?.activeUsers ?? 0

  return (
    <main className={styles.main}>
      <section aria-label="Filters" className={styles.controls}>
        <Segmented label="Window" onChange={onDays} options={WINDOWS} value={days} />
        <div className={styles.filterRow}>
          <Segmented label="Sign-up" onChange={onMethod} options={METHODS} value={method} />
          <Segmented label="Household" onChange={onPath} options={PATHS} value={path} />
        </div>
      </section>

      {status === "error" && (
        <div className={styles.error} role="alert">
          <p>{error}</p>
          <button onClick={onRetry} type="button">
            Try again
          </button>
        </div>
      )}

      {status === "loading" && funnel === null && (
        <p className={styles.loading} role="status">
          Loading insights…
        </p>
      )}

      {funnel && (
        <div aria-busy={status === "loading"} className={styles.results}>
          {empty && (
            <div className={styles.empty}>
              <h2>Nothing to show yet</h2>
              <p>No visits or sign-ups in the last {funnel.days} days.</p>
            </div>
          )}
          {!empty && (
            <>
              <section aria-labelledby="insights-before" className={styles.card}>
                <h2 className={styles.sectionTitle} id="insights-before">
                  Before sign-up
                </h2>
                <p className={styles.sectionNote}>
                  Anonymous visits by browser, so filters don&apos;t apply.{" "}
                  {funnel.visitorsWhoSignedUp} of these browsers were later used to create an
                  account.
                </p>
                <ol className={styles.steps}>
                  {funnel.beforeSignUp.map((step) => (
                    <StepRow key={step.key} quiet step={step} />
                  ))}
                </ol>
              </section>

              <section aria-labelledby="insights-funnel" className={styles.card}>
                <h2 className={styles.sectionTitle} id="insights-funnel">
                  After sign-up
                </h2>
                <p className={styles.sectionNote}>
                  People who signed up in the last {funnel.days} days and how far they got.
                </p>
                <ol className={styles.steps}>
                  {funnel.steps.map((step) => (
                    <StepRow key={step.key} step={step} />
                  ))}
                </ol>
              </section>
            </>
          )}

          {/* Everyone's activity: shown even when no one new signed up or matched the filters. */}
          <section aria-labelledby="insights-daily" className={styles.card}>
            <h2 className={styles.sectionTitle} id="insights-daily">
              Day by day
            </h2>
            <p className={styles.sectionNote}>
              Everyone over the last {funnel.days} days, so filters don&apos;t apply.
            </p>
            <dl className={styles.stats}>
              <div>
                <dt>Sign-ups</dt>
                <dd>{signUps}</dd>
              </div>
              <div>
                <dt>Avg. daily active</dt>
                <dd>{averageActive.toFixed(averageActive < 10 ? 1 : 0)}</dd>
              </div>
              <div>
                <dt>Active today</dt>
                <dd>{activeToday}</dd>
              </div>
            </dl>
          </section>
          {help && <HelpAnswersCard help={help} />}
          {csp && <SecurityCard csp={csp} />}
        </div>
      )}
    </main>
  )
}

export function InsightsScreen({ theme = "light" }: { theme?: Exclude<Theme, "system"> }) {
  const { navigate } = useChoreSync()
  const [days, setDays] = useState<InsightsWindow>(30)
  const [method, setMethod] = useState<InsightsMethod>("ALL")
  const [path, setPath] = useState<InsightsPath>("ALL")
  const [funnel, setFunnel] = useState<InsightsFunnel | null>(null)
  const [status, setStatus] = useState<"loading" | "ready" | "error">("loading")
  const [error, setError] = useState("")
  const sequence = useRef(0)
  const [csp, setCsp] = useState<CspSummary | null>(null)
  const [help, setHelp] = useState<HelpVotes | null>(null)

  useEffect(() => {
    let active = true
    insightsApi.csp().then(
      (summary) => {
        if (active) setCsp(summary)
      },
      // The card is optional: the funnel's own error state covers an account without access.
      () => {},
    )
    insightsApi.help().then(
      (votes) => {
        if (active) setHelp(votes)
      },
      () => {},
    )
    return () => {
      active = false
    }
  }, [])

  const load = useCallback(async () => {
    const request = ++sequence.current
    setStatus("loading")
    setError("")
    try {
      const result = await insightsApi.funnel(days, method, path)
      if (request !== sequence.current) return
      setFunnel(result)
      setStatus("ready")
    } catch (cause) {
      if (request !== sequence.current) return
      // Don't leave another filter's numbers on screen under this filter's selection.
      setFunnel(null)
      setStatus("error")
      setError(
        cause instanceof ApiError && cause.status === 404
          ? "Insights aren't available for this account."
          : "Unable to load insights. Please try again.",
      )
    }
  }, [days, method, path])

  useEffect(() => {
    void load()
    return () => {
      sequence.current += 1
    }
  }, [load])
  useRetryOnReturn(status === "error", load)

  return (
    <ProfileDestinationView destination="insights" theme={theme}>
      <ProfileDestinationHeader
        back={() => navigate("profile")}
        eyebrow="OWNER ONLY"
        subtitle="How people get from first visit to a working household."
        theme={theme}
        title="Insights"
      />
      <InsightsView
        csp={csp}
        days={days}
        error={error}
        funnel={funnel}
        help={help}
        method={method}
        onDays={setDays}
        onMethod={setMethod}
        onPath={setPath}
        onRetry={() => void load()}
        path={path}
        status={status}
      />
    </ProfileDestinationView>
  )
}
