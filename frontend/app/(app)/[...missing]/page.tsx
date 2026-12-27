import { notFound } from "next/navigation"

/** With two root layouts Next.js has none for unknown addresses; this gives them the app's. */
export default function MissingPage() {
  notFound()
}
