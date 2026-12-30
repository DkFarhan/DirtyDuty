import type { Metadata } from "next"
import { SITE_URL } from "@/lib/site"

/** Title, description and share picture (`share.jpg`, 1200x630) of the page at `address`. */
export function pageMetadata({
  address,
  title,
  description,
  pictureAlt,
}: {
  address: string
  title: string
  description: string
  pictureAlt: string
}): Metadata {
  const images = [{ url: `${address}/share.jpg`, width: 1200, height: 630, alt: pictureAlt }]
  return {
    metadataBase: new URL(SITE_URL),
    title,
    description,
    alternates: { canonical: address },
    openGraph: {
      type: "website",
      siteName: "DirtyDuty",
      url: address,
      title,
      description,
      images,
    },
    twitter: { card: "summary_large_image", title, description, images },
  }
}
