import { useSyncExternalStore } from "react"

const CALM = "(prefers-reduced-motion: reduce)"
const onCalm = (changed: () => void) => {
  const query = matchMedia(CALM)
  query.addEventListener("change", changed)
  return () => query.removeEventListener("change", changed)
}

export const isCalm = () => matchMedia(CALM).matches

/** Whether the reader asked for less motion. */
export const useCalm = () => useSyncExternalStore(onCalm, isCalm, () => false)
