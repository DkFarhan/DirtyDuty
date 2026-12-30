import { CouplesPage } from "@/components/couples/couples-page"
import { QUESTIONS } from "@/components/couples/content"
import { pageMetadata } from "@/components/public-page/page-metadata"
import { QuestionsData } from "@/components/public-page/questions-data"

export const metadata = pageMetadata({
  address: "/couples",
  title: "The chore app for couples | DirtyDuty",
  description:
    "A free chore app for couples. One shared shopping list, chores that take turns, and reminders that come from the app and not from you. No app store needed.",
  pictureAlt:
    "Chores shouldn’t come between you. A couch with two pillows and a pile of laundry, dishes and a trash bag between them.",
})

export default function Page() {
  return (
    <>
      <QuestionsData questions={QUESTIONS} />
      <CouplesPage />
    </>
  )
}
