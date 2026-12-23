import { expect, test } from "./support/fixtures"
import { createChore, createHousehold, signUp } from "./support/api"
import { dismissMoments, expectAccessible, openScreen, passProgressWelcome } from "./support/app"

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
  const recap = page.getByRole("checkbox", { name: "Monday recap" })
  await expect(recap).not.toBeChecked()
  await recap.check()
  await page.getByRole("button", { name: "Save preferences" }).click()
  await expect(page.getByRole("button", { name: "Save preferences" })).toBeDisabled()

  await page.reload()
  await expect(page.getByRole("checkbox", { name: "Monday recap" })).toBeChecked()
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
