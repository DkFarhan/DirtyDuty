import { expect, test } from "./support/fixtures"
import { createHousehold, newPassword, signUp, uniqueEmail, verificationCode } from "./support/api"
import { expectAccessible } from "./support/app"

test("sign up, verify the email, name shows, create a household", async ({ page }, testInfo) => {
  const email = uniqueEmail("Nadia")
  const password = newPassword()

  await page.goto("/")
  await expect(page.getByRole("heading", { name: "Welcome back" })).toBeVisible()
  await expectAccessible(page, "sign-in", testInfo)
  await page.getByRole("button", { name: "Sign up" }).click()

  await expect(page.getByRole("heading", { name: "Create account" })).toBeVisible()
  await expectAccessible(page, "sign-up", testInfo)
  await page.getByLabel("What should housemates call you?").fill("Nadia Park")
  await page.getByLabel("Email").fill(email)
  await page.getByLabel("Password", { exact: true }).fill(password)
  await page.getByLabel("Confirm password").fill(password)
  await page.getByLabel("Month").selectOption({ label: "June" })
  await page.getByLabel("Year").selectOption("1990")
  await page.getByRole("checkbox").check()
  await page.getByRole("button", { name: "Create account" }).click()

  await expect(page.getByRole("heading", { name: "Verify your email" })).toBeVisible()
  await expectAccessible(page, "verify-email", testInfo)
  await page.getByLabel("Six-digit code").fill(await verificationCode(email))
  await page.getByRole("button", { name: "Verify email" }).click()

  await expect(page.getByRole("heading", { name: "Welcome!" })).toBeVisible()
  await expectAccessible(page, "welcome", testInfo)
  await page.getByRole("button", { name: /^Create a household/ }).click()
  await expectAccessible(page, "create-household", testInfo)
  await page.getByRole("textbox").first().fill("Birch Lane")
  await page
    .getByRole("button", { name: /^(Create household|Create|Continue)$/ })
    .last()
    .click()

  // The name given at sign-up is the one the app greets with.
  await expect(page.getByRole("heading", { name: /Nadia/ }).first()).toBeVisible({
    timeout: 30_000,
  })
})

test("someone under 13 gets no account, and no second try", async ({ page }, testInfo) => {
  const email = uniqueEmail("Robin")
  const password = newPassword()
  const lastYear = String(new Date().getFullYear() - 1)

  await page.goto("/")
  await page.getByRole("button", { name: "Sign up" }).click()
  await expect(page.getByText("When were you born?")).toBeVisible()
  await expect(page.locator("body")).not.toContainText(/\b13\b/)
  await page.getByLabel("What should housemates call you?").fill("Robin Park")
  await page.getByLabel("Email").fill(email)
  await page.getByLabel("Password", { exact: true }).fill(password)
  await page.getByLabel("Confirm password").fill(password)
  await page.getByLabel("Month").selectOption({ label: "June" })
  await page.getByLabel("Year").selectOption(lastYear)
  await page.getByRole("checkbox").check()
  await page.getByRole("button", { name: "Create account" }).click()

  const refusal = page.getByText(
    "You can't create a DirtyDuty account right now. DirtyDuty is for people aged 13 and over.",
  )
  await expect(refusal).toBeVisible()
  await expectAccessible(page, "sign-up-refused", testInfo)

  // Still refused after a reload, with only that fact kept in the browser.
  await page.reload()
  await expect(refusal).toBeVisible()
  const stored = await page.evaluate(() =>
    JSON.stringify([{ ...localStorage }, { ...sessionStorage }, location.href, document.cookie]),
  )
  expect(stored).not.toContain(lastYear)
  expect(stored).not.toContain(email)

  // Nothing was created: the address can't sign in.
  await page.getByRole("button", { name: "Back to sign in" }).first().click()
  await page.getByLabel("Email").fill(email)
  await page.getByLabel("Password", { exact: true }).fill(password)
  await page.getByRole("button", { name: "Sign in" }).click()
  await expect(page.getByRole("alert").filter({ hasText: "Invalid email" })).toBeVisible()
})

for (const width of [390, 768]) {
  test(`the legal pages read well at ${width}px`, async ({ page }, testInfo) => {
    await page.setViewportSize({ width, height: 844 })
    for (const path of ["/privacy", "/terms"]) {
      await page.goto(path)
      await expect(page.getByText("Effective date: December 26, 2026")).toBeVisible()
      await expectAccessible(page, `${path.slice(1)}-${width}`, testInfo)
      const overflow = await page.evaluate(
        () => document.documentElement.scrollWidth - document.documentElement.clientWidth,
      )
      expect(overflow, `${path} scrolls sideways`).toBe(0)
    }
  })
}

test("sign out and sign back in", async ({ page }) => {
  const user = await signUp("Omar Haddad")
  await createHousehold(user)

  await page.goto("/")
  await page.getByLabel("Email").fill(user.email)
  await page.getByLabel("Password", { exact: true }).fill(user.password)
  await page.getByRole("button", { name: "Sign in" }).click()
  await expect(page.getByRole("heading", { name: /Omar/ }).first()).toBeVisible({ timeout: 30_000 })

  await page.goto("/?screen=profile")
  await page.getByRole("button", { name: "Sign out" }).click()
  await expect(page.getByRole("heading", { name: "Welcome back" })).toBeVisible()

  await page.getByLabel("Email").fill(user.email)
  await page.getByLabel("Password", { exact: true }).fill(user.password)
  await page.getByRole("button", { name: "Sign in" }).click()
  await expect(page.getByRole("heading", { name: /Omar/ }).first()).toBeVisible({ timeout: 30_000 })
})
