"use client"

import { Check } from "lucide-react"
import { type CSSProperties, useEffect, useId, useRef, useState } from "react"
import { createPortal } from "react-dom"
import type { ProgressWelcome, RevealMedal } from "@/lib/progress/api"
import { medalIcon } from "@/lib/progress/medals"
import { haptic, useReducedMotion } from "@/lib/progress/motion"
import { cabinetCopy, earnedChip, welcomeStartCopy } from "@/lib/progress/stories"
import { ringProgress } from "@/lib/progress/view-model"
import { cn } from "@/lib/utils"
import { AvatarRing } from "../avatar-ring"
import { MedalArt } from "../medal-art"
import { useMomentDialog } from "../moments/use-moment-dialog"
import { Orb } from "../orb"
import { ShinyButton } from "../shiny-button"
import styles from "./stories.module.css"
import { OVERLAY_TINTS } from "@/lib/progress/status-bar-tint"

/** Where the flow is: the two intro screens, then one medal at a time, then the cabinet. */
export type WelcomeStep =
  | { screen: "intro" }
  | { screen: "start" }
  | { screen: "medal"; index: number }
  | { screen: "cabinet" }

export type WelcomeFlowProps = {
  welcome: ProgressWelcome
  /** The viewer's face colours and initial, for the avatar ring. */
  face: readonly [string, string]
  initial: string
  /** Finished or skipped: marks the Welcome seen and opens Progress. */
  onFinish: () => void
  /** The screen to start on (previews). */
  initialStep?: WelcomeStep
  /** Previews render in place, in a fixed theme, with nothing made inert. */
  inline?: { theme: "light" | "dark" }
}

/**
 * The one-time Welcome to Progress (Figma 485:2, 485:121, 489:6, 489:73, 489:193): what Progress
 * is, where you start, and, with two or more medals, the medals revealed one by one with the rarest
 * last, then your cabinet. Escape skips to the end the same way finishing does.
 */
export function WelcomeFlow({
  welcome,
  face,
  initial,
  onFinish,
  initialStep = { screen: "intro" },
  inline,
}: WelcomeFlowProps) {
  const [step, setStep] = useState<WelcomeStep>(initialStep)
  const ref = useRef<HTMLDivElement>(null)
  const titleId = useId()
  const reduced = useReducedMotion()
  useMomentDialog(ref, onFinish, {
    inertSelector: inline ? "" : undefined,
    tint: OVERLAY_TINTS.stories,
  })

  const medals = welcome.medals ?? []
  const reveal = Boolean(welcome.revealMedals) && medals.length >= 2

  // Moving between screens puts focus back on the dialog, so its new title is announced.
  useEffect(() => {
    ref.current?.focus({ preventScroll: true })
  }, [step])

  const screen = (
    <div
      aria-labelledby={titleId}
      aria-modal="true"
      className={cn(
        styles.screen,
        inline && styles.inline,
        inline && styles[inline.theme],
        reduced && styles.reduced,
      )}
      data-pg-moment=""
      data-testid="welcome-flow"
      ref={ref}
      role="dialog"
      tabIndex={-1}
    >
      <div className={styles.column}>
        {step.screen === "intro" && (
          <Intro onNext={() => setStep({ screen: "start" })} titleId={titleId} />
        )}
        {step.screen === "start" && welcome.start && (
          <Start
            face={face}
            initial={initial}
            onNext={reveal ? () => setStep({ screen: "medal", index: 0 }) : onFinish}
            reveal={reveal}
            start={welcome.start}
            titleId={titleId}
          />
        )}
        {step.screen === "medal" && medals[step.index] && (
          <MedalReveal
            index={step.index}
            key={step.index}
            medals={medals}
            onNext={() =>
              setStep(
                step.index + 1 < medals.length
                  ? { screen: "medal", index: step.index + 1 }
                  : { screen: "cabinet" },
              )
            }
            onSkip={() => setStep({ screen: "cabinet" })}
            titleId={titleId}
          />
        )}
        {step.screen === "cabinet" && (
          <Cabinet medals={medals} onFinish={onFinish} titleId={titleId} welcome={welcome} />
        )}
      </div>
    </div>
  )
  return inline || typeof document === "undefined" ? screen : createPortal(screen, document.body)
}

// ---- 1 · Introducing Progress ----------------------------------------------------------------

const FLOATING = [
  { orb: "kindle", size: 60, left: "8%", top: 62, d: 0 },
  { orb: "steadfast", size: 112, left: "36%", top: 96, d: 120 },
  { orb: "unbroken", size: 64, left: "74%", top: 40, d: 60 },
  { orb: "spark", size: 48, left: "4%", top: 170, d: 180 },
  { orb: "ironclad", size: 40, left: "84%", top: 150, d: 240 },
  { orb: "relentless", size: 34, left: "18%", top: 236, d: 300 },
  { orb: "eternal", size: 38, left: "62%", top: 14, d: 360 },
] as const

function Intro({ onNext, titleId }: { onNext: () => void; titleId: string }) {
  return (
    <>
      <div aria-hidden="true" className={styles.cluster}>
        {FLOATING.map((item) => (
          <span
            className={styles.float}
            data-pg-motion=""
            key={item.orb}
            style={{ left: item.left, top: item.top, "--d": `${item.d}ms` } as CSSProperties}
          >
            <Orb label="" name={item.orb} size={item.size} />
          </span>
        ))}
        <span
          className={styles.float}
          style={{ left: "62%", top: 76, "--d": "200ms" } as CSSProperties}
        >
          <MedalArt icon={medalIcon("takeovers")} size={52} />
        </span>
        <span
          className={styles.float}
          style={{ left: "24%", top: 196, "--d": "260ms" } as CSSProperties}
        >
          <MedalArt icon={medalIcon("early_bird")} size={40} />
        </span>
      </div>
      <div className={styles.body}>
        <p className={styles.eyebrow}>New</p>
        <h2 className={styles.title} id={titleId} style={{ fontSize: 40, lineHeight: "48px" }}>
          Welcome to Progress.
        </h2>
        <p className={styles.text}>
          Points, streaks, medals and a house orb, all from the chores you already do.
        </p>
        <ul className={styles.bullets}>
          <li>
            <div>
              <strong>Every chore counts</strong>
              <span>On time earns full points, late still earns half.</span>
            </div>
          </li>
          <li>
            <div>
              <strong>Keep the week clean</strong>
              <span>Clean weeks grow your streak orb.</span>
            </div>
          </li>
          <li>
            <div>
              <strong>Do it together</strong>
              <span>The house orb grows when the house hits 90%.</span>
            </div>
          </li>
        </ul>
      </div>
      <div className={styles.actions}>
        <ShinyButton fullWidth onClick={onNext}>
          Show my progress
        </ShinyButton>
        <p className={styles.footnote}>We’ve already counted everything since you joined.</p>
      </div>
    </>
  )
}

// ---- 2 · Where you start ---------------------------------------------------------------------

function Start({
  start,
  face,
  initial,
  reveal,
  onNext,
  titleId,
}: {
  start: NonNullable<ProgressWelcome["start"]>
  face: readonly [string, string]
  initial: string
  reveal: boolean
  onNext: () => void
  titleId: string
}) {
  const copy = welcomeStartCopy(start)
  return (
    <>
      <div className={styles.avatarStage}>
        <span aria-hidden="true" className={styles.sunburst} style={{ top: -150 }} />
        <AvatarRing
          colors={face}
          initial={initial}
          label=""
          progress={ringProgress(start.weekCounted, start.weekDone)}
          size={112}
          tier={start.rankTier}
        />
        <span className={styles.levelChip}>{copy.level.detail}</span>
      </div>
      <div className={styles.body}>
        <p className={cn(styles.eyebrow, styles.goldEyebrow)}>Here’s where you start</p>
        <h2 className={styles.title} id={titleId}>
          {copy.headline}
        </h2>
        <p className={styles.text}>{copy.line}</p>
        <ul className={cn(styles.panel, styles.reveal)}>
          <li style={{ "--i": 0 } as CSSProperties}>
            <span
              aria-hidden="true"
              className={styles.levelDial}
              style={{ "--fill": 0.7 } as CSSProperties}
            >
              <span>{start.level}</span>
            </span>
            <span>
              <strong>{copy.level.title}</strong>
              <small>{copy.level.detail}</small>
            </span>
            <Check aria-hidden="true" className={styles.check} size={16} />
          </li>
          <li style={{ "--i": 1 } as CSSProperties}>
            <Orb
              label=""
              name={start.orb ?? "spark"}
              size={36}
              state={start.orb ? "earned" : "locked"}
            />
            <span>
              <strong>{copy.streak.title}</strong>
              <small>{copy.streak.detail}</small>
            </span>
            <Check aria-hidden="true" className={styles.check} size={16} />
          </li>
          <li style={{ "--i": 2 } as CSSProperties}>
            <MedalArt
              icon={medalIcon(start.rarest?.key ?? "takeovers")}
              locked={!copy.medals.earned}
              size={36}
            />
            <span>
              <strong className={copy.medals.earned ? styles.goldText : undefined}>
                {copy.medals.title}
              </strong>
              <small>{copy.medals.detail}</small>
            </span>
            <Check aria-hidden="true" className={styles.check} size={16} />
          </li>
        </ul>
      </div>
      <div className={styles.actions}>
        <ShinyButton fullWidth onClick={onNext}>
          {reveal ? "Show my medals" : "Open Progress"}
        </ShinyButton>
        {copy.titleLine && <p className={styles.footnote}>{copy.titleLine}</p>}
      </div>
    </>
  )
}

// ---- 3 · Medal reveal ------------------------------------------------------------------------

function StepDots({ at }: { at: number }) {
  return (
    <span aria-hidden="true" className={styles.dots}>
      {[0, 1, 2].map((i) => (
        <span data-on={i === at} key={i} />
      ))}
    </span>
  )
}

function MedalReveal({
  medals,
  index,
  onNext,
  onSkip,
  titleId,
}: {
  medals: RevealMedal[]
  index: number
  onNext: () => void
  onSkip: () => void
  titleId: string
}) {
  const medal = medals[index]
  const last = index === medals.length - 1
  // A soft haptic as the medal lands on the pedestal.
  useEffect(() => {
    const timer = window.setTimeout(() => haptic("light"), 680)
    return () => window.clearTimeout(timer)
  }, [])
  return (
    <>
      <div className={styles.welcomeTop}>
        <p className={cn(styles.eyebrow, styles.goldEyebrow)}>Welcome to Progress</p>
        <StepDots at={2} />
      </div>
      <div className={styles.spotlight}>
        <span aria-hidden="true" className={styles.beam} />
        {medal.rarest && <span aria-hidden="true" className={styles.sunburst} />}
        <span aria-hidden="true" className={styles.pedestal} />
        <div className={styles.flipWrap}>
          <div className={cn(styles.flip, medal.rarest && styles.rarestGlow)} data-pg-motion="">
            <MedalArt icon={medalIcon(medal.key)} size={150} />
          </div>
        </div>
      </div>
      <div className={cn(styles.medalText, styles.after)} data-pg-motion="">
        <span className={styles.dateChip}>{earnedChip(medal)}</span>
        <h2 className={cn(styles.medalName, styles.goldTitle)} id={titleId}>
          {medal.name}
        </h2>
        <p className={styles.text}>
          {medal.reason}
          {medal.rarest ? " Your rarest." : ""}
        </p>
        {medal.rarest && <p className={styles.footnote}>Saved the rarest for last.</p>}
      </div>
      <div className={cn(styles.panel, styles.tray)} aria-hidden="true">
        {medals.map((item, i) =>
          i < index ? (
            <MedalArt icon={medalIcon(item.key)} key={item.key} size={28} />
          ) : i === index ? (
            <MedalArt icon={medalIcon(item.key)} key={item.key} size={34} />
          ) : (
            <span className={styles.slot} key={item.key}>
              ?
            </span>
          ),
        )}
      </div>
      <p className={styles.trayCount}>
        {index + 1} of {medals.length}
      </p>
      <div className={styles.actions} style={{ gap: 4, paddingTop: 16 }}>
        <button className={styles.tapHint} onClick={onNext} type="button">
          {last ? "Tap to see your cabinet" : "Tap to reveal the next one"}
        </button>
        <button className={styles.textButton} onClick={onSkip} type="button">
          Skip to the end
        </button>
      </div>
    </>
  )
}

// ---- 3c · Your cabinet -----------------------------------------------------------------------

function Cabinet({
  welcome,
  medals,
  onFinish,
  titleId,
}: {
  welcome: ProgressWelcome
  medals: RevealMedal[]
  onFinish: () => void
  titleId: string
}) {
  const copy = welcome.cabinet ? cabinetCopy(welcome.cabinet) : null
  // The rarest takes the middle of the lower shelf, a little larger.
  const others = medals.filter((medal) => !medal.rarest)
  const rarest = medals.find((medal) => medal.rarest)
  const top = others.slice(0, 4)
  const rest = others.slice(4)
  const lower = rarest
    ? [
        ...rest.slice(0, Math.ceil(rest.length / 2)),
        rarest,
        ...rest.slice(Math.ceil(rest.length / 2)),
      ]
    : rest
  let i = 0
  const shelf = (items: RevealMedal[]) => (
    <div className={styles.shelf}>
      {items.map((medal) => (
        <span
          className={cn(styles.shelfMedal, medal.rarest && styles.rarestGlow)}
          data-pg-motion=""
          key={medal.key}
          style={{ "--i": i++ } as CSSProperties}
        >
          <MedalArt icon={medalIcon(medal.key)} label={medal.name} size={medal.rarest ? 70 : 56} />
        </span>
      ))}
    </div>
  )
  return (
    <>
      <div className={styles.welcomeTop}>
        <p className={cn(styles.eyebrow, styles.goldEyebrow)}>Welcome to Progress</p>
        <StepDots at={2} />
      </div>
      <div className={styles.shelves}>
        <span aria-hidden="true" className={styles.sunburst} style={{ left: -35, top: -60 }} />
        {top.length > 0 && shelf(top)}
        {lower.length > 0 && shelf(lower)}
      </div>
      {copy && (
        <div className={cn(styles.body, styles.centred)}>
          <h2 className={styles.title} id={titleId}>
            {copy.title}
          </h2>
          <p className={styles.text}>{copy.line}</p>
        </div>
      )}
      <div className={styles.actions}>
        <ShinyButton fullWidth onClick={onFinish} tone="gold">
          Open Progress
        </ShinyButton>
      </div>
    </>
  )
}
