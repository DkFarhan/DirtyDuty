"use client"

import { createContext, useCallback, useContext, useEffect, useMemo, useState } from "react"

export type Theme = "light" | "dark" | "system"

type ThemeContextValue = {
  theme: Theme
  resolvedTheme: Exclude<Theme, "system">
  setTheme: (theme: Theme) => void
  setPresentationLight: (forceLight: boolean) => void
}

const THEME_STORAGE_KEY = "dirtyduty-theme"
const ThemeContext = createContext<ThemeContextValue | null>(null)

function isTheme(value: string | null): value is Theme {
  return value === "light" || value === "dark" || value === "system"
}

/**
 * Storage can be off (blocked cookies, some private modes): touching it then throws a SecurityError.
 * Reads fall back to the system theme and writes are skipped, so the page still renders.
 */
function readSavedTheme(): Theme | null {
  try {
    const saved = window.localStorage.getItem(THEME_STORAGE_KEY)
    return isTheme(saved) ? saved : null
  } catch {
    return null
  }
}

function saveTheme(theme: Theme) {
  try {
    window.localStorage.setItem(THEME_STORAGE_KEY, theme)
  } catch {
    // Not persisted; the choice still applies for this visit.
  }
}

function systemPrefersDark() {
  return (
    typeof window.matchMedia === "function" &&
    window.matchMedia("(prefers-color-scheme: dark)").matches
  )
}

function applyTheme(theme: Theme) {
  const dark = theme === "dark" || (theme === "system" && systemPrefersDark())
  const root = document.documentElement
  root.classList.toggle("dark", dark)
  root.classList.toggle("light", !dark)
  root.dataset.theme = dark ? "dark" : "light"
  root.style.colorScheme = dark ? "dark" : "light"
  document.querySelectorAll<HTMLMetaElement>('meta[name="theme-color"]').forEach((meta) => {
    meta.content = dark ? "#061923" : "#edf8f4"
  })
}

export function ThemeProvider({ children }: { children: React.ReactNode }) {
  const [theme, setThemeState] = useState<Theme>("system")
  const [systemPrefersDark, setSystemPrefersDark] = useState(false)
  const [presentationLight, setPresentationLightState] = useState(false)
  const [initialized, setInitialized] = useState(false)
  const resolvedTheme = theme === "system" ? (systemPrefersDark ? "dark" : "light") : theme

  useEffect(() => {
    const savedTheme = readSavedTheme()
    if (savedTheme) setThemeState(savedTheme)
    setInitialized(true)

    const onStorage = (event: StorageEvent) => {
      if (event.key === THEME_STORAGE_KEY && isTheme(event.newValue)) {
        setThemeState(event.newValue)
      }
    }
    window.addEventListener("storage", onStorage)
    return () => window.removeEventListener("storage", onStorage)
  }, [])

  useEffect(() => {
    if (typeof window.matchMedia !== "function") return
    const media = window.matchMedia("(prefers-color-scheme: dark)")
    setSystemPrefersDark(media.matches)
    const onColorSchemeChange = (event: MediaQueryListEvent) => setSystemPrefersDark(event.matches)

    if (typeof media.addEventListener === "function") {
      media.addEventListener("change", onColorSchemeChange)
      return () => media.removeEventListener("change", onColorSchemeChange)
    }

    media.addListener(onColorSchemeChange)
    return () => media.removeListener(onColorSchemeChange)
  }, [])

  useEffect(() => {
    if (!initialized) return
    applyTheme(presentationLight ? "light" : resolvedTheme)
  }, [initialized, presentationLight, resolvedTheme])

  const setTheme = useCallback((nextTheme: Theme) => {
    saveTheme(nextTheme)
    setThemeState(nextTheme)
  }, [])

  const setPresentationLight = useCallback(
    (forceLight: boolean) => {
      setPresentationLightState(forceLight)
      if (initialized) applyTheme(forceLight ? "light" : theme)
    },
    [initialized, theme],
  )

  const value = useMemo(
    () => ({ theme, resolvedTheme, setTheme, setPresentationLight }),
    [resolvedTheme, setPresentationLight, setTheme, theme],
  )
  return <ThemeContext.Provider value={value}>{children}</ThemeContext.Provider>
}

export function useTheme() {
  const context = useContext(ThemeContext)
  if (!context) throw new Error("useTheme must be used within a ThemeProvider.")
  return context
}

export const themeStorageKey = THEME_STORAGE_KEY
