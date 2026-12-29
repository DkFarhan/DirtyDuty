import type { Page } from "@playwright/test"
import { helpAnswer } from "../lib/help/answers"
import { createHousehold, signUp } from "./support/api"
import { expectAccessible, openScreen } from "./support/app"
import { expect, test } from "./support/fixtures"

const question = (page: Page, name: string) => page.getByRole("heading", { level: 1, name })
const pathOf = (page: Page) => new URL(page.url()).pathname

// No test here sends a vote: "Was this helpful?" would count towards the day's totals.

test("the help center's front page opens a topic from its address, and searches", async ({
  page,
}, testInfo) => {
  await page.goto("/help#chores")
  await expect(question(page, "How can we help?")).toBeVisible()
  await expect(page.getByRole("link", { name: "How do I add a chore?" })).toBeVisible()
  await expectAccessible(page, "help", testInfo)

  const search = page.getByRole("searchbox", { name: "Search help" })
  await search.fill("streak")
  await page.keyboard.press("ArrowDown")
  await page.keyboard.press("Enter")
  await expect(question(page, helpAnswer("how-streaks-work")!.question)).toBeVisible()
})

test("an answer goes from its first tap to the end on a phone", async ({ page }, testInfo) => {
  const { question: title, steps } = helpAnswer("add-a-chore")!
  await page.goto("/help/add-a-chore")
  await expect(question(page, title)).toBeVisible()
  await expectAccessible(page, "help-answer", testInfo)

  const rows = page.getByRole("main").getByRole("list").first().getByRole("listitem")
  await expect(rows).toHaveCount(steps!.length)
  for (let at = 1; at <= steps!.length; at++) {
    await page
      .getByRole("button", { name: new RegExp(`^Step ${at} of ${steps!.length}: `) })
      .click()
  }
  // Folded away again, with the steps back in view.
  await expect(page.getByRole("button", { name: /^Step \d+ of/ })).toHaveCount(0)
  await expect(rows.first()).toBeInViewport()
})

test("an address that doesn't exist in the help center is a 404", async ({ page }) => {
  const response = await page.goto("/help/no-such-page")
  expect(response!.status()).toBe(404)
  await expect(page.getByRole("heading", { name: /not found/i })).toBeVisible()
})

test("Show me in the app opens the answer, and Back returns to Help & support, signed in", async ({
  signIn,
}) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const page = await signIn(owner)
  await openScreen(page, "help-support")
  await page.getByRole("button", { name: /^Chores and turns/ }).click()
  const row = page.getByRole("button", { name: "How do I add a chore?" })
  await row.click()
  await page.getByRole("link", { name: "Show me" }).click()
  await expect(question(page, "How do I add a chore?")).toBeVisible()
  expect(pathOf(page)).toBe("/help/add-a-chore")

  await page.goBack()
  await expect(page.getByRole("heading", { name: "Help & support" })).toBeVisible()
  await expect(row).toHaveAttribute("aria-expanded", "true")
})

test("opened from the home screen, the help center stays, with a way back to the app", async ({
  page,
}) => {
  // What an iPhone's home screen app reports.
  await page.addInitScript(() =>
    Object.defineProperty(navigator, "standalone", { get: () => true }),
  )
  await page.goto("/help/add-a-chore")
  await expect(question(page, "How do I add a chore?")).toBeVisible()
  expect(pathOf(page)).toBe("/help/add-a-chore")
  await expect(page.getByRole("link", { name: "Back to DirtyDuty" })).toBeVisible()
  await expect(page.getByRole("link", { name: "Get started free" })).toBeHidden()
  // Its footer leaves out what the app from the home screen would send to sign-in.
  await expect(page.getByRole("contentinfo").getByRole("link")).toHaveText([
    "Help",
    "Contact support",
    "Privacy Policy",
    "Terms of Service",
  ])
})
