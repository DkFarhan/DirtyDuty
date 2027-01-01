import type { Page, TestInfo } from "@playwright/test"
import { expect, test } from "./support/fixtures"
import { createChore, createHousehold, join, signUp } from "./support/api"
import { expectAccessible, expectDarkOnMint, openScreen, passProgressWelcome } from "./support/app"

/**
 * axe on every main screen and every sheet the flows open, in dark and light. The flow specs scan
 * as they go (dark); this one covers both themes in one pass. Fails on serious/critical issues
 * that e2e/a11y-allowlist.json doesn't name, and in dark mode on light words or icons on mint.
 */
for (const theme of ["dark", "light"] as const) {
  test(`accessibility: main screens and sheets (${theme})`, async ({ signIn }, testInfo) => {
    test.setTimeout(300_000)
    const owner = await signUp("Olivia Hart")
    const house = await createHousehold(owner)
    const maya = await signUp("Maya Chen")
    await join(owner, house, maya)
    await createChore(owner, house, "Wash the dishes", owner, null)
    await createChore(owner, house, "Take out the trash", maya, null)

    const page = await signIn(owner, theme)
    const scan = async (label: string) => {
      await expectAccessible(page, `${label}-${theme}`, testInfo)
      if (theme === "dark") await expectDarkOnMint(page, label)
    }
    const sheet = async (
      open: () => Promise<void>,
      label: string,
      close: "back" | "button" = "back",
    ) => {
      await open()
      const dialog = page.getByRole("dialog").last()
      await expect(dialog).toBeVisible()
      await scan(label)
      // On the post and chore forms, Back leaves the form along with the sheet: those close with Close.
      if (close === "back") await page.goBack()
      else await dialog.getByRole("button", { name: "Close" }).click()
      await expect(page.getByRole("dialog")).toHaveCount(0)
    }

    await openScreen(page, "dashboard")
    await scan("home")
    await openScreen(page, "my-chores")
    await scan("my-chores")
    await sheet(
      () => page.getByRole("button", { name: "More actions for Wash the dishes" }).first().click(),
      "chore-sheet",
    )
    await page.getByRole("button", { name: "Open the household calendar" }).click()
    await expect(page.locator("h1").first()).toBeVisible()
    await scan("calendar")

    await openScreen(page, "board")
    await scan("board")
    await page.getByRole("tab", { name: /^Lists/ }).click()
    await scan("lists")
    await openScreen(page, "board")
    await page.getByRole("button", { name: "Tell the house something…" }).click()
    await page.getByRole("textbox", { name: "What's happening?" }).fill("House dinner")
    await scan("post-form")
    await sheet(
      () => page.getByRole("button", { name: /^Type/ }).click(),
      "post-type-sheet",
      "button",
    )
    await sheet(
      () => page.getByRole("button", { name: /^Notify/ }).click(),
      "post-notify-sheet",
      "button",
    )

    await openScreen(page, "household")
    await scan("household")
    await sheet(
      () => page.getByRole("button", { name: "Actions for Maya Chen" }).click(),
      "member-sheet",
    )
    await page.getByRole("button", { name: /^Activity/ }).click()
    await expect(page.getByRole("heading", { name: "Activity", level: 1 })).toBeVisible()
    await scan("activity")
    for (const filter of ["Type", "Person", "Date"]) {
      await sheet(
        () => page.getByRole("button", { name: filter, exact: true }).click(),
        `activity-${filter.toLowerCase()}-sheet`,
      )
    }
    await sheet(
      () => page.getByRole("button", { name: /created Take out the trash/ }).click(),
      "activity-details-sheet",
    )
    await page.getByRole("button", { name: /created Take out the trash/ }).click()
    await page.getByRole("button", { name: "See this chore’s history" }).click()
    await expect(page.getByText(/created this chore/).first()).toBeVisible()
    await scan("chore-history")

    await openScreen(page, "admin")
    await scan("manage-chores")
    await page.getByRole("button", { name: "Create chore", exact: true }).click()
    await expect(page.getByRole("heading", { name: "Create a chore", level: 1 })).toBeVisible()
    await scan("chore-form")
    await sheet(
      () => page.getByRole("button", { name: /^How often/ }).click(),
      "how-often-sheet",
      "button",
    )
    await sheet(() => page.getByRole("button", { name: /^Who/ }).click(), "who-sheet", "button")

    await openProgress(page)
    for (const tab of ["This week", "Trophies", "History"]) {
      await page.getByRole("tab", { name: tab, exact: true }).click()
      await scan(`progress-${tab.toLowerCase().replace(" ", "-")}`)
    }

    for (const screen of [
      "profile",
      "notifications",
      "privacy-security",
      "away-mode",
      "household-settings",
    ]) {
      await openScreen(page, screen)
      await scan(screen)
    }
    await openScreen(page, "notifications")
    await page.getByRole("button", { name: "Notification preferences" }).click()
    await expect(page.getByRole("switch", { name: "Quiet hours" })).toBeVisible()
    await scan("notification-preferences")
    await sheet(
      () => page.getByRole("button", { name: /^Notification style/ }).click(),
      "notification-style-sheet",
    )
    await openScreen(page, "profile")
    await page.getByRole("button", { name: "Help & support" }).click()
    await expect(page.locator("h1").first()).toBeVisible()
    await scan("help")

    await memberSheets(await signIn(maya, theme), theme, testInfo)
  })
}

async function openProgress(page: Page) {
  await openScreen(page, "progress")
  // The one-time welcome can open a moment after the tabs show, so wait for it first.
  await expect(page.getByRole("dialog", { name: "Welcome to Progress." })).toBeVisible({
    timeout: 20_000,
  })
  await passProgressWelcome(page)
}

/** Sheets only a plain member sees: the hand-off picker. */
async function memberSheets(page: Page, theme: "dark" | "light", testInfo: TestInfo) {
  await openScreen(page, "dashboard")
  await page.getByRole("button", { name: "More actions for Take out the trash" }).first().click()
  await page.getByRole("button", { name: /^Ask someone to take it/ }).click()
  await expect(page.getByRole("dialog", { name: "Who should take it?" })).toBeVisible()
  await expectAccessible(page, `handoff-sheet-${theme}`, testInfo)
}
