import type { MetadataRoute } from "next"
import { SITE_URL } from "@/lib/site"

/** Everything may be read: a page kept out of search says so itself (noindex), which needs reading. */
export default function robots(): MetadataRoute.Robots {
  return { rules: { userAgent: "*", allow: "/" }, sitemap: `${SITE_URL}/sitemap.xml` }
}
