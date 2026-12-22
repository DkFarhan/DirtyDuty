import { beforeEach } from "vitest"

/**
 * Each test starts as a fresh page load. jsdom keeps one history for a whole test file, and the
 * store reopens the screen its entry names on load (F40), so a previous test's entry would
 * otherwise decide where the next test starts. Runs before a test file's own beforeEach hooks.
 */
beforeEach(() => {
  // The sheet-history harness takes window.history away when it uninstalls its fake.
  if (typeof window === "undefined" || !window.history) return
  window.history.replaceState(null, "", window.location.href)
})
