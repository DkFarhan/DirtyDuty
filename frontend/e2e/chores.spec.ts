import { expect, test } from "./support/fixtures"
import { createChore, createHousehold, join, signUp } from "./support/api"
import { expectAccessible, openScreen } from "./support/app"

test("quick-create a chore", async ({ signIn }, testInfo) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const page = await signIn(owner)

  await openScreen(page, "admin")
  await expectAccessible(page, "manage-chores", testInfo)
  await page.getByRole("button", { name: "Create chore", exact: true }).click()
  await expect(page.getByRole("heading", { name: "Create a chore", level: 1 })).toBeVisible()
  await expectAccessible(page, "chore-form", testInfo)
  await page.getByRole("textbox", { name: "What needs doing?" }).fill("Water the plants")
  await page.getByRole("button", { name: "Create chore", exact: true }).click()

  await expect(page.getByRole("heading", { name: "Manage chores", level: 1 })).toBeVisible()
  await expect(page.getByRole("button", { name: "Actions for Water the plants" })).toBeVisible()
})

test("mark a chore done, then Undo", async ({ signIn }, testInfo) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  await createChore(owner, house, "Wash the dishes", owner)
  const page = await signIn(owner)

  await openScreen(page, "my-chores")
  await expectAccessible(page, "my-chores", testInfo)
  const done = page.getByRole("button", { name: "I did it: Wash the dishes" })
  await expect(done.first()).toBeVisible()
  const before = await done.count()
  await done.first().click()

  const undo = page.getByRole("button", { name: /^Undo/ }).first()
  await expect(undo).toBeVisible()
  await expect(done).toHaveCount(before - 1)
  // Wait for the server to confirm the Undo (slow when the machine runs several workers), then
  // for the screen to show the chore again.
  const undone = page.waitForResponse(
    (r) => /\/uncomplete$/.test(r.url()) && r.request().method() === "POST",
    {
      timeout: 30_000,
    },
  )
  await undo.click()
  expect((await undone).ok()).toBe(true)
  await expect(done).toHaveCount(before, { timeout: 20_000 })

  // The Undo really reached the server: a reload still shows the chore to do.
  await page.reload()
  await expect(done.first()).toBeVisible()
  await expect(done).toHaveCount(before)
})

test("Back closes a sheet before it leaves the screen", async ({ signIn }, testInfo) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  await createChore(owner, house, "Wash the dishes", owner)
  const page = await signIn(owner)

  await openScreen(page, "dashboard")
  await page.getByRole("button", { name: "My Chores", exact: true }).click()
  await expect(page.getByRole("heading", { name: "My chores.", level: 1 })).toBeVisible()
  await page.getByRole("button", { name: "More actions for Wash the dishes" }).first().click()
  const sheet = page.getByRole("dialog", { name: "Wash the dishes" })
  await expect(sheet).toBeVisible()
  await expectAccessible(page, "chore-actions-sheet", testInfo)

  await page.goBack()
  await expect(sheet).toBeHidden()
  await expect(page.getByRole("heading", { name: "My chores.", level: 1 })).toBeVisible()

  await page.goBack()
  await expect(page.getByRole("heading", { name: "Olivia.", level: 1 })).toBeVisible()
})

test("hand a chore off to a housemate, who accepts it", async ({ signIn }, testInfo) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  const maya = await signUp("Maya Chen")
  await join(owner, house, maya)
  // No due time: a chore that is already due can't be handed off.
  await createChore(owner, house, "Take out the trash", maya, null)

  const mayaPage = await signIn(maya)
  await openScreen(mayaPage, "dashboard")
  await mayaPage
    .getByRole("button", { name: "More actions for Take out the trash" })
    .first()
    .click()
  await mayaPage.getByRole("button", { name: /^Ask someone to take it/ }).click()
  const who = mayaPage.getByRole("dialog", { name: "Who should take it?" })
  await expect(who).toBeVisible()
  await expectAccessible(mayaPage, "handoff-sheet", testInfo)
  await who.getByRole("radio", { name: /^Olivia Hart/ }).check()
  await who.getByRole("button", { name: "Send request" }).click()
  await expect(who).toBeHidden()

  const oliviaPage = await signIn(owner)
  await openScreen(oliviaPage, "dashboard")
  const take = oliviaPage.getByRole("button", { name: /^(Take it|Accept)/ }).first()
  await expect(take).toBeVisible({ timeout: 20_000 })
  await expectAccessible(oliviaPage, "handoff-request", testInfo)
  await take.click()

  await expect(
    oliviaPage.getByRole("button", { name: "I did it: Take out the trash" }).first(),
  ).toBeVisible({
    timeout: 20_000,
  })
})
