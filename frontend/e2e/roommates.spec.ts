import type { Page } from "@playwright/test"
import { expectAccessible } from "./support/app"
import { expect, test } from "./support/fixtures"

// A phone, as most visitors have.
test.use({ hasTouch: true })

const headline = (page: Page) => page.getByRole("heading", { level: 1 })
const note = (page: Page, text: RegExp) => page.getByRole("button", { name: text })
const throwAll = (page: Page) => page.getByRole("button", { name: "Throw them all" })
const putBack = (page: Page) => page.getByRole("button", { name: "Put them back" })
const point = (page: Page, name: RegExp) =>
  page.locator("main button[aria-pressed]", { hasText: name })

const REMINDER = "Take out trash is overdue. The task has requested a manager."
const BEFORE = "Retire the fridge notes."
const AFTER = "What changed? The app does the asking."

test("a visitor opens the roommates page, throws every note and puts them back", async ({
  page,
}, testInfo) => {
  const response = await page.goto("/roommates")
  // Every word is there without JavaScript.
  const html = await response!.text()
  for (const words of [REMINDER, "Cover for someone", "Can it split rent and bills?"]) {
    expect(html).toContain(words)
  }
  await expect(headline(page)).toHaveText(BEFORE)
  expect(new URL(page.url()).pathname).toBe("/roommates")
  await expectAccessible(page, "roommates", testInfo)

  await note(page, /not a tower game/).tap()
  await expect(note(page, /not a tower game/)).toBeHidden()
  await expect(page.getByText(REMINDER)).toBeVisible()
  await throwAll(page).tap()
  await expect(headline(page)).toHaveText(AFTER)
  await expect(note(page, /pls vacuum/)).toBeHidden()
  await expectAccessible(page, "roommates-empty", testInfo)

  await putBack(page).tap()
  await expect(headline(page)).toHaveText(BEFORE)
  await expect(note(page, /not a tower game/)).toBeVisible()
  await expect(page.getByText(REMINDER)).toBeHidden()
})

test("the keyboard throws the notes and never loses its place", async ({ page }) => {
  await page.goto("/roommates")
  await note(page, /whose PAN/).focus()
  await page.keyboard.press("Enter")
  // The falling note takes no focus any more: Shift+Tab goes past it.
  await page.keyboard.press("Shift+Tab")
  await expect(note(page, /whose PAN/)).not.toBeFocused()
  await note(page, /tower game/).focus()
  for (const next of [/HAIR/, /not mad/, /pls vacuum/]) {
    await page.keyboard.press("Enter")
    await expect(note(page, next)).toBeFocused()
  }
  await page.keyboard.press("Enter")
  await expect(putBack(page)).toBeFocused()
  await page.keyboard.press("Enter")
  await expect(throwAll(page)).toBeFocused()
  await expect(note(page, /whose PAN/)).toBeVisible()
})

test("the phone plays its three points, and pauses", async ({ page }) => {
  await page.goto("/roommates")
  await page.getByRole("button", { name: "Pause" }).scrollIntoViewIfNeeded()
  const [first, second] = [point(page, /Know whose turn/), point(page, /Show who does/)]
  await expect(first).toHaveAttribute("aria-pressed", "true")
  await expect(second).toHaveAttribute("aria-pressed", "true", { timeout: 8_000 })
  await page.getByRole("button", { name: "Pause" }).tap()
  await page.waitForTimeout(5_000)
  await expect(second).toHaveAttribute("aria-pressed", "true")
  await page.getByRole("button", { name: "Play" }).tap()
  await expect(point(page, /Cover for/)).toHaveAttribute("aria-pressed", "true", { timeout: 8_000 })
})

test("with reduced motion the phone stays still, and a note goes at once", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/roommates")
  await note(page, /whose PAN/).tap()
  await expect(note(page, /whose PAN/)).toBeHidden({ timeout: 300 })
  await page.getByRole("button", { name: "Play" }).scrollIntoViewIfNeeded()
  await page.waitForTimeout(5_000)
  await expect(point(page, /Know whose turn/)).toHaveAttribute("aria-pressed", "true")
  // The keyboard goes on to the next point.
  await page.getByRole("button", { name: "Next point" }).press("Enter")
  await expect(point(page, /Show who does/)).toHaveAttribute("aria-pressed", "true")
  await expect(page.getByRole("button", { name: "Play" })).toBeVisible()
})

test("a footer link opens the landing page at its scene, and Back returns", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/roommates")
  const medals = page.locator("footer").getByRole("link", { name: "Medals" })
  const scrolled = () => page.evaluate(() => Math.round(window.scrollY))
  await medals.click()
  await expect(page.locator("#wash")).toBeFocused()
  expect(new URL(page.url()).hash).toBe("#wash")
  // The medals come late in their scene: the same moment as from the landing page's own footer.
  const arrived = await scrolled()
  await medals.click()
  await expect.poll(scrolled).toBeCloseTo(arrived, -1)
  expect(arrived).toBeGreaterThan(
    await page.locator("#wash").evaluate((el: HTMLElement) => el.offsetTop + 500),
  )
  await page.goBack()
  await expect(headline(page)).toHaveText(BEFORE)
  await page.getByRole("contentinfo").getByRole("link", { name: "Questions" }).click()
  await expect(page.locator("#qs details").first()).toHaveAttribute("open", "")
  await expect(page.locator("#qs summary").first()).toBeInViewport()
})
