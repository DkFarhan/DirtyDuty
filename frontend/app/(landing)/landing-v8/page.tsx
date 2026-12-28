import type { Metadata } from "next"
import { headers } from "next/headers"
import { MEDIA, QUESTIONS } from "@/components/landing/v8/content"
import { LandingPage } from "@/components/landing/v8/landing-page"
import { SITE_URL } from "@/lib/site"

const title = "DirtyDuty: the chore app that knows whose turn it is"
const description =
  "Share chores fairly with roommates or your partner. Take turns, get reminders with personality, and see who did what. Free, no app store needed."
/** For link previews; search engines get the longer one. */
const shareDescription = "Free chore app for roommates and couples. No app store needed."
// share.png stays in the folder: previews made earlier still use it.
const image = {
  url: `${MEDIA}/share-2.png`,
  width: 1200,
  height: 630,
  alt: "Whose turn is it? A phone shows a DirtyDuty reminder: Wash the dishes has been waiting so long it now has seniority.",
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
    description: shareDescription,
    images: [image],
  },
  twitter: {
    card: "summary_large_image",
    title,
    description: shareDescription,
    images: [image],
  },
}

/** For search engines: what DirtyDuty is, the page and its picture, and the questions exactly as the page shows them. */
const structuredData = {
  "@context": "https://schema.org",
  "@graph": [
    { "@type": "WebSite", "@id": `${SITE_URL}/#website`, name: "DirtyDuty", url: `${SITE_URL}/` },
    {
      "@type": "WebPage",
      "@id": `${SITE_URL}/#webpage`,
      url: `${SITE_URL}/`,
      name: title,
      isPartOf: { "@id": `${SITE_URL}/#website` },
      primaryImageOfPage: {
        "@type": "ImageObject",
        url: `${SITE_URL}${MEDIA}/search.jpg`,
        width: 1200,
        height: 630,
      },
    },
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
