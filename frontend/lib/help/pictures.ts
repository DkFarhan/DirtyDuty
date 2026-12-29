import type { HelpAnswer } from "./answers"
import guides from "./guide-pictures.json"
import iosPictures from "./ios-pictures.json"

/** Percent of the picture; x and y are the middle of the button. */
export type HelpRing = { x: number; y: number; width: number; height: number }
export type HelpPicture = { src: string; ring: HelpRing | null }

/** Every picture there is, by file name: from our own guides, and the iPhone's screens. */
const rings = new Map<string, HelpRing | null>([
  ...Object.values(guides).flatMap((steps) =>
    steps.map(({ file, ring }) => [file, ring] as [string, HelpRing | null]),
  ),
  ...Object.entries(iosPictures),
])

export function helpPicture(name: string | undefined): HelpPicture | null {
  const file = `${name}.webp`
  const ring = rings.get(file)
  return ring === undefined ? null : { src: `/help/${file}`, ring }
}

/** All or nothing: the pictures of an answer's steps, or null unless each has one with a ring. */
export function stepPictures(answer: HelpAnswer): (HelpPicture & { ring: HelpRing })[] | null {
  const pictures = answer.steps?.map((step) => helpPicture(step.picture)) ?? []
  const lit = pictures.filter((p): p is HelpPicture & { ring: HelpRing } => Boolean(p?.ring))
  return lit.length > 0 && lit.length === pictures.length ? lit : null
}
