"use client"

import { type RefObject, useEffect, useRef } from "react"
import { pushStatusBarTint, type StatusBarTint } from "@/lib/progress/status-bar-tint"

const FOCUSABLE =
  'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])'

/**
 * Modal behaviour for a moment: focus moves into it (the dialog itself, so its title is announced
 * through aria-labelledby), Tab stays inside, Escape closes it, and the app behind is inert for
 * screen readers and pointers while it is open. Focus returns where it was on close. With a
 * `tint`, the iOS status bar takes the overlay's top colour while it is open (not in previews).
 */
export function useMomentDialog(
  ref: RefObject<HTMLElement | null>,
  onClose: () => void,
  {
    inertSelector = "[data-app-root]",
    tint,
  }: { inertSelector?: string; tint?: StatusBarTint } = {},
) {
  // Read at key time, so a new callback each render doesn't re-run the effect (and steal focus).
  const close = useRef(onClose)
  useEffect(() => {
    close.current = onClose
  }, [onClose])

  const tintDark = tint?.dark
  const tintLight = tint?.light
  useEffect(() => {
    // Previews (inertSelector "") sit inside a page and leave the status bar alone.
    if (!inertSelector || !tintDark || !tintLight) return
    return pushStatusBarTint({ dark: tintDark, light: tintLight })
  }, [inertSelector, tintDark, tintLight])

  useEffect(() => {
    const dialog = ref.current
    if (!dialog) return
    const previous = document.activeElement instanceof HTMLElement ? document.activeElement : null
    dialog.focus({ preventScroll: true })

    const background = inertSelector
      ? Array.from(document.querySelectorAll<HTMLElement>(inertSelector)).filter(
          (element) => !element.contains(dialog),
        )
      : []
    const restore = background.map((element) => {
      const hadInert = element.hasAttribute("inert")
      const hadHidden = element.getAttribute("aria-hidden")
      element.setAttribute("inert", "")
      element.setAttribute("aria-hidden", "true")
      return () => {
        if (!hadInert) element.removeAttribute("inert")
        if (hadHidden === null) element.removeAttribute("aria-hidden")
        else element.setAttribute("aria-hidden", hadHidden)
      }
    })

    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === "Escape") {
        event.preventDefault()
        close.current()
        return
      }
      if (event.key !== "Tab") return
      const items = Array.from(dialog.querySelectorAll<HTMLElement>(FOCUSABLE))
      if (items.length === 0) {
        event.preventDefault()
        return
      }
      const first = items[0]
      const last = items[items.length - 1]
      const active = document.activeElement
      if (event.shiftKey && (active === first || active === dialog)) {
        event.preventDefault()
        last.focus()
      } else if (!event.shiftKey && active === last) {
        event.preventDefault()
        first.focus()
      } else if (!dialog.contains(active)) {
        event.preventDefault()
        first.focus()
      }
    }
    document.addEventListener("keydown", onKeyDown)
    return () => {
      document.removeEventListener("keydown", onKeyDown)
      restore.forEach((undo) => undo())
      if (previous?.isConnected) previous.focus({ preventScroll: true })
    }
  }, [inertSelector, ref])
}
