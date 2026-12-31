import { AboutPage } from "@/components/about/about-page"
import { pageMetadata } from "@/components/public-page/page-metadata"

export const metadata = pageMetadata({
  address: "/about",
  title: "About DirtyDuty: why we built a chore app",
  description:
    "Nobody wants to be the one who asks. DirtyDuty remembers the chores and whose turn it is. Why we built it, what it can’t do and what you can count on.",
  pictureAlt:
    "Dirty Duty. The word Dirty is filled with food scraps and drips sauce. Below it: We took the worst job in the house.",
})

export default function Page() {
  return <AboutPage />
}
