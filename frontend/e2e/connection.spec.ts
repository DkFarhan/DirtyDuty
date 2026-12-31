import type { Page } from "@playwright/test"
import { expect, test } from "./support/fixtures"
import { createChore, createHousehold, signUp } from "./support/api"
import { openScreen } from "./support/app"

const NO_ANSWER = "Unable to connect to DirtyDuty. Please try again."

/** The next POST to {@link path} is saved, but the connection is gone before its answer comes. */
async function loseAnswer(page: Page, path: RegExp) {
  let lost = false
  await page.route(path, async (route) => {
    if (lost || route.request().method() !== "POST") return route.continue()
    lost = true
    await route.fetch()
    await route.abort("connectionreset")
  })
}

test("a chore whose answer got lost: the form says so, and sending it again saves it once", async ({
  signIn,
}) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const page = await signIn(owner)
  await openScreen(page, "admin")
  await loseAnswer(page, /\/chores$/)

  await page.getByRole("button", { name: "Create chore", exact: true }).first().click()
  const name = page.getByRole("textbox", { name: "What needs doing?" })
  await name.fill("Water the plants")
  const create = page.getByRole("button", { name: "Create chore", exact: true })
  await create.click()
  await expect(page.getByRole("alert").filter({ hasText: NO_ANSWER })).toBeVisible()
  await expect(name).toHaveValue("Water the plants")

  await create.click()
  await expect(page.getByRole("heading", { name: "Manage chores", level: 1 })).toBeVisible()
  await expect(page.getByRole("button", { name: "Actions for Water the plants" })).toHaveCount(1)
})

test("offline: a chore can't be marked done and stays to do; back online it can", async ({
  signIn,
}) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  await createChore(owner, house, "Wash the dishes", owner)
  const page = await signIn(owner)
  await openScreen(page, "my-chores")
  const done = page.getByRole("button", { name: "I did it: Wash the dishes" })
  await expect(done.first()).toBeVisible()
  const before = await done.count()

  await page.context().setOffline(true)
  await done.first().click()
  await expect(page.getByRole("alert").filter({ hasText: NO_ANSWER }).first()).toBeVisible()
  await expect(done).toHaveCount(before)

  await page.context().setOffline(false)
  await done.first().click()
  await expect(page.getByRole("button", { name: /^Undo/ }).first()).toBeVisible()
  await expect(done).toHaveCount(before - 1)
})
