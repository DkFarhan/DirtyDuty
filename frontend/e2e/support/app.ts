import AxeBuilder from "@axe-core/playwright"
import { expect, type Page, type TestInfo } from "@playwright/test"
import { readFileSync } from "node:fs"
import path from "node:path"

/** Opens a screen through the app's deep link (/?screen=…) and waits for its title. */
export async function openScreen(page: Page, screen: string) {
  await page.goto(`/?screen=${screen}`)
  await expect(page.locator("h1").first()).toBeVisible({ timeout: 30_000 })
  await dismissMoments(page)
}

/** Opens a screen that has no link of its own, the way a reload comes back to it. */
export async function reloadOn(page: Page, screen: string) {
  await page.evaluate(
    (ddScreen) => history.replaceState({ ...history.state, ddScreen }, "", "/"),
    screen,
  )
  await page.reload()
  await expect(page.locator("h1").first()).toBeVisible({ timeout: 30_000 })
  expect(await page.evaluate(() => history.state.ddScreen)).toBe(screen)
}

/**
 * Waits until nothing on screen is still loading: skeletons (role="status" with an aria-label
 * starting "Loading") and inline "Loading…" notes are gone. Then a short settle for animations.
 */
export async function expectLoaded(page: Page) {
  await expect(page.locator('[role="status"][aria-label^="Loading"]')).toHaveCount(0, {
    timeout: 30_000,
  })
  await expect(page.getByText(/^Loading.*…$/)).toHaveCount(0, { timeout: 30_000 })
  await page.waitForTimeout(300)
}

/** Progress celebrations (a new medal, a quest done) can open over any screen after sign-in. */
export async function dismissMoments(page: Page) {
  for (let i = 0; i < 6; i++) {
    const button = page
      .getByRole("button", { name: /^(Keep it going|Nice|Got it|Continue|Done)$/ })
      .last()
    if (!(await button.isVisible().catch(() => false))) return
    await button.click()
    await page.waitForTimeout(400)
  }
}

type AllowEntry = { rule: string; target: string; reason: string }
const allowlist: AllowEntry[] = JSON.parse(
  readFileSync(path.join(__dirname, "..", "a11y-allowlist.json"), "utf8").replace(
    /^\s*\/\/.*$/gm,
    "",
  ),
).entries

/**
 * The class attribute of an axe node's own element: its opening tag only, never its children
 * (attribute values are matched whole, as they may hold a ">" or the word class).
 */
function ownClass(html: string) {
  return /^<[^\s>]+(?:\s+[^\s=>]+(?:="[^"]*")?)*?\s+class="([^"]*)"/.exec(html)?.[1] ?? ""
}

/**
 * An entry names a node by its CSS target, or by the element's class: axe only puts the class in
 * the target when it needs it, and picks a unique aria-label instead when there is one.
 */
function allowed(rule: string, node: { target: unknown[]; html: string }) {
  return allowlist.some(
    (a) =>
      a.rule === rule &&
      (node.target.join(" ").includes(a.target) || ownClass(node.html).includes(a.target)),
  )
}

/**
 * axe scan of what is on screen now. Serious and critical violations fail the test unless the
 * allowlist names them (rule + a CSS target or class fragment, with the reason a fix needs a visual change).
 */
export async function expectAccessible(page: Page, label: string, testInfo: TestInfo) {
  await expectLoaded(page)
  const results = await new AxeBuilder({ page })
    .withTags(["wcag2a", "wcag2aa", "wcag21a", "wcag21aa"])
    .analyze()
  const blocking = results.violations
    .filter((v) => v.impact === "serious" || v.impact === "critical")
    .map((v) => ({
      ...v,
      nodes: v.nodes.filter((n) => !allowed(v.id, n)),
    }))
    .filter((v) => v.nodes.length > 0)
  if (blocking.length) {
    await testInfo.attach(`axe-${label}.json`, {
      body: JSON.stringify(blocking, null, 2),
      contentType: "application/json",
    })
  }
  const summary = blocking.map(
    (v) => `${v.id} (${v.impact}): ${v.nodes.map((n) => n.target.join(" ")).join(" | ")}`,
  )
  expect.soft(summary, `axe serious/critical on ${label}`).toEqual([])
}

/** Steps through Progress's one-time welcome story (if it shows) until the tabs are reachable. */
export async function passProgressWelcome(page: Page) {
  const tabs = page.getByRole("tab", { name: "This week", exact: true })
  const next = page
    .getByRole("dialog")
    .last()
    .getByRole("button", { name: /^(Show my progress|Open Progress|Next|Continue|Done|Close)$/ })
    .last()
  for (let i = 0; i < 15; i++) {
    await expect(tabs.or(next).first()).toBeVisible({ timeout: 20_000 })
    if (!(await page.getByRole("dialog").count())) break
    await next.click()
    await page.waitForTimeout(300)
  }
  await dismissMoments(page)
  await expect(tabs).toBeVisible()
}
