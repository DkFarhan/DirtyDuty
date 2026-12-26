// @vitest-environment jsdom

import { cleanup, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, describe, expect, it, vi } from "vitest"
import PrivacyPage from "./page"
import styles from "@/components/chore-sync/legal-document-layout.module.css"

describe("Privacy Policy page", () => {
  afterEach(() => {
    cleanup()
    vi.unstubAllEnvs()
    window.history.replaceState({}, "", "/")
  })

  it("renders publicly with its title, effective date, sections and legal links", async () => {
    vi.stubEnv("NEXT_PUBLIC_SUPPORT_EMAIL", "support@dirtyduty.test")

    render(<PrivacyPage />)

    const logo = document.querySelector(".auth-logo-surface.auth-logo-theme-aware")
    expect(logo?.querySelector(".auth-logo-theme-light")).toBeTruthy()
    expect(logo?.querySelector(".auth-logo-theme-dark")).toBeTruthy()
    expect(screen.getAllByRole("img", { name: "DirtyDuty" })).toHaveLength(1)
    expect(screen.getByRole("heading", { name: "DirtyDuty Privacy Policy", level: 1 })).toBeTruthy()
    expect(screen.getByText("Effective date: December 27, 2026")).toBeTruthy()
    expect(screen.getAllByRole("heading", { level: 2 })).toHaveLength(15)
    expect(screen.getByRole("heading", { name: "14. Contact" })).toBeTruthy()
    const contacts = screen.getAllByRole("link", { name: "support@dirtyduty.test" })
    expect(contacts.map((link) => link.getAttribute("href"))).toEqual(
      Array(4).fill("mailto:support@dirtyduty.test"),
    )
    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Back to DirtyDuty" }).getAttribute("href")).toBe("/")
    })
    expect(document.querySelector("main article")?.className).toBe(styles.article)
    expect(document.querySelector("#privacy-short-version")?.parentElement?.className).toBe(
      styles.glance,
    )
  })

  it("provides on-page links for the summary and every numbered section", () => {
    render(<PrivacyPage />)

    const links = screen.getByRole("navigation", { name: "On this page" }).querySelectorAll("a")
    expect(links).toHaveLength(15)
    expect(
      Array.from(links).every((link) => {
        const id = link.getAttribute("href")?.slice(1)
        return id !== undefined && document.getElementById(id) !== null
      }),
    ).toBe(true)
  })

  it("returns to Privacy & Security when opened from that screen", async () => {
    window.history.replaceState({}, "", "/privacy?returnTo=privacy-security")
    render(<PrivacyPage />)

    await waitFor(() => {
      expect(screen.getByRole("link", { name: "Back to DirtyDuty" }).getAttribute("href")).toBe(
        "/?screen=privacy-security",
      )
    })
  })

  it("shows a close-tab action for Signup", async () => {
    window.history.replaceState({}, "", "/privacy?returnTo=register")
    render(<PrivacyPage />)

    expect(await screen.findByRole("button", { name: "Back" })).toBeTruthy()
  })

  it("still reads properly without a support address", () => {
    vi.stubEnv("NEXT_PUBLIC_SUPPORT_EMAIL", "")
    render(<PrivacyPage />)

    expect(document.querySelector('a[href^="mailto:"]')).toBeNull()
    const text = document.querySelector("article")!.textContent!
    expect(text).toContain("Privacy contact: our support address")
    expect(text).toContain("Write to our support address. We will reply within 30 days")
    expect(text).toContain("has an account, write to our support address. We will look into it")
  })

  it("says what Cloudflare handles, where and which cookie it may set", () => {
    render(<PrivacyPage />)

    const row = screen.getByRole("rowheader", { name: "Cloudflare" }).closest("tr")!
    expect(row.previousElementSibling?.textContent).toContain("Oracle Cloud")
    expect(row.textContent).toContain(
      "Carries traffic between you and our servers and blocks attacks, so it handles your IP address and what the app sends and receives. It also forwards email sent to our support address",
    )
    const section = (id: string) =>
      document.getElementById(id)!.closest("section")!.textContent!.replace(/\s+/g, " ")
    expect(section("privacy-5")).toContain(
      "Our servers are in Montreal, Canada. Cloudflare passes traffic through its own data centers, which may be in other countries.",
    )
    expect(section("privacy-6")).toContain(
      "protect your session. Cloudflare may also set a security cookie if it needs to check that a visitor isn’t a bot.",
    )
  })

  it("says what happens to levels, refused accounts and refused sign-ups", () => {
    render(<PrivacyPage />)

    const section = (id: string) =>
      document.getElementById(id)!.closest("section")!.textContent!.replace(/\s+/g, " ")
    expect(section("privacy-6")).toContain(
      "a password-reset code while you use it. If a sign-up is refused because of age, your browser remembers that until you close the tab.",
    )
    expect(section("privacy-9")).toContain(
      "Members keep the medals they earned there, but lose the points, which can lower their level.",
    )
    expect(section("privacy-12")).toContain(
      "we lock the account straight away and normally delete it about 30 days later.",
    )
  })

  it("keeps its tables readable as tables, with a label for every cell on small screens", () => {
    render(<PrivacyPage />)

    const tables = screen.getAllByRole("table")
    expect(
      tables.map((table) =>
        within(table)
          .getAllByRole("columnheader")
          .map((header) => header.textContent),
      ),
    ).toEqual([
      ["Information", "What it includes", "Why we use it"],
      ["Provider", "What it does"],
      ["Information", "Kept for"],
    ])
    for (const table of tables) {
      const columns = within(table)
        .getAllByRole("columnheader")
        .map((header) => header.textContent)
      for (const row of within(table).getAllByRole("row").slice(1)) {
        expect(Array.from(row.children).map((cell) => cell.getAttribute("data-label"))).toEqual(
          columns,
        )
      }
    }
  })

  it.each(["", "?returnTo=https%3A%2F%2Fevil.example", "?returnTo=unknown-screen"])(
    "uses the public fallback for an absent or invalid return target (%s)",
    async (query) => {
      window.history.replaceState({}, "", `/privacy${query}`)
      render(<PrivacyPage />)

      await waitFor(() => {
        expect(screen.getByRole("link", { name: "Back to DirtyDuty" }).getAttribute("href")).toBe(
          "/",
        )
      })
    },
  )
})
