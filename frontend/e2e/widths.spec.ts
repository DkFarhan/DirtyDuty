import type { Page } from "@playwright/test"
import { expect, test } from "./support/fixtures"
import { createChore, createHousehold, join, signUp, today } from "./support/api"
import { runTimeZone } from "./support/time-zone"
import { expectLoaded, openScreen, passProgressWelcome, reloadOn } from "./support/app"

/**
 * Tablet and desktop: every signed-in screen sits on one centred column (globals.css,
 * --content-inset): 920px wide, never closer than 24px to the edge, header included, and nothing
 * scrolls sideways. Insights is missing here: only the operator's account can open it.
 */
const WIDTHS = [768, 1024, 1440, 1920]
// Activity's chips, the Board's switcher and the rank path run this far past the column (px).
const ROW_BLEED = 18

// A missing button fails here, not when the whole test runs out of time.
test.use({ actionTimeout: 15_000 })

test("tablet and desktop widths: every screen uses the same column", async ({ signIn }) => {
  test.setTimeout(240_000)
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  const maya = await signUp("Maya Chen")
  await join(owner, house, maya)
  await createChore(
    owner,
    house,
    "Sort the recycling, rinse the jars and take everything down to the shared bins",
    owner,
  )
  await createChore(owner, house, "Take out the trash", maya)
  const page = await signIn(owner)
  const check = (label: string) => expectOnColumn(page, label)
  const press = (name: string | RegExp) =>
    page
      .getByRole("button", { name, exact: typeof name === "string" })
      .first()
      .click()
  const title = (name: string) =>
    expect(page.getByRole("heading", { name, level: 1 })).toBeVisible()

  await openScreen(page, "dashboard")
  await check("home")
  await openScreen(page, "my-chores")
  await check("my-chores")
  await page.getByRole("tab", { name: /^Completed/ }).click()
  await check("my-chores-completed")
  await press("Open the household calendar")
  await title("Calendar")
  await check("calendar-week")
  await page.getByRole("tab", { name: "Month", exact: true }).click()
  await check("calendar-month")

  await openScreen(page, "board")
  await press("Tell the house something…")
  await title("Post to the house")
  await check("post-form")
  await page.getByRole("textbox", { name: "What's happening?" }).fill("Kitchen tap is dripping")
  await press(/^Type/)
  const type = page.getByRole("dialog", { name: "What kind of post?" })
  await type.getByText("Problem", { exact: true }).click()
  await expect(type).toBeHidden()
  await press("Post")
  await expect(page.getByRole("button", { name: "Kitchen tap is dripping" }).first()).toBeVisible()
  await check("board")
  await press("Kitchen tap is dripping")
  await expect(page.getByRole("heading", { name: "Kitchen tap is dripping" }).first()).toBeVisible()
  await check("board-post")
  await press("Mark fixed")
  await openScreen(page, "board")
  await press(/^Past posts/)
  await title("Past posts")
  await check("board-past")
  await openScreen(page, "board")
  await page.getByRole("tab", { name: /^Lists/ }).click()
  await check("lists")

  await openScreen(page, "household")
  await check("household")
  await press(/^Activity/)
  await title("Activity")
  await check("activity")
  await press(/created Take out the trash/)
  await press("See this chore’s history")
  await title("Take out the trash")
  await check("chore-history")

  await openScreen(page, "admin")
  await check("manage-chores")
  await press("Create chore")
  await title("Create a chore")
  await check("chore-form")

  await openScreen(page, "progress")
  await expect(page.getByRole("dialog", { name: "Welcome to Progress." })).toBeVisible({
    timeout: 20_000,
  })
  await passProgressWelcome(page)
  await check("progress-week")
  await page.getByRole("tab", { name: "History", exact: true }).click()
  await check("progress-history")
  await page.getByRole("tab", { name: "Trophies", exact: true }).click()
  await check("progress-trophies")
  await press(/See all medals/)
  await title("Trophy case.")
  await check("trophies-medals")
  await page.getByRole("tab", { name: /^Titles/ }).click()
  await check("trophies-titles")

  for (const screen of [
    "notifications",
    "profile",
    "appearance",
    "privacy-security",
    "away-mode",
    "household-settings",
  ]) {
    await openScreen(page, screen)
    await check(screen)
  }
  await openScreen(page, "notifications")
  await press("Notification preferences")
  await title("Preferences")
  await check("preferences")
  await openScreen(page, "profile")
  await press("Edit profile")
  await title("Edit profile")
  await check("edit-profile")
  await openScreen(page, "profile")
  await press("Help & support")
  await title("Help & support")
  await check("help")
})

test("a 320 px phone: the trophy case and My Chores stay inside the screen", async ({ signIn }) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  const maya = await signUp("Bartholomew-Alexander Featherstonehaugh")
  await join(owner, house, maya)
  // The owner's turn, done by a housemate with a long name: the widest row under Completed.
  const { id } = await owner.api.post<{ id: string }>(`/api/households/${house.id}/chores`, {
    title: "Take out the recycling",
    difficulty: 2,
    defaultPriority: "NORMAL",
    schedule: {
      kind: "AS_NEEDED",
      timezone: runTimeZone(),
      startsOn: today(),
      assignmentStrategy: "ROUND_ROBIN",
      participantUserIds: [owner.userId, maya.userId],
    },
  })
  const home = await maya.api.get<{ householdJobs: { id: string; choreId: string }[] }>(
    `/api/households/${house.id}/dashboard`,
  )
  const job = home.householdJobs.find((item) => item.choreId === id) ?? home.householdJobs[0]
  await maya.api.post(`/api/households/${house.id}/assignments/${job.id}/complete`, {})
  const page = await signIn(owner)
  await page.setViewportSize({ width: 320, height: 568 })
  const past = (selector: string) =>
    page.evaluate(
      (all) =>
        [...document.querySelectorAll(all)].filter(
          (element) => element.getBoundingClientRect().right > window.innerWidth,
        ).length,
      selector,
    )

  await openScreen(page, "progress")
  await passProgressWelcome(page)
  await reloadOn(page, "trophy-case")
  await expect(page.getByRole("heading", { name: "Still to earn" })).toBeVisible()
  expect(await past("[data-app-root] li")).toBe(0)

  await openScreen(page, "my-chores")
  await page.getByRole("tab", { name: /^Completed/ }).click()
  await expect(page.getByText(/did it for you/)).toBeVisible()
  expect(await past("[data-app-root] li, [data-app-root] li *")).toBe(0)
  await page.route("**/my-chores*", (route) => route.abort())
  await page.reload()
  const title = page.getByRole("heading", { name: "We couldn't load your chores." })
  await expect(title).toBeVisible()
  const message = page.getByRole("region", { name: "Chore load failed" }).getByRole("alert")
  const [above, below] = [await title.boundingBox(), await message.boundingBox()]
  expect(above!.y + above!.height).toBeLessThanOrEqual(below!.y)
})

async function expectOnColumn(page: Page, label: string) {
  await expectLoaded(page)
  for (const width of WIDTHS) {
    await page.setViewportSize({ width, height: 900 })
    const inset = Math.max(24, (width - 920) / 2)
    await expect
      .soft(async () => {
        const found = await page.evaluate(measure)
        expect(found.sideways, "sideways scrolling").toBe(0)
        // Rows that scroll sideways stay on the column too, bar a small deliberate bleed.
        for (const row of found.scrollers) {
          expect(row.left, `${row.name} starts at`).toBeGreaterThanOrEqual(inset - ROW_BLEED)
          expect(row.right, `${row.name} ends at`).toBeLessThanOrEqual(width - inset + ROW_BLEED)
        }
        expect(Math.abs(found.header - inset), `header at ${found.header}`).toBeLessThanOrEqual(2)
        if (found.action !== null) {
          expect(
            Math.abs(found.action - (width - inset)),
            `header action ends at ${found.action}`,
          ).toBeLessThanOrEqual(1)
        }
        expect(Math.abs(found.left - inset), `left edge ${found.left}`).toBeLessThanOrEqual(1)
        expect(
          Math.abs(found.right - (width - inset)),
          `right edge ${found.right}`,
        ).toBeLessThanOrEqual(1)
      }, `${label} at ${width}px, column from ${inset}`)
      .toPass({ timeout: 3_000 })
  }
  await page.setViewportSize({ width: 390, height: 844 })
}

/** The outer edges of everything drawn on the screen (text, cards, buttons) and of each row that
 * scrolls sideways. */
function measure() {
  const root = document.querySelector("[data-app-root]")!
  const width = window.innerWidth
  let left = Infinity
  let right = -Infinity
  const scrollsSideways = (element: Element) =>
    element.scrollWidth > element.clientWidth + 1 &&
    /auto|scroll/.test(getComputedStyle(element).overflowX)
  const scrollers = [...root.querySelectorAll("*")].filter(scrollsSideways).map((element) => {
    const box = element.getBoundingClientRect()
    const name = element.getAttribute("aria-label") ?? element.className
    return { name, left: box.left, right: box.right }
  })
  for (const element of root.querySelectorAll<HTMLElement>("*")) {
    // The bottom bar floats; decoration may bleed; rows that scroll sideways run past the column.
    if (element.closest('nav, svg, [aria-hidden="true"]')) continue
    const style = getComputedStyle(element)
    const box = element.getBoundingClientRect()
    if (box.width < 4 || box.height < 4 || style.visibility === "hidden") continue
    let scroller = element.parentElement
    while (scroller && scroller !== root) {
      if (scrollsSideways(scroller)) break
      scroller = scroller.parentElement
    }
    if (scroller && scroller !== root) continue
    const text = [...element.childNodes].some((n) => n.nodeType === 3 && n.textContent?.trim())
    const drawn =
      style.borderTopWidth !== "0px" ||
      style.backgroundImage !== "none" ||
      style.backgroundColor !== "rgba(0, 0, 0, 0)"
    // Full-width bands and page backgrounds are meant to reach the edges.
    if ((!text && !drawn) || box.width >= width - 1) continue
    let from = box.left
    let to = box.right
    if (!drawn) {
      const range = document.createRange()
      range.selectNodeContents(element)
      const ink = range.getBoundingClientRect()
      from = Math.max(from, ink.left)
      to = Math.min(to, ink.right)
    }
    left = Math.min(left, from)
    right = Math.max(right, to)
  }
  const heading = [...root.querySelectorAll("h1, header button")].map(
    (element) => element.getBoundingClientRect().left,
  )
  // Buttons beside the title (not Back): the last one ends on the column.
  const actions = [...root.querySelectorAll("header button")]
    .filter((element) => !/^Back/.test(element.getAttribute("aria-label") ?? ""))
    .map((element) => element.getBoundingClientRect().right)
  return {
    action: actions.length ? Math.max(...actions) : null,
    left,
    right,
    scrollers,
    header: Math.min(...heading),
    sideways: Math.max(0, document.documentElement.scrollWidth - width),
  }
}
