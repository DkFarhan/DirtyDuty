import type { Metadata } from "next"
import { headers } from "next/headers"
import { QUESTIONS } from "@/components/roommates/content"
import { RoommatesPage } from "@/components/roommates/roommates-page"
import { SITE_URL } from "@/lib/site"

const title = "The chore app for roommates | DirtyDuty"
const description =
  "A free chore app for roommates. It knows whose turn it is, sends the reminders and shows who did what. One link and everyone’s in, no app store needed."
const shareImage = {
  url: "/roommates/share.jpg",
  width: 1200,
  height: 630,
  alt: "Retire the fridge notes. A mint fridge covered in sticky notes such as “whose PAN is this?? it’s been 4 days”, with a phone’s lock screen behind them.",
}

export const metadata: Metadata = {
  metadataBase: new URL(SITE_URL),
  title,
  description,
  alternates: { canonical: "/roommates" },
  openGraph: {
    type: "website",
    siteName: "DirtyDuty",
    url: "/roommates",
    title,
    description,
    images: [shareImage],
  },
  twitter: { card: "summary_large_image", title, description, images: [shareImage] },
}

/** For search engines: the questions exactly as the page shows them. */
const structuredData = {
  "@context": "https://schema.org",
  "@type": "FAQPage",
  mainEntity: QUESTIONS.map(({ question, answer }) => ({
    "@type": "Question",
    name: question,
    acceptedAnswer: { "@type": "Answer", text: answer },
  })),
}

export default async function Page() {
  const nonce = (await headers()).get("x-nonce") ?? undefined
  return (
    <>
      <script
        dangerouslySetInnerHTML={{
          __html: JSON.stringify(structuredData).replace(/</g, "\\u003c"),
        }}
        nonce={nonce}
        suppressHydrationWarning
        type="application/ld+json"
      />
      <RoommatesPage />
    </>
  )
}
