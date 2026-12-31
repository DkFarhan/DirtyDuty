import type { Page } from "@playwright/test"
import { expectAccessible } from "./support/app"
import { expect, test } from "./support/fixtures"

// A phone, as most visitors have.
test.use({ hasTouch: true })

const word = (page: Page) => page.locator("[data-word]").first()
/** The food is there: from here on the first word is only a shape under it. */
const foodStarted = (page: Page) => expect(page.locator("section[data-filled]")).toBeVisible()

/**
 * A swipe that starts in the middle of the first word; {@link before} runs before the finger is
 * lifted. Single touches, because Input.synthesizeScrollGesture scrolls no page in Linux.
 */
async function swipe(
  page: Page,
  { x = 0, y = 0 }: { x?: number; y?: number },
  before?: () => Promise<void>,
) {
  const box = (await word(page).boundingBox())!
  const client = await page.context().newCDPSession(page)
  const touch = (type: "touchStart" | "touchMove", part: number) =>
    client.send("Input.dispatchTouchEvent", {
      type,
      touchPoints: [{ x: box.x + box.width / 2 + x * part, y: box.y + box.height / 2 + y * part }],
    })
  await touch("touchStart", 0)
  for (let step = 1; step <= 10; step++) await touch("touchMove", step / 10)
  await before?.()
  await client.send("Input.dispatchTouchEvent", { type: "touchEnd", touchPoints: [] })
}

test("a visitor finds the about page in the footer and can read all of it", async ({
  page,
}, testInfo) => {
  await page.goto("/families")
  await page.locator("footer").getByRole("link", { name: "About", exact: true }).click()
  await expect(page).toHaveURL(/\/about$/)
  await expect(page.getByRole("heading", { level: 1 })).toHaveText(
    "We took the worst job in the house.",
  )
  await expect(page).toHaveTitle("About DirtyDuty: why we built a chore app")
  await expect(page.locator("footer [aria-current]")).toHaveText("About")

  // Every word is there without JavaScript.
  const html = await (await page.request.get("/about")).text()
  for (const words of [
    "Not the dishes. The asking.",
    "“I did it last time.”",
    "Smell the trash.",
    "Unless you did. It keeps the history.",
    "Nobody can search for your home.",
    "never charge you without your agreement.",
    "And then it’s done.",
    "Got an idea?",
    "Anyone who shares a sink.",
  ]) {
    expect(html).toContain(words)
  }

  await foodStarted(page)
  await expectAccessible(page, "about", testInfo)
  await page.locator("footer").scrollIntoViewIfNeeded()
  await expectAccessible(page, "about-end", testInfo)
})

test("swiping across the letters wipes them, and up from them scrolls the page", async ({
  page,
}) => {
  await page.goto("/about")
  await foodStarted(page)
  const sponge = page.locator("section img")
  await expect(sponge).toHaveCSS("opacity", "0")
  await swipe(page, { x: -120 }, () => expect(sponge).toHaveCSS("opacity", "1"))
  expect(await page.evaluate(() => scrollY)).toBe(0)

  await swipe(page, { y: -150 })
  await expect.poll(() => page.evaluate(() => scrollY)).toBeGreaterThan(100)
})

test("with reduced motion the name is full at once and nothing moves", async ({ page }) => {
  await page.emulateMedia({ reducedMotion: "reduce" })
  await page.goto("/about")
  await foodStarted(page)
  const before = await page.screenshot()
  await page.waitForTimeout(1_000)
  expect((await page.screenshot()).equals(before)).toBe(true)
  expect(await page.evaluate(() => document.getAnimations().length)).toBe(0)
})
