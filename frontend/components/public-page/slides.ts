import { useEffect, useRef, useState, type RefObject } from "react"
import { useCalm } from "./calm"

/**
 * Slides that follow each other by themselves while {@link show} is on screen and the tab is in
 * front. Picking one stops them there; the pause button stops and starts them. For readers who asked
 * for less motion they only play once started.
 */
export function useSlides({
  count,
  time,
  share,
  calmAt = 0,
  show,
  bar,
}: {
  count: number
  /** How long each one shows, in milliseconds. */
  time: number
  /** How much of `show` has to be on screen, from 0 to 1. */
  share: number
  /** The one that shows with less motion, until another is picked. */
  calmAt?: number
  show: RefObject<HTMLElement | null>
  /** Gets --p: how much of the slide's time is over, or 1 while nothing plays. */
  bar?: RefObject<HTMLElement | null>
}) {
  const [current, setCurrent] = useState<number | null>(null)
  /** What the reader chose; until then it plays, unless they asked for less motion. */
  const [chosen, setChosen] = useState<boolean | null>(null)
  const [picked, setPicked] = useState(false)
  const [visible, setVisible] = useState(false)
  const [seen, setSeen] = useState(false)
  const calm = useCalm()
  const first = calm ? calmAt : 0
  const playing = chosen ?? !calm
  const spent = useRef(0)

  useEffect(() => {
    const eye = new IntersectionObserver(
      (entries) => {
        const { isIntersecting } = entries.at(-1)!
        setVisible(isIntersecting)
        if (isIntersecting) setSeen(true)
      },
      { threshold: share },
    )
    eye.observe(show.current!)
    return () => eye.disconnect()
  }, [share, show])

  useEffect(() => {
    const fill = (part: number) => bar?.current?.style.setProperty("--p", String(part))
    if (!playing) {
      spent.current = 0
      fill(1)
      return
    }
    fill(spent.current / time)
    if (!visible) return
    let last = performance.now()
    let frame = 0
    // No frames come while the tab is in the background, and the time away doesn't count.
    const tick = (now: number) => {
      spent.current += Math.min(100, Math.max(0, now - last))
      last = now
      if (spent.current >= time) {
        spent.current = 0
        setCurrent((before) => ((before ?? first) + 1) % count)
      }
      fill(spent.current / time)
      frame = requestAnimationFrame(tick)
    }
    frame = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(frame)
  }, [bar, count, first, playing, time, visible])

  return {
    at: current ?? first,
    playing,
    /** It has been on screen. */
    seen,
    /** The reader picked the one that shows. */
    picked,
    pick: (index: number) => {
      setCurrent(index)
      setPicked(true)
      setChosen(false)
    },
    playOrPause: () => {
      setPicked(false)
      setChosen(!playing)
    },
  }
}
