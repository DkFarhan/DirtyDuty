import type { Page } from "@playwright/test"
import { expect, test } from "./support/fixtures"
import { API_URL, createChore, createHousehold, join, signUp } from "./support/api"
import { expectLoaded, openScreen, passProgressWelcome, reloadOn } from "./support/app"

const NO_ANSWER = "Unable to connect to DirtyDuty. Please try again."

/** The next POST to {@link path} is saved, but the connection is gone before its answer comes. */
async function loseAnswer(page: Page, path: RegExp) {
  let lost = false
  await page.route(path, async (route) => {
    if (lost || route.request().method() !== "POST") return route.continue()
    lost = true
    await route.fetch()
    await route.abort("connectionreset")
  })
}

test("a chore whose answer got lost: the form says so, and sending it again saves it once", async ({
  signIn,
}) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const page = await signIn(owner)
  await openScreen(page, "admin")
  await loseAnswer(page, /\/chores$/)

  await page.getByRole("button", { name: "Create chore", exact: true }).first().click()
  const name = page.getByRole("textbox", { name: "What needs doing?" })
  await name.fill("Water the plants")
  const create = page.getByRole("button", { name: "Create chore", exact: true })
  await create.click()
  await expect(page.getByRole("alert").filter({ hasText: NO_ANSWER })).toBeVisible()
  await expect(name).toHaveValue("Water the plants")

  await create.click()
  await expect(page.getByRole("heading", { name: "Manage chores", level: 1 })).toBeVisible()
  await expect(page.getByRole("button", { name: "Actions for Water the plants" })).toHaveCount(1)
})

test("offline: a chore can't be marked done and stays to do; back online it can", async ({
  signIn,
}) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  await createChore(owner, house, "Wash the dishes", owner)
  const page = await signIn(owner)
  await openScreen(page, "my-chores")
  const done = page.getByRole("button", { name: "I did it: Wash the dishes" })
  await expect(done.first()).toBeVisible()
  const before = await done.count()

  await page.context().setOffline(true)
  await done.first().click()
  await expect(page.getByRole("alert").filter({ hasText: NO_ANSWER }).first()).toBeVisible()
  await expect(done).toHaveCount(before)

  await page.context().setOffline(false)
  await done.first().click()
  await expect(page.getByRole("button", { name: /^Undo/ }).first()).toBeVisible()
  await expect(done).toHaveCount(before - 1)
})

/** What says that something could not be loaded, or offers to load it again. */
const trouble = (page: Page) =>
  page
    .getByText(/Unable to (connect|load|refresh)|[Cc]ouldn[’']t (be loaded|load)|didn.t load/)
    .or(page.getByRole("button", { name: /^(Try again|Retry|Retry check)$/ }))

/** Loads that don't answer, except what the app needs to open at all. {@link only} narrows it. */
async function cutOff(page: Page, only = /./) {
  const reads = (url: URL) =>
    url.href.startsWith(`${API_URL}/api/`) &&
    !/\/api\/(auth\/.*|households)$/.test(url.pathname) &&
    only.test(url.pathname)
  await page.route(reads, (route) =>
    route.request().method() === "GET" ? route.abort("internetdisconnected") : route.continue(),
  )
  return async () => {
    await page.unroute(reads)
    await page.evaluate(() => window.dispatchEvent(new Event("online")))
  }
}

test("Home can't load: one message, whose Try again loads everything; a part alone says so itself", async ({
  signIn,
}) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  await createChore(owner, house, "Wash the dishes", owner)
  await owner.api.post(`/api/households/${house.id}/board/posts`, {
    type: "PROBLEM",
    title: "The tap drips",
    details: null,
    eventDate: null,
    startTime: null,
    endTime: null,
    pinned: false,
    notifyMode: "NONE",
    recipientUserIds: [],
  })
  const page = await signIn(owner)
  await cutOff(page)
  await openScreen(page, "dashboard")
  await expect(page.getByRole("button", { name: "Try again" })).toBeVisible()
  await expect(page.getByText(/Unable to|couldn[’']t/i)).toHaveCount(1)
  await expect(page.getByRole("button", { name: /^(Try again|Retry|Retry check)$/ })).toHaveCount(1)
  await page.unrouteAll()
  await page.getByRole("button", { name: "Try again" }).click()
  await expect(
    page.getByRole("button", { name: /^I did it: Wash the dishes/ }).first(),
  ).toBeVisible()
  await expect(page.getByRole("button", { name: /The tap drips/ })).toBeVisible()
  await expect(trouble(page)).toHaveCount(0)

  // Only the Board is missing: its own place says so, and the rest is there.
  const back = await cutOff(page, /\/board$/)
  await openScreen(page, "dashboard")
  await expect(page.getByRole("region", { name: "Board" }).getByRole("alert")).toContainText(
    "The Board couldn’t be loaded.",
  )
  await expect(page.getByRole("alert").filter({ hasText: /\S/ })).toHaveCount(1)
  await expect(
    page.getByRole("button", { name: /^I did it: Wash the dishes/ }).first(),
  ).toBeVisible()
  await back()
  await expect(page.getByRole("button", { name: /The tap drips/ })).toBeVisible()
  await expect(trouble(page)).toHaveCount(0)
})

test("back online: every screen loads what was missing by itself", async ({ signIn }) => {
  test.setTimeout(240_000)
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  const maya = await signUp("Maya Chen")
  await join(owner, house, maya)
  await createChore(owner, house, "Wash the dishes", owner)
  const page = await signIn(owner)
  // Its welcome would stand over the next screens.
  await openScreen(page, "progress")
  await passProgressWelcome(page)
  const button = (name: string | RegExp) => page.getByRole("button", { name }).first()
  const comesBack = async (back: () => Promise<void>) => {
    await expect(trouble(page).first()).toBeVisible({ timeout: 20_000 })
    await back()
    await expect(trouble(page)).toHaveCount(0, { timeout: 20_000 })
    await expectLoaded(page)
  }
  for (const screen of [
    "dashboard",
    "my-chores",
    "calendar",
    "board",
    "board-past",
    "household",
    "household-settings",
    "admin",
    "activity",
    "progress",
    "trophy-case",
    "hall-of-fame",
    "profile",
    "edit-profile",
    "notifications",
    "notification-preferences",
  ]) {
    await test.step(screen, async () => {
      const back = await cutOff(page)
      await reloadOn(page, screen)
      await comesBack(back)
    })
  }

  // The forms: what they need to open.
  for (const [screen, open] of [
    ["admin", () => button("Create chore").click()],
    ["board", () => button("Tell the house something…").click()],
    ["profile", () => button(/^Away mode/).click()],
  ] as const) {
    await test.step(`from ${screen}`, async () => {
      await reloadOn(page, screen)
      await expectLoaded(page)
      const back = await cutOff(page)
      await open()
      await comesBack(back)
    })
  }
})

test("a form that could not save keeps its words when the connection is back, and saves nothing", async ({
  signIn,
}) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  const page = await signIn(owner)
  await openScreen(page, "board")
  await page.getByRole("button", { name: "Tell the house something…" }).click()
  const title = page.getByRole("textbox", { name: "What's happening?" })
  await title.fill("Guests on Friday")
  await page.context().setOffline(true)
  await page.getByRole("button", { name: "Post", exact: true }).click()
  const message = page.getByRole("alert").filter({ hasText: NO_ANSWER })
  await expect(message).toBeVisible()

  await page.context().setOffline(false)
  await expect(message).toBeHidden()
  await expect(title).toHaveValue("Guests on Friday")
  const posts = () =>
    owner.api.get<{ posts: unknown[] }>(`/api/households/${house.id}/board`).then((b) => b.posts)
  expect(await posts()).toHaveLength(0)
  await page.getByRole("button", { name: "Post", exact: true }).click()
  await expect(page.getByRole("button", { name: "Guests on Friday", exact: true })).toBeVisible()
  expect(await posts()).toHaveLength(1)
})
