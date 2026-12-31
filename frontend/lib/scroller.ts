/** What scrolls this element: a container around it (some of the app's screens), or the page. */
export function scrollerOf(element: Element | null): Element {
  for (let up = element?.parentElement; up && up !== document.body; up = up.parentElement) {
    if (up.scrollHeight > up.clientHeight && /auto|scroll/.test(getComputedStyle(up).overflowY)) {
      return up
    }
  }
  return document.scrollingElement ?? document.documentElement
}
