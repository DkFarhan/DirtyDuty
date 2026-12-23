import { appendFileSync, mkdirSync } from "node:fs"
import path from "node:path"
import { test as base, type BrowserContext, type Page } from "@playwright/test"
import { signedInContext, type ApiUser } from "./api"

type SignIn = (user: ApiUser, theme?: "dark" | "light") => Promise<Page>

const CONSOLE_LOG = path.join(__dirname, "..", ".stack", "console.jsonl")

/**
 * Every console error and uncaught page error, one JSON line each in e2e/.stack/console.jsonl,
 * tagged "csp" when it's a Content-Security-Policy report (Report-Only mode logs what it would
 * block). e2e/console-summary.mjs turns the file into the CSP violation list and the error count.
 */
function recordConsole(context: BrowserContext, test: string) {
  mkdirSync(path.dirname(CONSOLE_LOG), { recursive: true })
  const write = (kind: string, text: string, url: string) =>
    appendFileSync(CONSOLE_LOG, JSON.stringify({ test, kind, text, url }) + "\n")
  context.on("console", (message) => {
    if (message.type() !== "error" && message.type() !== "warning") return
    const text = message.text()
    const csp = /Content Security Policy|Content-Security-Policy/i.test(text)
    if (!csp && message.type() !== "error") return
    write(csp ? "csp" : "error", text, message.location().url)
  })
  context.on("weberror", (error) => write("pageerror", String(error.error()), ""))
}

/**
 * `signIn(user)` opens a page already signed in as that person. Every context it opens is closed
 * when the test ends, so no page from an earlier test keeps polling the backend.
 */
export const test = base.extend<{ signIn: SignIn; watchConsole: void }>({
  watchConsole: [
    async ({ context }, provide, testInfo) => {
      recordConsole(context, testInfo.title)
      await provide()
    },
    { auto: true },
  ],
  signIn: async ({ browser }, provide, testInfo) => {
    const contexts: Awaited<ReturnType<typeof signedInContext>>[] = []
    await provide(async (user, theme) => {
      const context = await signedInContext(browser, user, theme)
      recordConsole(context, testInfo.title)
      contexts.push(context)
      return context.newPage()
    })
    await Promise.all(contexts.map((context) => context.close()))
  },
})

export { expect } from "@playwright/test"
