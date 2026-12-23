// @vitest-environment jsdom

import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { linkUser, resetAnalyticsForTests, trackAuthStart, trackVisit } from "./index"

type Sent = { name: string; anonId: string; device?: string; standalone?: boolean }

function sentBodies(fetchMock: ReturnType<typeof vi.fn>): Sent[] {
  return fetchMock.mock.calls.map((call) => JSON.parse(String((call[1] as RequestInit).body)))
}

function setPrivacy({ gpc, dnt }: { gpc?: boolean; dnt?: string }) {
  Object.defineProperty(navigator, "globalPrivacyControl", { configurable: true, value: gpc })
  Object.defineProperty(navigator, "doNotTrack", { configurable: true, value: dnt ?? null })
}

describe("usage analytics", () => {
  let fetchMock: ReturnType<typeof vi.fn>

  beforeEach(() => {
    localStorage.clear()
    resetAnalyticsForTests()
    setPrivacy({})
    fetchMock = vi.fn().mockResolvedValue(new Response(null, { status: 204 }))
    vi.stubGlobal("fetch", fetchMock)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it("sends a visit at most once per day, with a stored random id, as a keepalive beacon", () => {
    trackVisit(new Date("2030-04-01T08:00:00Z"))
    trackVisit(new Date("2030-04-01T20:00:00Z"))
    expect(fetchMock).toHaveBeenCalledOnce()
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit]
    expect(url).toMatch(/\/api\/events$/)
    expect(init).toMatchObject({ method: "POST", keepalive: true, credentials: "include" })
    const [visit] = sentBodies(fetchMock)
    expect(visit.name).toBe("visit")
    expect(visit.anonId).toMatch(/^[0-9a-f-]{36}$/)
    expect(visit.anonId).toBe(localStorage.getItem("dd.analytics.anonId"))
    expect(["mobile", "desktop"]).toContain(visit.device)

    trackVisit(new Date("2030-04-02T08:00:00Z"))
    expect(sentBodies(fetchMock).map((body) => body.anonId)).toEqual([visit.anonId, visit.anonId])
  })

  it("sends nothing anonymous when Global Privacy Control or Do Not Track is on", () => {
    setPrivacy({ gpc: true })
    trackVisit()
    trackAuthStart()
    linkUser()
    setPrivacy({ dnt: "1" })
    trackVisit()
    trackAuthStart()
    expect(fetchMock).not.toHaveBeenCalled()
    expect(localStorage.getItem("dd.analytics.anonId")).toBeNull()
  })

  it("links once per app load, a few loads at most, and only if this browser sent a beacon", () => {
    linkUser()
    expect(fetchMock).not.toHaveBeenCalled()

    trackAuthStart()
    trackAuthStart()
    linkUser()
    linkUser()
    expect(sentBodies(fetchMock).map((body) => body.name)).toEqual(["auth_start", "link_user"])

    // A 204 doesn't prove the link was kept (e.g. rate-limited), so later loads try again.
    for (let load = 0; load < 4; load++) {
      resetAnalyticsForTests()
      linkUser()
    }
    expect(sentBodies(fetchMock).filter((body) => body.name === "link_user")).toHaveLength(3)
  })

  it("never throws, whatever the network or storage does", () => {
    fetchMock.mockImplementation(() => {
      throw new TypeError("network down")
    })
    expect(() => trackVisit()).not.toThrow()
    fetchMock.mockRejectedValue(new TypeError("offline"))
    expect(() => trackAuthStart()).not.toThrow()
    vi.spyOn(Storage.prototype, "getItem").mockImplementation(() => {
      throw new Error("storage blocked")
    })
    expect(() => trackVisit(new Date("2031-01-01T00:00:00Z"))).not.toThrow()
    expect(() => linkUser()).not.toThrow()
  })
})
