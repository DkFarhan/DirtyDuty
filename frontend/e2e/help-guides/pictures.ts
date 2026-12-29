import { mkdirSync, readFileSync, readdirSync, rmSync, writeFileSync } from "node:fs"
import path from "node:path"
import {
  expect,
  test,
  type Browser,
  type CDPSession,
  type Locator,
  type Page,
  type Request,
} from "@playwright/test"
import { BASE_URL } from "../support/api"
import { expectLoaded } from "../support/app"
import iosPictures from "../../lib/help/ios-pictures.json"
import { guides, type Guide, type Step, type Walk } from "./guides"
import { sampleHome, type Home, type Person } from "./home"
import { STACK_DIR, STORY_NOW, STORY_ZONE, restoreSnapshot, setStoryTime } from "./story"
import { STATUS_BAR, toWebp, writeIfChanged } from "./webp"

const FRONTEND = path.join(__dirname, "..", "..")
const PICTURES = path.join(FRONTEND, "public", "help")
const MANIFEST = path.join(FRONTEND, "lib", "help", "guide-pictures.json")
const SHOTS = path.join(STACK_DIR, "help-shots")

const SCREEN = { width: 393, height: 852 }
/** The most a ring may take of the screen when only the top of something tall is lit, in percent. */
const UPPER_PART = 26
/** Room between the button and its ring, in CSS pixels. */
const RING_ROOM = 6

/** Messages that slide in over the screen and leave again. */
const TOASTS = '[class*="toast" i]:not([class*="toastArea"])'

/** Percent of the picture; x and y are the ring's centre. */
type Ring = { x: number; y: number; width: number; height: number }
type Picture = { text: string; file: string; ring: Ring | null }
type Shot = Picture & { webp: Buffer }

const picked = (process.env.HELP_GUIDES ?? "").split(/\s+/).filter(Boolean)
const unknown = picked.filter((id) => !guides.some((guide) => guide.id === id))
if (unknown.length) {
  throw new Error(
    `No guide called ${unknown.join(", ")}. Guides: ${guides.map((g) => g.id).join(", ")}`,
  )
}
const chosen = guides.filter((guide) => !picked.length || picked.includes(guide.id))
const taken = new Map<string, Shot[]>()
let home: Home

test.beforeAll(async () => {
  test.setTimeout(300_000)
  home = await sampleHome()
})

for (const guide of chosen) {
  test(guide.id, async ({ browser }) => {
    await setStoryTime(STORY_NOW)
    await restoreSnapshot(guide.home ?? "filled")
    const walk = new GuideWalk(guide, browser)
    const shots: Shot[] = []
    try {
      for (const [index, step] of guide.steps.entries()) {
        shots.push(await takeStep(walk, guide, { browser: guide.browser, ...step }, index + 1))
      }
      taken.set(guide.id, shots)
    } finally {
      // Also after a failure, to see how far the guide got (e2e/.stack/help-shots/).
      mkdirSync(SHOTS, { recursive: true })
      for (const { file, webp } of shots) writeFileSync(path.join(SHOTS, file), webp)
      writeFileSync(
        path.join(SHOTS, `${guide.id}.json`),
        JSON.stringify(shots.map(({ text, file, ring }) => ({ text, file, ring }))),
      )
      await walk.close()
    }
  })
}

/** Only a run in which every guide still works changes the pictures. */
test.afterAll(async ({ browser }) => {
  if (chosen.some((guide) => !taken.has(guide.id))) return
  mkdirSync(PICTURES, { recursive: true })
  mkdirSync(path.dirname(MANIFEST), { recursive: true })
  const before: Record<string, Picture[]> = picked.length
    ? JSON.parse(readFileSync(MANIFEST, "utf8"))
    : {}
  const manifest: Record<string, Picture[]> = {}
  let changed = 0
  for (const guide of guides) {
    const shots = taken.get(guide.id)
    if (!shots) {
      if (before[guide.id]) manifest[guide.id] = before[guide.id]
      continue
    }
    manifest[guide.id] = shots.map(({ text, file, ring }) => ({ text, file, ring }))
    for (const shot of shots) {
      if (await writeIfChanged(browser, path.join(PICTURES, shot.file), shot.webp)) changed++
    }
  }
  const used = new Set(Object.values(manifest).flatMap((steps) => steps.map((step) => step.file)))
  for (const file of readdirSync(PICTURES)) {
    // The iPhone's own screens were made by hand (ios-pictures.json): never this script's to touch.
    if (file.startsWith("ios-") || file in iosPictures) continue
    if (file.endsWith(".webp") && !used.has(file)) rmSync(path.join(PICTURES, file))
  }
  writeFileSync(MANIFEST, JSON.stringify(manifest, null, 2) + "\n")
  console.log(`${used.size} pictures, ${changed} new or changed`)
})

/** One phone per person, opened when a guide first needs it. */
class GuideWalk implements Walk {
  private pages = new Map<string, Page>()
  /** What the phones have asked the backend and are still waiting for. */
  private underway = new Set<Request>()
  private phones = new Map<Page, CDPSession>()
  private inBrowser = false
  page!: Page

  constructor(
    private guide: Guide,
    private browser: Browser,
  ) {}

  get home() {
    return home
  }

  async open(person: Person | "someone new", address: string) {
    let page = this.pages.get(person)
    if (!page) {
      const context = await this.browser.newContext({
        baseURL: BASE_URL,
        viewport: SCREEN,
        deviceScaleFactor: 2,
        isMobile: true,
        hasTouch: true,
        colorScheme: "dark",
        locale: "en-US",
        timezoneId: STORY_ZONE,
        permissions: ["notifications", "clipboard-write"],
        storageState: person === "someone new" ? undefined : home.people[person].session,
      })
      // Stands still (timers run on), so no clock or countdown differs between two runs.
      await context.clock.setFixedTime(STORY_NOW)
      await context.addInitScript(() => {
        try {
          localStorage.setItem("dirtyduty-theme", "dark")
        } catch {
          // about:blank has no storage.
        }
      })
      // A medal earned by a guide's own taps would celebrate over the next picture.
      await context.route("**/progress/moments", (route) =>
        route.fulfill({ json: { moments: [] } }),
      )
      context.on("request", (request) => {
        if (request.url().includes("/api/")) this.underway.add(request)
      })
      context.on("requestfinished", (request) => this.underway.delete(request))
      context.on("requestfailed", (request) => this.underway.delete(request))
      page = await context.newPage()
      this.pages.set(person, page)
    }
    // Leaving at once could cut off what the last tap saves.
    if (this.page) await this.answered()
    this.page = page
    await this.fit(page)
    await page.goto(address)
    await settle(page)
    await this.answered()
    return page
  }

  /**
   * The phone's screen under the status bar that webp.ts draws. The app opened from the home screen
   * starts at the very top and leaves the bar its room; a page in the browser starts below it.
   */
  async hold(browser = false) {
    this.inBrowser = browser
    if (this.page) await this.fit(this.page)
  }

  private async fit(page: Page) {
    const top = this.inBrowser ? 0 : STATUS_BAR
    // The screen keeps these only as long as the session that set them.
    const phone = this.phones.get(page) ?? (await page.context().newCDPSession(page))
    this.phones.set(page, phone)
    await phone.send("Emulation.setSafeAreaInsetsOverride", { insets: { top, topMax: top } })
    await page.setViewportSize({
      ...SCREEN,
      height: SCREEN.height - (this.inBrowser ? STATUS_BAR : 0),
    })
  }

  /** Waits until the app has every answer, also to what an answer made it ask next. */
  async answered() {
    for (let quiet = 0; quiet < 3; quiet++) {
      await this.page.waitForTimeout(100)
      if (this.underway.size) quiet = -1
    }
  }

  async close() {
    await Promise.all([...this.pages.values()].map((page) => page.context().close()))
  }
}

async function takeStep(walk: GuideWalk, guide: Guide, step: Step, number: number): Promise<Shot> {
  const where = `Guide "${guide.id}", step ${number} ("${step.text}")`
  await walk.hold(step.browser)
  await test.step(`${number}. ${step.text}`, () => step.go?.(walk) ?? Promise.resolve())
  const { page } = walk
  await walk.answered()
  await settle(page, step.toast)

  const target = step.tap?.(page)
  const subject = target ?? step.show?.(page)
  if (subject) await bringIntoView(page, subject, where)
  await settle(page, step.toast)
  const ring = target ? await ringAround(page, target, where, step) : null

  const png = await page.screenshot({ animations: "disabled", caret: "hide", scale: "device" })
  const file = `${guide.id}-${number}.webp`
  const webp = await toWebp(page.context().browser()!, png, await scrolled(page))

  if (target) {
    try {
      if (step.look) {
        // Nothing to tap: the ring only shows where to look.
      } else if (step.act) await step.act(target, walk)
      else await target.tap({ timeout: 5_000 })
    } catch (error) {
      throw new Error(`${where}: the picture was taken, but tapping the button failed`, {
        cause: error,
      })
    }
  }
  return { text: step.text, file, ring, webp }
}

/** Fonts in, nothing loading, one-off animations over, no toast left and nothing in focus. */
async function settle(page: Page, keepToast = false) {
  await expectLoaded(page)
  await page.evaluate(async () => {
    await document.fonts.ready
    if (document.activeElement instanceof HTMLElement) document.activeElement.blur()
    const running = () =>
      document
        .getAnimations()
        .filter(
          (a) => a.playState === "running" && a.effect?.getComputedTiming().endTime !== Infinity,
        )
    for (let i = 0; i < 40 && running().length; i++) {
      await new Promise((resolve) => setTimeout(resolve, 50))
    }
    await Promise.all(
      [...document.images].map((image) => (image.complete ? null : image.decode().catch(() => {}))),
    )
  })
  // "Marked done · Undo" and the like go by themselves after a few seconds.
  if (!keepToast) await expect(page.locator(TOASTS)).toHaveCount(0)
}

/** Whether something is scrolled up behind the status bar. */
function scrolled(page: Page) {
  return page.evaluate(() =>
    [...document.querySelectorAll("*")].some(
      (element) => element.scrollTop > 4 && element.getBoundingClientRect().top < 40,
    ),
  )
}

/** Scrolls as a person would: only when the button isn't comfortably on screen, to the middle. */
async function bringIntoView(page: Page, target: Locator, where: string) {
  try {
    await expect(target).toHaveCount(1)
    await expect(target).toBeVisible()
  } catch {
    const count = await target.count()
    throw new Error(
      `${where}: ${count > 1 ? `${count} buttons match, expected one` : "the button isn't on the screen"}. Expected ${target}`,
    )
  }
  await target.evaluate((element) => {
    const box = element.getBoundingClientRect()
    const middle = document.elementFromPoint(box.x + box.width / 2, box.y + box.height / 2)
    const reachable = middle && (element.contains(middle) || middle.contains(element))
    if (box.top < 90 || box.bottom > innerHeight - 110 || !reachable) {
      element.scrollIntoView({ block: "center", behavior: "instant" })
    }
  })
}

async function ringAround(
  page: Page,
  target: Locator,
  where: string,
  { browser, upper }: Step,
): Promise<Ring> {
  const covered = await target.evaluate((element) => {
    const box = element.getBoundingClientRect()
    const x = box.x + box.width / 2
    const y = box.y + box.height / 2
    if (x < 0 || y < 0 || x > innerWidth || y > innerHeight) return "it is off the screen"
    const top = document.elementFromPoint(x, y)
    const label = element.closest("label")
    if (top && (element.contains(top) || top.contains(element) || label?.contains(top))) return null
    return `it is covered by <${top?.tagName.toLowerCase()} class="${top?.className}">`
  })
  if (covered)
    throw new Error(`${where}: the button can't be tapped, ${covered}. Expected ${target}`)
  const box = (await target.boundingBox())!
  if (browser) box.y += STATUS_BAR
  const left = Math.max(0, box.x - RING_ROOM)
  const top = Math.max(0, box.y - RING_ROOM)
  const right = Math.min(SCREEN.width, box.x + box.width + RING_ROOM)
  const bottom = Math.min(
    SCREEN.height,
    box.y + box.height + RING_ROOM,
    ...(upper ? [top + (SCREEN.height * UPPER_PART) / 100] : []),
  )
  const percent = (value: number, of: number) => Math.round((value / of) * 1000) / 10
  return {
    x: percent((left + right) / 2, SCREEN.width),
    y: percent((top + bottom) / 2, SCREEN.height),
    width: percent(right - left, SCREEN.width),
    height: percent(bottom - top, SCREEN.height),
  }
}
