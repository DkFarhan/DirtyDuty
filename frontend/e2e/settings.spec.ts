import { expect, test } from "./support/fixtures"
import { createChore, createHousehold, signUp } from "./support/api"
import {
  dismissMoments,
  expectAccessible,
  openScreen,
  passProgressWelcome,
  reloadOn,
} from "./support/app"

test("Progress: the three tabs, and it opens on This week after a reload", async ({
  signIn,
}, testInfo) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  await createChore(owner, house, "Wash the dishes", owner)
  const page = await signIn(owner)

  await openScreen(page, "progress")
  // The one-time welcome story, scanned on its first card.
  await expect(page.getByRole("dialog", { name: "Welcome to Progress." })).toBeVisible({
    timeout: 20_000,
  })
  await expectAccessible(page, "progress-welcome", testInfo)
  await passProgressWelcome(page)

  const tab = (name: string) => page.getByRole("tab", { name, exact: true })
  await expect(tab("This week")).toHaveAttribute("aria-selected", "true")
  await expectAccessible(page, "progress-this-week", testInfo)
  await tab("Trophies").click()
  await expect(tab("Trophies")).toHaveAttribute("aria-selected", "true")
  await expectAccessible(page, "progress-trophies", testInfo)
  await tab("History").click()
  await expect(tab("History")).toHaveAttribute("aria-selected", "true")
  await expectAccessible(page, "progress-history", testInfo)

  await page.reload()
  await dismissMoments(page)
  await expect(tab("This week")).toHaveAttribute("aria-selected", "true")
})

test("Notification settings: turn on Monday recap and save", async ({ signIn }, testInfo) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const page = await signIn(owner)

  await openScreen(page, "notifications")
  await expectAccessible(page, "notifications", testInfo)
  await page.getByRole("button", { name: "Notification preferences" }).click()
  const recap = page.getByRole("switch", { name: "Monday recap" })
  await expect(recap).not.toBeChecked()
  await expectAccessible(page, "notification-preferences", testInfo)
  await recap.check()

  // The browser's Back asks first, and closing the question stays with the change.
  await page.goBack()
  const question = page.getByRole("dialog", { name: "Save your changes?" })
  await expect(question).toBeVisible()
  await expectAccessible(page, "notification-preferences-unsaved", testInfo)
  await question.getByRole("button", { name: "Close" }).click()
  await expect(recap).toBeChecked()

  await page.getByRole("button", { name: "Save preferences" }).click()
  await expect(page.getByRole("button", { name: "Save preferences" })).toBeDisabled()

  await page.reload()
  await expect(page.getByRole("switch", { name: "Monday recap" })).toBeChecked()
  await page.goBack()
  await expect(page.getByRole("heading", { name: "Notifications", level: 1 })).toBeVisible()
})

test("Away mode: turn it on, then off again", async ({ signIn }, testInfo) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const page = await signIn(owner)

  await openScreen(page, "away-mode")
  await expectAccessible(page, "away-mode", testInfo)
  await page.getByRole("button", { name: "Set away" }).click()
  // The default dates ("This weekend") start today on a weekend (away now: "I'm back now") and
  // later on a weekday (upcoming: "Cancel away dates"). Either way, turning it off ends it.
  const end = page.getByRole("button", { name: /^(Cancel away dates|I'm back now)$/ })
  await expect(end).toBeVisible()
  await expectAccessible(page, "away-mode-on", testInfo)
  await end.click()
  const confirm = page.getByRole("dialog", {
    name: /^(Cancel these away dates\?|End away mode now\?)$/,
  })
  await expect(confirm).toBeVisible()
  await expectAccessible(page, "away-end-sheet", testInfo)
  await confirm.getByRole("button", { name: /^(Cancel dates|End now)$/ }).click()
  await expect(page.getByRole("button", { name: "Set away" })).toBeVisible()
})

test("the trophy case's tabs look like the Board's, in dark and light", async ({ signIn }) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  for (const theme of ["dark", "light"] as const) {
    const page = await signIn(owner, theme)
    // Its welcome would stand over the trophy case.
    await openScreen(page, "progress")
    await passProgressWelcome(page)
    const looks = async (screen: string) => {
      await reloadOn(page, screen)
      await expect(page.getByRole("tab").first()).toBeVisible()
      return page.getByRole("tablist").evaluate((list) =>
        [list, ...list.querySelectorAll('[role="tab"]')].map((part) => {
          const { borderColor, borderRadius, backgroundColor, color, font, height, padding } =
            getComputedStyle(part)
          // The row itself carries no text.
          const text = part === list ? null : [color, font]
          return { borderColor, borderRadius, backgroundColor, height, padding, text }
        }),
      )
    }
    expect(await looks("trophy-case"), theme).toEqual(await looks("board"))
  }
})
