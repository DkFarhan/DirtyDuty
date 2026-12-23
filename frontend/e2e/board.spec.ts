import { expect, test } from "./support/fixtures"
import { createHousehold, join, signUp } from "./support/api"
import { expectAccessible, openScreen } from "./support/app"

test("Board event that repeats every week: post it, open it, a housemate says Got it", async ({
  signIn,
}, testInfo) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  const maya = await signUp("Maya Chen")
  await join(owner, house, maya)

  const page = await signIn(owner)
  await openScreen(page, "board")
  await expectAccessible(page, "board", testInfo)
  await page.getByRole("button", { name: "Tell the house something…" }).click()
  await expect(page.getByRole("heading", { name: "Post to the house", level: 1 })).toBeVisible()
  await page.getByRole("textbox", { name: "What's happening?" }).fill("House dinner")
  await expectAccessible(page, "post-form", testInfo)

  await page.getByRole("button", { name: /^Type/ }).click()
  const type = page.getByRole("dialog", { name: "What kind of post?" })
  await expectAccessible(page, "post-type-sheet", testInfo)
  await type.getByText("Event", { exact: true }).click()
  await expect(type).toBeHidden()

  await page.getByRole("button", { name: /^When/ }).click()
  const when = page.getByRole("dialog", { name: "When is it?" })
  await expect(when).toBeVisible()
  await expectAccessible(page, "when-sheet", testInfo)
  await when.getByText("Every week", { exact: true }).click()
  await when.getByRole("button", { name: "Done" }).click()
  await expect(when).toBeHidden()

  await page.getByRole("button", { name: "Post", exact: true }).click()
  const post = page.getByRole("button", { name: "House dinner", exact: true }).first()
  await expect(post).toBeVisible()
  await post.click()
  await expect(page.getByRole("heading", { name: "House dinner" }).first()).toBeVisible()
  await expect(page.getByText(/every week|weekly|repeats/i).first()).toBeVisible()
  await expectAccessible(page, "board-post", testInfo)

  const mayaPage = await signIn(maya)
  await openScreen(mayaPage, "board")
  await mayaPage.getByRole("button", { name: "House dinner", exact: true }).first().click()
  await expect(mayaPage.getByRole("heading", { name: "House dinner" }).first()).toBeVisible()
  await mayaPage.getByRole("button", { name: "Got it", exact: true }).click()
  await expect(mayaPage.getByRole("status").filter({ hasText: "You got it" })).toBeVisible()
})

test("Lists: add an item, then mark it bought", async ({ signIn }, testInfo) => {
  const owner = await signUp("Olivia Hart")
  await createHousehold(owner)
  const page = await signIn(owner)

  await openScreen(page, "board")
  await page.getByRole("tab", { name: /^Lists/ }).click()
  const add = page.getByRole("textbox", { name: /^Add to / })
  await expect(add).toBeVisible()
  await expectAccessible(page, "lists", testInfo)
  await add.fill("Oat milk")
  await page.getByRole("button", { name: "Add item" }).click()

  await expect(page.getByText("Oat milk", { exact: true }).first()).toBeVisible()
  // The screen marks it bought straight away; wait for the server to confirm, then reload.
  const bought = page.waitForResponse(
    (r) => /\/buy$/.test(r.url()) && r.request().method() === "POST",
  )
  await page.getByRole("button", { name: "Mark bought: Oat milk" }).click()
  expect((await bought).ok()).toBe(true)

  await page.reload()
  await page.getByRole("tab", { name: /^Lists/ }).click()
  await page
    .locator("button[aria-expanded]")
    .filter({ hasText: /bought/i })
    .click()
  await expect(page.getByRole("list", { name: "Bought today" }).getByText("Oat milk")).toBeVisible()
})
