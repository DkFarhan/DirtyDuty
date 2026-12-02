"use client"

import { Check } from "lucide-react"
import type { ProgressQuests, Quest } from "@/lib/progress/api"
import {
  doneLabel,
  medalLine,
  QUEST_FLAG,
  QUESTS_ANCHOR,
  questIcon,
  summaryCopy,
} from "@/lib/progress/quests"
import { cn } from "@/lib/utils"
import { MedalArt } from "../medal-art"
import styles from "./quests-card.module.css"

/**
 * "Your quests" on the Progress tab (Figma 510:418 / 510:421; light 515:421): the summary, one row
 * per quest, and the Quest medal. Light week, all done and no quests are states of the same card.
 */
export function QuestsSection({ quests, timeZone }: { quests: ProgressQuests; timeZone: string }) {
  return (
    <section aria-labelledby="progress-quests-title" className={styles.section} id={QUESTS_ANCHOR}>
      <div className={styles.sectionHead}>
        <h2 id="progress-quests-title">Your quests</h2>
        <span>NEW EVERY MONDAY</span>
      </div>
      {quests.quests.length === 0 ? (
        <NoQuests />
      ) : (
        <QuestsCard quests={quests} timeZone={timeZone} />
      )}
    </section>
  )
}

function QuestsCard({ quests, timeZone }: { quests: ProgressQuests; timeZone: string }) {
  const summary = summaryCopy(quests.summary)
  return (
    <div className={styles.card} data-testid="quests-card">
      <div className={styles.summary}>
        <span className={styles.summaryLeft}>{summary.left}</span>
        <span className={styles.summaryRight}>{summary.right}</span>
      </div>
      {summary.allDone && <p className={styles.note}>New quests arrive Monday at noon.</p>}
      <ul className={styles.rows}>
        {quests.quests.map((quest) => (
          <li key={quest.id}>
            <QuestRow quest={quest} timeZone={timeZone} />
          </li>
        ))}
      </ul>
      <QuestMedalRow medal={quests.medal} />
    </div>
  )
}

/** The "Quest row" component (Figma 509:86), State=Active or State=Done. */
export function QuestRow({ quest, timeZone }: { quest: Quest; timeZone: string }) {
  const done = quest.status === "DONE"
  const Icon = questIcon(quest.icon)
  const fraction = quest.target > 0 ? Math.min(1, quest.progress / quest.target) : 0
  return (
    <div
      className={cn(styles.row, done && styles.done)}
      data-quest-state={done ? "done" : "active"}
    >
      <span aria-hidden="true" className={styles.tile}>
        <Icon size={20} strokeWidth={1.75} />
        {done && (
          <span className={styles.check}>
            <Check size={10} strokeWidth={3} />
          </span>
        )}
      </span>
      <div className={styles.body}>
        <div className={styles.titleRow}>
          <p className={styles.title}>{quest.title}</p>
          <span className={styles.reward}>+{quest.reward}</span>
        </div>
        <p className={styles.rule}>{quest.rule}</p>
        <div className={styles.progressRow}>
          <div
            aria-label={`${quest.title}: ${quest.progress} of ${quest.target}`}
            aria-valuemax={quest.target}
            aria-valuemin={0}
            aria-valuenow={quest.progress}
            className={styles.bar}
            role="progressbar"
          >
            <span className={styles.barFill} style={{ width: `${fraction * 100}%` }} />
          </div>
          <span className={styles.count}>
            {quest.progress} / {quest.target}
          </span>
        </div>
        <p className={styles.reason}>
          {done ? doneLabel(quest.completedAt, timeZone) : quest.reason}
        </p>
      </div>
    </div>
  )
}

function QuestMedalRow({ medal }: { medal: ProgressQuests["medal"] }) {
  const copy = medalLine(medal)
  return (
    <div className={styles.medalRow}>
      <MedalArt compact icon={QUEST_FLAG} size={30} />
      <div className={styles.medalText}>
        <p className={styles.medalName}>{copy.name}</p>
        <p className={styles.medalLine}>{copy.line}</p>
      </div>
      <span className={styles.medalCount}>{copy.count}</span>
    </div>
  )
}

/** Q4: nothing of yours this week. */
function NoQuests() {
  return (
    <div className={cn(styles.card, styles.empty)} data-testid="quests-empty">
      <span aria-hidden="true" className={styles.tile}>
        <QUEST_FLAG size={20} strokeWidth={1.75} />
      </span>
      <p className={styles.emptyTitle}>No quests this week</p>
      <p className={styles.emptyBody}>
        Quests come from your chores, and none are yours this week. Enjoy the week off.
      </p>
      <p className={styles.emptyNote}>New quests every Monday at noon.</p>
    </div>
  )
}
