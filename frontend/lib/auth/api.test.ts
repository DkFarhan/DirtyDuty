import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import {
  ApiError,
  ageRefusal,
  api,
  clearCsrfToken,
  getCsrfToken,
  isBirthMonthError,
  registerFieldErrors,
  setReviewDueHandler,
  setSessionEndedHandler,
} from "./api"

describe("auth API client", () => {
  const fetchMock = vi.fn()

  beforeEach(() => {
    fetchMock.mockReset()
    vi.stubGlobal("fetch", fetchMock)
    clearCsrfToken()
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it("reports a 401 as the session ending, except where it means a wrong password", async () => {
    const sessionEnded = vi.fn()
    setSessionEndedHandler(sessionEnded)
    try {
      fetchMock.mockResolvedValueOnce(new Response(null, { status: 401 }))
      await expect(api.get("/api/households")).rejects.toMatchObject({ status: 401 })
      expect(sessionEnded).toHaveBeenCalledTimes(1)

      fetchMock
        .mockResolvedValueOnce(
          new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
            status: 200,
            headers: { "content-type": "application/json" },
          }),
        )
        .mockResolvedValueOnce(new Response(null, { status: 401 }))
      await expect(api.post("/api/auth/login", {})).rejects.toMatchObject({ status: 401 })
      expect(sessionEnded).toHaveBeenCalledTimes(1)
    } finally {
      setSessionEndedHandler(null)
    }
  })

  it("sends a key with each new thing, and the same one again only until an answer comes", async () => {
    const answer = (status: number, body: unknown) =>
      new Response(JSON.stringify(body), {
        status,
        headers: { "content-type": "application/json" },
      })
    const keys: string[] = []
    let status: number | "lost" = 201
    fetchMock.mockImplementation(async (_url: string, init?: RequestInit) => {
      if (init?.method !== "POST") return answer(200, { token: "t", headerName: "X-CSRF-TOKEN" })
      const key = new Headers(init.headers).get("Idempotency-Key")
      if (key) keys.push(key)
      if (status === "lost") throw new TypeError("Failed to fetch")
      return answer(status, { id: "saved" })
    })
    const send = async (how: typeof status, body: unknown, path = "/api/households/h/chores") => {
      status = how
      await api.post(path, body).catch(() => {})
      return keys.at(-1)
    }
    const bins = { title: "Bins" }

    // No answer, or the server failed: the same key, for as long as it takes.
    const first = await send("lost", bins)
    expect(first).toMatch(/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/)
    expect(await send(500, bins)).toBe(first)
    // Changed content, another kind and another household are something else, and change nothing.
    expect(await send(201, { title: "Bins out" })).not.toBe(first)
    expect(await send(201, bins, "/api/households/h/board/posts")).not.toBe(first)
    expect(await send(201, bins, "/api/households/other/chores")).not.toBe(first)
    expect(await send(201, bins)).toBe(first)
    // Answered: the same words are a new thing.
    const second = await send("lost", bins)
    expect(second).not.toBe(first)
    // A refusal ends the key as well.
    expect(await send(400, bins)).toBe(second)
    const third = await send("lost", bins)
    expect(third).not.toBe(second)
    // Someone else signs in: what they send is their own.
    await send(200, undefined, "/api/auth/logout")
    expect(await send(201, bins)).not.toBe(third)

    for (const path of ["/api/households", "/api/households/h/chores/batch"]) {
      const before = keys.length
      const key = await send("lost", bins, path)
      expect(await send(201, bins, path)).toBe(key)
      expect(keys.length).toBe(before + 2)
    }
    // Nothing else carries one.
    const before = keys.length
    await send(200, {}, "/api/households/h/assignments/a/complete")
    expect(keys.length).toBe(before)
  })

  it("sends the key of a first try that is still on its way", async () => {
    const keys: (string | null)[] = []
    const json = (body: unknown) =>
      new Response(JSON.stringify(body), { headers: { "content-type": "application/json" } })
    let arrive = () => {}
    fetchMock.mockImplementation(async (_url: string, init?: RequestInit) => {
      if (init?.method !== "POST") return json({ token: "t", headerName: "X-CSRF-TOKEN" })
      keys.push(new Headers(init.headers).get("Idempotency-Key"))
      if (keys.length === 1) await new Promise<void>((resolve) => (arrive = resolve))
      return json({ id: "saved" })
    })
    const post = () => api.post("/api/households/h/board/posts", { title: "Tap drips" })
    const slow = post()
    await vi.waitFor(() => expect(keys).toHaveLength(1))
    await post()
    arrive()
    await slow
    expect(keys[1]).toBe(keys[0])
  })

  it("takes the same words for something new an hour after the last try", async () => {
    vi.useFakeTimers({ toFake: ["Date"] })
    try {
      const keys: (string | null)[] = []
      fetchMock.mockImplementation(async (_url: string, init?: RequestInit) => {
        if (init?.method !== "POST")
          return new Response(JSON.stringify({ token: "t", headerName: "X-CSRF-TOKEN" }), {
            headers: { "content-type": "application/json" },
          })
        keys.push(new Headers(init.headers).get("Idempotency-Key"))
        throw new TypeError("Failed to fetch")
      })
      const post = () =>
        api.post("/api/households/h/chores", { title: "Windows" }).catch(() => undefined)
      await post()
      vi.advanceTimersByTime(59 * 60_000)
      await post()
      vi.advanceTimersByTime(61 * 60_000)
      await post()
      expect(keys[1]).toBe(keys[0])
      expect(keys[2]).not.toBe(keys[0])
    } finally {
      vi.useRealTimers()
    }
  })

  it("a late refusal of one doesn't end the key of the same words sent after an answer", async () => {
    const keys: (string | null)[] = []
    const json = (status: number, body: unknown) =>
      new Response(JSON.stringify(body), {
        status,
        headers: { "content-type": "application/json" },
      })
    let refuse = () => {}
    fetchMock.mockImplementation(async (_url: string, init?: RequestInit) => {
      if (init?.method !== "POST") return json(200, { token: "t", headerName: "X-CSRF-TOKEN" })
      const turn = keys.push(new Headers(init.headers).get("Idempotency-Key"))
      if (turn === 1) {
        await new Promise<void>((resolve) => (refuse = resolve))
        return json(409, {})
      }
      if (turn === 3) throw new TypeError("Failed to fetch")
      return json(201, { id: "saved" })
    })
    const post = () =>
      api.post("/api/households/h/chores", { title: "Curtains" }).catch(() => undefined)
    const slow = post()
    await vi.waitFor(() => expect(keys).toHaveLength(1))
    await post()
    await post()
    refuse()
    await slow
    await post()
    expect(keys[2]).not.toBe(keys[0])
    expect(keys[3]).toBe(keys[2])
  })

  it("says that something sent once more was saved and removed since", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "t", headerName: "X-CSRF-TOKEN" }), {
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(new Response(null, { status: 410 }))
    await expect(api.post("/api/households/h/chores", {})).rejects.toMatchObject({
      message: "This was saved, and has been removed since.",
    })
  })

  it("reports a call refused until the policies are reviewed, but no other 403", async () => {
    const reviewDue = vi.fn()
    setReviewDueHandler(reviewDue)
    const refused = (body: unknown) =>
      new Response(JSON.stringify(body), {
        status: 403,
        headers: { "content-type": "application/json" },
      })
    try {
      fetchMock.mockResolvedValueOnce(refused({ error: "Forbidden" }))
      await expect(api.get("/api/households")).rejects.toMatchObject({ status: 403 })
      expect(reviewDue).not.toHaveBeenCalled()

      fetchMock.mockResolvedValueOnce(refused({ code: "LEGAL_ACCEPTANCE_REQUIRED" }))
      await expect(api.get("/api/households")).rejects.toMatchObject({ status: 403 })
      expect(reviewDue).toHaveBeenCalledTimes(1)
    } finally {
      setReviewDueHandler(null)
    }
  })

  it("ignores a late 401 from before a new sign-in, but not a current one", async () => {
    const sessionEnded = vi.fn()
    setSessionEndedHandler(sessionEnded)
    const json = (body: unknown) =>
      new Response(JSON.stringify(body), {
        status: 200,
        headers: { "content-type": "application/json" },
      })
    try {
      // Sent under the old session; its answer is held back until after the new sign-in.
      let answerLate: (response: Response) => void = () => undefined
      fetchMock.mockImplementationOnce(
        () => new Promise<Response>((resolve) => (answerLate = resolve)),
      )
      const late = api.get("/api/households")

      fetchMock
        .mockResolvedValueOnce(json({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }))
        .mockResolvedValueOnce(new Response(null, { status: 204 }))
      await api.post("/api/auth/login", {})

      answerLate(new Response(null, { status: 401 }))
      await expect(late).rejects.toMatchObject({ status: 401 })
      expect(sessionEnded).not.toHaveBeenCalled()

      fetchMock.mockResolvedValueOnce(new Response(null, { status: 401 }))
      await expect(api.get("/api/households")).rejects.toMatchObject({ status: 401 })
      expect(sessionEnded).toHaveBeenCalledTimes(1)
    } finally {
      setSessionEndedHandler(null)
    }
  })

  it("fetches CSRF with credentials and keeps the token in memory", async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
        status: 200,
        headers: { "content-type": "application/json" },
      }),
    )

    await expect(getCsrfToken()).resolves.toEqual({
      token: "csrf-token",
      headerName: "X-CSRF-TOKEN",
    })
    expect(fetchMock).toHaveBeenCalledWith("http://localhost:8080/api/auth/csrf", {
      credentials: "include",
    })
    expect(globalThis.localStorage).toBeUndefined()
    expect(globalThis.sessionStorage).toBeUndefined()
  })

  it("includes credentials and the CSRF header on POST, PUT, PATCH, and DELETE", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValue(
        new Response(JSON.stringify({ ok: true }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )

    await api.post("/api/auth/login", { email: "user@example.com", password: "not-logged" })
    await api.put("/api/test", { value: 1 })
    await api.patch("/api/test", { value: 2 })
    await api.delete("/api/test")

    expect(fetchMock).toHaveBeenNthCalledWith(
      2,
      "http://localhost:8080/api/auth/login",
      expect.objectContaining({
        method: "POST",
        credentials: "include",
        body: JSON.stringify({ email: "user@example.com", password: "not-logged" }),
      }),
    )
    expect(fetchMock).toHaveBeenCalledTimes(5)
    for (const [, options] of fetchMock.mock.calls.slice(1)) {
      expect(options.credentials).toBe("include")
      expect(options.headers.get("X-CSRF-TOKEN")).toBe("csrf-token")
    }
  })

  it("stops waiting for a server that never answers", async () => {
    vi.useFakeTimers()
    try {
      fetchMock.mockReturnValueOnce(new Promise(() => undefined))
      const answer = expect(api.get("/api/households")).rejects.toMatchObject({ kind: "network" })
      await vi.advanceTimersByTimeAsync(30_000)
      await answer
    } finally {
      vi.useRealTimers()
    }
  })

  it("does not attach CSRF to GET requests", async () => {
    fetchMock.mockResolvedValueOnce(new Response(JSON.stringify({ ok: true }), { status: 200 }))

    await api.get("/api/auth/me")
    expect(fetchMock).toHaveBeenCalledWith("http://localhost:8080/api/auth/me", {
      method: "GET",
      credentials: "include",
      headers: expect.any(Headers),
      body: undefined,
    })
    expect(fetchMock.mock.calls[0][1].headers.has("X-CSRF-TOKEN")).toBe(false)
  })

  it("treats an answer cancelled halfway as a failure, not as an empty one", async () => {
    const requests = new AbortController()
    fetchMock.mockResolvedValueOnce({
      ok: true,
      headers: new Headers({ "content-type": "application/json" }),
      json: async () => {
        requests.abort()
        throw new DOMException("Aborted", "AbortError")
      },
    })
    await expect(api.get("/api/households", { signal: requests.signal })).rejects.toMatchObject({
      kind: "network",
    })
  })

  it("handles a successful 204 mutation response", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(new Response(null, { status: 204 }))

    await expect(api.post<void>("/api/auth/logout")).resolves.toBeNull()
    expect(fetchMock).toHaveBeenCalledTimes(2)
  })

  it("does not imply logout succeeded when the server rejects it", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(new Response(null, { status: 401 }))

    const error = await api.post("/api/auth/logout").catch((requestError) => requestError)
    expect(error).toBeInstanceOf(ApiError)
    if (!(error instanceof ApiError)) throw error
    expect(error.message).toBe("Unable to confirm sign out. Your session may still be active.")
  })

  it("normalizes non-JSON server errors and network failures", async () => {
    fetchMock.mockResolvedValueOnce(new Response("database exploded", { status: 500 }))
    await expect(api.get("/api/auth/me")).rejects.toMatchObject({
      kind: "server",
      message: "Something went wrong. Please try again.",
    })

    fetchMock.mockRejectedValueOnce(new TypeError("offline"))
    await expect(api.get("/api/auth/me")).rejects.toMatchObject({
      kind: "network",
      message: "Unable to connect to DirtyDuty. Please try again.",
    })
  })

  it("invalidates a cached CSRF token on 403 without replaying the unsafe request", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "old-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(new Response(null, { status: 403 }))

    await expect(api.post("/api/auth/logout")).rejects.toMatchObject({ kind: "forbidden" })
    expect(fetchMock).toHaveBeenCalledTimes(2)

    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "new-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(new Response(null, { status: 204 }))

    await api.post("/api/auth/logout")
    expect(fetchMock).toHaveBeenCalledTimes(4)
    expect(fetchMock.mock.calls[3][1].headers.get("X-CSRF-TOKEN")).toBe("new-token")
  })

  it("fetches a new CSRF token and retries once when the server says the token is out of date", async () => {
    const json = (status: number, body: unknown) =>
      new Response(JSON.stringify(body), {
        status,
        headers: { "content-type": "application/json" },
      })
    const outdated = () => json(403, { status: 403, code: "CSRF_TOKEN_INVALID" })
    fetchMock
      .mockResolvedValueOnce(json(200, { token: "old-token", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(outdated())
      .mockResolvedValueOnce(json(200, { token: "new-token", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(new Response(null, { status: 204 }))

    await api.post("/api/auth/login", { email: "user@example.com" })
    expect(fetchMock).toHaveBeenCalledTimes(4)
    expect(fetchMock.mock.calls[3][0]).toContain("/api/auth/login")
    expect(fetchMock.mock.calls[3][1].headers.get("X-CSRF-TOKEN")).toBe("new-token")
    expect(fetchMock.mock.calls[3][1].body).toBe(fetchMock.mock.calls[1][1].body)

    // Only once: a second refusal is reported.
    fetchMock
      .mockResolvedValueOnce(outdated())
      .mockResolvedValueOnce(json(200, { token: "newer-token", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(outdated())
    await expect(api.post("/api/auth/login", {})).rejects.toMatchObject({ kind: "forbidden" })
    expect(fetchMock).toHaveBeenCalledTimes(7)

    // A signed-in write is never sent again by itself: the account may have changed.
    fetchMock
      .mockResolvedValueOnce(json(200, { token: "token", headerName: "X-CSRF-TOKEN" }))
      .mockResolvedValueOnce(outdated())
    await expect(api.post("/api/auth/sign-out-others")).rejects.toMatchObject({ status: 403 })
    expect(fetchMock).toHaveBeenCalledTimes(9)
  })

  it("normalizes duplicate and validation responses without exposing backend internals", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ message: "A user with this email already exists." }), {
          status: 409,
          headers: { "content-type": "application/json" },
        }),
      )

    const error = await api
      .post("/api/auth/register", { email: "user@example.com" })
      .catch((requestError) => requestError)

    expect(error).toBeInstanceOf(ApiError)
    if (!(error instanceof ApiError)) throw error
    expect(error.status).toBe(409)
    expect(error.kind).toBe("conflict")
    expect(error.message).toBe(
      "Unable to complete registration with this email. If you've registered before, try signing in or recovering your account.",
    )
    expect(error.message).not.toContain("SQL")

    fetchMock.mockResolvedValueOnce(
      new Response(
        JSON.stringify({ message: "<img src=x onerror=alert(1)> internal stack trace" }),
        {
          status: 400,
          headers: { "content-type": "application/json" },
        },
      ),
    )

    const validationError = await api
      .post("/api/auth/register", {})
      .catch((requestError) => requestError)
    expect(validationError).toBeInstanceOf(ApiError)
    if (!(validationError instanceof ApiError)) throw validationError
    expect(validationError.message).toBe("Please check your information and try again.")
    expect(validationError.message).not.toContain("internal stack trace")
    expect(validationError.message).not.toContain("<img")
  })

  it("shows the safe recurring-history explanation only for chore updates", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            message:
              "A recurring chore with existing assignment history cannot be converted to one-time. Create a separate one-time chore to preserve its history.",
          }),
          { status: 400, headers: { "content-type": "application/json" } },
        ),
      )

    await expect(
      api.put("/api/households/home-1/chores/chore-1", {
        schedule: { recurrenceRule: "FREQ=ONCE" },
      }),
    ).rejects.toMatchObject({
      status: 400,
      message:
        "This chore has recurring assignment history and can't be changed to a one-time chore. Keep its recurring schedule or create a new one-time chore.",
    })
  })

  it("shows the known occurrence action messages and hides anything else", async () => {
    const failure = (message: string) =>
      new Response(JSON.stringify({ message }), {
        status: 400,
        headers: { "content-type": "application/json" },
      })
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(failure("This chore is already scheduled on that day."))
      .mockResolvedValueOnce(failure("Choose between 1 and 3 people for this chore."))
      .mockResolvedValueOnce(failure("Internal validation detail"))

    await expect(
      api.post("/api/households/h/assignments/a/move", { date: "2026-11-20" }),
    ).rejects.toMatchObject({ message: "This chore is already scheduled on that day." })
    await expect(
      api.put("/api/households/h/assignments/a/assignees", { userIds: [] }),
    ).rejects.toMatchObject({ message: "Choose between 1 and 3 people for this chore." })
    await expect(api.post("/api/households/h/assignments/a/skip")).rejects.toMatchObject({
      message: "Please check your information and try again.",
    })
  })

  it("shows why a cancelled turn can't be completed and hides other completion details", async () => {
    const failure = (message: string) =>
      new Response(JSON.stringify({ message }), {
        status: 400,
        headers: { "content-type": "application/json" },
      })
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(failure("This chore was cancelled, so it can't be done."))
      .mockResolvedValueOnce(failure("Internal validation detail"))

    await expect(api.post("/api/households/h/assignments/a/complete")).rejects.toMatchObject({
      message: "This chore was cancelled, so it can't be done.",
    })
    await expect(api.post("/api/households/h/assignments/a/complete")).rejects.toMatchObject({
      message: "Please check your information and try again.",
    })
  })

  it("shows the known chore-category messages and hides anything else", async () => {
    const csrf = () =>
      new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
        status: 200,
        headers: { "content-type": "application/json" },
      })
    const failure = (status: number, message: string) =>
      new Response(JSON.stringify({ message }), {
        status,
        headers: { "content-type": "application/json" },
      })
    fetchMock
      .mockResolvedValueOnce(csrf())
      .mockResolvedValueOnce(failure(409, "A category with this name already exists."))
      .mockResolvedValueOnce(failure(400, "A household can have at most 40 categories."))
      .mockResolvedValueOnce(
        failure(400, "The new order must list every category in this household exactly once."),
      )
      .mockResolvedValueOnce(failure(404, "Category was not found in this household."))
      .mockResolvedValueOnce(failure(400, "Internal validation detail"))

    await expect(
      api.post("/api/households/home-1/chore-categories", { name: "Kitchen" }),
    ).rejects.toMatchObject({ status: 409, message: "A category with this name already exists." })
    await expect(
      api.post("/api/households/home-1/chore-categories", { name: "One more" }),
    ).rejects.toMatchObject({ message: "A household can have at most 40 categories." })
    await expect(
      api.put("/api/households/home-1/chore-categories/order", { categoryIds: [] }),
    ).rejects.toMatchObject({
      message: "The new order must list every category in this household exactly once.",
    })
    await expect(api.delete("/api/households/home-1/chore-categories/cat-1")).rejects.toMatchObject(
      { status: 404, message: "Category was not found in this household." },
    )
    await expect(
      api.put("/api/households/home-1/chore-categories/cat-1", { name: "x" }),
    ).rejects.toMatchObject({ message: "Please check your information and try again." })
  })

  it("shows the chore form's schedule messages and a plain one for a member who left", async () => {
    const failure = (message: string) =>
      new Response(JSON.stringify({ message }), {
        status: 400,
        headers: { "content-type": "application/json" },
      })
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(
        failure("This schedule never produces a date. Check its start date and active months."),
      )
      .mockResolvedValueOnce(
        failure("Every selected participant must be an ACTIVE member of this household."),
      )
      .mockResolvedValueOnce(
        failure("Rotation and random pools must contain at least People Needed members."),
      )

    await expect(api.post("/api/households/home-1/chores", { title: "x" })).rejects.toMatchObject({
      message: "This schedule never produces a date. Check its start date and active months.",
    })
    await expect(
      api.put("/api/households/home-1/chores/chore-1", { title: "x" }),
    ).rejects.toMatchObject({
      message: "Someone you picked is no longer in the household. Check Who and try again.",
    })
    await expect(api.post("/api/households/home-1/chores", { title: "x" })).rejects.toMatchObject({
      message:
        "Not enough people are picked for how many do it each time. Check Who and try again.",
    })
  })

  it("shows the reminder-level messages on chores and household settings only", async () => {
    const failure = (message: string, status = 400) =>
      new Response(JSON.stringify({ message }), {
        status,
        headers: { "content-type": "application/json" },
      })
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(failure("Choose a reminder level."))
      .mockResolvedValueOnce(
        failure("Only the household owner or an admin can change reminders for new chores.", 403),
      )
      .mockResolvedValueOnce(failure("Choose a reminder level."))

    await expect(api.post("/api/households/home-1/chores", { title: "x" })).rejects.toMatchObject({
      message: "Choose a reminder level.",
    })
    await expect(
      api.put("/api/households/home-1/settings/reminders", { defaultReminderMode: "OFF" }),
    ).rejects.toMatchObject({
      message: "Only the household owner or an admin can change reminders for new chores.",
    })
    await expect(
      api.put("/api/households/home-1/settings", { name: "x" }),
    ).rejects.not.toMatchObject({ message: "Choose a reminder level." })
  })

  it("does not expose other chore-update validation messages", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ message: "Internal validation detail" }), {
          status: 400,
          headers: { "content-type": "application/json" },
        }),
      )

    await expect(
      api.put("/api/households/home-1/chores/chore-1", { title: "Changed title" }),
    ).rejects.toMatchObject({
      status: 400,
      message: "Please check your information and try again.",
    })
  })

  it("preserves only safe email-verification errors needed for recovery", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            message: "The verification code is invalid or expired.",
          }),
          { status: 400, headers: { "content-type": "application/json" } },
        ),
      )

    const error = await api
      .post("/api/auth/email-verification/verify", { code: "000000" })
      .catch((requestError) => requestError)

    expect(error).toBeInstanceOf(ApiError)
    if (!(error instanceof ApiError)) throw error
    expect(error.message).toBe("The verification code is invalid or expired.")
  })

  it("preserves the same-password recovery error for the recovery form", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            message: "Your new password must be different from your current password.",
          }),
          { status: 400, headers: { "content-type": "application/json" } },
        ),
      )

    const error = await api
      .post("/api/auth/email-verification/recovery/complete", {
        email: "person@example.com",
        code: "123456",
        newPassword: "OriginalPassword123!",
      })
      .catch((requestError) => requestError)

    expect(error).toBeInstanceOf(ApiError)
    if (!(error instanceof ApiError)) throw error
    expect(error.message).toBe("Your new password must be different from your current password.")
  })

  it("preserves the structured owned-household conflict payload for the account deletion blocker", async () => {
    fetchMock
      .mockResolvedValueOnce(
        new Response(JSON.stringify({ token: "csrf-token", headerName: "X-CSRF-TOKEN" }), {
          status: 200,
          headers: { "content-type": "application/json" },
        }),
      )
      .mockResolvedValueOnce(
        new Response(
          JSON.stringify({
            status: 409,
            error: "Conflict",
            message: "You still own households.",
            ownedHouseholds: [{ id: "household-1", name: "Maple House" }],
          }),
          {
            status: 409,
            headers: { "content-type": "application/json" },
          },
        ),
      )

    const error = await api
      .post("/api/auth/delete-account", {
        password: "password",
        email: "user@example.com",
      })
      .catch((requestError) => requestError)

    expect(error).toBeInstanceOf(ApiError)
    if (!(error instanceof ApiError)) throw error
    expect(error.kind).toBe("conflict")
    expect(error.message).toBe("You still own households.")
    expect(error.details).toMatchObject({
      ownedHouseholds: [{ id: "household-1", name: "Maple House" }],
    })
  })

  it("names the verification gate instead of an expired security token", async () => {
    fetchMock.mockResolvedValueOnce(
      new Response(
        JSON.stringify({
          status: 403,
          error: "Forbidden",
          code: "EMAIL_VERIFICATION_REQUIRED",
          emailVerificationRequired: true,
        }),
        { status: 403, headers: { "content-type": "application/json" } },
      ),
    )

    const failure: unknown = await api.get("/api/notifications/preferences").catch((error) => error)
    expect(failure).toBeInstanceOf(ApiError)
    const message = (failure as ApiError).message
    expect(message).toBe("Verify your email to continue.")
    expect(message).not.toMatch(/security token/)
  })
})

describe("age check errors", () => {
  const refused = (error: string, status = 403) => new ApiError("x", status, "forbidden", { error })

  it("tells a deleted account from a locked one, and leaves other errors alone", () => {
    expect(ageRefusal(refused("AGE_REQUIREMENT"))).toBe("not-allowed")
    expect(ageRefusal(refused("AGE_REFUSED"))).toBe("locked")
    expect(ageRefusal(refused("Forbidden"))).toBeNull()
    expect(ageRefusal(new Error("x"))).toBeNull()
    expect(isBirthMonthError(refused("BIRTH_MONTH_INVALID", 400))).toBe(true)
    expect(isBirthMonthError(refused("Bad Request", 400))).toBe(false)
  })
})

describe("registerFieldErrors", () => {
  const serverError = (message: string) =>
    new ApiError("Please check your information and try again.", 400, "validation", { message })

  it("puts each known server message on its register field", () => {
    expect(
      registerFieldErrors(
        serverError(
          "{displayName=Display name must be between 2 and 100 characters, email=Email must be valid, password=Password must be between 12 and 128 characters}",
        ),
      ),
    ).toEqual({
      name: "Display name must be between 2 and 100 characters.",
      email: "Email must be valid.",
      password: "Password must be between 12 and 128 characters.",
    })
  })

  it("ignores unknown fields and messages, and anything that isn't a 400", () => {
    expect(registerFieldErrors(serverError("{termsAccepted=must be true}"))).toEqual({})
    expect(registerFieldErrors(serverError("{email=org.example.Internal}"))).toEqual({})
    expect(registerFieldErrors(serverError("Validation failed."))).toEqual({})
    expect(registerFieldErrors(new ApiError("x", 409, "conflict", { message: "{}" }))).toEqual({})
    expect(registerFieldErrors(new Error("nope"))).toEqual({})
  })
})
