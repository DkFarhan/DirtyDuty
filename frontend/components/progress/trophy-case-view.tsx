"use client"

import { Check, ChevronLeft, ListChecks, Lock } from "lucide-react"
import { type CSSProperties, useId } from "react"
import type {
  ProgressTitles,
  ProgressTrophyCase,
  RankTier,
  TitleOption,
  WornTitle,
} from "@/lib/progress/api"
import {
  centrepieceLine,
  medalIcon,
  nextTierLine,
  shelves,
  tierDots,
  titleTone,
} from "@/lib/progress/medals"
import { cn } from "@/lib/utils"
import { AvatarRing } from "./avatar-ring"
import { MedalArt } from "./medal-art"
import { ShinyButton } from "./shiny-button"
import styles from "./trophy-case-view.module.css"

export type TrophyTab = "medals" | "titles"

export type TrophyCaseViewProps = {
  theme: "light" | "dark"
  tab: TrophyTab
  onTab: (tab: TrophyTab) => void
  onBack: () => void
  viewerName: string
  /** The viewer's face colours and rank rim, for the title preview. */
  face: readonly [string, string]
  rankTier: RankTier
  trophy: ProgressTrophyCase | null
  titles: ProgressTitles | null
  state: "loading" | "error" | "ready"
  onRetry: () => void
  /** The title picked in the picker (not yet worn); null shows what is worn. */
  selectedKey: string | null
  onSelect: (key: string) => void
  /** Wears the selected title. */
  onWear: () => void
  saving: boolean
  saveError: string | null
}

/** Trophy case (Figma 473:2 / 476:2): a back-button screen with Medals and Titles tabs. */
export function TrophyCaseView(props: TrophyCaseViewProps) {
  const { theme, tab, onTab, onBack, viewerName, trophy, titles, state } = props
  const unlockedTitles = titles
    ? new Set(
        titles.groups.flatMap((group) =>
          group.titles.filter((title) => title.unlocked).map((title) => title.key),
        ),
      ).size
    : null
  return (
    <div className={cn(styles.screen, theme === "dark" ? styles.dark : styles.light)}>
      <main aria-busy={state === "loading"} className={styles.scroll} data-scroll-container>
        <span aria-hidden="true" className={styles.atmosphere} />
        <header className={styles.header}>
          <div className={styles.crumbRow}>
            <button
              aria-label="Back to Progress"
              className={styles.back}
              onClick={onBack}
              type="button"
            >
              <ChevronLeft aria-hidden="true" size={20} strokeWidth={2} />
            </button>
            <p className={styles.crumb}>PROGRESS / {(viewerName || "You").toUpperCase()}</p>
          </div>
          <h1 className={styles.title}>Trophy case.</h1>
          <p className={styles.subtitle}>Medals you’ve earned and titles you can wear.</p>
        </header>

        <div aria-label="Trophy case" className={styles.tabs} role="tablist">
          <TabButton
            active={tab === "medals"}
            count={trophy?.earnedCount ?? null}
            label="Medals"
            onClick={() => onTab("medals")}
          />
          <TabButton
            active={tab === "titles"}
            count={unlockedTitles}
            label="Titles"
            onClick={() => onTab("titles")}
          />
        </div>

        {state === "error" ? (
          <section className={styles.errorCard} role="alert">
            <p className={styles.errorTitle}>We couldn’t load your trophy case.</p>
            <p className={styles.muted}>Check your connection and try again.</p>
            <ShinyButton onClick={props.onRetry}>Try again</ShinyButton>
          </section>
        ) : state === "loading" || (tab === "medals" ? !trophy : !titles) ? (
          <div aria-label="Loading trophy case" className={styles.skeleton} role="status">
            <div className={cn(styles.shimmer, styles.skeletonCabinet)} />
            <div className={cn(styles.shimmer, styles.skeletonRow)} />
            <div className={cn(styles.shimmer, styles.skeletonRow)} />
          </div>
        ) : tab === "medals" && trophy ? (
          <div role="tabpanel">
            <MedalsTab trophy={trophy} />
          </div>
        ) : titles ? (
          <div role="tabpanel">
            <TitlesTab {...props} titles={titles} />
          </div>
        ) : null}
      </main>
    </div>
  )
}

function TabButton({
  active,
  label,
  count,
  onClick,
}: {
  active: boolean
  label: string
  count: number | null
  onClick: () => void
}) {
  return (
    <button
      aria-selected={active}
      className={cn(styles.tab, active && styles.tabActive)}
      onClick={onClick}
      role="tab"
      type="button"
    >
      {label}
      {count !== null && <span className={styles.tabCount}>{count}</span>}
    </button>
  )
}

// ---- Medals ------------------------------------------------------------------------------

function MedalsTab({ trophy }: { trophy: ProgressTrophyCase }) {
  const rows = shelves(trophy)
  const centre = trophy.centrepiece
  return (
    <>
      <section aria-label="Your medals" className={styles.cabinet}>
        <span aria-hidden="true" className={styles.spotlight} />
        <div className={styles.pedestalWrap}>
          {centre ? (
            <MedalArt
              className={styles.centreMedal}
              icon={medalIcon(centre.key)}
              label={`${centre.name} medal`}
              size={112}
            />
          ) : (
            <MedalArt className={styles.centreMedal} icon={Lock} locked size={112} />
          )}
          <span aria-hidden="true" className={styles.pedestal} />
        </div>
        {centre ? (
          <>
            <h2 className={styles.centreName}>{centre.name}</h2>
            <p className={styles.centreLine}>{centrepieceLine(centre)}</p>
          </>
        ) : (
          <>
            <h2 className={cn(styles.centreName, styles.centreEmpty)}>Your first medal</h2>
            <p className={styles.centreLine}>Earn one and it stands here.</p>
          </>
        )}
        <div className={styles.chips}>
          <span className={cn(styles.chip, styles.chipGold)}>{trophy.earnedCount} earned</span>
          <span className={styles.chip}>{trophy.toUnlockCount} to unlock</span>
        </div>
        {rows.length > 0 && (
          <>
            <p className={styles.shelfLabel}>On the shelf</p>
            {rows.map((row, index) => (
              <ul className={styles.shelf} key={index}>
                {row.map((medal) => (
                  <li className={styles.shelfItem} key={medal.key}>
                    <MedalArt icon={medalIcon(medal.key)} size={56} />
                    <span>{medal.name}</span>
                  </li>
                ))}
              </ul>
            ))}
          </>
        )}
      </section>

      {trophy.closestToNext.length > 0 && (
        <section aria-labelledby="closest-title" className={styles.section}>
          <div className={styles.sectionHead}>
            <h2 id="closest-title">Closest to next</h2>
            <span>Sorted by progress</span>
          </div>
          <ul className={styles.list}>
            {trophy.closestToNext.map((item) => (
              <li className={styles.listRow} key={item.key}>
                <MedalArt icon={medalIcon(item.key)} locked={item.tier === 0} size={44} />
                <div className={styles.listBody}>
                  <div className={styles.listHead}>
                    <span className={styles.listName}>
                      {item.name}
                      <span
                        aria-label={`Tier ${item.tier} of ${item.maxTier}`}
                        className={styles.dots}
                        role="img"
                      >
                        {tierDots(item.tier, item.maxTier).map((lit, i) => (
                          <span className={cn(styles.dot, lit && styles.dotLit)} key={i} />
                        ))}
                      </span>
                    </span>
                    <span className={styles.listCount}>
                      {Math.min(item.current, item.target)} / {item.target}
                    </span>
                  </div>
                  <Bar fraction={item.current / item.target} label={`${item.name} progress`} />
                  <p className={styles.listSub}>{nextTierLine(item)}</p>
                </div>
              </li>
            ))}
          </ul>
        </section>
      )}

      {trophy.stillToEarn.length > 0 && (
        <section aria-labelledby="still-title" className={styles.section}>
          <div className={styles.sectionHead}>
            <h2 id="still-title">Still to earn</h2>
          </div>
          <ul className={styles.lockedGrid}>
            {trophy.stillToEarn.map((item) => (
              <li className={styles.lockedCard} key={item.key}>
                <div className={styles.lockedHead}>
                  <MedalArt icon={Lock} locked size={40} />
                  <span>{item.name}</span>
                </div>
                <p>{item.howToEarn}</p>
              </li>
            ))}
          </ul>
        </section>
      )}
    </>
  )
}

function Bar({
  fraction,
  label,
  tone = "gold",
}: {
  fraction: number
  label: string
  tone?: "gold" | "mint"
}) {
  const clamped = Math.min(1, Math.max(0, Number.isFinite(fraction) ? fraction : 0))
  return (
    <div
      aria-label={label}
      aria-valuemax={100}
      aria-valuemin={0}
      aria-valuenow={Math.round(clamped * 100)}
      className={styles.bar}
      role="progressbar"
    >
      <span
        className={cn(styles.barFill, tone === "mint" && styles.barMint)}
        style={{ width: `${clamped * 100}%` }}
      />
    </div>
  )
}

// ---- Titles ------------------------------------------------------------------------------

function findTitle(titles: ProgressTitles, key: string): TitleOption | null {
  for (const group of titles.groups) {
    const found = group.titles.find((title) => title.key === key)
    if (found) return found
  }
  return null
}

/** The key the picker shows as worn: the suggested one while nothing is chosen. */
function wornKey(titles: ProgressTitles) {
  return titles.chosenKey ?? titles.suggested.key
}

function TitlesTab({
  titles,
  viewerName,
  face,
  rankTier,
  selectedKey,
  onSelect,
  onWear,
  saving,
  saveError,
}: TrophyCaseViewProps & { titles: ProgressTitles }) {
  const current = wornKey(titles)
  const selected: WornTitle =
    selectedKey && selectedKey !== current
      ? ((): WornTitle => {
          const option = findTitle(titles, selectedKey)
          return option ? { key: option.key, name: option.name, kind: option.kind } : titles.worn
        })()
      : titles.worn
  const previewing = selected.key !== titles.worn.key
  const tone = titleTone(selected.kind)
  const [suggestedGroup, ...groups] = titles.groups
  const suggested = suggestedGroup?.titles[0]

  return (
    <>
      <section aria-label="How your housemates see you" className={styles.preview}>
        <div className={styles.previewHead}>
          <AvatarRing
            colors={face}
            initial={(viewerName.trim()[0] ?? "?").toUpperCase()}
            label=""
            progress={1}
            size={56}
            tier={rankTier}
          />
          <div className={styles.previewWho}>
            <p className={styles.previewName}>{viewerName || "You"}</p>
            <p className={styles.muted}>
              Level {titles.level}, {titles.rank}
            </p>
          </div>
          <span className={cn(styles.chip, previewing ? styles.chipGold : styles.chipMint)}>
            {previewing ? "Previewing" : "Wearing"}
          </span>
        </div>
        <p
          aria-live="polite"
          className={cn(styles.previewTitle, tone === "gold" && styles.goldText)}
        >
          {selected.name}
        </p>
        {previewing ? (
          <p className={styles.previewSwap}>
            <span>{titles.worn.name}</span>
            <span aria-hidden="true">→</span>
            <strong className={tone === "gold" ? styles.gold : styles.mint}>{selected.name}</strong>
          </p>
        ) : null}
        <p className={styles.previewNote}>
          {previewing
            ? "Everyone in the house sees it once you save."
            : "How your housemates see you."}
        </p>
      </section>

      {suggested && (
        <button
          aria-pressed={selected.key === suggested.key}
          className={cn(styles.suggested, selected.key === suggested.key && styles.picked)}
          onClick={() => onSelect(suggested.key)}
          type="button"
        >
          <span aria-hidden="true" className={styles.iconBox}>
            <ListChecks size={20} strokeWidth={1.75} />
          </span>
          <span className={styles.suggestedBody}>
            <span className={styles.suggestedEyebrow}>Suggested for you</span>
            <span className={styles.suggestedName}>{suggested.name}</span>
            <span className={styles.muted}>{suggested.detail}</span>
          </span>
          {titles.chosenKey === null && (
            <span className={cn(styles.chip, styles.chipMint)}>Wearing</span>
          )}
        </button>
      )}

      {groups.map((group) => (
        <TitleGroup
          current={titles.chosenKey}
          group={group}
          key={group.key}
          level={titles.level}
          onSelect={onSelect}
          selectedKey={selected.key}
        />
      ))}

      <div className={styles.wearBar}>
        {saveError && (
          <p className={styles.saveError} role="alert">
            {saveError}
          </p>
        )}
        <ShinyButton disabled={!previewing || saving} fullWidth onClick={onWear} tone="mint">
          {saving
            ? "Saving…"
            : previewing
              ? `Wear ${selected.name}`
              : `Wearing ${titles.worn.name}`}
        </ShinyButton>
      </div>
    </>
  )
}

function TitleGroup({
  group,
  selectedKey,
  current,
  level,
  onSelect,
}: {
  group: ProgressTitles["groups"][number]
  selectedKey: string
  current: string | null
  level: number
  onSelect: (key: string) => void
}) {
  const headingId = useId()
  const unlocked = group.titles.filter((title) => title.unlocked)
  if (group.key === "rank") {
    return <RankGroup group={group} level={level} onSelect={onSelect} selectedKey={selectedKey} />
  }
  const meta = group.key === "awards" ? `${unlocked.length} won` : `${unlocked.length} unlocked`
  return (
    <section aria-labelledby={headingId} className={styles.section}>
      <div className={styles.sectionHead}>
        <h2 id={headingId}>{group.name}</h2>
        <span>{meta}</span>
      </div>
      <ul className={group.key === "awards" ? styles.awardList : styles.titleGrid}>
        {group.titles.map((title) => (
          <li key={title.key}>
            <TitleCard
              onSelect={onSelect}
              selected={selectedKey === title.key}
              title={title}
              wearing={current === title.key}
              wide={group.key === "awards"}
            />
          </li>
        ))}
      </ul>
    </section>
  )
}

function TitleCard({
  title,
  selected,
  wearing,
  wide,
  onSelect,
}: {
  title: TitleOption
  selected: boolean
  wearing: boolean
  wide: boolean
  onSelect: (key: string) => void
}) {
  const gold = titleTone(title.kind) === "gold"
  const Icon = gold ? medalIcon(title.key.replace(/^award:/, "")) : ListChecks
  if (!title.unlocked) {
    return (
      <div className={cn(styles.titleCard, styles.titleLocked, wide && styles.titleWide)}>
        <span aria-hidden="true" className={styles.iconBox}>
          <Icon size={18} strokeWidth={1.75} />
        </span>
        <span className={styles.titleName}>{title.name}</span>
        <span className={styles.titleDetail}>{title.detail}</span>
        {title.current !== null && title.target !== null && title.target > 1 && (
          <Bar
            fraction={title.current / title.target}
            label={`${title.name} progress`}
            tone="mint"
          />
        )}
      </div>
    )
  }
  return (
    <button
      aria-pressed={selected}
      className={cn(
        styles.titleCard,
        wide && styles.titleWide,
        gold && styles.titleGold,
        selected && styles.picked,
      )}
      onClick={() => onSelect(title.key)}
      type="button"
    >
      <span aria-hidden="true" className={cn(styles.iconBox, gold && styles.iconGold)}>
        <Icon size={18} strokeWidth={1.75} />
      </span>
      {selected && (
        <span aria-hidden="true" className={styles.check}>
          <Check size={14} strokeWidth={2.5} />
        </span>
      )}
      {wearing && !selected && (
        <span className={cn(styles.chip, styles.chipMint, styles.wearing)}>Wearing</span>
      )}
      <span className={cn(styles.titleName, gold && styles.gold)}>{title.name}</span>
      <span className={styles.titleDetail}>{title.detail}</span>
    </button>
  )
}

function RankGroup({
  group,
  level,
  selectedKey,
  onSelect,
}: {
  group: ProgressTitles["groups"][number]
  level: number
  selectedKey: string
  onSelect: (key: string) => void
}) {
  const reached = group.titles.filter((title) => title.unlocked)
  // The ranks reached and the next two; the rest are summed up below.
  const shown = group.titles.slice(0, reached.length + 2)
  const hidden = group.titles.length - shown.length
  const last = group.titles[group.titles.length - 1]
  return (
    <section aria-labelledby="rank-title" className={styles.section}>
      <div className={styles.sectionHead}>
        <h2 id="rank-title">Rank</h2>
        <span>Level {level}</span>
      </div>
      <div className={styles.rankCard}>
        <ol className={styles.rankPath} style={{ "--rank-count": shown.length } as CSSProperties}>
          {shown.map((title, index) => {
            const isCurrent = index === reached.length - 1
            return (
              <li className={styles.rankStep} key={title.key}>
                {title.unlocked ? (
                  <button
                    aria-label={`Wear ${title.name}`}
                    aria-pressed={selectedKey === title.key}
                    className={cn(
                      styles.rankDot,
                      styles.rankReached,
                      isCurrent && styles.rankCurrent,
                      selectedKey === title.key && styles.rankPicked,
                    )}
                    onClick={() => onSelect(title.key)}
                    type="button"
                  />
                ) : (
                  <span aria-hidden="true" className={styles.rankDot} />
                )}
                <span className={cn(styles.rankName, !title.unlocked && styles.faint)}>
                  {title.name}
                </span>
                {!title.unlocked && <span className={styles.rankLevel}>{title.detail}</span>}
              </li>
            )
          })}
        </ol>
        <p className={styles.rankNote}>Earned ranks are titles too. Tap one to wear it.</p>
        {hidden > 0 && last && (
          <p className={styles.rankNote}>
            {hidden} more {hidden === 1 ? "rank" : "ranks"} up to {last.name}
          </p>
        )}
      </div>
    </section>
  )
}
