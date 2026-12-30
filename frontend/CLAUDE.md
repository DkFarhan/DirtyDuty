@AGENTS.md

## Help center pictures

`pnpm help:pictures` retakes the help center's pictures: it starts the browser tests' throwaway
stack (needs Docker) with its clock set to a fixed day, fills the sample home "Maple Street", walks
through the guides in `e2e/help-guides/guides.ts` and writes `public/help/*.webp` and
`lib/help/guide-pictures.json` (the ring around each button, in percent). Run it after changing a
screen a guide shows, or with guide ids for only those (`pnpm help:pictures add-a-chore`), then look
at the pictures that changed. If a button is gone it stops, says which guide and step, and changes
nothing.

The pictures get an iPhone's status bar (`webp.ts`). The iPhone's own screens (`public/help/ios-*.webp`,
rings in `lib/help/ios-pictures.json`) were made by hand; the script leaves them alone. The words are
in `lib/help/answers.ts`, for `/help` and for Help & support in the app: an answer lights up only if
every step names a picture.

`public/roommates/ranking.webp` (the page for roommates) was taken by hand from the same sample home,
with clearly different points this week; the script leaves it alone too.

The three phone pictures of the page for couples (`public/couples/{remind,trade,thank}.webp`) were
taken by hand the same way, from a home of two on the story's day: Maya asks for Sam's "Take out
trash", asks Sam to swap Wash dishes for her Clean bathroom, and thanks Sam for the trash. The page's
phone with the shared list (`components/couples/lists-tab.tsx`) is drawn, not a picture: when the
Board's Lists tab changes, change it too.
