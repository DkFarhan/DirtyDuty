import type { MetadataRoute } from "next"
import { helpAnswers } from "@/lib/help/answers"
import { SITE_URL } from "@/lib/site"

export default function sitemap(): MetadataRoute.Sitemap {
  return [
    "/",
    "/join",
    "/roommates",
    "/couples",
    "/families",
    "/about",
    "/help",
    ...helpAnswers.map(({ id }) => `/help/${id}`),
    "/privacy",
    "/terms",
  ].map((path) => ({ url: SITE_URL + path }))
}
