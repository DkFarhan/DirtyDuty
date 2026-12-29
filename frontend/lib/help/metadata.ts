import type { Metadata } from "next"
import { SHARE_IMAGE } from "@/components/landing/v8/content"
import { SITE_URL } from "@/lib/site"

/** Title, description, address and link preview of one help page. */
export function helpMetadata(path: string, question: string, description: string): Metadata {
  const title = `${question} | DirtyDuty help`
  return {
    metadataBase: new URL(SITE_URL),
    title,
    description,
    alternates: { canonical: path },
    openGraph: {
      type: "website",
      siteName: "DirtyDuty",
      url: path,
      title: question,
      description,
      images: [SHARE_IMAGE],
    },
    twitter: {
      card: "summary_large_image",
      title: question,
      description,
      images: [SHARE_IMAGE],
    },
  }
}
