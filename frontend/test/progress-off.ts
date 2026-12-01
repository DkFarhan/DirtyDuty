import { vi } from "vitest"

/**
 * Progress is off in tests unless a test turns it on: /progress/me answers 404, as for a household
 * whose progress_enabled flag is false. Without this, the Progress provider's request would take a
 * response that app-shell tests queue for other calls (they mock fetch in order).
 */
vi.mock("@/lib/progress/api", async (importOriginal) => {
  const actual = await importOriginal<typeof import("@/lib/progress/api")>()
  const { ApiError } = await import("@/lib/auth/api")
  return {
    ...actual,
    progressApi: {
      me: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      household: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      moments: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      ackMoments: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      trophyCase: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      titles: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      chooseTitle: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      housemate: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      quests: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      walls: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      hallOfFame: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      welcome: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      welcomeSeen: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      recap: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      recapSeen: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
      dismissRisk: vi.fn(() => Promise.reject(new ApiError("Not Found", 404, "validation"))),
    },
  }
})
