import { expect, test } from "./support/fixtures"
import {
  Api,
  createHousehold,
  join,
  newPassword,
  signUp,
  uniqueEmail,
  verificationCode,
} from "./support/api"
import { expectAccessible, openScreen } from "./support/app"

test("sign up, verify the email, name shows, create a household", async ({ page }, testInfo) => {
  const email = uniqueEmail("Nadia")
  const password = newPassword()

  await page.goto("/login")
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

  await page.goto("/login")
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
  const api = await Api.create()
  await expect(api.post("/api/auth/login", { email, password })).rejects.toThrow("-> 401")
})

for (const width of [390, 768]) {
  test(`the legal pages read well at ${width}px`, async ({ page }, testInfo) => {
    await page.setViewportSize({ width, height: 844 })
    for (const [path, date] of [
      ["/privacy", "December 27, 2026"],
      ["/terms", "December 26, 2026"],
    ]) {
      await page.goto(path)
      await expect(page.getByText(`Effective date: ${date}`)).toBeVisible()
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

  await page.goto("/login")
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

test("an address that doesn't exist looks like the app and leads back to it", async ({
  page,
  signIn,
}, testInfo) => {
  await page.emulateMedia({ colorScheme: "dark" })
  const response = await page.goto("/no-such-page")
  expect(response!.status()).toBe(404)
  await expect(page.locator("html")).toHaveClass(/dark/)
  await expect(page.getByRole("heading", { name: "Page not found" })).toBeVisible()
  await expectAccessible(page, "not-found", testInfo)
  await page.getByRole("link", { name: "Go to DirtyDuty" }).click()
  await expect(page.getByRole("heading", { level: 1, name: /Whose turn/ })).toBeVisible()

  const user = await signUp("Tariq Aziz")
  await createHousehold(user)
  const signedIn = await signIn(user, "light")
  await signedIn.goto("/no-such-page")
  await signedIn.getByRole("link", { name: "Go to DirtyDuty" }).click()
  await expect(signedIn.getByRole("heading", { name: /Tariq/ }).first()).toBeVisible({
    timeout: 30_000,
  })
})

test("Manage chores sends someone who can't add chores Home, which says who can", async ({
  signIn,
}) => {
  const owner = await signUp("Hana Sato")
  const member = await signUp("Leo Costa")
  await join(owner, await createHousehold(owner), member)
  const page = await signIn(member)
  await openScreen(page, "admin")
  await expect(page.getByText("Your housemates can add the first one.")).toBeVisible()
  await expect(page.getByText("Chores didn’t load.")).toHaveCount(0)
})
