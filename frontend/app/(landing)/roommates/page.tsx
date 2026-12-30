import { pageMetadata } from "@/components/public-page/page-metadata"
import { QuestionsData } from "@/components/public-page/questions-data"
import { QUESTIONS } from "@/components/roommates/content"
import { RoommatesPage } from "@/components/roommates/roommates-page"

export const metadata = pageMetadata({
  address: "/roommates",
  title: "The chore app for roommates | DirtyDuty",
  description:
    "A free chore app for roommates. It knows whose turn it is, sends the reminders and shows who did what. One link and everyone’s in, no app store needed.",
  pictureAlt:
    "Retire the fridge notes. A mint fridge covered in sticky notes such as “whose PAN is this?? it’s been 4 days”, with a phone’s lock screen behind them.",
})

export default function Page() {
  return (
    <>
      <QuestionsData questions={QUESTIONS} />
      <RoommatesPage />
    </>
  )
}
