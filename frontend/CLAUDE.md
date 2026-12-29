@AGENTS.md

## Help center pictures

`pnpm help:pictures` retakes the help center's pictures: it starts the browser tests' throwaway
stack (needs Docker) with its clock set to a fixed day, fills the sample home "Maple Street", walks
through the guides in `e2e/help-guides/guides.ts` and writes `public/help/*.webp` and
`lib/help/guide-pictures.json` (the ring around each button, in percent). Run it after changing a
screen a guide shows, or with guide ids for only those (`pnpm help:pictures add-a-chore`), then look
at the pictures that changed. If a button is gone it stops, says which guide and step, and changes
nothing.
