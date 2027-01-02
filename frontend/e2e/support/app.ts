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

type OnMint = { what: string; state: string; ink: string; ratio: number }

/**
 * Dark mode: everything mint on screen now (buttons, badges, ticked boxes), with each text and icon
 * on it, as it is and when hovered, pressed and disabled. Axe doesn't look at icons. An ink that is
 * lighter than its mint, or too close to it, fails the test.
 */
export async function expectDarkOnMint(page: Page, label: string) {
  const cdp = await page.context().newCDPSession(page)
  await cdp.send("DOM.enable")
  await cdp.send("CSS.enable")
  // Not a <style> tag: the page's Content-Security-Policy may block one without its nonce.
  const still = await page.evaluateHandle(() => {
    const sheet = new CSSStyleSheet()
    sheet.replaceSync("*, ::before, ::after { transition: none !important }")
    document.adoptedStyleSheets = [...document.adoptedStyleSheets, sheet]
    return sheet
  })
  const force = async (states: string[]) => {
    const { root } = await cdp.send("DOM.getDocument")
    const { nodeIds } = await cdp.send("DOM.querySelectorAll", {
      nodeId: root.nodeId,
      selector: "button, a",
    })
    for (const nodeId of nodeIds)
      // A button can leave the page meanwhile (a message that goes by itself).
      await cdp
        .send("CSS.forcePseudoState", { nodeId, forcedPseudoClasses: states })
        .catch(() => undefined)
  }
  const all: OnMint[] = []
  for (const state of ["as it is", "hover", "active", "disabled"]) {
    if (state === "hover" || state === "active") await force(["hover", state])
    else await force([])
    all.push(...(await page.evaluate(measureOnMint, state)))
  }
  await still.evaluate((sheet) => {
    document.adoptedStyleSheets = document.adoptedStyleSheets.filter((one) => one !== sheet)
  })
  await cdp.detach()
  const light = all.filter((item) => item.ratio < 4.5)
  expect.soft(light, `light on mint on ${label}`).toEqual([])
  return all
}

/** Runs in the page. */
function measureOnMint(state: string) {
  const canvas = document.createElement("canvas").getContext("2d", { willReadFrequently: true })!
  const rgba = (color: string) => {
    canvas.clearRect(0, 0, 1, 1)
    canvas.fillStyle = color
    canvas.fillRect(0, 0, 1, 1)
    return [...canvas.getImageData(0, 0, 1, 1).data]
  }
  const light = (color: number[]) => {
    const [r, g, b] = color
      .slice(0, 3)
      .map((v) => v / 255)
      .map((v) => (v <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4))
    return 0.2126 * r + 0.7152 * g + 0.0722 * b
  }
  /** An element's own opaque background; a gradient counts as its first colour. */
  const ground = (element: Element) => {
    const style = getComputedStyle(element)
    const first = /(rgba?|color|oklab|oklch)\([^()]*\)/.exec(style.backgroundImage)
    const color = rgba(first ? first[0] : style.backgroundColor)
    return color[3] > 230 ? color : null
  }
  const isMint = ([r, g, b]: number[]) => g > 170 && b > 150 && g - r > 40 && Math.abs(g - b) < 50
  const found: OnMint[] = []
  const buttons = [...document.querySelectorAll<HTMLButtonElement>("button")]
  const was = buttons.map((button) => button.disabled)
  if (state === "disabled") for (const button of buttons) button.disabled = true
  for (const element of document.querySelectorAll("body *")) {
    const icon = element.tagName.toLowerCase() === "svg"
    const words = [...element.childNodes].some((n) => n.nodeType === 3 && n.textContent?.trim())
    const box = element.getBoundingClientRect()
    if ((!icon && !words) || box.width < 1 || box.height < 1) continue
    const style = getComputedStyle(element)
    if (style.visibility === "hidden" || style.opacity === "0") continue
    // A profile picture has its person's colour, in both themes.
    if (element.closest('[class*="face" i], [class*="avatar" i]')) continue
    let holder: Element | null = element
    while (holder && !ground(holder)) holder = holder.parentElement
    const mint = holder && ground(holder)
    if (!holder || !mint || !isMint(mint)) continue
    // An icon's lines; its shapes where it has none.
    const shape = icon
      ? (element.querySelector("path, line, circle, polyline, rect") ?? element)
      : element
    const drawn = getComputedStyle(shape)
    const ink = rgba(icon ? (drawn.stroke !== "none" ? drawn.stroke : drawn.fill) : style.color)
    // The phone hides a button's words by making them transparent: nothing to read there.
    if (ink[3] === 0 || (words && parseFloat(style.fontSize) === 0)) continue
    const [high, low] = [light(mint), light(ink)].sort((a, b) => b - a)
    const button = element.closest("button, a, [role]") ?? holder
    found.push({
      what: `${button.getAttribute("aria-label") ?? button.textContent?.trim().slice(0, 40)}${icon ? " (icon)" : ""}`,
      state,
      ink: `rgb(${ink.slice(0, 3).join(" ")})`,
      ratio: light(ink) > light(mint) ? 1 : Math.round(((high + 0.05) / (low + 0.05)) * 10) / 10,
    })
  }
  buttons.forEach((button, index) => (button.disabled = was[index]))
  return found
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
