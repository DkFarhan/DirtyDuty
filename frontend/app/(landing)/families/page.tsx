import { QUESTIONS } from "@/components/families/content"
import { FamiliesPage } from "@/components/families/families-page"
import { pageMetadata } from "@/components/public-page/page-metadata"
import { QuestionsData } from "@/components/public-page/questions-data"

export const metadata = pageMetadata({
  address: "/families",
  title: "The chore app for families with teens | DirtyDuty",
  description:
    "A free chore app for families with teens. Everyone gets a turn, parents too, and the app sends the reminders, so you don’t have to ask. No app store needed.",
  pictureAlt:
    "Nobody did it. A kitchen counter with a pizza box, dirty bowls, a wet towel, an empty paper roll and a full trash can, each with the tag Nobody.",
})

export default function Page() {
  return (
    <>
      <QuestionsData questions={QUESTIONS} />
      <FamiliesPage />
    </>
  )
}
