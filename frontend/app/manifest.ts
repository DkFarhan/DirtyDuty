import type { MetadataRoute } from "next"

export default function manifest(): MetadataRoute.Manifest {
  return {
    name: "DirtyDuty",
    short_name: "DirtyDuty",
    description:
      "DirtyDuty is a mobile-first household chore management app. Track chores, share your household, and keep everyone in sync.",
    id: "/",
    // Says the app is meant: "/" alone shows the landing page to anyone signed out.
    start_url: "/?source=app",
    display: "standalone",
    background_color: "#ffffff",
    theme_color: "#0d9488",
    icons: [
      {
        src: "/icon-192.png",
        sizes: "192x192",
        type: "image/png",
        purpose: "any",
      },
      {
        src: "/icon-512.png",
        sizes: "512x512",
        type: "image/png",
        purpose: "any",
      },
    ],
  }
}
