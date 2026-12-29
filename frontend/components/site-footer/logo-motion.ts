import { smooth } from "@/components/landing/v8/engine/maths"

/**
 * The two halves of the footer's big logo slide together as it scrolls into view. Returns what
 * draws them for the current scroll position: the landing page's engine calls it every frame, the
 * other pages while the logo is near (footer-logo-motion.tsx).
 */
export function footerLogo() {
  const [mark, d, arrow] = ["mark", "mD", "mA"].map((id) => document.getElementById(id)!)
  return function draw(calm: boolean) {
    const box = mark.getBoundingClientRect()
    if (box.top >= innerHeight) return
    const left = calm ? 0 : 1 - smooth((innerHeight - box.top) / box.height, 0.1, 0.8)
    d.setAttribute(
      "transform",
      `translate(${left * 120} ${left * 46}) rotate(${left * 24} 160 130)`,
    )
    arrow.setAttribute(
      "transform",
      `translate(${-left * 110} ${left * 70}) rotate(${-left * 38} 130 140)`,
    )
  }
}
