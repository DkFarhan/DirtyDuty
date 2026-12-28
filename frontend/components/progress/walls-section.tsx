"use client"

import { ChevronRight, Crown, Heart, Sparkles, Target, type LucideIcon } from "lucide-react"
import type { CSSProperties } from "react"
import type { ProgressWalls, WallMember } from "@/lib/progress/api"
import { faceFor, initialOf } from "@/lib/progress/view-model"
import { type FameKey, fameCards, fameCopy, shameCopy } from "@/lib/progress/walls"
import { isFormerMember } from "@/lib/names"
import { cn } from "@/lib/utils"
import { DustBunny } from "./dust-bunny"
import styles from "./walls.module.css"

export const FAME_ICONS: Record<FameKey, LucideIcon> = {
  mvp: Crown,
  mostReliable: Target,
  bestTeammate: Heart,
}

/** A member's face: their colour's gradient and initial. */
export function WallFace({
  member,
  colorFor,
  size,
  className,
}: {
  member: WallMember
  colorFor: (userId: string) => string
  size: number
  className?: string
}) {
  const [from, to] = faceFor(colorFor(member.userId))
  return (
    <span
      aria-hidden="true"
      className={cn(styles.face, className)}
      style={
        {
          "--face-a": from,
          "--face-b": to,
          "--face-size": `${size}px`,
        } as CSSProperties
      }
    >
      {initialOf(member.displayName)}
    </span>
  )
}

/**
 * The Progress tab's monthly walls (Figma 470:2, 470:102): the Wall of Fame with last month's
 * three awards, then the Wall of Shame when the household has it on.
 */
export function WallsSection({
  walls,
  timeZone,
  colorFor,
  onOpenHallOfFame,
}: {
  walls: ProgressWalls
  timeZone: string
  colorFor: (userId: string) => string
  onOpenHallOfFame?: () => void
}) {
  const copy = fameCopy(walls, timeZone)
  const shame = shameCopy(walls, timeZone)
  return (
    <>
      <section aria-labelledby="progress-fame-title" className={styles.section}>
        <div className={styles.sectionHead}>
          <h2 id="progress-fame-title">Wall of Fame</h2>
          {onOpenHallOfFame && walls.fameState !== "none_yet" && (
            <button className={styles.hallLink} onClick={onOpenHallOfFame} type="button">
              Hall of Fame
              <ChevronRight aria-hidden="true" size={16} strokeWidth={2} />
            </button>
          )}
        </div>
        {walls.fameState === "awarded" ? (
          <ul className={styles.fameRow}>
            {fameCards(walls.fame).map((card) => {
              const Icon = FAME_ICONS[card.key]
              return (
                <li
                  className={cn(styles.fameCard, !card.winner && styles.fameCardEmpty)}
                  key={card.key}
                >
                  <Icon
                    aria-hidden="true"
                    className={styles.fameIcon}
                    size={20}
                    strokeWidth={1.6}
                  />
                  <span className={styles.fameLabel}>{card.label}</span>
                  {card.winner ? (
                    <>
                      <WallFace colorFor={colorFor} member={card.winner.member} size={40} />
                      <span
                        className={cn(
                          styles.fameName,
                          isFormerMember(card.winner.member.displayName) && styles.whole,
                        )}
                      >
                        {card.winner.member.displayName}
                      </span>
                      <span className={styles.fameStat}>{card.stat}</span>
                    </>
                  ) : (
                    <>
                      <span aria-hidden="true" className={styles.faceEmpty} />
                      <span className={cn(styles.fameName, styles.faint)}>No winner</span>
                      <span className={styles.fameStat}>Nobody this time</span>
                    </>
                  )}
                </li>
              )
            })}
          </ul>
        ) : (
          <div className={styles.stateCard}>
            <p className={styles.stateTitle}>{copy.title}</p>
            <p className={styles.stateBody}>{copy.body}</p>
          </div>
        )}
        {copy.footnote && <p className={styles.footnote}>{copy.footnote}</p>}
      </section>

      {shame && (
        <section aria-labelledby="progress-shame-title" className={styles.section}>
          <div className={styles.sectionHead}>
            <h2 id="progress-shame-title">Wall of Shame</h2>
            <span className={styles.funChip}>Just for fun</span>
          </div>
          {shame.kind === "winner" ? (
            <ShameCard colorFor={colorFor} shame={shame} />
          ) : (
            <div className={cn(styles.shameCard, styles.cleanCard)}>
              {shame.kind === "clean" && <CleanSparkles />}
              <p className={styles.cleanTitle}>{shame.title}</p>
              <p className={styles.cleanBody}>{shame.body}</p>
            </div>
          )}
        </section>
      )}
    </>
  )
}

type ShameWinnerCopy = Extract<NonNullable<ReturnType<typeof shameCopy>>, { kind: "winner" }>

/** The Wall of Shame winner card; the setting's live preview uses it too. */
export function ShameCard({
  shame,
  colorFor,
}: {
  shame: ShameWinnerCopy
  colorFor: (userId: string) => string
}) {
  return (
    <div className={styles.shameCard}>
      <div className={styles.shameTop}>
        <DustBunny className={styles.bunny} />
        <div className={styles.shameText}>
          <p className={styles.shameEyebrow}>{shame.eyebrow}</p>
          <p className={styles.shameTitle}>{shame.title}</p>
          <p className={styles.shameWinner}>
            <WallFace colorFor={colorFor} member={shame.member} size={24} />
            {shame.member.displayName}
          </p>
        </div>
      </div>
      <div className={styles.shameStat}>
        <span>{shame.unfinishedLabel}</span>
        <strong>{shame.unfinished}</strong>
      </div>
      <p className={styles.shameNudge}>{shame.nudge}</p>
    </div>
  )
}

function CleanSparkles() {
  return (
    <span aria-hidden="true" className={styles.sparkles}>
      <Sparkles size={40} strokeWidth={1.4} />
    </span>
  )
}
