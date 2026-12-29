// @vitest-environment jsdom

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { clearCsrfToken } from "@/lib/auth/api"
import { ChoreSyncProvider, useChoreSync } from "@/lib/chore-sync/store"
import type { NotificationPreferences } from "@/lib/notifications/api"
import { removeBrowserPushSubscription } from "@/lib/notifications/push"
import { StaticProgressProvider } from "@/lib/progress/progress-context"
import { resetSheetHistory, sheetHistorySettled } from "@/lib/sheet-history"
import { NotificationPreferencesScreen } from "./screens/notification-preferences-screen"

const pushHealthMocks = vi.hoisted(() => ({
  refresh: vi.fn(),
  restore: vi.fn(),
  repair: vi.fn(),
  cancelPendingSetup: vi.fn(),
  setPushEnabled: vi.fn(),
  state: vi.fn(),
  device: vi.fn(),
}))

const householdMock = vi.hoisted(() => ({ timezone: null as string | null }))
vi.mock("@/lib/household/household-context", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/lib/household/household-context")>()
  return {
    ...actual,
    useOptionalHouseholds: () =>
      householdMock.timezone
        ? ({ activeHousehold: { timezone: householdMock.timezone } } as ReturnType<
            typeof actual.useOptionalHouseholds
          >)
        : null,
  }
})

vi.mock("@/lib/notifications/push", () => ({
  removeBrowserPushSubscription: vi.fn(),
}))
vi.mock("@/lib/notifications/push-health", () => ({
  usePushSubscriptionHealth: () => ({
    state: pushHealthMocks.state(),
    refresh: pushHealthMocks.refresh,
    restore: pushHealthMocks.restore,
    repair: pushHealthMocks.repair,
    cancelPendingSetup: pushHealthMocks.cancelPendingSetup,
    device: pushHealthMocks.device(),
    setPushEnabled: pushHealthMocks.setPushEnabled,
  }),
}))

const fetchMock = vi.fn<typeof fetch>()
const preferences: NotificationPreferences = {
  choreAssignedEnabled: true,
  choreRemindersEnabled: true,
  overdueEnabled: true,
  choreCompletionEnabled: true,
  householdUpdatesEnabled: true,
  quietHoursStart: "21:30:00",
  quietHoursEnd: "06:30:00",
  quietHoursEnabled: true,
  notificationStyleOverride: null,
  householdNotificationStyle: "NORMAL",
  funnyNotificationsEnabled: false,
  competitiveNotificationsEnabled: true,
  pushEnabled: false,
  thanksEnabled: true,
  weeklyRecapPushEnabled: false,
  streakRiskPushEnabled: false,
}
let currentPreferences: Partial<NotificationPreferences> = { ...preferences }
let saveStatus = 200

function jsonResponse(payload: unknown, status = 200) {
  return new Response(JSON.stringify(payload), {
    status,
    headers: { "content-type": "application/json" },
  })
}

function Shown() {
  const { screen: current } = useChoreSync()
  return current === "notification-preferences" ? (
    <NotificationPreferencesScreen />
  ) : (
    <p>On {current}</p>
  )
}

function open() {
  return render(
    <ChoreSyncProvider initialScreen="notification-preferences">
      <Shown />
    </ChoreSyncProvider>,
  )
}

const toggle = (name: string) => screen.findByRole<HTMLInputElement>("switch", { name })
const saveButton = () => screen.getByRole<HTMLButtonElement>("button", { name: "Save preferences" })
const savedBody = () => {
  const request = fetchMock.mock.calls.find(
    ([url, init]) =>
      String(url).endsWith("/api/notifications/preferences") && init?.method === "PUT",
  )
  return request ? JSON.parse(String(request[1]?.body)) : null
}

describe("notification preferences", () => {
  beforeEach(() => {
    fetchMock.mockReset()
    Object.values(pushHealthMocks).forEach((mock) => mock.mockReset())
    pushHealthMocks.state.mockReturnValue({ status: "disabled", reason: null, message: null })
    pushHealthMocks.device.mockReturnValue({ permission: "default" })
    pushHealthMocks.restore.mockResolvedValue(true)
    vi.mocked(removeBrowserPushSubscription).mockReset().mockResolvedValue(null)
    currentPreferences = { ...preferences }
    saveStatus = 200
    fetchMock.mockImplementation(async (input, init) => {
      const url = String(input)
      if (url.endsWith("/api/notifications/preferences") && init?.method === "PUT") {
        return saveStatus === 200
          ? jsonResponse(JSON.parse(String(init.body)))
          : jsonResponse({ message: "Save failed." }, saveStatus)
      }
      if (url.endsWith("/api/notifications/preferences")) return jsonResponse(currentPreferences)
      if (url.endsWith("/api/auth/csrf"))
        return jsonResponse({ token: crypto.randomUUID(), headerName: "X-CSRF-TOKEN" })
      throw new Error(`Unexpected request: ${init?.method ?? "GET"} ${url}`)
    })
    vi.stubGlobal("fetch", fetchMock)
    clearCsrfToken()
    window.history.replaceState(null, "", "/")
  })

  afterEach(async () => {
    cleanup()
    // Leaving with changes makes the app take a step back in history, which can land after the test.
    // With no screen listening it would never be ticked off, and the next test's Back be taken for it.
    if (!sheetHistorySettled()) {
      await new Promise((landed) => window.addEventListener("popstate", landed, { once: true }))
    }
    resetSheetHistory()
    vi.unstubAllGlobals()
    clearCsrfToken()
    householdMock.timezone = null
  })

  it("turns quiet hours on with 10 PM to 8 AM in the household's zone, and saves them", async () => {
    householdMock.timezone = "America/Halifax"
    currentPreferences = {
      ...preferences,
      quietHoursStart: null,
      quietHoursEnd: null,
      quietHoursEnabled: false,
    }
    open()
    fireEvent.click(await toggle("Quiet hours"))
    const from = screen.getByLabelText("Quiet hours from")
    const to = screen.getByLabelText("Quiet hours to")
    expect(from).toHaveProperty("value", "22:00")
    expect(to).toHaveProperty("value", "08:00")
    expect(
      screen.getByText(/They still appear in the app right away\..*\(America\/Halifax\)/),
    ).toBeTruthy()

    // A window needs different start and end times.
    fireEvent.change(to, { target: { value: "22:00" } })
    expect(screen.getByRole("alert").textContent).toBe(
      "Quiet hours can’t start and end at the same time.",
    )
    expect(saveButton().disabled).toBe(true)
    fireEvent.change(to, { target: { value: "07:30" } })
    fireEvent.click(saveButton())
    expect(await screen.findByText("Preferences saved")).toBeTruthy()
    expect(saveButton().disabled).toBe(true)
    expect(savedBody()).toMatchObject({
      quietHoursEnabled: true,
      quietHoursStart: "22:00:00",
      quietHoursEnd: "07:30:00",
    })
    fireEvent.click(await toggle("Quiet hours"))
    expect(screen.queryByLabelText("Quiet hours from")).toBeNull()
  })

  it("keeps the changes on screen when saving fails, then saves the style too", async () => {
    saveStatus = 500
    open()
    const funny = await toggle("Funny messages")
    fireEvent.click(funny)
    fireEvent.click(screen.getByRole("button", { name: /^Notification style/ }))
    expect(screen.getByRole("radio", { name: /^Household default/ }).ariaChecked).toBe("true")
    fireEvent.click(screen.getByRole("radio", { name: "Motivational" }))
    expect(screen.queryByRole("dialog")).toBeNull()

    fireEvent.click(saveButton())
    expect((await screen.findByRole("alert")).textContent).toBe(
      "Couldn’t save your preferences. Check your connection and try again.",
    )
    expect(funny.checked).toBe(true)

    saveStatus = 200
    fetchMock.mockClear()
    fireEvent.click(saveButton())
    expect(await screen.findByText("Preferences saved")).toBeTruthy()
    expect(savedBody()).toMatchObject({
      funnyNotificationsEnabled: true,
      notificationStyleOverride: "MOTIVATIONAL",
    })
  })

  it("offers to load again when preferences don't load", async () => {
    const answer = fetchMock.getMockImplementation()!
    fetchMock.mockRejectedValueOnce(new TypeError("offline"))
    open()
    expect(await screen.findByText("Couldn’t load your preferences")).toBeTruthy()
    fetchMock.mockImplementation(answer)
    fireEvent.click(screen.getByRole("button", { name: "Try again" }))
    expect(await toggle("Thanks").catch(() => toggle("Chore updates"))).toBeTruthy()
  })

  it("sets this phone up for push only on Save", async () => {
    open()
    const push = await toggle("Push notifications")
    fireEvent.click(push)
    expect(push.checked).toBe(true)
    expect(pushHealthMocks.restore).not.toHaveBeenCalled()
    fireEvent.click(saveButton())
    expect(await screen.findByText("Preferences saved")).toBeTruthy()
    expect(pushHealthMocks.restore).toHaveBeenCalledOnce()
  })

  it.each([
    ["vapid-key-mismatch", "Set up again", "repair"],
    ["missing-subscription", "Set up again", "restore"],
    ["check-failed", "Try again", "refresh"],
    ["permission-denied", "Check again", "refresh"],
  ] as const)("recovers push after %s", async (reason, button, action) => {
    currentPreferences = { ...preferences, pushEnabled: true }
    pushHealthMocks.state.mockReturnValue({ status: "attention", reason, message: "Details." })
    open()
    fireEvent.click(await screen.findByRole("button", { name: button }))
    await waitFor(() => expect(pushHealthMocks[action]).toHaveBeenCalledOnce())
  })

  it("turns push off here when the browser can't have it", async () => {
    currentPreferences = { ...preferences, pushEnabled: true }
    pushHealthMocks.device.mockReturnValue({ permission: "unsupported" })
    open()
    const push = await toggle("Push notifications")
    expect(push.disabled).toBe(true)
    expect(push.checked).toBe(false)
    expect(screen.getByText(/^This browser can’t get push notifications\./)).toBeTruthy()
    // Only shown as off: the account's setting, for other phones, isn't a change to save.
    expect(saveButton().disabled).toBe(true)
  })

  it("shows Progress and Thanks only while the household has Progress on", async () => {
    open()
    await toggle("Chore reminders")
    expect(screen.queryByText("Progress")).toBeNull()
    expect(screen.queryByRole("switch", { name: "Thanks" })).toBeNull()
    cleanup()

    // An account that never touched them: the server may leave them out.
    delete currentPreferences.weeklyRecapPushEnabled
    render(
      <ChoreSyncProvider>
        <StaticProgressProvider value={{ status: "enabled" }}>
          <NotificationPreferencesScreen />
        </StaticProgressProvider>
      </ChoreSyncProvider>,
    )
    const recap = await toggle("Monday recap")
    expect(recap.checked).toBe(false)
    expect(await toggle("Thanks")).toBeTruthy()
    fireEvent.click(recap)
    fireEvent.click(saveButton())
    expect(await screen.findByText("Preferences saved")).toBeTruthy()
    expect(savedBody()).toMatchObject({
      weeklyRecapPushEnabled: true,
      streakRiskPushEnabled: false,
    })
  })

  describe("leaving with unsaved changes", () => {
    const back = () => fireEvent.click(screen.getByRole("button", { name: "Back" }))

    it("goes straight back when nothing changed", async () => {
      open()
      await toggle("Funny messages")
      back()
      expect(await screen.findByText("On notifications")).toBeTruthy()
    })

    it("asks first; closing stays, Don't save leaves without saving", async () => {
      open()
      fireEvent.click(await toggle("Funny messages"))
      back()
      expect(screen.getByRole("dialog", { name: "Save your changes?" })).toBeTruthy()
      fireEvent.click(screen.getByRole("button", { name: "Close" }))
      expect((await toggle("Funny messages")).checked).toBe(true)
      back()
      fireEvent.click(screen.getByRole("button", { name: "Don’t save" }))
      expect(await screen.findByText("On notifications")).toBeTruthy()
      expect(savedBody()).toBeNull()
    })

    it("saves, then leaves", async () => {
      open()
      fireEvent.click(await toggle("Funny messages"))
      back()
      fireEvent.click(screen.getByRole("button", { name: "Save" }))
      expect(await screen.findByText("On notifications")).toBeTruthy()
      expect(savedBody()).toMatchObject({ funnyNotificationsEnabled: true })
    })

    it("asks on the browser's Back too, each time", async () => {
      open()
      fireEvent.click(await toggle("Funny messages"))
      act(() => window.history.back())
      expect(await screen.findByRole("dialog", { name: "Save your changes?" })).toBeTruthy()
      act(() => window.history.back())
      await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull())
      expect((await toggle("Funny messages")).checked).toBe(true)
      act(() => window.history.back())
      expect(await screen.findByRole("dialog", { name: "Save your changes?" })).toBeTruthy()
    })
  })
})
