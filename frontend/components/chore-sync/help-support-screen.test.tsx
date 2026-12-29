// @vitest-environment jsdom

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { ChoreSyncProvider } from "@/lib/chore-sync/store"
import { helpAnswer, helpTopics } from "@/lib/help/answers"
import { HelpSupportScreen } from "./screens/help-support-screen"

const clipboardWriteText = vi.fn<(text: string) => Promise<void>>()

function renderScreen({
  theme = "light",
}: {
  theme?: "light" | "dark"
} = {}) {
  return render(
    <ChoreSyncProvider>
      <HelpSupportScreen theme={theme} />
    </ChoreSyncProvider>,
  )
}

function mailtoParameters(href: string) {
  return new URLSearchParams(href.slice(href.indexOf("?") + 1))
}

describe("help and support screen", () => {
  beforeEach(() => {
    vi.stubEnv("NEXT_PUBLIC_SUPPORT_EMAIL", "support@dirtyduty.test")
    clipboardWriteText.mockReset()
    clipboardWriteText.mockResolvedValue()
    Object.defineProperty(navigator, "clipboard", {
      configurable: true,
      value: { writeText: clipboardWriteText },
    })
    window.history.replaceState({}, "", "/")
  })

  afterEach(() => {
    cleanup()
    vi.unstubAllEnvs()
    vi.restoreAllMocks()
    window.localStorage.clear()
    window.sessionStorage.clear()
    document.cookie = "SESSION=; Max-Age=0; path=/"
    window.history.replaceState({}, "", "/")
  })

  it("shows the help center's topics, one open at a time, with a whole answer in it", () => {
    renderScreen()
    const topic = (name: RegExp) => screen.getByRole("button", { name })
    for (const { name } of helpTopics) {
      expect(topic(new RegExp(`^${name}`)).getAttribute("aria-expanded")).toBe("false")
    }

    fireEvent.click(topic(/^Chores/))
    const question = screen.getByRole("button", { name: helpAnswer("add-a-chore")!.question })
    fireEvent.click(question)
    expect(question.getAttribute("aria-expanded")).toBe("true")
    const answer = document.getElementById("answer-add-a-chore")!
    expect(
      within(answer)
        .getAllByRole("listitem")
        .map((step) => step.textContent),
    ).toEqual(expect.arrayContaining(helpAnswer("add-a-chore")!.steps!.map((step) => step.text)))
    expect(within(answer).getByRole("link", { name: "Show me" }).getAttribute("href")).toBe(
      "/help/add-a-chore",
    )

    fireEvent.click(topic(/^Swaps/))
    expect(topic(/^Chores/).getAttribute("aria-expanded")).toBe("false")
    expect(screen.queryByRole("button", { name: helpAnswer("add-a-chore")!.question })).toBeNull()
  })

  it("comes back from Show me with the same answer open", () => {
    window.sessionStorage.setItem("dd.help.shown", "add-a-chore")
    renderScreen()
    expect(
      screen
        .getByRole("button", { name: helpAnswer("add-a-chore")!.question })
        .getAttribute("aria-expanded"),
    ).toBe("true")
    expect(window.sessionStorage.getItem("dd.help.shown")).toBeNull()
  })

  it("searches all answers, best match first, and goes back to the topics", () => {
    renderScreen()
    const search = screen.getByRole("searchbox", { name: "Search help articles" })
    fireEvent.change(search, { target: { value: "password" } })
    expect(
      screen.getByRole("button", { name: helpAnswer("forgot-password")!.question }),
    ).toBeTruthy()
    expect(screen.queryByRole("button", { name: /^Chores/ })).toBeNull()

    fireEvent.change(search, { target: { value: "" } })
    expect(screen.getByRole("button", { name: /^Chores/ })).toBeTruthy()

    fireEvent.change(search, { target: { value: "xylophone" } })
    expect(screen.getByText("No help articles match that search.")).toBeTruthy()
  })

  it("renders the current Help structure and theme-specific assets", () => {
    renderScreen({ theme: "dark" })

    expect(
      document.querySelector('img[src="/profile-redesign/icons/help-mark-dark.svg"]'),
    ).toBeTruthy()
    expect(
      document.querySelectorAll('img[src="/profile-redesign/icons/help-chevron-down-dark.svg"]')
        .length,
    ).toBeGreaterThan(0)

    const report = screen.getByRole("region", { name: "Report a problem" })
    const feedback = screen.getByRole("region", { name: "Send feedback" })
    const services = screen.getByLabelText("Help desk services")
    expect(services.textContent).toContain("QUICK ANSWERSPROBLEM REPORTSIDEAS")
    expect(screen.getByText(/DIRTYDUTY\s+·\s+MADE FOR SHARED HOMES/)).toBeTruthy()
    // App icons, not unicode glyphs (⌕, !, ✦).
    expect(report.querySelector("svg.lucide-circle-alert")).toBeTruthy()
    expect(feedback.querySelector("svg.lucide-lightbulb")).toBeTruthy()
    expect(
      document.querySelector("#help-search")?.parentElement?.querySelector("svg.lucide-search"),
    ).toBeTruthy()
    expect(document.body.textContent).not.toMatch(/[⌕✦]/)
    expect(report.querySelector("details")).toBeTruthy()
    expect(feedback.querySelector("details")).toBeTruthy()
    expect(
      within(report).getByRole("button", { name: "Open email app" }).hasAttribute("disabled"),
    ).toBe(true)
    expect(
      within(report).getByRole("button", { name: "Copy message" }).hasAttribute("disabled"),
    ).toBe(true)
    expect(
      within(feedback).getByRole("button", { name: "Open email app" }).hasAttribute("disabled"),
    ).toBe(true)
    expect(
      within(feedback).getByRole("button", { name: "Copy message" }).hasAttribute("disabled"),
    ).toBe(true)

    const feedbackType = screen.getByLabelText<HTMLSelectElement>("Feedback type")
    expect(feedbackType.value).toBe("General feedback")
    expect(
      feedback.querySelector('img[src="/profile-redesign/icons/help-chevron-down-dark.svg"]'),
    ).toBeTruthy()
  })

  it("validates problem fields and prepares a safe diagnostic email and copy message", async () => {
    const privatePath = "/households/123e4567-e89b-12d3-a456-426614174000?token=private"
    window.history.replaceState({}, "", privatePath)
    window.localStorage.setItem("authToken", "storage-secret")
    document.cookie = "SESSION=cookie-secret; path=/"
    renderScreen()

    const report = within(screen.getByRole("region", { name: "Report a problem" }))
    const openEmailButtons = report.getAllByRole("button", { name: "Open email app" })
    expect(openEmailButtons[0].hasAttribute("disabled")).toBe(true)
    expect(report.getByRole("button", { name: "Copy message" }).hasAttribute("disabled")).toBe(true)

    fireEvent.change(screen.getByRole("textbox", { name: "Short summary" }), {
      target: { value: "Chore completion failed" },
    })
    fireEvent.change(screen.getByRole("textbox", { name: "What happened?" }), {
      target: { value: "The chore showed an error." },
    })

    const emailLink = await report.findByRole("link", { name: "Open email app" })
    expect(emailLink.getAttribute("href")).toContain("mailto:support@dirtyduty.test?")
    const parameters = mailtoParameters(emailLink.getAttribute("href") ?? "")
    expect(parameters.get("subject")).toBe("DirtyDuty problem: Chore completion failed")
    expect(parameters.get("body")).toContain("The chore showed an error.")
    expect(parameters.get("body")).toContain("Route: /households/:id")
    expect(parameters.get("body")).toContain("Time (UTC):")
    expect(parameters.get("body")).not.toContain("token=private")

    fireEvent.click(report.getByRole("button", { name: "Copy message" }))
    await waitFor(() => expect(report.getByRole("status").textContent).toContain("Message copied"))
    const copiedMessage = clipboardWriteText.mock.calls[0]?.[0] ?? ""
    expect(copiedMessage).toContain("Chore completion failed")
    expect(copiedMessage).toContain("/households/:id")
    expect(copiedMessage).not.toContain("storage-secret")
    expect(copiedMessage).not.toContain("cookie-secret")
    expect(copiedMessage).not.toContain("token=private")
  })

  it("keeps feedback separate and creates an email without diagnostics", () => {
    renderScreen()
    fireEvent.change(screen.getByRole("combobox", { name: "Feedback type" }), {
      target: { value: "Feature idea" },
    })
    fireEvent.change(screen.getByRole("textbox", { name: "Message" }), {
      target: { value: 'A weekly chore overview & "cleanup"? is useful.' },
    })

    const emailLink = screen.getByRole("link", { name: "Open email app" })
    const href = emailLink.getAttribute("href") ?? ""
    const parameters = mailtoParameters(href)
    const encodedBody = href.split("&body=")[1]
    expect(href).toContain("mailto:support@dirtyduty.test?")
    expect(href).toContain("%20")
    expect(href).toContain("%0A")
    expect(href).toContain("%26")
    expect(href).toContain("%3F")
    expect(href).toContain("%22")
    expect(href).not.toContain("+")
    expect(decodeURIComponent(encodedBody ?? "")).toContain("Hi DirtyDuty team,\n\n")
    expect(emailLink.getAttribute("href")).toContain("mailto:support@dirtyduty.test?")
    expect(parameters.get("subject")).toBe("DirtyDuty feedback: Feature idea")
    expect(parameters.get("body")).toContain('A weekly chore overview & "cleanup"?')
    expect(parameters.get("body")).not.toContain("Safe diagnostics:")
    expect(parameters.get("body")).not.toContain("Route:")
  })

  it("allows copying feedback when support email is not configured", async () => {
    vi.stubEnv("NEXT_PUBLIC_SUPPORT_EMAIL", "  ")
    renderScreen()
    const feedbackForm = within(screen.getByRole("region", { name: "Send feedback" }))
    fireEvent.change(screen.getByRole("textbox", { name: "Message" }), {
      target: { value: "Thanks for making chores easier." },
    })

    expect(
      screen.getAllByText(
        "Email support is not configured for this environment. You can still copy your message.",
      ),
    ).toHaveLength(2)
    expect(feedbackForm.queryByRole("link", { name: "Open email app" })).toBeNull()

    fireEvent.click(feedbackForm.getByRole("button", { name: "Copy message" }))
    await waitFor(() =>
      expect(
        feedbackForm
          .getAllByRole("status")
          .some((status) => status.textContent?.includes("Message copied")),
      ).toBe(true),
    )
    expect(clipboardWriteText.mock.calls[0]?.[0]).toContain("Thanks for making chores easier.")
  })
})
