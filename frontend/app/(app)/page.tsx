import type { Metadata } from "next"
import { headers } from "next/headers"
import { AppShell } from "@/components/chore-sync/app-shell"
import { APP_PAGE_HEADER } from "@/lib/app-address"
import { SIGN_IN_TITLE, SIGN_UP_TITLE } from "@/lib/app-title"

/**
 * The app at "/", sign-in at /login and sign-up at /join: one page (proxy.ts sends all three here),
 * because the app moves between these addresses by itself. As separate pages, Back across a reload
 * would make Next.js swap the page and drop the screen kept on the history entry.
 */
const address = async () => (await headers()).get(APP_PAGE_HEADER)

export async function generateMetadata(): Promise<Metadata> {
  switch (await address()) {
    case "/login":
      return { title: { absolute: SIGN_IN_TITLE }, robots: { index: false, follow: false } }
    case "/join":
      return {
        title: { absolute: SIGN_UP_TITLE },
        description:
          "Create a free account, name your home and share the chores with the people you live with. No app store needed.",
      }
    default:
      return {}
  }
}

export default async function Page() {
  return <AppShell initialScreen={(await address()) === "/join" ? "register" : "login"} />
}
