import type { Page } from "@playwright/test"
import { expect, test } from "./support/fixtures"
import { createHousehold, signUp } from "./support/api"
import { openScreen } from "./support/app"

const heading = (page: Page, name: string) => page.getByRole("heading", { name, level: 1 })

test("Back after saving never shows the form again: it goes to where it was opened from", async ({
  signIn,
}) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const page = await signIn(owner)
  await openScreen(page, "household")
  await expect(heading(page, "Your household.").or(page.locator("h1")).first()).toBeVisible()
  await page.getByRole("button", { name: "Board", exact: true }).click()
  await expect(heading(page, "Board.")).toBeVisible()

  // A new post.
  await page.getByRole("button", { name: "Tell the house something…" }).click()
  await page.getByRole("textbox", { name: "What's happening?" }).fill("Guests on Friday")
  await page.getByRole("button", { name: "Post", exact: true }).click()
  const post = page.getByRole("button", { name: "Guests on Friday", exact: true })
  await expect(post).toBeVisible()

  // The same post, edited.
  await post.click()
  await expect(heading(page, "Guests on Friday")).toBeVisible()
  await page.getByRole("button", { name: "Edit post" }).click()
  await page.getByRole("textbox", { name: "What's happening?" }).fill("Guests on Saturday")
  await page.getByRole("button", { name: /^Save/ }).click()
  await expect(heading(page, "Guests on Saturday")).toBeVisible()

  await page.goBack()
  await expect(heading(page, "Board.")).toBeVisible()
  await page.goBack()
  await expect(heading(page, "Board.")).toBeHidden()
  await expect(page.getByRole("textbox", { name: "What's happening?" })).toBeHidden()

  // Leaving without saving works as before: Back goes to the form's own opener.
  await openScreen(page, "admin")
  await page.getByRole("button", { name: "Create chore", exact: true }).first().click()
  await expect(heading(page, "Create a chore")).toBeVisible()
  await page.goBack()
  await expect(heading(page, "Manage chores")).toBeVisible()

  // A new chore.
  await page.getByRole("button", { name: "Create chore", exact: true }).first().click()
  await page.getByRole("textbox", { name: "What needs doing?" }).fill("Water the plants")
  await page.getByRole("button", { name: "Create chore", exact: true }).click()
  await expect(page.getByRole("button", { name: "Actions for Water the plants" })).toBeVisible()
  await page.goBack()
  await expect(heading(page, "Create a chore")).toBeHidden()
  await page.goForward()
  await expect(heading(page, "Create a chore")).toBeHidden()
})
