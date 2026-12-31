"use client"

import { ChevronRight, Crown, Lock, Plus, Shield } from "lucide-react"
import {
  type CSSProperties,
  type KeyboardEvent,
  type ReactNode,
  useLayoutEffect,
  useRef,
  useState,
} from "react"
import { BottomNav, type NavKey } from "@/components/chore-sync/bottom-nav"
import type {
  ProgressHousehold,
  ProgressMe,
  ProgressQuests,
  ProgressTrophyCase,
  ProgressWalls,
  RankTier,
} from "@/lib/progress/api"
import { medalIcon, medalTierLabel, titleTone, trophyPreview } from "@/lib/progress/medals"
import type { SeenValues } from "@/lib/progress/last-seen"
import { useProgressMoments } from "@/lib/progress/moments-context"
import { useCountUp, useFillFrom } from "@/lib/progress/motion"
import {
  closesLabel,
  WEEK_CLOSES,
  faceFor,
  formatThousands,
  headerEyebrow,
  heroCopy,
  historyCells,
  houseCard,
  initialOf,
  isNewMember,
  othersLine,
  levelCard,
  orbRow,
  rankingLayout,
  recordTiles,
  ringLabel,
  ringProgress,
  type RankedMember,
} from "@/lib/progress/view-model"
import { cn } from "@/lib/utils"
import { AvatarRing } from "./avatar-ring"
import { MedalArt } from "./medal-art"
import { QuestsSection } from "./quests/quests-card"
import { Orb } from "./orb"
import { ShinyButton } from "./shiny-button"
import { WallsSection } from "./walls-section"
import styles from "./progress-screen-view.module.css"

type ProgressScreenState = "loading" | "error" | "ready"

/** The three views under the header. Local state only: switching adds no history entry. */
export type ProgressTab = "week" | "trophies" | "history"

const PROGRESS_TABS: readonly { value: ProgressTab; label: string }[] = [
  { value: "week", label: "This week" },
  { value: "trophies", label: "Trophies" },
  { value: "history", label: "History" },
]

export interface ProgressScreenViewProps {
  theme: "light" | "dark"
  state: ProgressScreenState
  householdName: string
  timeZone: string
  viewerId: string | null
  viewerName: string
  me: ProgressMe | null
  household: ProgressHousehold | null
  /** A member's colour token (calendar colours by join order). */
  colorFor: (userId: string) => string
  /** The values last seen, so fills animate from there (empty: from 0). */
  seen: SeenValues
  /** First open this session: sections rise in. */
  animateEntrance: boolean
  onRetry: () => void
  onOpenProfile: () => void
  onNavigate: (destination: NavKey) => void
  /** The viewer's medals for the trophy row; null hides it (loading, failed or older backend). */
  trophy?: ProgressTrophyCase | null
  onOpenTrophyCase?: () => void
  /** Opens a housemate's card from the ranking. */
  onOpenMember?: (member: RankedMember) => void
  /** Last month's walls; null hides them (loading, failed, or an older backend). */
  walls?: ProgressWalls | null
  onOpenHallOfFame?: () => void
  /** A solo home's "Invite a housemate" (the existing invite flow); absent when you can't invite. */
  onInvite?: () => void
  /** The viewer's weekly quests; null hides the section (loading, failed or an older backend). */
  quests?: ProgressQuests | null
  /** The tab shown; without it the view keeps its own, starting on "This week". */
  tab?: ProgressTab
  onTabChange?: (tab: ProgressTab) => void
}

export function ProgressScreenView(props: ProgressScreenViewProps) {
  const { theme, state, me, household } = props
  const [ownTab, setOwnTab] = useState<ProgressTab>("week")
  const tab = props.tab ?? ownTab
  const onTabChange = props.onTabChange ?? setOwnTab
  const ready = state === "ready" && me && household
  // The entrance rise once ready: the header and switcher first, then ReadyContent from 2.
  const headRise = (position: number) =>
    ready && props.animateEntrance
      ? {
          className: styles.rise,
          style: { "--rise-delay": `${position * 50}ms` } as CSSProperties,
        }
      : {}
  return (
    <div className={cn(styles.screen, theme === "dark" ? styles.dark : styles.light)}>
      <main aria-busy={state === "loading"} className={styles.scroll} data-scroll-container>
        <span aria-hidden="true" className={styles.atmosphereCyan} />
        <span aria-hidden="true" className={styles.atmosphereOrb} />
        {/* The header and switcher stay mounted from loading to ready, so a tab focused while
            loading keeps its focus. */}
        <Section {...headRise(0)}>
          <Header {...props} me={me} />
        </Section>
        <Section {...headRise(1)}>
          <TabSwitcher onChange={onTabChange} tab={tab} />
        </Section>
        {ready ? (
          <ReadyContent {...props} household={household} me={me} tab={tab} />
        ) : (
          // Loading and failure look the same on every tab.
          <TabPanel tab={tab}>
            {state === "error" ? <ErrorCard onRetry={props.onRetry} /> : <Skeleton />}
          </TabPanel>
        )}
      </main>
      <BottomNav active="progress" navigate={props.onNavigate} theme={theme} />
    </div>
  )
}

// ---- Header --------------------------------------------------------------------------------

function Header({
  householdName,
  me,
  viewerId,
  viewerName,
  colorFor,
  seen,
  onOpenProfile,
}: ProgressScreenViewProps) {
  const weekStart = me?.thisWeek.weekStart
  return (
    <header className={styles.header}>
      <p className={styles.eyebrow}>
        {weekStart ? headerEyebrow(householdName, weekStart) : householdName.toUpperCase()}
      </p>
      <h1 className={styles.title}>Progress.</h1>
      <p className={styles.subtitle}>{WEEK_CLOSES}.</p>
      {me && (
        <HeaderRing
          counted={me.thisWeek.counted}
          done={me.thisWeek.done}
          face={faceFor(viewerId ? colorFor(viewerId) : null)}
          from={seen.ring ?? 0}
          initial={initialOf(viewerName || "?")}
          onOpen={onOpenProfile}
          tier={me.rankTier ?? 0}
        />
      )}
    </header>
  )
}

// ---- Tabs ----------------------------------------------------------------------------------

const tabId = (tab: ProgressTab) => `progress-tab-${tab}`
const panelId = (tab: ProgressTab) => `progress-panel-${tab}`

/** Insights' segmented control on Progress's tokens, as tabs: arrows, Home and End move. */
function TabSwitcher({
  tab,
  onChange,
}: {
  tab: ProgressTab
  onChange: (tab: ProgressTab) => void
}) {
  const list = useRef<HTMLDivElement>(null)
  const select = (next: ProgressTab) => {
    onChange(next)
    list.current?.querySelector<HTMLButtonElement>(`#${tabId(next)}`)?.focus()
  }
  const onKeyDown = (event: KeyboardEvent<HTMLDivElement>) => {
    const index = PROGRESS_TABS.findIndex((option) => option.value === tab)
    const last = PROGRESS_TABS.length - 1
    const next =
      event.key === "ArrowRight"
        ? index === last
          ? 0
          : index + 1
        : event.key === "ArrowLeft"
          ? index === 0
            ? last
            : index - 1
          : event.key === "Home"
            ? 0
            : event.key === "End"
              ? last
              : null
    if (next === null) return
    event.preventDefault()
    select(PROGRESS_TABS[next].value)
  }
  return (
    <div
      aria-label="Progress"
      className={styles.tabs}
      onKeyDown={onKeyDown}
      ref={list}
      role="tablist"
    >
      {PROGRESS_TABS.map((option) => {
        const selected = option.value === tab
        return (
          <button
            aria-controls={panelId(option.value)}
            aria-selected={selected}
            className={styles.tab}
            id={tabId(option.value)}
            key={option.value}
            onClick={() => onChange(option.value)}
            role="tab"
            tabIndex={selected ? 0 : -1}
            type="button"
          >
            {option.label}
          </button>
        )
      })}
    </div>
  )
}

function TabPanel({ tab, children }: { tab: ProgressTab; children: ReactNode }) {
  return (
    <div aria-labelledby={tabId(tab)} id={panelId(tab)} role="tabpanel">
      {children}
    </div>
  )
}

function HeaderRing({
  counted,
  done,
  face,
  from,
  initial,
  onOpen,
  tier,
}: {
  counted: number
  done: number
  face: readonly [string, string]
  from: number
  initial: string
  onOpen: () => void
  tier: RankTier
}) {
  const shown = useFillFrom(ringProgress(counted, done), from)
  // Pulses once when an on-time completion's "+N" arrives (Phase 4).
  const { pulseTick } = useProgressMoments()
  // Only ticks that arrive while this ring is mounted pulse; an earlier completion doesn't replay.
  const [mountedTick] = useState(pulseTick)
  return (
    <button
      aria-label={ringLabel(counted, done)}
      className={styles.headerRing}
      data-progress-ring=""
      onClick={onOpen}
      type="button"
    >
      <AvatarRing colors={face} initial={initial} label="" progress={shown} size={48} tier={tier} />
      {pulseTick > mountedTick && (
        <span aria-hidden="true" className={styles.ringPulse} data-pg-motion="" key={pulseTick} />
      )}
    </button>
  )
}

// ---- Ready ---------------------------------------------------------------------------------

function ReadyContent(
  props: ProgressScreenViewProps & {
    me: ProgressMe
    household: ProgressHousehold
    tab: ProgressTab
  },
) {
  const { me, household, viewerId, colorFor, seen, timeZone, animateEntrance, tab } = props
  const house = houseCard(household)
  const ranking = rankingLayout(household, viewerId, colorFor)
  let index = 2 // after the header and switcher
  const rise = () => ({
    className: animateEntrance ? styles.rise : undefined,
    style: animateEntrance ? ({ "--rise-delay": `${index++ * 50}ms` } as CSSProperties) : undefined,
  })
  const wallsShown = Boolean(props.walls) && !house.solo
  const hasHistory = me.history.length > 0

  return (
    <>
      <TabPanel tab={tab}>
        {tab === "week" && (
          <>
            <Section {...rise()}>
              <StreakHero streak={me.streak} />
            </Section>
            <div className={styles.cards}>
              <Section {...rise()}>
                <HouseCardView from={seen.house ?? 0} household={household} />
              </Section>
            </div>
            {props.quests && (
              <Section {...rise()}>
                <QuestsSection quests={props.quests} timeZone={timeZone} />
              </Section>
            )}
            {/* A solo home: "Better together" in place of the ranking (Figma 487:6). */}
            {house.solo && (
              <Section {...rise()}>
                <div className={styles.inviteWrap}>
                  <InviteCard
                    face={faceFor(viewerId ? colorFor(viewerId) : null)}
                    initial={initialOf(props.viewerName || "?")}
                    onInvite={props.onInvite}
                  />
                </div>
              </Section>
            )}
            {!house.solo && isNewMember(me) && (
              <Section {...rise()}>
                <section aria-labelledby="progress-week-title" className={styles.section}>
                  <div className={styles.sectionHead}>
                    <h2 id="progress-week-title">This week</h2>
                    <span>{closesLabel(household.thisWeek.closesAt, timeZone)}</span>
                  </div>
                  <EmptyCard
                    body={`Finish your first chore and you’ll show up next to ${othersLine(household, viewerId)}.`}
                    title="You’re not on the board yet"
                  />
                </section>
              </Section>
            )}
            {!house.solo && !isNewMember(me) && ranking.kind !== "hidden" && (
              <Section {...rise()}>
                <section aria-labelledby="progress-week-title" className={styles.section}>
                  <div className={styles.sectionHead}>
                    <h2 id="progress-week-title">This week</h2>
                    <span>{closesLabel(household.thisWeek.closesAt, timeZone)}</span>
                  </div>
                  {ranking.kind === "podium" && (
                    <Podium members={ranking.podium} onOpen={props.onOpenMember} />
                  )}
                  {ranking.rows.length > 0 && (
                    <ol className={styles.rows}>
                      {ranking.rows.map((member) => (
                        <RankRow key={member.userId} member={member} onOpen={props.onOpenMember} />
                      ))}
                    </ol>
                  )}
                </section>
              </Section>
            )}
          </>
        )}
        {tab === "trophies" && (
          <>
            <div className={styles.cards}>
              <Section {...rise()}>
                <LevelCardView from={seen} me={me} />
              </Section>
            </div>
            {props.trophy && (
              <Section {...rise()}>
                <TrophyRow onOpen={props.onOpenTrophyCase} trophy={props.trophy} />
              </Section>
            )}
            {hasHistory && (
              <Section {...rise()}>
                <Records me={me} />
              </Section>
            )}
          </>
        )}
        {tab === "history" &&
          (!wallsShown && !hasHistory ? (
            // Nothing closed yet and no walls (a new home, or a solo one): one quiet line.
            <p className={styles.tabEmpty}>Your weeks show up here once your first one closes.</p>
          ) : (
            <>
              {wallsShown && props.walls && (
                <Section {...rise()}>
                  <WallsSection
                    colorFor={colorFor}
                    onOpenHallOfFame={props.onOpenHallOfFame}
                    timeZone={timeZone}
                    walls={props.walls}
                  />
                </Section>
              )}
              <Section {...rise()}>
                <History me={me} />
              </Section>
            </>
          ))}
      </TabPanel>
    </>
  )
}

function Section({
  className,
  style,
  children,
}: {
  className?: string
  style?: CSSProperties
  children: ReactNode
}) {
  return (
    <div className={className} style={style}>
      {children}
    </div>
  )
}

// ---- Streak hero ---------------------------------------------------------------------------

function StreakHero({ streak }: { streak: ProgressMe["streak"] }) {
  const row = orbRow(streak.current)
  const copy = heroCopy(streak)
  const scroller = useRef<HTMLDivElement>(null)
  const currentRef = useRef<HTMLDivElement>(null)

  // Centre the current orb before first paint; the row then scroll-snaps by hand.
  useLayoutEffect(() => {
    const container = scroller.current
    const current = currentRef.current
    if (!container || !current) return
    container.scrollLeft = current.offsetLeft - (container.clientWidth - current.offsetWidth) / 2
  }, [row.currentIndex])

  return (
    <section aria-label="Your streak" className={styles.hero}>
      <div className={styles.orbs}>
        {/* Scrolls sideways, so keyboard users can focus it and scroll with the arrow keys. */}
        <div
          aria-label="Streak levels"
          className={styles.orbRow}
          ref={scroller}
          role="group"
          tabIndex={0}
        >
          {row.cells.map((cell, index) => {
            const isCurrent = index === row.currentIndex
            return (
              <div
                aria-label={`${cell.label}, ${cell.weeks} ${cell.weeks === 1 ? "week" : "weeks"}, ${
                  row.empty && isCurrent ? "not lit yet" : cell.state
                }`}
                className={cn(
                  styles.orbCell,
                  isCurrent && styles.orbCellCurrent,
                  row.empty && isCurrent && styles.orbCellEmpty,
                )}
                key={cell.orb}
                ref={isCurrent ? currentRef : undefined}
                role="img"
              >
                <Orb
                  label=""
                  name={cell.orb}
                  size={isCurrent ? 150 : 86}
                  state={row.empty ? "locked" : cell.state}
                />
                {!isCurrent && (
                  <span className={styles.orbCaption}>
                    <span>{cell.label}</span>
                    <span>
                      {cell.weeks} {cell.weeks === 1 ? "week" : "weeks"}
                    </span>
                  </span>
                )}
              </div>
            )
          })}
        </div>
      </div>
      {copy.eyebrow && <p className={styles.heroEyebrow}>{copy.eyebrow}</p>}
      <h2 className={styles.heroTitle}>{copy.title}</h2>
      {copy.next && <p className={styles.heroNext}>{copy.next}</p>}
      <div className={styles.pills}>
        <span className={styles.pill}>
          {copy.shields.count > 0 ? (
            <span aria-hidden="true" className={styles.shieldIcons}>
              {Array.from({ length: copy.shields.count }, (_, i) => (
                <Shield key={i} size={15} strokeWidth={1.75} />
              ))}
            </span>
          ) : (
            <Shield aria-hidden="true" size={15} strokeWidth={1.75} />
          )}
          {copy.shields.label}
        </span>
        {copy.best && (
          <span className={cn(styles.pill, styles.goldPill)}>
            <Crown aria-hidden="true" size={15} strokeWidth={1.75} />
            {copy.best}
          </span>
        )}
      </div>
    </section>
  )
}

// ---- Level card ----------------------------------------------------------------------------

function LevelCardView({ me, from }: { me: ProgressMe; from: SeenValues }) {
  const card = levelCard(me)
  const fill = useFillFrom(card.fraction, from.level ?? 0)
  const points = useCountUp(me.totalPoints, from.points ?? null)
  return (
    <section aria-label="Level" className={styles.card}>
      <div className={styles.levelRow}>
        <div>
          <p className={styles.cardEyebrow}>{card.rank}</p>
          <p className={styles.levelTitle}>{card.level}</p>
        </div>
        {card.title ? (
          <div className={styles.nextRank}>
            <span>Your title</span>
            <strong className={titleTone(card.title.kind) === "gold" ? styles.gold : undefined}>
              {card.title.name}
            </strong>
          </div>
        ) : (
          card.nextRank && (
            <div className={styles.nextRank}>
              <span>Next rank</span>
              <strong>{card.nextRank}</strong>
            </div>
          )
        )}
      </div>
      <Bar fraction={fill} label={`Level progress ${Math.round(card.fraction * 100)}%`} />
      <div className={styles.cardMeta}>
        <span>{formatThousands(Math.round(points))} points earned</span>
        <span className={styles.mint}>{card.toNext}</span>
      </div>
    </section>
  )
}

function Bar({ fraction, label, goal }: { fraction: number; label: string; goal?: number }) {
  return (
    <div
      aria-label={label}
      aria-valuemax={100}
      aria-valuemin={0}
      aria-valuenow={Math.round(fraction * 100)}
      className={styles.bar}
      role="progressbar"
    >
      <span className={styles.barFill} style={{ width: `${fraction * 100}%` }} />
      {goal !== undefined && (
        <span aria-hidden="true" className={styles.goalMarker} style={{ left: `${goal * 100}%` }} />
      )}
    </div>
  )
}

// ---- House card ----------------------------------------------------------------------------

function HouseCardView({ household, from }: { household: ProgressHousehold; from: number }) {
  const card = houseCard(household)
  const fill = useFillFrom(card.fraction, from)
  return (
    <section aria-label="House streak" className={styles.card}>
      <div className={styles.houseRow}>
        <Orb label="" name="house" size={76} state={card.stage === "seed" ? "locked" : "earned"} />
        <div className={styles.houseText}>
          <p className={cn(styles.cardEyebrow, styles.gold)}>{card.eyebrow}</p>
          <p className={styles.houseTitle}>{card.title}</p>
          <p className={styles.houseMeta}>
            <span>{card.stageLabel}</span>
            {card.shield && (
              <>
                <span aria-hidden="true" className={styles.dot} />
                <span>{card.shield}</span>
              </>
            )}
          </p>
        </div>
      </div>
      <hr className={styles.divider} />
      <div className={styles.weekHead}>
        <span className={cn(styles.status, !card.onTrack && styles.behind)}>
          <span aria-hidden="true" className={styles.statusDot} />
          {card.status}
        </span>
        <span className={styles.mint}>{card.percent}</span>
      </div>
      <Bar
        fraction={fill}
        goal={household.thisWeek.goal}
        label={`House this week ${card.percent}`}
      />
      <div className={styles.cardMeta}>
        <span>{card.helper}</span>
        <span className={styles.gold}>Goal {Math.round(household.thisWeek.goal * 100)}%</span>
      </div>
    </section>
  )
}

// ---- Ranking -------------------------------------------------------------------------------

function Face({ member, size, first }: { member: RankedMember; size: number; first?: boolean }) {
  return (
    <span
      aria-hidden="true"
      className={cn(styles.face, first && styles.faceFirst)}
      style={
        {
          "--face-size": `${size}px`,
          "--face-a": member.face[0],
          "--face-b": member.face[1],
        } as CSSProperties
      }
    >
      {member.initial}
    </span>
  )
}

function YouChip() {
  return <span className={styles.you}>You</span>
}

/** 2-1-3 with steps rising from the floor, 1st last; avatars drop on after. */
function Podium({
  members,
  onOpen,
}: {
  members: RankedMember[]
  onOpen?: (member: RankedMember) => void
}) {
  const order = [members[1], members[0], members[2]].filter(Boolean) as RankedMember[]
  return (
    <ol aria-label="Top three" className={styles.podium}>
      {order.map((member) => {
        const place = member.rank
        const first = place === 1
        const stepDelay = ({ 1: 160, 2: 80, 3: 0 } as Record<number, number>)[place] ?? 0
        return (
          <li
            className={cn(styles.podiumSpot, styles[`place${place}` as keyof typeof styles])}
            key={member.userId}
          >
            <div
              className={styles.podiumMember}

              style={{ "--drop-delay": `${stepDelay + 240}ms` } as CSSProperties}
            >
              {first && <Crown aria-hidden="true" className={styles.crown} size={22} />}
              {onOpen ? (
                <button
                  aria-label={`Open ${member.name}'s card`}
                  className={styles.faceButton}
                  onClick={() => onOpen(member)}
                  type="button"
                >
                  <Face first={first} member={member} size={first ? 66 : 54} />
                </button>
              ) : (
                <Face first={first} member={member} size={first ? 66 : 54} />
              )}
              <span className={styles.podiumName}>
                <span className={styles.nameText}>{member.name}</span>
                {member.isYou && <YouChip />}
              </span>
              <span className={cn(styles.podiumPoints, first && styles.gold)}>
                {member.points}
                <small>pts</small>
              </span>
              <span className={styles.onTime}>{member.onTime}</span>
            </div>
            <div
              aria-label={`Place ${place}`}
              className={cn(styles.step, first && styles.stepFirst)}

              style={{ "--step-delay": `${stepDelay}ms` } as CSSProperties}
            >
              {place}
            </div>
          </li>
        )
      })}
    </ol>
  )
}

function RankRow({
  member,
  onOpen,
}: {
  member: RankedMember
  onOpen?: (member: RankedMember) => void
}) {
  const body = (
    <>
      <span className={styles.rowRank}>{member.rank}</span>
      <Face member={member} size={38} />
      <span className={styles.rowWho}>
        <span className={styles.rowName}>
          <span className={styles.nameText}>{member.name}</span>
          {member.isYou && <YouChip />}
        </span>
        {member.title && (
          <span
            className={cn(styles.rowTitle, titleTone(member.title.kind) === "gold" && styles.gold)}
          >
            {member.title.name}
          </span>
        )}
      </span>
      <span className={styles.rowScore}>
        <span className={styles.rowPoints}>
          {member.points}
          <small>pts</small>
        </span>
        <span className={styles.onTime}>{member.onTime}</span>
      </span>
    </>
  )
  return (
    <li className={styles.row}>
      {onOpen ? (
        // Named by its content (rank, name, title, points, on time); it opens their card.
        <button
          aria-haspopup="dialog"
          className={styles.rowButton}
          onClick={() => onOpen(member)}
          type="button"
        >
          {body}
        </button>
      ) : (
        body
      )}
    </li>
  )
}

// ---- Trophy case row -----------------------------------------------------------------------

function TrophyRow({ trophy, onOpen }: { trophy: ProgressTrophyCase; onOpen?: () => void }) {
  const preview = trophyPreview(trophy)
  const seeAll = onOpen && (
    <button className={styles.trophyLink} onClick={onOpen} type="button">
      See all medals and titles
      <ChevronRight aria-hidden="true" size={16} strokeWidth={2} />
    </button>
  )
  return (
    <section aria-labelledby="progress-trophy-title" className={styles.section}>
      <div className={styles.sectionHead}>
        <h2 id="progress-trophy-title">Trophy case</h2>
        <span>{preview.countLabel}</span>
      </div>
      {trophy.earnedCount === 0 ? (
        <>
          <FirstMedalCard trophy={trophy} />
          {seeAll}
        </>
      ) : (
        <div className={styles.card}>
          <ul className={styles.trophyRow}>
            {preview.earned.map((medal) => (
              <li className={styles.trophyItem} key={medal.key}>
                <MedalArt icon={medalIcon(medal.key)} size={56} />
                <span className={styles.trophyName}>{medal.name}</span>
                <span className={styles.trophyTier}>
                  {medal.maxTier > 1 ? `Tier ${medal.tier}` : medalTierLabel(medal)}
                </span>
              </li>
            ))}
            {preview.next && (
              <li className={styles.trophyItem}>
                <MedalArt className={styles.trophyLocked} icon={Lock} locked size={56} />
                <span className={cn(styles.trophyName, styles.faint)}>{preview.next.name}</span>
                <span className={styles.trophyTier}>Next</span>
              </li>
            )}
          </ul>
          {seeAll}
        </div>
      )}
    </section>
  )
}

// ---- History -------------------------------------------------------------------------------

function History({ me }: { me: ProgressMe }) {
  const cells = historyCells(me.history, me.thisWeek)
  return (
    <section aria-labelledby="progress-history-title" className={styles.section}>
      <div className={styles.sectionHead}>
        <h2 id="progress-history-title">Your history</h2>
        <span>LAST 12 WEEKS</span>
      </div>
      {me.history.length === 0 ? (
        <EmptyCard
          body="Each week you finish shows up here as a dot: clean, shield used, missed or week off."
          title="Your history starts this week"
        />
      ) : (
        <div className={styles.card}>
          <ol aria-label="Last 12 weeks" className={styles.weeks}>
            {cells.map((cell) => (
              <li
                aria-label={`Week of ${cell.weekStart}: ${cell.spoken}`}
                className={cn(styles.week, styles[`week_${cell.kind}` as keyof typeof styles])}
                data-week={cell.kind}
                key={cell.weekStart}
                style={
                  cell.kind === "now" ? ({ "--fill": cell.fill ?? 0 } as CSSProperties) : undefined
                }
              >
                {cell.kind === "shield" && (
                  <Shield aria-hidden="true" className={styles.weekIcon} strokeWidth={2.4} />
                )}
              </li>
            ))}
          </ol>
          <ul aria-label="Legend" className={styles.legend}>
            <li>
              <span className={cn(styles.key, styles.week_clean)} />
              Clean
            </li>
            <li>
              <span className={cn(styles.key, styles.week_shield)} data-legend="shield">
                <Shield aria-hidden="true" className={styles.weekIcon} strokeWidth={2.6} />
              </span>
              Shield used
            </li>
            <li>
              <span className={cn(styles.key, styles.week_missed)} />
              Missed
            </li>
            <li>
              <span className={cn(styles.key, styles.week_off)} />
              Week off
            </li>
            <li>
              <span
                className={cn(styles.key, styles.week_now)}
                style={{ "--fill": 0.5 } as CSSProperties}
              />
              This week
            </li>
          </ul>
        </div>
      )}
    </section>
  )
}

// ---- Records -------------------------------------------------------------------------------

/** The records tiles, in their own card on the Trophies tab (they used to close the history). */
function Records({ me }: { me: ProgressMe }) {
  return (
    <section aria-labelledby="progress-records-title" className={styles.section}>
      <div className={styles.sectionHead}>
        <h2 id="progress-records-title">Records</h2>
      </div>
      <div className={styles.card}>
        <dl className={styles.records}>
          {recordTiles(me.records).map((tile) => (
            <div key={tile.label}>
              <dt>
                {tile.label}
                {tile.record && <span className={styles.recordTag}>Record</span>}
              </dt>
              <dd>
                <span className={cn(styles.recordValue, tile.record && styles.gold)}>
                  {tile.value}
                </span>
                {tile.unit && <span className={styles.recordUnit}>{tile.unit}</span>}
              </dd>
            </div>
          ))}
        </dl>
      </div>
    </section>
  )
}

// ---- Solo and first-week states ------------------------------------------------------------

function EmptyCard({ title, body, art }: { title: string; body: string; art?: ReactNode }) {
  return (
    <div className={styles.emptyCard}>
      {art}
      <div>
        <p className={styles.emptyTitle}>{title}</p>
        <p className={styles.emptyBody}>{body}</p>
      </div>
    </div>
  )
}

/** No medal yet: the closest one, and how to earn it (Figma 487:854). */
function FirstMedalCard({ trophy }: { trophy: ProgressTrophyCase }) {
  const closest = trophy.closestToNext[0]
  const locked = trophy.stillToEarn[0]
  const body = closest
    ? `${closest.name}: ${closest.current} of ${closest.target} so far.`
    : locked
      ? `${locked.name}: ${locked.howToEarn.charAt(0).toLowerCase()}${locked.howToEarn.slice(1)}`
      : "Finish chores to earn your first."
  return (
    <EmptyCard
      art={<MedalArt className={styles.trophyLocked} icon={Lock} locked size={48} />}
      body={body}
      title={closest && closest.current > 0 ? "Your first medal is close" : "Your first medal"}
    />
  )
}

/** A solo home: rankings, walls and thanks start when someone joins (Figma 487:411). */
function InviteCard({
  face,
  initial,
  onInvite,
}: {
  face: readonly [string, string]
  initial: string
  onInvite?: () => void
}) {
  return (
    <section aria-labelledby="progress-invite-title" className={cn(styles.card, styles.inviteCard)}>
      <div aria-hidden="true" className={styles.ghostSeats}>
        <span
          className={styles.face}
          style={
            { "--face-size": "44px", "--face-a": face[0], "--face-b": face[1] } as CSSProperties
          }
        >
          {initial}
        </span>
        <span className={styles.ghostSeat}>
          <Plus size={16} strokeWidth={2} />
        </span>
        <span className={styles.ghostSeat}>
          <Plus size={16} strokeWidth={2} />
        </span>
      </div>
      <h2 className={styles.inviteTitle} id="progress-invite-title">
        Better together
      </h2>
      <p className={styles.inviteBody}>
        Rankings, the Wall of Fame and thanks turn on when someone joins your home. Your level,
        streak and medals already count.
      </p>
      {onInvite && (
        <button className={styles.inviteButton} onClick={onInvite} type="button">
          Invite a housemate
        </button>
      )}
    </section>
  )
}

// ---- Loading and error ---------------------------------------------------------------------

function Skeleton() {
  return (
    <div aria-label="Loading progress" className={styles.skeleton} role="status">
      <div className={cn(styles.shimmer, styles.skeletonOrb)} />
      <div className={cn(styles.shimmer, styles.skeletonLine)} />
      <div className={cn(styles.shimmer, styles.skeletonLineShort)} />
      <div className={cn(styles.shimmer, styles.skeletonCard)} />
      <div className={cn(styles.shimmer, styles.skeletonCard)} />
    </div>
  )
}

function ErrorCard({ onRetry }: { onRetry: () => void }) {
  return (
    <section className={cn(styles.card, styles.errorCard)} role="alert">
      <p className={styles.errorTitle}>We couldn’t load your progress.</p>
      <p className={styles.errorBody}>Check your connection and try again.</p>
      <ShinyButton onClick={onRetry}>Try again</ShinyButton>
    </section>
  )
}
