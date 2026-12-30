import type { Page } from "@playwright/test"
import { API_URL, createHousehold, signUp, type ApiUser } from "./support/api"
import { dismissMoments, expectAccessible } from "./support/app"
import { expect, test } from "./support/fixtures"

/** Words only the landing page has. */
const LANDING_WORDS = "Whose turn"

const landing = (page: Page) =>
  page.getByRole("heading", { level: 1, name: /Whose turn\s*is it\?/ })
const signInScreen = (page: Page) => page.getByRole("heading", { name: "Welcome back" })
const pathOf = (page: Page) => new URL(page.url()).pathname

async function fillSignIn(page: Page, user: Pick<ApiUser, "email" | "password">) {
  await page.getByLabel("Email").fill(user.email)
  await page.getByLabel("Password", { exact: true }).fill(user.password)
  await page.getByRole("button", { name: "Sign in", exact: true }).click()
}

async function expectHome(page: Page, name: string) {
  await expect(page.getByRole("heading", { name: new RegExp(name) }).first()).toBeVisible({
    timeout: 30_000,
  })
  expect(pathOf(page)).toBe("/")
}

test("a new visitor sees the landing page, and its links lead to sign-up and sign-in", async ({
  page,
}, testInfo) => {
  const response = await page.goto("/?utm_source=poster")
  expect(response!.headers()["cache-control"]).toBe("private, no-store")
  expect(await response!.text()).toContain(LANDING_WORDS)
  await expect(landing(page)).toBeVisible()
  await expectAccessible(page, "landing", testInfo)

  await page.getByRole("banner").getByRole("link", { name: "Sign in" }).click()
  await expect(signInScreen(page)).toBeVisible()
  expect(pathOf(page)).toBe("/login")

  // Trying to sign in starts a session (its first step does), but nobody is signed in. Asked for
  // here directly: a refused sign-in would count as a console error (e2e/console-summary.mjs).
  await page.request.get(`${API_URL}/api/auth/csrf`)
  expect((await page.context().cookies()).map((cookie) => cookie.name)).toContain("SESSION")
  await page.goto("/")
  await expect(landing(page)).toBeVisible()
  await page.getByRole("link", { name: "Get started free" }).first().click()
  await expect(page.getByRole("heading", { name: "Create account" })).toBeVisible()
  expect(pathOf(page)).toBe("/join")
})

test("the landing page is accessible at its end too", async ({ page }, testInfo) => {
  await page.goto("/")
  await expect(landing(page)).toBeVisible()
  await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight))
  await expect(page.getByRole("link", { name: "Privacy Policy" })).toBeInViewport()
  await expectAccessible(page, "landing-end", testInfo)
})

test("a shared link shows the landing page's picture and its short description", async ({
  page,
}) => {
  await page.goto("/")
  for (const [image, description] of [
    ['meta[property="og:image"]', 'meta[property="og:description"]'],
    ['meta[name="twitter:image"]', 'meta[name="twitter:description"]'],
  ]) {
    await expect(page.locator(image)).toHaveAttribute("content", /\/landing\/v8\/share-2\.png$/)
    await expect(page.locator(description)).toHaveAttribute(
      "content",
      "Free chore app for roommates and couples. No app store needed.",
    )
  }
  expect((await page.request.get("/landing/v8/share-2.png")).ok()).toBe(true)
})

/** The short texts under the titles on phones, and where in their scene they show. */
const PHONE_TEXTS = [
  ["board", 0.1, "Post a heads-up, plan the visit, share the shopping list."],
  ["board", 0.95, "See who has read it."],
  ["remind", 0.3, "Everyone picks their own voice and quiet hours."],
  ["wash", 0.96, "Collect thanks, and get the credit even when it wasn’t your job."],
] as const

/** Scrolls to a share of the way through a scene. */
const scrollInto = (page: Page, id: string, share: number) =>
  page.locator(`#${id}`).evaluate((el: HTMLElement, q) => {
    const [into, through] = ["--i", "--c"].map(
      (name) => +getComputedStyle(el).getPropertyValue(name),
    )
    window.scrollTo(0, el.offsetTop + ((into + through * q) * innerHeight) / 100)
  }, share)

for (const { height, shown } of [
  { height: 695, shown: true },
  { height: 553, shown: false },
]) {
  test(`phones ${height}px high ${shown ? "show" : "leave out"} the texts under the titles`, async ({
    page,
  }) => {
    await page.setViewportSize({ width: 375, height })
    await page.emulateMedia({ reducedMotion: "reduce" })
    await page.goto("/")
    for (const [id, share, text] of PHONE_TEXTS) {
      const scene = page.locator(`#${id}`)
      await scrollInto(page, id, share)
      const line = scene.getByText(text, { exact: true })
      // Its title shows either way: the reader is at the right place.
      await expect(scene.locator(".tx", { has: page.getByText(text) }).locator("h2")).toBeVisible()
      await expect(line).toBeVisible({ visible: shown })
    }
  })
}

test("a phone held sideways: on the Board nothing covers the text or the phone picture", async ({
  page,
}) => {
  await page.setViewportSize({ width: 734, height: 315 })
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/")
  const right = async (selector: string) => {
    const boxes = await page
      .locator(selector)
      .evaluateAll((els) => els.map((el) => el.getBoundingClientRect().right))
    return Math.max(...boxes)
  }

  await scrollInto(page, "board", 0.08)
  await expect(page.getByRole("heading", { name: /The fridge door/ })).toBeVisible()
  await expect(page.locator("#notes > *")).toHaveCount(3)
  for (const note of await page.locator("#notes > *").all()) await expect(note).toBeVisible()
  const phone = await page.locator("#bph").boundingBox()
  expect(await right("#notes > *")).toBeLessThanOrEqual(phone!.x)

  await scrollInto(page, "board", 0.97)
  await expect(page.getByRole("heading", { name: /Nobody can say/ })).toBeVisible()
  await expect(page.locator("#who3 > *").last()).toBeVisible()
  const text = await page.locator("#b2 p").boundingBox()
  for (const card of await page.locator("#who3 > *").all()) {
    expect((await card.boundingBox())!.y).toBeGreaterThanOrEqual(text!.y + text!.height)
  }
})

test("a phone held sideways: the whole Pause button is inside the film", async ({ page }) => {
  await page.setViewportSize({ width: 734, height: 315 })
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/")
  await scrollInto(page, "vid", 0.5)
  // With reduced motion the film waits, so the button says "Play".
  await expect(page.locator("#vb")).toBeInViewport({ ratio: 1 })
  const film = (await page.locator("#mv").boundingBox())!
  const button = (await page.locator("#vb").boundingBox())!
  expect(button.x).toBeGreaterThanOrEqual(film.x)
  expect(button.y).toBeGreaterThanOrEqual(film.y)
  expect(button.x + button.width).toBeLessThanOrEqual(film.x + film.width)
  expect(button.y + button.height).toBeLessThanOrEqual(film.y + film.height)
})

test("a small, nearly square window cuts off neither the newest reminder nor the streak orb", async ({
  page,
}) => {
  await page.setViewportSize({ width: 600, height: 500 })
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/")
  await scrollInto(page, "remind", 0.9)
  await expect(page.locator("#stack .nt")).toHaveCount(4)
  const phone = (await page.locator("#rph").boundingBox())!
  await expect
    .poll(async () => {
      const card = (await page.locator("#stack .nt").last().boundingBox())!
      return card.y + card.height
    })
    .toBeLessThan(phone.y + phone.height)

  await scrollInto(page, "orbs", 0.82)
  await expect(page.locator("#oname")).toHaveText("Eternal")
  await expect(page.locator("#orb")).toBeInViewport({ ratio: 1 })
})

test("the fallen things fit again when only the window's height changes", async ({ page }) => {
  await page.setViewportSize({ width: 980, height: 700 })
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/")
  await page.locator("#pit").scrollIntoViewIfNeeded()
  const width = () =>
    page
      .locator("#pit .fall")
      .first()
      .evaluate((el: HTMLElement) => el.offsetWidth)
  await expect.poll(width).toBeGreaterThan(0)
  const before = await width()
  await page.setViewportSize({ width: 980, height: 480 })
  await expect.poll(width).toBeLessThan(before * 0.9)
})

test("turning the phone keeps the reader at the same place", async ({ page }) => {
  const upright = { width: 393, height: 740 }
  await page.setViewportSize(upright)
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/")
  /** How far through a scene the reader is, 0 to 1. */
  const share = (id: string) =>
    page.locator(`#${id}`).evaluate((el: HTMLElement) => {
      const [into, through] = ["--i", "--c"].map(
        (name) => +getComputedStyle(el).getPropertyValue(name),
      )
      return (((scrollY - el.offsetTop) / innerHeight) * 100 - into) / through
    })
  // The Board too: its way through is longer upright than sideways.
  for (const [id, at] of [
    ["remind", 0.6],
    ["board", 0.9],
  ] as const) {
    await scrollInto(page, id, at)
    // The page has drawn this place before it is turned.
    await expect(page.locator(`#${id} > .stage`)).not.toHaveClass(/off/)
    for (const size of [{ width: 852, height: 345 }, upright]) {
      await page.setViewportSize(size)
      await expect.poll(() => share(id)).toBeCloseTo(at, 1)
    }
  }
})

test("upright, with the browser's bars hidden: the last scene stays until the end covers it", async ({
  page,
}) => {
  // Chrome on a computer has no such bars, so the page gets the height it has while they show.
  await page.route("**/*.css*", async (route) => {
    const response = await route.fetch()
    const css = (await response.text()).replace(
      /(\d*\.?\d+)svh\b/g,
      (_, share) => `${share * 6.59}px`,
    )
    await route.fulfill({ response, body: css })
  })
  await page.setViewportSize({ width: 393, height: 793 })
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/")
  await expect(landing(page)).toBeVisible()
  // The end still leaves a gap of 60px above it.
  await page.evaluate(() => {
    const end = document.getElementById("end")!
    window.scrollTo(0, end.getBoundingClientRect().top + window.scrollY - 60)
  })
  await expect
    .poll(() => page.locator("#end").evaluate((el) => el.getBoundingClientRect().top))
    .toBeCloseTo(60, 0)
  await expect(page.locator("#board > .stage")).toHaveClass(/off/)
  await expect(page.locator("#come > .stage")).not.toHaveClass(/off/)
})

test("a signed-in person always gets the app, never any of the landing page", async ({
  signIn,
}) => {
  const user = await signUp("Priya Nair")
  await createHousehold(user)
  const page = await signIn(user)

  const first = await page.goto("/")
  expect(await first!.text()).not.toContain(LANDING_WORDS)
  await expectHome(page, "Priya")
  const again = await page.reload()
  expect(await again!.text()).not.toContain(LANDING_WORDS)
  await expectHome(page, "Priya")

  const second = await page.context().newPage()
  const response = await second.goto("/")
  expect(await response!.text()).not.toContain(LANDING_WORDS)
  await expectHome(second, "Priya")

  // Sign-in has nothing to ask them.
  await second.goto("/login")
  await expectHome(second, "Priya")
})

test("a tapped alert opens its screen, through sign-in when signed out", async ({
  page,
  signIn,
}) => {
  const user = await signUp("Tomas Reyes")
  await createHousehold(user)

  const signedIn = await signIn(user)
  await signedIn.goto("/?screen=my-chores")
  await expect(signedIn.getByRole("heading", { name: "My Chores" }).first()).toBeVisible({
    timeout: 30_000,
  })

  await page.goto("/?screen=my-chores")
  await expect(signInScreen(page)).toBeVisible()
  await expect.poll(() => pathOf(page)).toBe("/login")
  await page.reload()
  await expect(signInScreen(page)).toBeVisible()
  await fillSignIn(page, user)
  await expectHome(page, "Tomas")
})

test("a failed Google sign-in says so, at /login", async ({ page }) => {
  await page.goto("/?auth=google-error")
  await expect(page.getByText("Google sign-in was not completed. Please try again.")).toBeVisible()
  await expect.poll(() => page.url()).toMatch(/\/login$/)
})

test("signing out ends at /login, and Back never breaks", async ({ page }) => {
  const user = await signUp("Hana Sato")
  await createHousehold(user)
  await page.goto("/login")
  await fillSignIn(page, user)
  await expectHome(page, "Hana")
  await dismissMoments(page)

  await page.goto("/?screen=profile")
  await page.getByRole("button", { name: "Sign out" }).click()
  await expect(signInScreen(page)).toBeVisible()
  expect(pathOf(page)).toBe("/login")
  await page.reload()
  await expect(signInScreen(page)).toBeVisible()
  expect(pathOf(page)).toBe("/login")

  // Signed in again and moved around: Back works across a reload, though it began at /login.
  await fillSignIn(page, user)
  await expectHome(page, "Hana")
  await dismissMoments(page)
  await page.getByRole("button", { name: "Board", exact: true }).first().click()
  const board = page.getByRole("heading", { name: /Board/ }).first()
  await expect(board).toBeVisible()
  await page.reload()
  await expect(board).toBeVisible()
  for (const again of [false, true]) {
    if (again) {
      await page.goForward()
      await expect(board).toBeVisible()
    }
    await page.goBack()
    await expectHome(page, "Hana")
  }

  // The session ended while the app was closed: opening a screen leads to sign-in, not the landing
  // page. (Closed first, or a request still under way would be refused: a console error.)
  await page.goto("about:blank")
  await page.context().clearCookies()
  await page.goto("/?screen=household")
  await expect(signInScreen(page)).toBeVisible({ timeout: 30_000 })
  await expect.poll(() => pathOf(page)).toBe("/login")

  await page.goto("/")
  await expect(landing(page)).toBeVisible()
})

test("an invite link works for a new person and a signed-in one", async ({ page, signIn }) => {
  const owner = await signUp("Ines Costa")
  const household = await createHousehold(owner, "Cedar House")
  const link = await owner.api.get<{ token?: string; url?: string }>(
    `/api/households/${household.id}/invite-link`,
  )
  const path = `/join/${link.token ?? link.url!.split("/").pop()!}`

  await page.goto(path)
  await expect(page.getByText("Cedar House").first()).toBeVisible()
  expect(pathOf(page)).toBe(path)
  const guest = await signUp("Leo Brandt")
  await page.getByRole("button", { name: "I already have an account" }).click()
  await expect(signInScreen(page)).toBeVisible()
  expect(pathOf(page)).toBe("/login")
  await fillSignIn(page, guest)
  await expect(page.getByText(/Welcome to Cedar House/)).toBeVisible({ timeout: 30_000 })
  expect(pathOf(page)).toBe("/")

  const member = await signIn(await signUp("Mira Olsen"))
  await member.goto(path)
  await member.getByRole("button", { name: /^Join/ }).click()
  await expect(member.getByText(/Welcome to Cedar House/)).toBeVisible({ timeout: 30_000 })
  expect(pathOf(member)).toBe("/")
})

test("two tabs with different invites: a refresh keeps each tab's own", async ({ page }) => {
  const invite = async (owner: string, name: string) => {
    const user = await signUp(owner)
    const household = await createHousehold(user, name)
    const link = await user.api.get<{ token?: string; url?: string }>(
      `/api/households/${household.id}/invite-link`,
    )
    return `/join/${link.token ?? link.url!.split("/").pop()!}`
  }
  const guest = await signUp("Noor Haddad")
  const paths = [await invite("Ida Berg", "Birch House"), await invite("Owen Pike", "Willow House")]

  const second = await page.context().newPage()
  for (const [tab, path, name] of [
    [page, paths[0], "Birch House"],
    [second, paths[1], "Willow House"],
  ] as const) {
    await tab.goto(path)
    await expect(tab.getByText(name).first()).toBeVisible()
    await tab.getByRole("button", { name: "I already have an account" }).click()
    await expect(signInScreen(tab)).toBeVisible()
  }

  await page.reload()
  await expect(signInScreen(page)).toBeVisible()
  expect(page.url()).toMatch(/\/login$/)
  await fillSignIn(page, guest)
  await expect(page.getByText(/Welcome to Birch House/)).toBeVisible({ timeout: 30_000 })

  // Done here: another refresh doesn't pick up the other tab's invite.
  await page.reload()
  await expectHome(page, "Noor")
  const households = await guest.api.get<{ name: string }[]>("/api/households")
  expect(households.map(({ name }) => name)).toEqual(["Birch House"])

  // The other tab still has its own.
  await second.reload()
  await expect(second.getByText(/Welcome to Willow House/)).toBeVisible({ timeout: 30_000 })
})

test("a footer link shows somebody signed in the landing page too, and Back returns", async ({
  signIn,
}) => {
  const user = await signUp("Tessa Lind")
  await createHousehold(user)
  const page = await signIn(user)
  await page.goto("/couples")
  await page.getByRole("contentinfo").getByRole("link", { name: "Board" }).click()
  await expect(page.locator("#board")).toBeFocused()
  await expect(page.locator('link[rel="canonical"]')).toHaveAttribute("href", /^https:[^?]+$/)
  await page.goBack()
  await expect(page.getByRole("heading", { level: 1 })).toHaveText(/come between you/)
  await page.goto("/")
  await expectHome(page, "Tessa")
})
