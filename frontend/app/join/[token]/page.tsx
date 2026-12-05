import type { Metadata } from "next"
import { AppShell } from "@/components/chore-sync/app-shell"

export const metadata: Metadata = {
  title: "Join a household | DirtyDuty",
  robots: { index: false, follow: false },
  // The link is the invitation: other sites get at most the origin in Referer, never the path.
  // ("no-referrer" would also null the Origin header, which the API's CORS check refuses.)
  referrer: "strict-origin",
}

export default async function JoinHouseholdLinkPage({
  params,
}: {
  params: Promise<{ token: string }>
}) {
  const { token } = await params
  return <AppShell initialScreen="join-link" joinToken={token} />
}
