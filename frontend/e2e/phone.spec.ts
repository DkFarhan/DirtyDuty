import { expect, test } from "./support/fixtures"
import { createChore, createHousehold, signUp } from "./support/api"
import { openScreen } from "./support/app"

const UPRIGHT = { width: 390, height: 844 }
const SIDEWAYS = { width: 844, height: 390 }

test("turning the phone keeps the chore in the middle; Edit chore opens at its top", async ({
  signIn,
}) => {
  const owner = await signUp("Olivia Hart")
  const house = await createHousehold(owner)
  for (const name of ["Wash the dishes", "Water the plants", "Sweep the floor", "Feed the cat"]) {
    await createChore(owner, house, name, owner)
  }
  const page = await signIn(owner)

  await openScreen(page, "my-chores")
  const card = page.getByRole("button", { name: /^I did it: / }).nth(12)
  await card.evaluate((button) => button.scrollIntoView({ block: "center" }))
  // How far down the screen it stands, as a share of its height.
  const place = () =>
    card.evaluate((button) => {
      const { top, height } = button.getBoundingClientRect()
      return (top + height / 2) / innerHeight
    })
  const before = await place()
  // Longer than the pause after which the place is noted.
  await page.waitForTimeout(400)
  for (const size of [SIDEWAYS, UPRIGHT]) {
    await page.setViewportSize(size)
    await page.waitForTimeout(700)
    expect(Math.abs((await place()) - before)).toBeLessThan(0.15)
  }

  await openScreen(page, "admin")
  await page.evaluate(() => window.scrollTo(0, document.documentElement.scrollHeight))
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBeGreaterThan(0)
  await page
    .getByRole("button", { name: /^Actions for / })
    .last()
    .click()
  await page
    .getByRole("button", { name: /^Edit/ })
    .or(page.getByRole("menuitem", { name: /^Edit/ }))
    .first()
    .click()
  await expect(page.getByRole("heading", { name: "Edit a chore", level: 1 })).toBeInViewport()
})
