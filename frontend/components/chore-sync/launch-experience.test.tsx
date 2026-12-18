// @vitest-environment jsdom

import { readFileSync } from "node:fs"
import { act, cleanup, render, screen, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { LaunchExperience } from "./launch-experience"
import styles from "./launch-experience.module.css"
import { launchTiming } from "./launch-timing"

describe("launch experience", () => {
  beforeEach(() => {
    // The real timing; the shared test setup turns the splash minimum off.
    Object.assign(launchTiming, { minimumSplashMs: 900, splashExitMs: 180 })
    vi.useFakeTimers()
  })

  afterEach(() => {
    cleanup()
    vi.useRealTimers()
  })

  it("shows the approved background and all four exported brand layers", () => {
    render(
      <LaunchExperience isReady={false}>
        <button type="button">App content</button>
      </LaunchExperience>,
    )

    const splash = screen.getByRole("status", { name: "Starting DirtyDuty" })
    expect(within(splash).queryByText("DirtyDuty")).toBeNull()
    expect(within(splash).queryByText("Keep your home running smoothly")).toBeNull()
    expect(splash.className).toBeTruthy()
    expect(splash.querySelector('img[src="/brand/dirtyduty-splash-mark-dark.svg"]')).toBeTruthy()
    expect(splash.querySelector('img[src="/brand/dirtyduty-splash-mark-green.svg"]')).toBeTruthy()
    expect(splash.querySelector('img[src="/brand/dirtyduty-splash-wordmark.svg"]')).toBeTruthy()
    expect(splash.querySelector('img[src="/brand/dirtyduty-splash-tagline.svg"]')).toBeTruthy()
    expect(screen.queryByRole("button", { name: "App content" })).toBeNull()
  })

  it("has a dark copy of each ink layer and a dark canvas, so it follows the theme", () => {
    render(
      <LaunchExperience isReady={false}>
        <span />
      </LaunchExperience>,
    )

    const splash = screen.getByRole("status", { name: "Starting DirtyDuty" })
    for (const layer of ["mark-dark", "wordmark", "tagline"]) {
      const light = splash.querySelector(`img[src="/brand/dirtyduty-splash-${layer}.svg"]`)
      const dark = splash.querySelector(`img[src="/brand/dirtyduty-splash-${layer}-on-dark.svg"]`)
      expect(light?.className).toContain(styles.onLight)
      expect(dark?.className).toContain(styles.onDark)
    }
    const css = readFileSync("components/chore-sync/launch-experience.module.css", "utf8")
    expect(css).toMatch(
      /:global\(\.dark\) \.splash \{[^}]*background-color: #061923;[^}]*splash-background-on-dark\.svg/,
    )
  })

  it("keeps a fast startup splash for at least 900ms, then fades out", async () => {
    render(
      <LaunchExperience isReady>
        <button type="button">App content</button>
      </LaunchExperience>,
    )

    expect(screen.getByRole("status", { name: "Starting DirtyDuty" })).toBeTruthy()
    expect(screen.queryByRole("button", { name: "App content" })).toBeNull()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(899)
    })
    expect(screen.getByRole("status", { name: "Starting DirtyDuty" }).className).not.toContain(
      "exiting",
    )
    expect(screen.queryByRole("button", { name: "App content" })).toBeNull()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1)
    })
    expect(screen.getByRole("status", { name: "Starting DirtyDuty" }).className).toContain(
      "exiting",
    )
    expect(screen.queryByRole("button", { name: "App content" })).toBeNull()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(179)
    })
    expect(screen.getByRole("status", { name: "Starting DirtyDuty" })).toBeTruthy()

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1)
    })
    expect(screen.queryByRole("status", { name: "Starting DirtyDuty" })).toBeNull()
    expect(screen.getByRole("button", { name: "App content" })).toBeTruthy()
  })

  it("stays visible beyond 900ms until startup is ready", async () => {
    const view = render(
      <LaunchExperience isReady={false}>
        <button type="button">App content</button>
      </LaunchExperience>,
    )

    await act(async () => {
      await vi.advanceTimersByTimeAsync(1_200)
    })
    expect(screen.getByRole("status", { name: "Starting DirtyDuty" }).className).not.toContain(
      "exiting",
    )
    expect(screen.queryByRole("button", { name: "App content" })).toBeNull()

    view.rerender(
      <LaunchExperience isReady>
        <button type="button">App content</button>
      </LaunchExperience>,
    )
    expect(screen.getByRole("status", { name: "Starting DirtyDuty" }).className).toContain(
      "exiting",
    )

    await act(async () => {
      await vi.advanceTimersByTimeAsync(180)
    })
    expect(screen.queryByRole("status", { name: "Starting DirtyDuty" })).toBeNull()
    expect(screen.getByRole("button", { name: "App content" })).toBeTruthy()
  })

  it("does not show the splash again when app content changes after startup", async () => {
    const view = render(
      <LaunchExperience isReady>
        <button type="button">Home screen</button>
      </LaunchExperience>,
    )
    await act(async () => {
      await vi.advanceTimersByTimeAsync(900)
    })
    await act(async () => {
      await vi.advanceTimersByTimeAsync(180)
    })

    view.rerender(
      <LaunchExperience isReady>
        <button type="button">Profile screen</button>
      </LaunchExperience>,
    )
    expect(screen.queryByRole("status", { name: "Starting DirtyDuty" })).toBeNull()
    expect(screen.getByRole("button", { name: "Profile screen" })).toBeTruthy()
  })
})

describe("production launch timing", () => {
  it("defaults to a 900 ms minimum and a 180 ms exit, without the fast-launch override", async () => {
    // test/fast-launch.ts zeroes the shared instance; a fresh copy is the module as shipped.
    vi.resetModules()
    const { launchTiming: shipped } = await import("./launch-timing")
    expect(shipped).not.toBe(launchTiming)
    expect(shipped).toEqual({ minimumSplashMs: 900, splashExitMs: 180 })
  })
})
