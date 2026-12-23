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
