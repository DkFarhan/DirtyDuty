import { expect, test } from "./support/fixtures"
import { createChore, createHousehold, join, signUp } from "./support/api"
import { expectAccessible, openScreen } from "./support/app"

test("Notifications: a waiting request, reading on open, and one that closed meanwhile", async ({
  signIn,
}, testInfo) => {
  const owner = await signUp("Olivia Hart")
  const maya = await signUp("Maya Chen")
  const house = await createHousehold(owner)
  await join(owner, house, maya)
  await createChore(owner, house, "Wash the dishes", owner)
  const upcoming = await owner.api.get<Array<{ id: string }>>(
    `/api/households/${house.id}/my-chores?status=UPCOMING`,
  )
  const request = await owner.api.post<{ id: string }>(`/api/households/${house.id}/requests`, {
    type: "HANDOFF",
    occurrenceId: upcoming[0].id,
    targetUserId: maya.userId,
  })
  await createChore(owner, house, "Water the plants", maya)

  const page = await signIn(maya)
  await openScreen(page, "dashboard")
  const bell = page.getByRole("button", { name: /^Notifications/ })
  await expect(bell).toHaveAccessibleName(/\d/)
  await bell.click()

  const waiting = page.getByRole("region", { name: "Waiting for you" })
  await expect(waiting.getByText("1 request", { exact: true })).toBeVisible()
  const today = page.getByRole("region", { name: "Today" })
  await expect(today.getByRole("button", { name: /^New\. / }).first()).toBeVisible()
  // The open request isn't repeated in the list below.
  await expect(today.getByText("asks for a hand")).toHaveCount(0)
  await expectAccessible(page, "notifications-list", testInfo)

  // Opening it cleared the count; the next visit has no dots left, only the request.
  await page.getByRole("button", { name: "Back" }).click()
  await expect(bell).not.toHaveAccessibleName(/\d/)
  await bell.click()
  await expect(page.getByText("1 request waiting")).toBeVisible()
  await expect(today.getByRole("button", { name: /^New\. / })).toHaveCount(0)

  await owner.api.post(`/api/households/${house.id}/requests/${request.id}/cancel`, {})
  await waiting.getByRole("button", { name: /^Open request/ }).click()
  await expect(page.getByText("This request was already answered or closed.")).toBeVisible()
  await expect(waiting).toHaveCount(0)
})
