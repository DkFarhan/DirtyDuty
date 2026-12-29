import type { BrowserContext, Page } from "@playwright/test"
import { createHousehold, signedInContext, signUp } from "./support/api"
import { expect, test } from "./support/fixtures"

const FILES = "**/_next/static/**"

const tab = (page: Page, name: string) => page.getByRole("button", { name, exact: true })
const homeOpen = (page: Page) => expect(tab(page, "My Chores")).toBeVisible({ timeout: 30_000 })
const boardOpen = (page: Page) =>
  expect(tab(page, "Board")).toHaveAttribute("aria-current", "page", { timeout: 30_000 })

/** No quiet loading, so a screen's file is only asked for when the screen is opened. */
async function savesData(context: BrowserContext) {
  await context.addInitScript(() => {
    Object.defineProperty(navigator, "connection", { value: { saveData: true } })
  })
}

/** Resolves once the Board's file has come quietly (call it before opening the page). */
async function boardFileCame(page: Page) {
  await page.waitForResponse(
    async (response) =>
      /\/_next\/static\/.*\.js$/.test(response.url()) &&
      (await response.text()).includes("Tell the house something…"),
    { timeout: 45_000 },
  )
  // One screen loads after another: when the next one's file is asked for, the Board is ready.
  await page.waitForRequest(FILES)
}

/** Counts how often the page itself is loaded. */
function countLoads(page: Page) {
  const loads = { count: 0 }
  page.on("request", (request) => {
    if (request.isNavigationRequest() && request.frame() === page.mainFrame()) loads.count++
  })
  return loads
}

// These contexts are opened by hand, not with signIn: a missing file is a console error, and the
// run's list of those (console-summary.mjs) is for the ones nobody expects.

test("a screen whose file a deploy removed: one reload, and it opens", async ({ browser }) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const context = await signedInContext(browser, owner)
  await savesData(context)
  const page = await context.newPage()
  await page.goto("/")
  await homeOpen(page)

  const loads = countLoads(page)
  // Gone for the page that is open; a reload gets the new version's files.
  await page.route(FILES, (route) =>
    loads.count === 0 ? route.fulfill({ status: 404 }) : route.continue(),
  )
  await tab(page, "Board").click()
  await boardOpen(page)
  expect(loads.count).toBe(1)
  await context.close()
})

test("a file that stays missing: one reload, then a message, never a loop", async ({ browser }) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const context = await signedInContext(browser, owner)
  await savesData(context)
  const page = await context.newPage()
  await page.goto("/")
  await homeOpen(page)

  const loads = countLoads(page)
  const gone = new Set<string>()
  await page.route(FILES, (route) => {
    const file = new URL(route.request().url()).pathname
    if (loads.count === 0) gone.add(file)
    return gone.has(file) ? route.fulfill({ status: 404 }) : route.continue()
  })
  await tab(page, "Board").click()
  const reload = page.getByRole("button", { name: "Reload" })
  await expect(page.getByText("DirtyDuty was updated")).toBeVisible({ timeout: 30_000 })
  await expect(reload).toBeVisible()
  await page.waitForTimeout(3000)
  expect(loads.count).toBe(1)

  await page.unroute(FILES)
  await reload.click()
  await boardOpen(page)
  await context.close()
})

test("never reloads by itself over something typed", async ({ browser }) => {
  const context = await browser.newContext()
  await savesData(context)
  const page = await context.newPage()
  await page.goto("/login")
  const email = page.getByLabel("Email")
  await email.fill("someone@example.com")

  const loads = countLoads(page)
  await page.route(FILES, (route) => route.fulfill({ status: 404 }))
  await page.getByRole("button", { name: "Sign up" }).click()
  await expect(page.getByRole("button", { name: "Reload" })).toBeVisible({ timeout: 30_000 })
  expect(loads.count).toBe(0)
  await page.getByRole("button", { name: "Go back" }).click()
  await expect(page.getByRole("button", { name: "Reload" })).toHaveCount(0)
  await expect(email).toHaveValue("someone@example.com")
  await context.close()
})

test("offline: the tabs open once their files came quietly; before that the app says so", async ({
  browser,
}) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  for (const quietly of [true, false]) {
    const context = await signedInContext(browser, owner)
    if (!quietly) await savesData(context)
    const page = await context.newPage()
    const boardReady = quietly && boardFileCame(page)
    await page.goto("/")
    await homeOpen(page)
    await boardReady

    await context.setOffline(true)
    await tab(page, "Board").click()
    if (quietly) {
      await boardOpen(page)
    } else {
      const message = page.getByRole("alert").filter({ hasText: "Can’t reach DirtyDuty" })
      await expect(message).toBeVisible({ timeout: 30_000 })
      // Back online it opens by itself.
      await context.setOffline(false)
      await boardOpen(page)
      await expect(message).toHaveCount(0)
    }
    await context.close()
  }
})
