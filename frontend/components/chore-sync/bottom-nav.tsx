"use client"

import { createContext, useContext } from "react"
import { useProgress, type ProgressStatus } from "@/lib/progress/progress-context"
import styles from "./bottom-nav.module.css"

export type NavKey = "dashboard" | "my-chores" | "board" | "household" | "profile" | "progress"

/**
 * Whether the viewer has unseen active board posts (the Board tab's dot). The app shell provides
 * it; previews and tests without a provider get no dot.
 */
export const BoardUnseenContext = createContext(false)
type BottomNavigationTheme = "light" | "dark"

interface BottomNavProps {
  active: NavKey
  navigate: (screen: NavKey) => void
  theme?: BottomNavigationTheme
  ariaLabel?: string
}

const baseTabs: Array<{ id: NavKey; label: string }> = [
  { id: "dashboard", label: "Home" },
  { id: "my-chores", label: "My Chores" },
  { id: "board", label: "Board" },
  { id: "household", label: "Household" },
]

/**
 * With Progress on, it takes the 5th tab and Profile moves behind the avatar ring. Until that is
 * known the 5th place stays empty, unless the viewer is on one of the two.
 */
function tabsFor(progress: ProgressStatus, active: NavKey): Array<{ id: NavKey; label: string }> {
  if (progress === "enabled" || (progress === "loading" && active === "progress")) {
    return [...baseTabs, { id: "progress", label: "Progress" }]
  }
  if (progress === "loading" && active !== "profile") return baseTabs
  return [...baseTabs, { id: "profile", label: "Profile" }]
}

function NavigationIcon({ destination }: { destination: NavKey }) {
  switch (destination) {
    case "dashboard":
      return (
        <svg aria-hidden="true" className={styles.icon} fill="none" viewBox="0 0 23 23">
          <path
            d="M3.35417 9.87083L11.5 3.35417L19.6458 9.87083V19.6458H3.35417V9.87083Z"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M8.625 19.6458V12.9375H14.375V19.6458"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
        </svg>
      )
    case "my-chores":
      return (
        <svg aria-hidden="true" className={styles.icon} fill="none" viewBox="0 0 23 23">
          <path
            d="M3.35417 5.55833L4.98333 7.1875L7.475 4.3125"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M10.8292 6.22917H19.7417"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M3.35417 11.5L4.98333 13.1292L7.475 10.2542"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M10.8292 12.1708H19.7417"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M3.83333 18.2083H7.1875M10.8292 18.2083H19.7417"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
        </svg>
      )
    case "board":
      // lucide "sticky-note", on its 24px grid.
      return (
        <svg aria-hidden="true" className={styles.icon} fill="none" viewBox="0 0 24 24">
          <path
            d="M21 9a2.4 2.4 0 0 0-.706-1.706l-3.588-3.588A2.4 2.4 0 0 0 15 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2z"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M15 3v5a1 1 0 0 0 1 1h5"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
        </svg>
      )
    case "household":
      return (
        <svg aria-hidden="true" className={styles.icon} fill="none" viewBox="0 0 23 23">
          <path
            d="M11.6917 7.66667C11.6917 9.36034 10.3187 10.7333 8.625 10.7333C6.93133 10.7333 5.55833 9.36034 5.55833 7.66667C5.55833 5.97299 6.93133 4.6 8.625 4.6C10.3187 4.6 11.6917 5.97299 11.6917 7.66667Z"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M2.68333 19.1667V17.4417C2.68333 14.375 5.07917 12.65 8.625 12.65C12.1708 12.65 14.5667 14.375 14.5667 17.4417V19.1667"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M16.2917 5.175C16.8379 5.37375 17.3111 5.73343 17.6488 6.2066C17.9865 6.67977 18.1729 7.24419 18.1832 7.82541C18.1936 8.40663 18.0276 8.97735 17.707 9.46227C17.3864 9.94719 16.9263 10.3235 16.3875 10.5417"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M16.3875 12.9375C18.975 13.1292 20.3167 14.4708 20.3167 17.0583V19.1667"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
        </svg>
      )
    case "progress":
      // lucide "trophy", on its 24px grid.
      return (
        <svg aria-hidden="true" className={styles.icon} fill="none" viewBox="0 0 24 24">
          {[
            "M10 14.66v1.626a2 2 0 0 1-.976 1.696A5 5 0 0 0 7 21.978",
            "M14 14.66v1.626a2 2 0 0 0 .976 1.696A5 5 0 0 1 17 21.978",
            "M18 9h1.5a1 1 0 0 0 0-5H18",
            "M4 22h16",
            "M6 9a6 6 0 0 0 12 0V3a1 1 0 0 0-1-1H7a1 1 0 0 0-1 1z",
            "M6 9H4.5a1 1 0 0 1 0-5H6",
          ].map((d) => (
            <path
              d={d}
              key={d}
              stroke="currentColor"
              strokeLinecap="round"
              strokeLinejoin="round"
              strokeWidth="1.75"
            />
          ))}
        </svg>
      )
    case "profile":
      return (
        <svg aria-hidden="true" className={styles.icon} fill="none" viewBox="0 0 23 23">
          <path
            d="M14.8542 7.7625C14.8542 9.61496 13.3525 11.1167 11.5 11.1167C9.64754 11.1167 8.14583 9.61496 8.14583 7.7625C8.14583 5.91005 9.64754 4.40833 11.5 4.40833C13.3525 4.40833 14.8542 5.91005 14.8542 7.7625Z"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
          <path
            d="M4.50417 19.3583V18.4C4.50417 15.2375 7.28333 12.9375 11.5 12.9375C15.7167 12.9375 18.4958 15.2375 18.4958 18.4V19.3583"
            stroke="currentColor"
            strokeLinecap="round"
            strokeLinejoin="round"
            strokeWidth="1.75"
          />
        </svg>
      )
  }
}

export function BottomNav({
  active,
  navigate,
  theme,
  ariaLabel = "Primary navigation",
}: BottomNavProps) {
  const boardUnseen = useContext(BoardUnseenContext)
  const tabs = tabsFor(useProgress().status, active)
  return (
    <nav aria-label={ariaLabel} className={styles.navigation} data-theme={theme}>
      <div className={styles.capsule}>
        <span
          aria-hidden="true"
          className={styles.activeIsland}
          data-active={active}
          style={{ ["--nav-index" as string]: tabs.findIndex((tab) => tab.id === active) }}
        />
        <div className={styles.items}>
          {tabs.map(({ id, label }) => {
            const isActive = id === active
            const dot = id === "board" && boardUnseen
            return (
              <button
                key={id}
                onClick={() => navigate(id)}
                aria-current={isActive ? "page" : undefined}
                aria-label={dot ? `${label}, new posts` : label}
                className={styles.item}
                type="button"
              >
                <span className={styles.iconWrap}>
                  <NavigationIcon destination={id} />
                  {dot && <span aria-hidden="true" className={styles.dot} />}
                </span>
                <span className={styles.label}>{label}</span>
              </button>
            )
          })}
        </div>
      </div>
    </nav>
  )
}
