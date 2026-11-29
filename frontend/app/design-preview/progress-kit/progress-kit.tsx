"use client"

import { Award, Flame, Sparkles, Trophy } from "lucide-react"
import { useState } from "react"
import { AvatarRing } from "@/components/progress/avatar-ring"
import { MedalArt } from "@/components/progress/medal-art"
import { Orb, type OrbState } from "@/components/progress/orb"
import { ShinyButton } from "@/components/progress/shiny-button"
import { Sticker, type StickerKind } from "@/components/progress/sticker"
import { haptic } from "@/lib/progress/motion"
import { ORB_PALETTES, type OrbName, STREAK_LADDER } from "@/lib/progress/orbs"
import styles from "./progress-kit.module.css"

const ORBS: OrbName[] = [...STREAK_LADDER.map((step) => step.orb), "house"]
const ORB_STATES: OrbState[] = ["earned", "current", "locked"]
const STICKERS: StickerKind[] = ["sparkling", "lifesaver", "squeaky-clean", "appreciated"]
const FACE: readonly [string, string] = ["#4FD3C8", "#1A6F8A"]
const PROGRESS_STEPS = [0, 0.33, 0.66, 1]

function weeksFor(name: OrbName) {
  const step = STREAK_LADDER.find((entry) => entry.orb === name)
  return step ? ` · ${step.weeks} wk` : ""
}

export function ProgressKit() {
  const [dark, setDark] = useState(
    () => typeof document !== "undefined" && document.documentElement.classList.contains("dark"),
  )
  const [stepIndex, setStepIndex] = useState(2)
  const [playKey, setPlayKey] = useState(0)

  function toggleTheme() {
    const next = !document.documentElement.classList.contains("dark")
    const root = document.documentElement
    root.classList.toggle("dark", next)
    root.classList.toggle("light", !next)
    root.dataset.theme = next ? "dark" : "light"
    root.style.colorScheme = next ? "dark" : "light"
    setDark(next)
  }

  const progress = PROGRESS_STEPS[stepIndex]

  return (
    <main className={styles.page}>
      <div className={styles.inner}>
        <header className={styles.header}>
          <h1 className={styles.title}>Progress kit</h1>
          <button
            type="button"
            className={styles.toggle}
            onClick={toggleTheme}
            suppressHydrationWarning
          >
            {dark ? "Light theme" : "Dark theme"}
          </button>
        </header>

        <section className={styles.section}>
          <h2>Streak orbs</h2>
          <p className={styles.hint}>Earned, current and locked, left to right.</p>
          <div className={styles.orbGrid}>
            {ORBS.map((name) => (
              <div key={name} className={styles.orbCell}>
                <Orb name={name} size={56} state="earned" />
                <div className={styles.orbStates}>
                  {ORB_STATES.slice(1).map((state) => (
                    <Orb key={state} name={name} size={28} state={state} />
                  ))}
                </div>
                <span className={styles.caption}>
                  {ORB_PALETTES[name].label}
                  {weeksFor(name)}
                </span>
              </div>
            ))}
          </div>
        </section>

        <section className={styles.section}>
          <h2>Medals</h2>
          <div className={styles.row}>
            <MedalArt icon={Trophy} size={64} label="Trophy medal, earned" />
            <MedalArt icon={Flame} size={64} label="Streak medal, earned" />
            <MedalArt icon={Award} size={48} label="Award medal, earned" />
            <MedalArt icon={Trophy} size={64} locked label="Trophy medal, locked" />
            <MedalArt icon={Sparkles} size={48} locked label="Sparkle medal, locked" />
          </div>
        </section>

        <section className={styles.section}>
          <h2>Avatar ring</h2>
          <div className={styles.row}>
            <AvatarRing initial="A" colors={FACE} progress={0} />
            <AvatarRing initial="B" colors={FACE} progress={0.66} />
            <AvatarRing initial="C" colors={FACE} progress={1} />
            <AvatarRing initial="D" colors={FACE} progress={1} ring="rank" label="D, rank ring" />
          </div>
          <div className={styles.row}>
            <AvatarRing initial="F" colors={FACE} progress={progress} size={64} />
            <AvatarRing
              initial="F"
              colors={FACE}
              progress={progress}
              size={64}
              ring="rank"
              label={`F, rank ring at ${Math.round(progress * 100)}%`}
            />
            <ShinyButton
              onClick={() => {
                setStepIndex((index) => (index + 1) % PROGRESS_STEPS.length)
                haptic("light")
              }}
            >
              Progress {Math.round(progress * 100)}%
            </ShinyButton>
          </div>
        </section>

        <section className={styles.section}>
          <h2>Stickers</h2>
          <div className={styles.row}>
            {STICKERS.map((kind) => (
              <Sticker key={kind} kind={kind} size={64} />
            ))}
          </div>
        </section>

        <section className={styles.section}>
          <h2>Buttons</h2>
          <ShinyButton fullWidth>Keep the streak going</ShinyButton>
          <ShinyButton tone="gold" fullWidth onClick={() => haptic("success")}>
            Claim your medal
          </ShinyButton>
          <ShinyButton disabled fullWidth>
            Disabled
          </ShinyButton>
        </section>

        <section className={styles.section}>
          <h2>Motion</h2>
          <p className={styles.hint}>pg-pop, pg-ripple, pg-pulse and pg-rise.</p>
          <div className={styles.row} key={playKey}>
            <div className={styles.demo}>
              <span
                className={`${styles.demoDot} ${playKey ? styles.pop : ""}`}
                data-pg-motion=""
              />
            </div>
            <div className={styles.demo}>
              {playKey > 0 && <span className={styles.ripple} data-pg-motion="" />}
              <span className={styles.demoDot} />
            </div>
            <div className={styles.demo}>
              <span
                className={`${styles.demoDot} ${playKey ? styles.pulse : ""}`}
                data-pg-motion=""
              />
            </div>
            <div className={styles.demo}>
              <span
                className={`${styles.demoDot} ${playKey ? styles.rise : ""}`}
                data-pg-motion=""
              />
            </div>
          </div>
          <ShinyButton
            onClick={() => {
              setPlayKey((key) => key + 1)
              haptic("strong")
            }}
          >
            Play
          </ShinyButton>
        </section>
      </div>
    </main>
  )
}
