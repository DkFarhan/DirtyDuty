import type { Page } from "@playwright/test"
import { expectAccessible } from "./support/app"
import { expect, test } from "./support/fixtures"

// A phone, as most visitors have.
test.use({ hasTouch: true })

const BEFORE = "Chores shouldn’t come between you."
const AFTER = "There you are."

const headline = (page: Page) => page.getByRole("heading", { level: 1 })
const thing = (page: Page, name: string) => page.getByRole("button", { name, exact: true })
const clear = (page: Page) => page.getByRole("button", { name: "Clear the couch" })
const putBack = (page: Page) => page.getByRole("button", { name: "Put it all back" })
/** A point about the shared list, or one of the three words. */
const pick = (page: Page, name: RegExp) =>
  page.locator("main button[aria-pressed]", { hasText: name })
const height = (page: Page) => page.evaluate(() => document.documentElement.scrollHeight)

test("a visitor opens the couples page, clears the couch and puts it all back", async ({
  page,
}, testInfo) => {
  const response = await page.goto("/couples")
  // Every word is there without JavaScript.
  const html = await response!.text()
  for (const words of [AFTER, "Not just groceries.", "One tap, one sticker.", "keep score of us"]) {
    expect(html).toContain(words)
  }
  await expect(headline(page)).toHaveText(BEFORE)
  await expectAccessible(page, "couples", testInfo)
  const before = await height(page)

  await thing(page, "Trash").tap()
  await expect(thing(page, "Trash")).toBeHidden()
  await expect(page.getByText("Trash: the app reminded Sam.")).toBeVisible()
  await clear(page).tap()
  await expect(headline(page)).toHaveText(AFTER)
  await expect(thing(page, "Kitchen")).toBeHidden()
  expect(await height(page)).toBe(before)
  // Once the evening is there.
  await page.waitForTimeout(1_000)
  await expectAccessible(page, "couples-clear", testInfo)

  await putBack(page).tap()
  await expect(headline(page)).toHaveText(BEFORE)
  await expect(thing(page, "Trash")).toBeVisible()
})

test("the keyboard clears the couch without losing its place, and picks a word", async ({
  page,
}) => {
  await page.goto("/couples")
  await thing(page, "Trash").focus()
  for (const next of ["Laundry", "Dishes", "Bathroom", "Kitchen"]) {
    await page.keyboard.press("Enter")
    await expect(thing(page, next)).toBeFocused()
  }
  await page.keyboard.press("Enter")
  await expect(putBack(page)).toBeFocused()
  await page.keyboard.press("Enter")
  await expect(clear(page)).toBeFocused()

  await expect(pick(page, /Remind\./)).toHaveAttribute("aria-pressed", "true")
  await pick(page, /Trade\./).press("Enter")
  await expect(pick(page, /Trade\./)).toHaveAttribute("aria-pressed", "true")
  await expect(page.getByRole("img", { name: /swap one chore/ })).toBeInViewport()
  await pick(page, /Thank\./).press("Space")
  await expect(page.getByRole("img", { name: /Stickers/ })).toBeInViewport()
})

test("the shared list plays, pauses and keeps its height", async ({ page }) => {
  await page.goto("/couples")
  const phone = page.locator("main [aria-hidden='true']", { hasText: "’s phone" })
  await pick(page, /You notice/).scrollIntoViewIfNeeded()
  const before = await height(page)
  await expect(phone).toContainText("Milk", { timeout: 8_000 })
  await page.getByRole("button", { name: "Pause" }).tap()
  const paused = await phone.textContent()
  await page.waitForTimeout(1_500)
  expect(await phone.textContent()).toBe(paused)

  await pick(page, /One of you gets it/).press("Enter")
  await expect(phone).toContainText("Sam’s phone")
  await expect(phone).toContainText("Milk bought", { timeout: 8_000 })
  await expect(pick(page, /Not just groceries/)).toHaveAttribute("aria-pressed", "true", {
    timeout: 8_000,
  })
  await expect(phone).toContainText("Add to Party…", { timeout: 10_000 })
  expect(await height(page)).toBe(before)
})

test("with reduced motion the list shows the end of each point and stays still", async ({
  page,
}) => {
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/couples")
  const phone = page.locator("main [aria-hidden='true']", { hasText: "’s phone" })
  await pick(page, /You notice/).scrollIntoViewIfNeeded()
  await expect(phone).toContainText("Dish soap")
  await pick(page, /Not just groceries/).press("Enter")
  await expect(phone).toContainText("Sunscreen")
  const shown = await phone.textContent()
  await page.waitForTimeout(2_000)
  expect(await phone.textContent()).toBe(shown)
  await expect(page.getByRole("button", { name: "Pause" })).toBeHidden()
})
