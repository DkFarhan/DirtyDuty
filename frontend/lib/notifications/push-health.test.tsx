// @vitest-environment jsdom

import { webcrypto } from "node:crypto"
import { act, cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { ApiError } from "@/lib/auth/api"
import type { PushSubscriptionHealth } from "./api"
import {
  confirmPushAgain,
  PushSubscriptionHealthProvider,
  usePushSubscriptionHealth,
} from "./push-health"

type AuthLike = {
  user: { userId: string; emailVerified: boolean; legalAcceptanceRequired?: boolean } | null
  isAuthenticated: boolean
  isLoading: boolean
  features: { emailVerification: boolean }
}

const mocks = vi.hoisted(() => ({
  auth: {
    value: {
      user: { userId: "user-1", emailVerified: true },
      isAuthenticated: true,
      isLoading: false,
      features: { emailVerification: true },
    } as AuthLike,
  },
  preferences: vi.fn(),
  confirm: vi.fn(),
  unsubscribe: vi.fn(),
  publicKey: vi.fn(),
  subscribe: vi.fn(),
  inspect: vi.fn(),
  create: vi.fn(),
  requestPermission: vi.fn(),
  prepareWorker: vi.fn(),
  inspectDevice: vi.fn(),
  repair: vi.fn(),
  remove: vi.fn(),
  fingerprint: vi.fn(),
  VapidKeyMismatchError: class extends Error {},
}))

vi.mock("@/lib/auth/auth-context", () => ({
  useAuth: () => mocks.auth.value,
}))

vi.mock("./api", () => ({
  notificationApi: {
    preferences: mocks.preferences,
    confirmPushSubscription: mocks.confirm,
    unsubscribePush: mocks.unsubscribe,
    pushPublicKey: mocks.publicKey,
    subscribePush: mocks.subscribe,
    testPushNotification: vi.fn(),
  },
}))

vi.mock("./push", () => ({
  browserPushEndpointFingerprint: mocks.fingerprint,
  inspectBrowserPushSubscription: mocks.inspect,
  inspectBrowserPushDevice: mocks.inspectDevice,
  createBrowserPushSubscription: mocks.create,
  requestBrowserNotificationPermission: mocks.requestPermission,
  prepareBrowserPushWorker: mocks.prepareWorker,
  repairBrowserPushSubscription: mocks.repair,
  removeBrowserPushSubscription: mocks.remove,
  PushVapidKeyMismatchError: mocks.VapidKeyMismatchError,
}))

const subscription = {
  endpoint: "https://push.example.test/endpoint-secret",
  expirationTime: null,
  options: { applicationServerKey: null, userVisibleOnly: true },
  getKey: () => null,
  unsubscribe: async () => true,
  toJSON: () => ({ keys: { p256dh: "public-key", auth: "auth-secret" } }),
} satisfies PushSubscription
const confirmed: PushSubscriptionHealth = {
  status: "CONFIRMED",
  lastClientConfirmedAt: new Date().toISOString(),
}
const originalCrypto = Object.getOwnPropertyDescriptor(window, "crypto")

function Probe() {
  const { state, refresh, restore, repair, setPushEnabled, device } = usePushSubscriptionHealth()
  return (
    <div>
      <output data-testid="push-status">{state.status}</output>
      <output data-testid="push-reason">{state.reason ?? "none"}</output>
      <output data-testid="push-message">{state.message ?? "none"}</output>
      <output data-testid="device-subscription">{device.subscription}</output>
      <output data-testid="device-worker">{device.worker}</output>
      <button onClick={() => void refresh(true)}>Refresh</button>
      <button onClick={() => void restore()}>Restore</button>
      <button onClick={() => void repair()}>Repair</button>
      <button onClick={() => setPushEnabled(false)}>Disable</button>
      <button onClick={() => setPushEnabled(true)}>Enable</button>
    </div>
  )
}

function renderHealth() {
  return render(
    <PushSubscriptionHealthProvider>
      <Probe />
    </PushSubscriptionHealthProvider>,
  )
}

describe("push subscription health", () => {
  beforeEach(() => {
    localStorage.clear()
    vi.stubGlobal("crypto", webcrypto)
    Object.defineProperty(window, "crypto", { configurable: true, value: webcrypto })
    mocks.auth.value = {
      user: { userId: "user-1", emailVerified: true },
      isAuthenticated: true,
      isLoading: false,
      features: { emailVerification: true },
    }
    mocks.preferences.mockReset().mockResolvedValue({ pushEnabled: true })
    mocks.confirm.mockReset().mockResolvedValue(confirmed)
    mocks.unsubscribe.mockReset().mockResolvedValue(undefined)
    mocks.publicKey.mockReset().mockResolvedValue({ available: true, publicKey: "vapid" })
    mocks.subscribe.mockReset().mockResolvedValue(undefined)
    mocks.inspect.mockReset().mockResolvedValue({ status: "subscribed", subscription })
    mocks.inspectDevice.mockReset().mockResolvedValue({
      permission: "granted",
      worker: "ready",
      subscription: "present",
    })
    mocks.create.mockReset().mockResolvedValue(subscription)
    mocks.requestPermission.mockReset().mockResolvedValue("granted")
    mocks.prepareWorker.mockReset().mockResolvedValue(undefined)
    mocks.repair.mockReset().mockResolvedValue(subscription)
    mocks.remove.mockReset().mockResolvedValue(null)
    mocks.fingerprint
      .mockReset()
      .mockImplementation(async (endpoint: string) =>
        Array.from(
          new Uint8Array(
            await webcrypto.subtle.digest("SHA-256", new TextEncoder().encode(endpoint)),
          ),
          (byte) => byte.toString(16).padStart(2, "0"),
        ).join(""),
      )
  })

  afterEach(() => {
    cleanup()
    vi.useRealTimers()
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
    if (originalCrypto) Object.defineProperty(window, "crypto", originalCrypto)
    else Reflect.deleteProperty(window, "crypto")
  })

  it("automatically confirms a locally subscribed endpoint without replacing it", async () => {
    renderHealth()

    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    expect(mocks.confirm).toHaveBeenCalledWith({
      endpoint: subscription.endpoint,
      publicKey: "public-key",
      authSecret: "auth-secret",
    })
    expect(mocks.subscribe).not.toHaveBeenCalled()
    expect(mocks.create).not.toHaveBeenCalled()
    expect(Object.keys(localStorage).join(" ")).not.toContain(subscription.endpoint)
  })

  it("uses the per-user, per-endpoint 24-hour confirmation cache", async () => {
    const first = renderHealth()
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    expect(mocks.confirm).toHaveBeenCalledOnce()
    first.unmount()

    renderHealth()
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    expect(mocks.confirm).toHaveBeenCalledOnce()
    expect(mocks.inspect).toHaveBeenCalledTimes(2)
  })

  it("rechecks after the local confirmation cache expires", async () => {
    const first = renderHealth()
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    first.unmount()
    const endpointHash = Array.from(
      new Uint8Array(
        await webcrypto.subtle.digest("SHA-256", new TextEncoder().encode(subscription.endpoint)),
      ),
      (byte) => byte.toString(16).padStart(2, "0"),
    ).join("")
    localStorage.setItem(
      `dirtyduty.push-confirmation.v1:user-1:${endpointHash}`,
      String(Date.now() - 25 * 60 * 60 * 1000),
    )

    renderHealth()
    await waitFor(() => expect(mocks.confirm).toHaveBeenCalledTimes(2))
  })

  it("throttles lifecycle checks locally for 15 minutes", async () => {
    renderHealth()
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    expect(mocks.inspect).toHaveBeenCalledOnce()

    await act(async () => {
      document.dispatchEvent(new Event("visibilitychange"))
      window.dispatchEvent(new Event("pageshow"))
    })
    expect(mocks.inspect).toHaveBeenCalledOnce()

    const now = Date.now()
    vi.spyOn(Date, "now").mockReturnValue(now + 15 * 60 * 1000 + 1)
    await act(async () => {
      document.dispatchEvent(new Event("visibilitychange"))
    })
    await waitFor(() => expect(mocks.inspect).toHaveBeenCalledTimes(2))
  })

  it("requires an explicit gesture to create and register a missing subscription", async () => {
    mocks.inspect.mockResolvedValue({ status: "missing", subscription: null })
    renderHealth()

    await waitFor(() =>
      expect(screen.getByTestId("push-reason").textContent).toBe("missing-subscription"),
    )
    expect(mocks.create).not.toHaveBeenCalled()
    expect(mocks.subscribe).not.toHaveBeenCalled()

    fireEvent.click(screen.getByRole("button", { name: "Restore" }))

    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    expect(mocks.create).toHaveBeenCalledWith("vapid")
    expect(mocks.subscribe).toHaveBeenCalledOnce()
    expect(mocks.confirm).toHaveBeenCalledOnce()
  })

  it("renews an expired local subscription and synchronizes the fresh endpoint", async () => {
    const oldSubscription = subscription
    const freshSubscription = {
      ...subscription,
      endpoint: "https://push.example.test/fresh-endpoint",
      toJSON: () => ({ keys: { p256dh: "fresh-public-key", auth: "fresh-auth-secret" } }),
    } satisfies PushSubscription
    mocks.preferences.mockResolvedValue({ pushEnabled: true })
    mocks.inspect.mockResolvedValue({ status: "subscribed", subscription: oldSubscription })
    mocks.repair.mockResolvedValue(freshSubscription)
    renderHealth()

    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    fireEvent.click(screen.getByRole("button", { name: "Repair" }))

    await waitFor(() => expect(mocks.repair).toHaveBeenCalledWith("vapid"))
    await waitFor(() =>
      expect(mocks.subscribe).toHaveBeenCalledWith({
        endpoint: freshSubscription.endpoint,
        publicKey: "fresh-public-key",
        authSecret: "fresh-auth-secret",
      }),
    )
    expect(mocks.unsubscribe).toHaveBeenCalledWith(oldSubscription.endpoint)
    expect(mocks.confirm).toHaveBeenLastCalledWith({
      endpoint: freshSubscription.endpoint,
      publicKey: "fresh-public-key",
      authSecret: "fresh-auth-secret",
    })
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
  })

  it("confirms again when the other devices were signed out", async () => {
    renderHealth()
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    expect(mocks.confirm).toHaveBeenCalledOnce()

    act(() => confirmPushAgain())
    await waitFor(() => expect(mocks.confirm).toHaveBeenCalledTimes(2))
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
  })

  it("confirms again after a check that was still under way", async () => {
    let answer: (health: PushSubscriptionHealth) => void = () => {}
    mocks.confirm.mockImplementationOnce(
      () =>
        new Promise<PushSubscriptionHealth>((resolve) => {
          answer = resolve
        }),
    )
    renderHealth()
    await waitFor(() => expect(mocks.confirm).toHaveBeenCalledOnce())

    act(() => confirmPushAgain())
    await act(async () => answer(confirmed))
    await waitFor(() => expect(mocks.confirm).toHaveBeenCalledTimes(2))
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
  })

  it("confirms again after signing out and in", async () => {
    const view = renderHealth()
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    const signedIn = mocks.auth.value

    mocks.auth.value = { ...signedIn, user: null, isAuthenticated: false }
    view.rerender(
      <PushSubscriptionHealthProvider>
        <Probe />
      </PushSubscriptionHealthProvider>,
    )
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("disabled"))
    mocks.auth.value = signedIn
    view.rerender(
      <PushSubscriptionHealthProvider>
        <Probe />
      </PushSubscriptionHealthProvider>,
    )
    await waitFor(() => expect(mocks.confirm).toHaveBeenCalledTimes(2))
  })

  it("keeps an unknown endpoint unbound until explicit sync", async () => {
    mocks.confirm.mockResolvedValue({
      status: "SYNC_REQUIRED",
      lastClientConfirmedAt: null,
    })
    renderHealth()

    await waitFor(() => expect(screen.getByTestId("push-reason").textContent).toBe("sync-required"))
    expect(mocks.subscribe).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole("button", { name: "Refresh" }))
    await waitFor(() => expect(mocks.inspect).toHaveBeenCalledTimes(2))
    expect(mocks.confirm).toHaveBeenCalledOnce()

    mocks.confirm.mockResolvedValue(confirmed)
    fireEvent.click(screen.getByRole("button", { name: "Restore" }))
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    expect(mocks.subscribe).toHaveBeenCalledOnce()
  })

  it("throttles subscription conflicts and keeps the endpoint unbound", async () => {
    mocks.subscribe.mockRejectedValue(
      new ApiError("This push subscription conflicts with the current account.", 409, "conflict"),
    )
    renderHealth()
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))

    fireEvent.click(screen.getByRole("button", { name: "Restore" }))
    await waitFor(() => expect(screen.getByTestId("push-reason").textContent).toBe("sync-required"))
    expect(screen.getByTestId("push-message").textContent).toContain(
      "registered to another account",
    )
    fireEvent.click(screen.getByRole("button", { name: "Refresh" }))
    await waitFor(() => {
      expect(mocks.inspect.mock.calls.length).toBeGreaterThanOrEqual(2)
      expect(mocks.confirm).toHaveBeenCalledOnce()
      expect(screen.getByTestId("push-reason").textContent).toBe("sync-required")
    })
  })

  it("reports local device state when the saved account preference is disabled", async () => {
    mocks.preferences.mockResolvedValue({ pushEnabled: false })
    renderHealth()

    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("disabled"))
    await waitFor(() => expect(mocks.inspectDevice).toHaveBeenCalledOnce())
    expect(mocks.inspect).not.toHaveBeenCalled()
    expect(mocks.confirm).not.toHaveBeenCalled()
    expect(mocks.create).not.toHaveBeenCalled()
  })

  it("stops lifecycle checks and recovery after push is disabled", async () => {
    renderHealth()
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    fireEvent.click(screen.getByRole("button", { name: "Disable" }))
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("disabled"))

    await act(async () => {
      window.dispatchEvent(new Event("online"))
      window.dispatchEvent(new Event("pageshow"))
    })
    expect(mocks.inspect).toHaveBeenCalledOnce()
    expect(mocks.create).not.toHaveBeenCalled()
    expect(mocks.subscribe).not.toHaveBeenCalled()
  })

  it("continues an explicit setup after a delayed permission grant", async () => {
    let permission: NotificationPermission = "default"
    vi.stubGlobal(
      "Notification",
      class {
        static get permission() {
          return permission
        }
      },
    )
    mocks.requestPermission.mockImplementation(async () => permission)
    mocks.inspect.mockResolvedValue({ status: "missing", subscription: null })
    renderHealth()
    await waitFor(() =>
      expect(screen.getByTestId("push-reason").textContent).toBe("missing-subscription"),
    )

    fireEvent.click(screen.getByRole("button", { name: "Restore" }))
    await waitFor(() =>
      expect(screen.getByTestId("push-reason").textContent).toBe("permission-required"),
    )
    expect(mocks.create).not.toHaveBeenCalled()

    permission = "granted"
    await act(async () => window.dispatchEvent(new Event("pageshow")))

    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    expect(mocks.create).toHaveBeenCalledWith("vapid")
    expect(mocks.subscribe).toHaveBeenCalledOnce()
  })

  it.each([
    ["permission-denied", "permission-denied"],
    ["permission-required", "permission-required"],
    ["unsupported", "unsupported"],
    ["missing-registration", "missing-registration"],
    ["worker-starting", "worker-starting"],
    ["unexpected-registration", "unexpected-registration"],
  ] as const)(
    "surfaces the browser state %s without assuming subscription loss",
    async (input, output) => {
      mocks.inspect.mockResolvedValue({ status: input, subscription: null })
      renderHealth()

      await waitFor(() => {
        expect(screen.getByTestId("push-status").textContent).toBe("attention")
        expect(screen.getByTestId("push-reason").textContent).toBe(output)
      })
      expect(mocks.confirm).not.toHaveBeenCalled()
      expect(mocks.create).not.toHaveBeenCalled()
    },
  )

  it("treats backend confirmation failure as unknown, not as a missing subscription", async () => {
    mocks.confirm.mockRejectedValue(new Error("network unavailable"))
    renderHealth()

    await waitFor(() => {
      expect(screen.getByTestId("push-reason").textContent).toBe("check-failed")
      expect(screen.getByTestId("push-message").textContent).toContain("network unavailable")
    })
    expect(mocks.create).not.toHaveBeenCalled()
  })

  it("waits for email verification before reading preferences, then checks once verified", async () => {
    mocks.auth.value = {
      user: { userId: "user-1", emailVerified: false },
      isAuthenticated: true,
      isLoading: false,
      features: { emailVerification: true },
    }
    const { rerender } = renderHealth()
    await act(async () => undefined)
    expect(mocks.preferences).not.toHaveBeenCalled()
    expect(screen.queryByText(/security token expired/i)).toBeNull()

    // Verified in the same visit (register → verify → name → household, no reload).
    mocks.auth.value = {
      user: { userId: "user-1", emailVerified: true },
      isAuthenticated: true,
      isLoading: false,
      features: { emailVerification: true },
    }
    rerender(
      <PushSubscriptionHealthProvider>
        <Probe />
      </PushSubscriptionHealthProvider>,
    )
    await waitFor(() => expect(mocks.preferences).toHaveBeenCalledOnce())
  })

  it("retries a failed preference lookup before checking subscription health", async () => {
    mocks.preferences
      .mockRejectedValueOnce(new Error("network unavailable"))
      .mockResolvedValueOnce({ pushEnabled: true })
    renderHealth()

    await waitFor(() => expect(screen.getByTestId("push-reason").textContent).toBe("check-failed"))
    expect(mocks.inspect).not.toHaveBeenCalled()
    fireEvent.click(screen.getByRole("button", { name: "Refresh" }))

    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    expect(mocks.preferences).toHaveBeenCalledTimes(2)
    expect(mocks.inspect).toHaveBeenCalledOnce()
  })

  it("deduplicates simultaneous lifecycle checks while confirmation is in flight", async () => {
    let resolveConfirmation: (value: PushSubscriptionHealth) => void = () => undefined
    mocks.confirm.mockImplementation(
      () =>
        new Promise<PushSubscriptionHealth>((resolve) => {
          resolveConfirmation = resolve
        }),
    )
    renderHealth()

    await waitFor(() => expect(mocks.confirm).toHaveBeenCalledOnce())
    await act(async () => {
      document.dispatchEvent(new Event("visibilitychange"))
      window.dispatchEvent(new Event("pageshow"))
      window.dispatchEvent(new Event("online"))
    })
    expect(mocks.inspect).toHaveBeenCalledOnce()
    expect(mocks.confirm).toHaveBeenCalledOnce()

    await act(async () => resolveConfirmation(confirmed))
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
  })

  it("does not let a prior account's in-flight confirmation update the new account", async () => {
    let resolveOldConfirmation: (value: PushSubscriptionHealth) => void = () => undefined
    mocks.confirm.mockImplementationOnce(
      () =>
        new Promise<PushSubscriptionHealth>((resolve) => {
          resolveOldConfirmation = resolve
        }),
    )
    const { rerender } = renderHealth()
    await waitFor(() => expect(mocks.confirm).toHaveBeenCalledOnce())

    mocks.auth.value = {
      user: { userId: "user-2", emailVerified: true },
      isAuthenticated: true,
      isLoading: false,
      features: { emailVerification: true },
    }
    rerender(
      <PushSubscriptionHealthProvider>
        <Probe />
      </PushSubscriptionHealthProvider>,
    )
    await waitFor(() => expect(screen.getByTestId("push-status").textContent).toBe("healthy"))
    await act(async () =>
      resolveOldConfirmation({
        status: "SYNC_REQUIRED",
        lastClientConfirmedAt: null,
      }),
    )
    expect(screen.getByTestId("push-status").textContent).toBe("healthy")
    const keys = Array.from({ length: localStorage.length }, (_, index) => localStorage.key(index))
    expect(keys.some((key) => key?.startsWith("dirtyduty.push-confirmation.v1:user-1:"))).toBe(
      false,
    )
  })

  it("does not apply a prior account's deferred device inspection to the new account", async () => {
    let resolveOldInspection: (value: {
      permission: "granted"
      worker: "ready"
      subscription: "present"
    }) => void = () => undefined
    mocks.preferences.mockResolvedValue({ pushEnabled: false })
    mocks.inspectDevice
      .mockImplementationOnce(
        () =>
          new Promise((resolve) => {
            resolveOldInspection = resolve
          }),
      )
      .mockResolvedValueOnce({
        permission: "granted",
        worker: "ready",
        subscription: "missing",
      })
    const { rerender } = renderHealth()
    await waitFor(() => expect(mocks.inspectDevice).toHaveBeenCalledOnce())

    mocks.auth.value = {
      user: { userId: "user-2", emailVerified: true },
      isAuthenticated: true,
      isLoading: false,
      features: { emailVerification: true },
    }
    rerender(
      <PushSubscriptionHealthProvider>
        <Probe />
      </PushSubscriptionHealthProvider>,
    )
    await waitFor(() => expect(mocks.inspectDevice).toHaveBeenCalledTimes(2))
    await waitFor(() =>
      expect(screen.getByTestId("device-subscription").textContent).toBe("missing"),
    )

    await act(async () =>
      resolveOldInspection({
        permission: "granted",
        worker: "ready",
        subscription: "present",
      }),
    )
    expect(screen.getByTestId("device-subscription").textContent).toBe("missing")
  })

  it("ignores worker preparation that completes after an account change", async () => {
    let resolveOldWorker: () => void = () => undefined
    mocks.preferences
      .mockResolvedValueOnce({ pushEnabled: true })
      .mockResolvedValueOnce({ pushEnabled: false })
    mocks.prepareWorker.mockImplementationOnce(
      () =>
        new Promise<void>((resolve) => {
          resolveOldWorker = resolve
        }),
    )
    mocks.inspectDevice.mockResolvedValue({
      permission: "granted",
      worker: "missing",
      subscription: "missing",
    })
    const { rerender } = renderHealth()
    await waitFor(() => expect(mocks.prepareWorker).toHaveBeenCalledOnce())

    mocks.auth.value = {
      user: { userId: "user-2", emailVerified: true },
      isAuthenticated: true,
      isLoading: false,
      features: { emailVerification: true },
    }
    rerender(
      <PushSubscriptionHealthProvider>
        <Probe />
      </PushSubscriptionHealthProvider>,
    )
    await waitFor(() => expect(screen.getByTestId("device-worker").textContent).toBe("missing"))

    await act(async () => resolveOldWorker())
    expect(screen.getByTestId("device-worker").textContent).toBe("missing")
  })
})
