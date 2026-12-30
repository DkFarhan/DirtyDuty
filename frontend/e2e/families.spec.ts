import type { Locator, Page } from "@playwright/test"
import { expectAccessible } from "./support/app"
import { expect, test } from "./support/fixtures"

// A phone, as most visitors have.
test.use({ hasTouch: true })

const BEFORE = "Nobody did it."
const AFTER = "Everybody did it."

const headline = (page: Page) => page.getByRole("heading", { level: 1 })
/** A thing in the kitchen, by its name. */
const thing = (page: Page, name: string) =>
  page.getByRole("button", { name: new RegExp(`^${name}: `) })
const next = (page: Page) => page.getByRole("button", { name: "Find out who’s next" })
const messUp = (page: Page) => page.getByRole("button", { name: "Mess it up again" })
/** The evening's four times, or the week's seven days, with their pause button. */
const evening = (page: Page) => page.getByRole("group", { name: "Time of the evening" })
const week = (page: Page) => page.getByRole("group", { name: "Days" })
/** The whole part, not only its buttons: the evening plays while Leo's phone is in view. */
const show = (group: Locator) =>
  group.evaluate((el) => el.closest("section")!.scrollIntoView({ block: "center" }))
const height = (page: Page) => page.evaluate(() => document.documentElement.scrollHeight)

test("a visitor opens the families page, cleans the kitchen and messes it up again", async ({
  page,
}, testInfo) => {
  const response = await page.goto("/families")
  // Every word is there without JavaScript, all seven days too.
  const html = await response!.text()
  for (const words of [
    AFTER,
    "“I did it last time.”",
    "We’re out of milk.",
    "Grandma’s coming Sunday.",
    "Practice runs late.",
    "Leo’s off to camp.",
    "Dad cleans the bathroom.",
    "Nothing to sort out.",
    "Does it pay allowance?",
  ]) {
    expect(html).toContain(words)
  }
  await expect(headline(page)).toHaveText(BEFORE)
  await expectAccessible(page, "families", testInfo)
  const before = await height(page)

  await thing(page, "Dishes").tap()
  await expect(thing(page, "Dishes")).toHaveAccessibleName("Dishes: Dad did it")
  await expect(headline(page)).toHaveText(BEFORE)
  await next(page).tap()
  await expect(headline(page)).toHaveText(AFTER)
  expect(await height(page)).toBe(before)
  // Once the page is mint and the tags have turned.
  await page.waitForTimeout(1_000)
  await expectAccessible(page, "families-clean", testInfo)

  await messUp(page).tap()
  await expect(headline(page)).toHaveText(BEFORE)
  await expect(thing(page, "Dishes")).toHaveAccessibleName("Dishes: Nobody")
})

test("the keyboard cleans the kitchen without losing its place", async ({ page }) => {
  await page.goto("/families")
  const things = page.locator("main button", { hasText: "Nobody" })
  await expect(things).toHaveCount(5)
  await things.first().focus()
  for (let i = 0; i < 5; i++) {
    await page.keyboard.press(i % 2 ? "Space" : "Enter")
    await expect(things.nth(i)).toBeFocused()
    await expect(things.nth(i)).toHaveAttribute("aria-disabled", "true")
    await page.keyboard.press("Tab")
  }
  await expect(headline(page)).toHaveText(AFTER)
  await expect(messUp(page)).toBeFocused()
  await page.keyboard.press("Enter")
  await expect(next(page)).toBeFocused()
  await expect(headline(page)).toHaveText(BEFORE)
})

test("the evening and the week play, pause and keep their height", async ({ page }) => {
  await page.goto("/families")
  const before = await height(page)
  for (const [group, last] of [
    [evening(page), "9:06"],
    [week(page), "Sun"],
  ] as const) {
    const button = (name: string) => group.getByRole("button", { name, exact: true })
    const isOn = (name: string) => expect(button(name)).toHaveAttribute("aria-pressed", "true")
    const shown = async () => (await group.locator("[aria-pressed='true']").textContent())!
    const goesOnFrom = (name: string) =>
      expect(button(name)).toHaveAttribute("aria-pressed", "false", { timeout: 8_000 })
    await show(group)
    await goesOnFrom(await shown())
    await button("Pause").tap()
    const paused = await shown()
    await page.waitForTimeout(4_200)
    await isOn(paused)
    await button("Play").tap()
    await show(group)
    await goesOnFrom(paused)

    // A tap shows that one and stops.
    await button(last).tap()
    await isOn(last)
    await expect(button("Play")).toBeVisible()
    await page.waitForTimeout(4_200)
    await isOn(last)
  }
  await expect(page.getByRole("heading", { name: "Nothing to sort out." })).toBeVisible()
  expect(await height(page)).toBe(before)
})

test("with reduced motion the evening shows its end, the week Monday, and both stay still", async ({
  page,
}) => {
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/families")
  for (const [group, shown, other] of [
    [evening(page), "9:06", "6:00"],
    [week(page), "Mon", "Fri"],
  ] as const) {
    const button = (name: string) => group.getByRole("button", { name, exact: true })
    await show(group)
    await page.waitForTimeout(4_200)
    await expect(button(shown)).toHaveAttribute("aria-pressed", "true")
    await button(other).tap()
    await expect(button(other)).toHaveAttribute("aria-pressed", "true")
  }
})
