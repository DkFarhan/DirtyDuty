"use client"

import { useEffect, type RefObject } from "react"
import { useCalm } from "@/components/public-page/calm"
import { loadFood, wordIn } from "./food"

/**
 * Runs a scene with food on {@link canvas}, over the element the canvas lies in, once the food is
 * there. Its memory goes as soon as the page is left, also when the browser keeps the page for the
 * way back; then the scene starts again, `again` set. Without the picture the name stays as it is.
 */
export function useFoodScene(
  canvas: RefObject<HTMLCanvasElement | null>,
  run: (
    parts: { box: HTMLElement; canvas: HTMLCanvasElement; sheet: HTMLImageElement },
    how: { calm: boolean; again: boolean },
  ) => () => void,
) {
  const calm = useCalm()
  useEffect(() => {
    const element = canvas.current!
    const box = element.parentElement!
    const controller = new AbortController()
    const { signal } = controller
    let left = false
    let stop: (() => void) | undefined
    const start = async (again: boolean) => {
      left = false
      const sheet = await loadFood(wordIn(box).word).catch(() => null)
      if (sheet && !stop && !left) stop = run({ box, canvas: element, sheet }, { calm, again })
    }
    const leave = () => {
      left = true
      stop?.()
      stop = undefined
    }
    void start(false)
    window.addEventListener("pagehide", leave, { signal })
    window.addEventListener("pageshow", (event) => event.persisted && void start(true), { signal })
    return () => {
      controller.abort()
      leave()
    }
  }, [calm, canvas, run])
}
