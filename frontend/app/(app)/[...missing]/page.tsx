import type { Metadata } from "next"
import { notFound } from "next/navigation"

export const metadata: Metadata = { title: "Page not found" }

/** With two root layouts Next.js has none for unknown addresses; this gives them the app's. */
export default function MissingPage() {
  notFound()
}
