import type { Metadata } from "next"
import { headers } from "next/headers"
import { MEDIA, QUESTIONS } from "@/components/landing/v8/content"
import { LandingPage } from "@/components/landing/v8/landing-page"
import { SITE_URL } from "@/lib/site"

const title = "DirtyDuty: the chore app that knows whose turn it is"
const description =
  "Share chores fairly with roommates or your partner. Take turns, get reminders with personality, and see who did what. Free, no app store needed."
const image = {
  url: `${MEDIA}/share.png`,
  width: 1200,
  height: 630,
  alt: "Whose turn is it? DirtyDuty",
}

export const metadata: Metadata = {
  metadataBase: new URL(SITE_URL),
  title,
  description,
  alternates: { canonical: "/" },
  openGraph: {
    type: "website",
    siteName: "DirtyDuty",
    url: "/",
    title,
    description,
    images: [image],
  },
  twitter: { card: "summary_large_image", title, description, images: [image] },
}

/** For search engines: what DirtyDuty is, and the questions exactly as the page shows them. */
const structuredData = {
  "@context": "https://schema.org",
  "@graph": [
    {
      "@type": "WebApplication",
      name: "DirtyDuty",
      url: `${SITE_URL}/`,
      description,
      applicationCategory: "LifestyleApplication",
      operatingSystem: "Any",
      offers: { "@type": "Offer", price: "0", priceCurrency: "USD" },
    },
    {
      "@type": "FAQPage",
      mainEntity: QUESTIONS.map(({ question, answer }) => ({
        "@type": "Question",
        name: question,
        acceptedAnswer: { "@type": "Answer", text: answer },
      })),
    },
  ],
}

/** What "/" shows to visitors; proxy.ts rewrites it here. */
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
      <LandingPage />
    </>
  )
}
