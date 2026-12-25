"use client"

import { Check, ChevronLeft, ListChecks, Lock } from "lucide-react"
import { type CSSProperties, type KeyboardEvent, useEffect, useId, useRef } from "react"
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
  medalTierLabel,
  tierDots,
  titleTone,
} from "@/lib/progress/medals"
import { cn } from "@/lib/utils"
import { AvatarRing } from "./avatar-ring"
import { MedalArt } from "./medal-art"
import { ShinyButton } from "./shiny-button"
import styles from "./trophy-case-view.module.css"

export type TrophyTab = "medals" | "titles"

const TABS: readonly TrophyTab[] = ["medals", "titles"]

export type LoadState = "loading" | "error" | "ready"

/**
 * A title picked in the picker (not yet worn). A null key is "Suggested for you": wear whatever is
 * suggested, following it as it changes.
 */
export type TitleSelection = { key: string | null }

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
  /** Each tab loads on its own, so one failing leaves the other usable. */
  state: Record<TrophyTab, LoadState>
  onRetry: (tab: TrophyTab) => void
  /** Null shows what is worn. */
  selection: TitleSelection | null
  /** A title key, or null for "Suggested for you". */
  onSelect: (key: string | null) => void
  /** Wears the selected title. */
  onWear: () => void
  saving: boolean
  saveError: string | null
}

/** Trophy case (Figma 473:2 / 476:2): a back-button screen with Medals and Titles tabs. */
export function TrophyCaseView(props: TrophyCaseViewProps) {
  const { theme, tab, onTab, onBack, viewerName, trophy, titles, state } = props
  const baseId = useId()
  const tabRefs = useRef<Partial<Record<TrophyTab, HTMLButtonElement | null>>>({})
  const tabId = (key: TrophyTab) => `${baseId}-tab-${key}`
  const panelId = (key: TrophyTab) => `${baseId}-panel-${key}`
  const onTabKey = (event: KeyboardEvent<HTMLDivElement>) => {
    const index = TABS.indexOf(tab)
    const next =
      event.key === "ArrowRight"
        ? TABS[(index + 1) % TABS.length]
        : event.key === "ArrowLeft"
          ? TABS[(index - 1 + TABS.length) % TABS.length]
          : event.key === "Home"
            ? TABS[0]
            : event.key === "End"
              ? TABS[TABS.length - 1]
              : null
    if (!next) return
    event.preventDefault()
    onTab(next)
    tabRefs.current[next]?.focus()
  }
  const unlockedTitles = titles
    ? new Set(
        titles.groups.flatMap((group) =>
          group.titles.filter((title) => title.unlocked).map((title) => title.key),
        ),
      ).size
    : null
  // The wear bar shows only while there is something to save: the "Wearing" chips already show
  // the current title. It stays up while a save is in flight.
  const pick =
    tab === "titles" && state.titles === "ready" && titles
      ? titlePick(titles, props.selection)
      : null
  const showWearBar = pick !== null && (pick.previewing || props.saving)
  return (
    <div className={cn(styles.screen, theme === "dark" ? styles.dark : styles.light)}>
      <main
        aria-busy={state[tab] === "loading"}
        className={cn(styles.scroll, showWearBar && styles.scrollWithBar)}
        data-scroll-container
      >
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

        <div aria-label="Trophy case" className={styles.tabs} onKeyDown={onTabKey} role="tablist">
          {TABS.map((key) => (
            <TabButton
              active={tab === key}
              controls={panelId(key)}
              count={key === "medals" ? (trophy?.earnedCount ?? null) : unlockedTitles}
              id={tabId(key)}
              key={key}
              label={key === "medals" ? "Medals" : "Titles"}
              onClick={() => onTab(key)}
              ref={(button) => {
                tabRefs.current[key] = button
              }}
            />
          ))}
        </div>

        {TABS.map((key) => (
          <div
            aria-labelledby={tabId(key)}
            hidden={tab !== key}
            id={panelId(key)}
            key={key}
            role="tabpanel"
          >
            {tab !== key ? null : state[key] === "error" ? (
              <section className={styles.errorCard} role="alert">
                <p className={styles.errorTitle}>
                  {key === "medals"
                    ? "We couldn’t load your medals."
                    : "We couldn’t load your titles."}
                </p>
                <p className={styles.muted}>Check your connection and try again.</p>
                <ShinyButton onClick={() => props.onRetry(key)}>Try again</ShinyButton>
              </section>
            ) : key === "medals" && state.medals === "ready" && trophy ? (
              <MedalsTab trophy={trophy} />
            ) : key === "titles" && state.titles === "ready" && titles ? (
              <TitlesTab {...props} titles={titles} />
            ) : (
              <div aria-label="Loading trophy case" className={styles.skeleton} role="status">
                <div className={cn(styles.shimmer, styles.skeletonCabinet)} />
                <div className={cn(styles.shimmer, styles.skeletonRow)} />
                <div className={cn(styles.shimmer, styles.skeletonRow)} />
              </div>
            )}
          </div>
        ))}
      </main>
      {showWearBar && pick && (
        <div className={styles.wearBar}>
          <div className={styles.wearInner}>
            {props.saveError && (
              <p className={styles.saveError} role="alert">
                {props.saveError}
              </p>
            )}
            <div className="bar-buttons">
              <ShinyButton disabled={props.saving} fullWidth onClick={props.onWear} tone="mint">
                {props.saving ? "Saving…" : `Wear ${pick.selected.name}`}
              </ShinyButton>
            </div>
          </div>
        </div>
      )}
    </div>
  )
}

function TabButton({
  active,
  id,
  controls,
  label,
  count,
  onClick,
  ref,
}: {
  active: boolean
  id: string
  controls: string
  label: string
  count: number | null
  onClick: () => void
  ref: (button: HTMLButtonElement | null) => void
}) {
  return (
    <button
      aria-controls={controls}
      aria-selected={active}
      className={cn(styles.tab, active && styles.tabActive)}
      id={id}
      onClick={onClick}
      ref={ref}
      role="tab"
      tabIndex={active ? 0 : -1}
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
                      <span aria-label={medalTierLabel(item)} className={styles.dots} role="img">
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

/** The pick, or what is worn: a title key, or null while wearing the suggestion automatically. */
function titlePick(titles: ProgressTitles, selection: TitleSelection | null) {
  const option = selection?.key ? findTitle(titles, selection.key) : null
  const pickedKey =
    selection && (selection.key === null || option) ? selection.key : titles.chosenKey
  // Switching between the suggestion and an explicit pick is a change even when the title is the
  // same one: it decides whether the title follows the suggestion.
  const previewing = pickedKey !== titles.chosenKey
  const selected: WornTitle = !previewing
    ? titles.worn
    : pickedKey === null || !option
      ? titles.suggested
      : { key: option.key, name: option.name, kind: option.kind }
  return { pickedKey, previewing, selected }
}

function TitlesTab({
  titles,
  viewerName,
  face,
  rankTier,
  selection,
  onSelect,
  saving,
}: TrophyCaseViewProps & { titles: ProgressTitles }) {
  const { pickedKey, previewing, selected } = titlePick(titles, selection)
  const sameTitle = selected.key === titles.worn.key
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
        {previewing && !sameTitle ? (
          <p className={styles.previewSwap}>
            <span>{titles.worn.name}</span>
            <span aria-hidden="true">→</span>
            <strong className={tone === "gold" ? styles.gold : styles.mint}>{selected.name}</strong>
          </p>
        ) : null}
        <p className={styles.previewNote}>
          {!previewing
            ? "How your housemates see you."
            : !sameTitle
              ? "Everyone in the house sees it once you save."
              : pickedKey === null
                ? "Your title will follow the suggestion as it changes."
                : "Your title will stay put when the suggestion changes."}
        </p>
      </section>

      {suggested && (
        <button
          aria-pressed={pickedKey === null}
          className={cn(styles.suggested, pickedKey === null && styles.picked)}
          disabled={saving}
          onClick={() => onSelect(null)}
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
          // A pick while a save is pending would be dropped when the save lands.
          disabled={saving}
          group={group}
          key={group.key}
          level={titles.level}
          onSelect={onSelect}
          selectedKey={pickedKey}
        />
      ))}
    </>
  )
}

function TitleGroup({
  group,
  selectedKey,
  current,
  level,
  disabled,
  onSelect,
}: {
  group: ProgressTitles["groups"][number]
  selectedKey: string | null
  current: string | null
  level: number
  disabled: boolean
  onSelect: (key: string) => void
}) {
  const headingId = useId()
  const unlocked = group.titles.filter((title) => title.unlocked)
  if (group.key === "rank") {
    return (
      <RankGroup
        disabled={disabled}
        group={group}
        level={level}
        onSelect={onSelect}
        selectedKey={selectedKey}
      />
    )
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
              disabled={disabled}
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
  disabled,
  onSelect,
}: {
  title: TitleOption
  selected: boolean
  wearing: boolean
  wide: boolean
  disabled: boolean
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
      disabled={disabled}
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
  disabled,
  onSelect,
}: {
  group: ProgressTitles["groups"][number]
  level: number
  selectedKey: string | null
  disabled: boolean
  onSelect: (key: string) => void
}) {
  const scrollRef = useRef<HTMLDivElement>(null)
  const reached = group.titles.filter((title) => title.unlocked)
  // When the path scrolls (all ten ranks on a narrow phone), start with the current rank in view.
  useEffect(() => {
    const scroller = scrollRef.current
    const current = scroller?.querySelector<HTMLElement>("[data-current]")
    if (!scroller || !current || scroller.scrollWidth <= scroller.clientWidth) return
    const offset = current.getBoundingClientRect().left - scroller.getBoundingClientRect().left
    scroller.scrollLeft += offset - (scroller.clientWidth - current.offsetWidth) / 2
  }, [])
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
        <div className={styles.rankScroll} ref={scrollRef}>
          <ol className={styles.rankPath} style={{ "--rank-count": shown.length } as CSSProperties}>
            {shown.map((title, index) => {
              const isCurrent = index === reached.length - 1
              return (
                <li
                  className={styles.rankStep}
                  data-current={isCurrent || undefined}
                  key={title.key}
                >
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
                      disabled={disabled}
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
        </div>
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
