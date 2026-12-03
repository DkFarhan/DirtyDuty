import { describe, expect, it } from "vitest"
import { questsPreview } from "@/components/progress/quests/quests-preview-fixtures"
import { currentQuests } from "./quests"

describe("currentQuests", () => {
  const data = questsPreview("mid") // week of 2026-11-23

  it("shows quests of this household and the Progress week /me shows", () => {
    expect(currentQuests({ householdId: "h1", data }, "h1", "2026-11-23")).toBe(data)
  })

  it("hides a response from an earlier week until a matching one arrives", () => {
    expect(currentQuests({ householdId: "h1", data }, "h1", "2026-11-30")).toBeNull()
  })

  it("hides another household's quests, and everything before /me loads", () => {
    expect(currentQuests({ householdId: "h2", data }, "h1", "2026-11-23")).toBeNull()
    expect(currentQuests({ householdId: "h1", data }, "h1", undefined)).toBeNull()
    expect(currentQuests(null, "h1", "2026-11-23")).toBeNull()
  })
})
