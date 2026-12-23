import { test as base, type Page } from "@playwright/test"
import { signedInContext, type ApiUser } from "./api"

type SignIn = (user: ApiUser, theme?: "dark" | "light") => Promise<Page>

/**
 * `signIn(user)` opens a page already signed in as that person. Every context it opens is closed
 * when the test ends, so no page from an earlier test keeps polling the backend.
 */
export const test = base.extend<{ signIn: SignIn }>({
  signIn: async ({ browser }, provide) => {
    const contexts: Awaited<ReturnType<typeof signedInContext>>[] = []
    await provide(async (user, theme) => {
      const context = await signedInContext(browser, user, theme)
      contexts.push(context)
      return context.newPage()
    })
    await Promise.all(contexts.map((context) => context.close()))
  },
})

export { expect } from "@playwright/test"
