/**
 * Screens that scroll the page would otherwise open as far down as the screen before them was. Not
 * so for Back and Forward: there the browser returns to where the person had been.
 */
let opensAnew = false

/** The store says how the next screen comes: opened, or returned to by Back or Forward. */
export function screenChanges(opened: boolean) {
  opensAnew = opened
}

/** Once per opened screen, when it is there. */
export function startAtTop() {
  if (opensAnew && window.scrollY > 0) window.scrollTo({ top: 0, behavior: "instant" })
  opensAnew = false
}
