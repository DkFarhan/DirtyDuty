"use client"

import { useEffect, useMemo, useState } from "react"
import { StaticMomentsProvider } from "@/lib/progress/moments-context"
import { ReducedMotionOverride } from "@/lib/progress/motion"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { faceFor } from "@/lib/progress/view-model"
import { HousemateCard } from "./housemate-card"
import { MomentPreviewStage } from "./moments/moment-preview-stage"
import {
  momentPreviewLabel,
  momentPreviews,
  type MomentPreview,
} from "./moments/moment-preview-fixtures"
import {
  createProgressPreviewFixture,
  PREVIEW_VIEWER,
  previewColorFor,
  progressPreviewScenarioLabel,
  progressPreviewScenarios,
  type ProgressPreviewScenario,
} from "./progress-preview-fixtures"
import { ProgressScreenView } from "./progress-screen-view"
import { HallOfFameView } from "./hall-of-fame-view"
import { type TitleSelection, TrophyCaseView } from "./trophy-case-view"
import { WallOfShameSetting } from "./wall-of-shame-setting"
import { RecapStories } from "./stories/recap-stories"
import { WelcomeFlow, type WelcomeStep } from "./stories/welcome-flow"
import {
  HALL_EMPTY_NOW,
  HALL_EMPTY_PREVIEW,
  RECAP_PREVIEW_NOW,
  recapPreview,
  TROPHY_NONE,
  welcomePreview,
} from "./stories/stories-preview-fixtures"
import { StreakRiskBanner } from "./streak-risk/streak-risk-banner"
import type { RecapOutcome } from "@/lib/progress/api"
import { ThanksPreview, previewSets, type PreviewSet } from "./thanks/thanks-preview"
import {
  HALL_PREVIEW,
  wallsPreview,
  wallsPreviewLabel,
  wallsPreviews,
  type WallsPreview,
} from "./walls-preview-fixtures"
import {
  HOUSEMATE_PREVIEW,
  TITLES_EARNED,
  TITLES_LOCKED,
  TROPHY_EARNED,
  TROPHY_LOCKED,
} from "./trophy-preview-fixtures"
import { QuestNudge } from "./quests/quest-nudge"
import { QuestToast } from "./quests/quest-toast"
import {
  NUDGE_PREVIEW,
  questsPreview,
  questsPreviewLabel,
  questsPreviews,
  type QuestsPreview,
} from "./quests/quests-preview-fixtures"
import styles from "./progress-design-preview.module.css"

function isScenario(value: string | null): value is ProgressPreviewScenario {
  return value !== null && progressPreviewScenarios.includes(value as ProgressPreviewScenario)
}

const views = [
  "progress",
  "trophy-medals",
  "trophy-titles",
  "housemate",
  "hall",
  "setting",
  "thanks",
  "sticker-sheet",
  "welcome",
  "recap",
  "risk",
  "hall-empty",
  "quests-around",
] as const
type PreviewView = (typeof views)[number]
const viewLabel: Record<PreviewView, string> = {
  progress: "Progress tab",
  "trophy-medals": "Trophy case: medals",
  "trophy-titles": "Trophy case: titles",
  housemate: "Housemate card",
  hall: "Hall of Fame",
  setting: "Wall of Shame setting",
  thanks: "Thanks: cards",
  "sticker-sheet": "Thanks: sticker sheet",
  welcome: "Welcome",
  recap: "Monday recap",
  risk: "Home: streak at risk",
  "hall-empty": "Hall of Fame: empty",
  "quests-around": "Quests: nudge and toast",
}

const welcomeSteps = ["intro", "start", "medal", "rarest", "cabinet"] as const
type WelcomeStepName = (typeof welcomeSteps)[number]
const recapOutcomes: RecapOutcome[] = ["CLEAN", "SHIELD_USED", "BROKEN", "FROZEN"]

function welcomeStep(name: WelcomeStepName, medals: number): WelcomeStep {
  if (name === "medal") return { screen: "medal", index: 0 }
  if (name === "rarest") return { screen: "medal", index: medals - 1 }
  return { screen: name }
}

function isWalls(value: string | null): value is WallsPreview {
  return value !== null && wallsPreviews.includes(value as WallsPreview)
}

function isView(value: string | null): value is PreviewView {
  return value !== null && views.includes(value as PreviewView)
}

function isMoment(value: string | null): value is MomentPreview {
  return value !== null && momentPreviews.includes(value as MomentPreview)
}

/**
 * Dev-only: the Progress tab from fixtures, every state, both themes, the Phase 4 moments over it,
 * the Phase 5 trophy case and housemate card, and the Phase 6 walls, Hall of Fame and setting
 * (?scenario=…&theme=…&moment=…&reduced=1&medals=locked&walls=awarded|not_enough_members|none_yet|
 * shame_winner|shame_clean&view=trophy-medals|trophy-titles|housemate|hall|setting|thanks|
 * sticker-sheet&set=bathroom|kitchen|laundry|outdoor|house&shame=on), and the Phase 8 stories:
 * view=welcome&step=intro|start|medal|rarest|cabinet&reveal=0, view=recap&card=0–3&outcome=CLEAN|
 * SHIELD_USED|BROKEN|FROZEN&solo=1&recapQuests=0, view=risk, view=hall-empty, and Quests:
 * quests=mid|light|all-done|none on the tab, view=quests-around (the Home nudge and the toast).
 */
export function ProgressDesignPreview() {
  const [scenario, setScenario] = useState<ProgressPreviewScenario>("five")
  const [theme, setTheme] = useState<"light" | "dark">("dark")
  const [controls, setControls] = useState(true)
  const [moment, setMoment] = useState<MomentPreview>("none")
  const [reduced, setReduced] = useState(false)
  // Bumped by Replay: remounts the moment so its motion runs again.
  const [replay, setReplay] = useState(0)
  const [pulseTick, setPulseTick] = useState(0)
  const [view, setView] = useState<PreviewView>("progress")
  const [lockedMedals, setLockedMedals] = useState(false)
  const [selectedTitle, setSelectedTitle] = useState<TitleSelection | null>(null)
  const [walls, setWalls] = useState<WallsPreview>("awarded")
  const [shameOn, setShameOn] = useState(false)
  const [stickerSet, setStickerSet] = useState<PreviewSet>("bathroom")
  const [step, setStep] = useState<WelcomeStepName>("intro")
  const [reveal, setReveal] = useState(true)
  const [card, setCard] = useState(0)
  const [outcome, setOutcome] = useState<RecapOutcome>("CLEAN")
  const [soloRecap, setSoloRecap] = useState(false)
  const [quests, setQuests] = useState<QuestsPreview>("mid")
  const [recapQuests, setRecapQuests] = useState(true)

  useEffect(() => {
    const params = new URLSearchParams(window.location.search)
    const requested = params.get("scenario")
    if (isScenario(requested)) setScenario(requested)
    if (params.get("theme") === "light") setTheme("light")
    if (params.get("capture") === "1") setControls(false)
    const requestedMoment = params.get("moment")
    if (isMoment(requestedMoment)) setMoment(requestedMoment)
    if (params.get("reduced") === "1") setReduced(true)
    const requestedView = params.get("view")
    if (isView(requestedView)) setView(requestedView)
    if (params.get("medals") === "locked") setLockedMedals(true)
    const requestedWalls = params.get("walls")
    if (isWalls(requestedWalls)) setWalls(requestedWalls)
    if (params.get("shame") === "on") setShameOn(true)
    const requestedStep = params.get("step")
    if (requestedStep && (welcomeSteps as readonly string[]).includes(requestedStep)) {
      setStep(requestedStep as WelcomeStepName)
    }
    if (params.get("reveal") === "0") setReveal(false)
    const requestedCard = Number(params.get("card"))
    if (Number.isInteger(requestedCard) && requestedCard > 0) setCard(requestedCard)
    const requestedOutcome = params.get("outcome")
    if (requestedOutcome && (recapOutcomes as string[]).includes(requestedOutcome)) {
      setOutcome(requestedOutcome as RecapOutcome)
    }
    if (params.get("solo") === "1") setSoloRecap(true)
    const requestedQuests = params.get("quests")
    if (requestedQuests && (questsPreviews as readonly string[]).includes(requestedQuests)) {
      setQuests(requestedQuests as QuestsPreview)
    }
    if (params.get("recapQuests") === "0") setRecapQuests(false)
    const requestedSet = params.get("set")
    if (requestedSet && (previewSets as string[]).includes(requestedSet)) {
      setStickerSet(requestedSet as PreviewSet)
    }
  }, [])

  // The app's theme is the .dark/.light class on <html>.
  useEffect(() => {
    const root = document.documentElement
    root.classList.toggle("dark", theme === "dark")
    root.classList.toggle("light", theme === "light")
    root.dataset.theme = theme
    root.style.colorScheme = theme
  }, [theme])

  const fixture = createProgressPreviewFixture(scenario)
  // Loading and error carry no /me and their real status, so the nav shows today's tabs, as the
  // app does until /me answers.
  const providerValue = useMemo(
    () => ({
      status:
        fixture.state === "ready"
          ? ("enabled" as const)
          : fixture.state === "loading"
            ? ("loading" as const)
            : ("error" as const),
      me: fixture.me,
      viewerId: PREVIEW_VIEWER,
      viewerName: "Alex",
      householdId: "preview-household",
      householdName: "The Common Room",
      timeZone: "UTC",
      colorFor: previewColorFor,
    }),
    [fixture.me, fixture.state],
  )

  const momentsValue = useMemo(() => ({ pulseTick }), [pulseTick])

  return (
    <ReducedMotionOverride value={reduced}>
      <div data-pg-reduced={reduced ? "true" : "false"}>
        <StaticProgressProvider value={providerValue}>
          <StaticMomentsProvider value={momentsValue}>
            {view === "welcome" ? (
              <WelcomeFlow
                face={faceFor(previewColorFor(PREVIEW_VIEWER))}
                initial="A"
                initialStep={welcomeStep(step, welcomePreview(reveal).medals?.length ?? 1)}
                inline={{ theme }}
                key={`welcome-${step}-${reveal}-${theme}-${replay}-${reduced}`}
                onFinish={() => undefined}
                welcome={welcomePreview(reveal)}
              />
            ) : view === "recap" ? (
              <RecapStories
                colorFor={previewColorFor}
                householdName="The Common Room"
                initialCard={card}
                inline={{ theme }}
                key={`recap-${card}-${outcome}-${soloRecap}-${recapQuests}-${theme}-${replay}-${reduced}`}
                now={RECAP_PREVIEW_NOW}
                onClose={() => undefined}
                recap={recapPreview(outcome, soloRecap, recapQuests)}
                timeZone="UTC"
                viewerId={PREVIEW_VIEWER}
              />
            ) : view === "quests-around" ? (
              <div className={styles.riskPage} data-theme={theme}>
                <QuestToast
                  hold={Number.POSITIVE_INFINITY}
                  key={`toast-${theme}-${replay}-${reduced}`}
                  onClose={() => undefined}
                  onOpen={() => undefined}
                  reward={20}
                  theme={theme}
                  title="Bathroom duty"
                />
                <QuestNudge onOpen={() => undefined} quest={NUDGE_PREVIEW} theme={theme} />
              </div>
            ) : view === "risk" ? (
              <div className={styles.riskPage} data-theme={theme}>
                <StreakRiskBanner
                  key={`risk-${theme}-${replay}`}
                  left={2}
                  onDismiss={() => undefined}
                  onOpen={() => undefined}
                  streak={7}
                  theme={theme}
                />
              </div>
            ) : view === "hall-empty" ? (
              <HallOfFameView
                colorFor={previewColorFor}
                hall={HALL_EMPTY_PREVIEW}
                householdName="The Common Room"
                key={`hall-empty-${theme}`}
                now={HALL_EMPTY_NOW}
                onBack={() => setView("progress")}
                onRetry={() => undefined}
                state="ready"
                theme={theme}
              />
            ) : view === "thanks" || view === "sticker-sheet" ? (
              <ThanksPreview
                key={`${view}-${stickerSet}-${theme}-${replay}`}
                sheet={view === "sticker-sheet" ? stickerSet : null}
                theme={theme}
              />
            ) : view === "hall" ? (
              <HallOfFameView
                colorFor={previewColorFor}
                hall={HALL_PREVIEW}
                householdName="The Common Room"
                key={`hall-${theme}-${replay}`}
                onBack={() => setView("progress")}
                onRetry={() => undefined}
                state="ready"
                theme={theme}
              />
            ) : view === "setting" ? (
              <div className={styles.settingPage}>
                <WallOfShameSetting
                  busy={false}
                  colorFor={previewColorFor}
                  enabled={shameOn}
                  error=""
                  onChange={setShameOn}
                  today={new Date(2026, 10, 25)}
                  viewerId="user-rubayet"
                  viewerName="Rubayet"
                />
              </div>
            ) : view === "trophy-medals" || view === "trophy-titles" ? (
              <TrophyCaseView
                face={faceFor(previewColorFor(PREVIEW_VIEWER))}
                key={`${view}-${theme}-${lockedMedals}`}
                onBack={() => setView("progress")}
                onRetry={() => undefined}
                onSelect={(key) => setSelectedTitle({ key })}
                onTab={(tab) => setView(tab === "medals" ? "trophy-medals" : "trophy-titles")}
                onWear={() => setSelectedTitle(null)}
                rankTier={0}
                saveError={null}
                saving={false}
                selection={selectedTitle}
                state={{ medals: "ready", titles: "ready" }}
                tab={view === "trophy-medals" ? "medals" : "titles"}
                theme={theme}
                titles={lockedMedals ? TITLES_LOCKED : TITLES_EARNED}
                trophy={lockedMedals ? TROPHY_LOCKED : TROPHY_EARNED}
                viewerName="Alex"
              />
            ) : (
              <ProgressScreenView
                animateEntrance
                colorFor={previewColorFor}
                household={fixture.household}
                householdName="The Common Room"
                key={`${scenario}-${theme}`}
                me={fixture.me}
                onNavigate={() => undefined}
                onOpenProfile={() => undefined}
                onRetry={() => undefined}
                seen={{}}
                state={fixture.state}
                theme={theme}
                timeZone="UTC"
                viewerId={PREVIEW_VIEWER}
                viewerName="Alex"
                onOpenMember={() => setView("housemate")}
                onOpenTrophyCase={() => setView("trophy-medals")}
                trophy={
                  fixture.state !== "ready"
                    ? null
                    : scenario === "new-member"
                      ? TROPHY_NONE
                      : lockedMedals
                        ? TROPHY_LOCKED
                        : TROPHY_EARNED
                }
                onInvite={() => undefined}
                walls={fixture.state === "ready" ? wallsPreview(walls) : null}
                quests={fixture.state === "ready" ? questsPreview(quests) : null}
                onOpenHallOfFame={() => setView("hall")}
              />
            )}
            {view === "housemate" && (
              <HousemateCard
                face={faceFor(previewColorFor(HOUSEMATE_PREVIEW.userId))}
                housemate={HOUSEMATE_PREVIEW}
                inertSelector=""
                name={HOUSEMATE_PREVIEW.displayName}
                onClose={() => setView("progress")}
                onRetry={() => undefined}
                state="ready"
                theme={theme}
              />
            )}
            <MomentPreviewStage
              colors={faceFor(previewColorFor(PREVIEW_VIEWER))}
              initial="A"
              key={`${moment}-${replay}-${theme}-${reduced}`}
              moment={moment}
              onPulse={() => setPulseTick((tick) => tick + 1)}
            />
            {controls && (
              <div className={styles.controls}>
                <select
                  aria-label="Scenario"
                  onChange={(event) => setScenario(event.target.value as ProgressPreviewScenario)}
                  value={scenario}
                >
                  {progressPreviewScenarios.map((item) => (
                    <option key={item} value={item}>
                      {progressPreviewScenarioLabel[item]}
                    </option>
                  ))}
                </select>
                <button onClick={() => setTheme(theme === "dark" ? "light" : "dark")} type="button">
                  {theme === "dark" ? "Light" : "Dark"}
                </button>
                <select
                  aria-label="Moment"
                  onChange={(event) => setMoment(event.target.value as MomentPreview)}
                  value={moment}
                >
                  {momentPreviews.map((item) => (
                    <option key={item} value={item}>
                      {momentPreviewLabel[item]}
                    </option>
                  ))}
                </select>
                <select
                  aria-label="View"
                  onChange={(event) => setView(event.target.value as PreviewView)}
                  value={view}
                >
                  {views.map((item) => (
                    <option key={item} value={item}>
                      {viewLabel[item]}
                    </option>
                  ))}
                </select>
                <select
                  aria-label="Walls"
                  onChange={(event) => setWalls(event.target.value as WallsPreview)}
                  value={walls}
                >
                  {wallsPreviews.map((item) => (
                    <option key={item} value={item}>
                      {wallsPreviewLabel[item]}
                    </option>
                  ))}
                </select>
                <select
                  aria-label="Quests"
                  onChange={(event) => setQuests(event.target.value as QuestsPreview)}
                  value={quests}
                >
                  {questsPreviews.map((item) => (
                    <option key={item} value={item}>
                      {questsPreviewLabel[item]}
                    </option>
                  ))}
                </select>
                <label>
                  <input
                    checked={recapQuests}
                    onChange={(event) => setRecapQuests(event.target.checked)}
                    type="checkbox"
                  />{" "}
                  Recap quests
                </label>
                <select
                  aria-label="Sticker set"
                  onChange={(event) => setStickerSet(event.target.value as PreviewSet)}
                  value={stickerSet}
                >
                  {previewSets.map((item) => (
                    <option key={item} value={item}>
                      {item}
                    </option>
                  ))}
                </select>
                <label>
                  <input
                    checked={lockedMedals}
                    onChange={(event) => setLockedMedals(event.target.checked)}
                    type="checkbox"
                  />{" "}
                  Mostly locked
                </label>
                <select
                  aria-label="Welcome step"
                  onChange={(event) => setStep(event.target.value as WelcomeStepName)}
                  value={step}
                >
                  {welcomeSteps.map((item) => (
                    <option key={item} value={item}>
                      Welcome: {item}
                    </option>
                  ))}
                </select>
                <label>
                  <input
                    checked={reveal}
                    onChange={(event) => setReveal(event.target.checked)}
                    type="checkbox"
                  />{" "}
                  Medal reveal
                </label>
                <select
                  aria-label="Recap card"
                  onChange={(event) => setCard(Number(event.target.value))}
                  value={card}
                >
                  {[0, 1, 2, 3].map((item) => (
                    <option key={item} value={item}>
                      Recap card {item + 1}
                    </option>
                  ))}
                </select>
                <select
                  aria-label="Recap outcome"
                  onChange={(event) => setOutcome(event.target.value as RecapOutcome)}
                  value={outcome}
                >
                  {recapOutcomes.map((item) => (
                    <option key={item} value={item}>
                      {item}
                    </option>
                  ))}
                </select>
                <label>
                  <input
                    checked={soloRecap}
                    onChange={(event) => setSoloRecap(event.target.checked)}
                    type="checkbox"
                  />{" "}
                  Solo recap
                </label>
                <button onClick={() => setReplay((count) => count + 1)} type="button">
                  Replay
                </button>
                <label>
                  <input
                    checked={reduced}
                    onChange={(event) => setReduced(event.target.checked)}
                    type="checkbox"
                  />{" "}
                  Reduce motion
                </label>
              </div>
            )}
          </StaticMomentsProvider>
        </StaticProgressProvider>
      </div>
    </ReducedMotionOverride>
  )
}
