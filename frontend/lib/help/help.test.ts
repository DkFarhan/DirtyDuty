import { existsSync, readdirSync } from "node:fs"
import path from "node:path"
import { describe, expect, it } from "vitest"
import { helpAnswer, helpAnswers, helpMessages, helpTopics, lightsUp } from "./answers"
import guides from "./guide-pictures.json"
import iosPictures from "./ios-pictures.json"
import { helpPicture, stepPictures } from "./pictures"
import { searchHelp } from "./search"

const PICTURES = path.join(process.cwd(), "public", "help")
const steps = [
  ...Object.entries(guides).flatMap(([guide, list]) =>
    list.map((step, index) => ({ name: `${guide}-${index + 1}`, ...step })),
  ),
  ...Object.entries(iosPictures).map(([file, ring]) => ({ name: file.slice(0, -5), file, ring })),
]

describe("help guide pictures", () => {
  it("has a picture for every step, and a ring inside it", () => {
    for (const { name, file, ring } of steps) {
      expect(file).toBe(`${name}.webp`)
      expect(existsSync(path.join(PICTURES, file)), file).toBe(true)
      if (!ring) continue
      expect(ring.width, name).toBeGreaterThan(0)
      expect(ring.height, name).toBeGreaterThan(0)
      // Rings are rounded to a tenth of a percent.
      expect(ring.x - ring.width / 2, name).toBeGreaterThanOrEqual(-0.1)
      expect(ring.y - ring.height / 2, name).toBeGreaterThanOrEqual(-0.1)
      expect(ring.x + ring.width / 2, name).toBeLessThanOrEqual(100.1)
      expect(ring.y + ring.height / 2, name).toBeLessThanOrEqual(100.1)
    }
  })

  it("has no picture that no step uses", () => {
    const used = steps.map((step) => step.file)
    expect(readdirSync(PICTURES).filter((file) => !used.includes(file))).toEqual([])
  })
})

describe("help answers", () => {
  it("have ids of their own that work as an address and in the vote table", () => {
    const ids = helpAnswers.map(({ id }) => id)
    expect(new Set(ids).size).toBe(ids.length)
    for (const id of ids) expect(id).toMatch(/^[a-z0-9-]{1,60}$/)
  })

  it("belong to a topic, and every topic and front page message has answers", () => {
    for (const { id, topic } of helpAnswers) {
      expect(
        helpTopics.map((t) => t.id),
        id,
      ).toContain(topic)
    }
    for (const { id } of helpTopics) {
      expect(
        helpAnswers.some((answer) => answer.topic === id),
        id,
      ).toBe(true)
    }
    for (const { answer } of helpMessages) expect(helpAnswer(answer), answer).toBeDefined()
  })

  it("light up only with a picture and a ring for every step, and miss no picture they name", () => {
    for (const answer of helpAnswers) {
      const named = [answer.picture, ...(answer.steps ?? []).map((step) => step.picture)]
      for (const name of named.filter(Boolean)) {
        expect(helpPicture(name), `${answer.id}: ${name}`).not.toBeNull()
      }
      expect(stepPictures(answer) !== null, answer.id).toBe(lightsUp(answer))
    }
  })

  it("say what skipping a day really does", () => {
    // Balanced and Mix it up don't count turns, and "After it’s done" counts
    // finished times only: the last sentence is about taking turns on set days.
    expect(helpAnswer("skip-a-chore")?.answer).toBe(
      "Yes. An owner or admin can skip one day. Nobody loses points or a streak. If a chore on set days takes turns, it still counts as that person’s turn.",
    )
  })

  it("are found by what people type, best first", () => {
    expect(searchHelp("how do I swap?")[0].id).toBe("swap-a-turn")
    expect(searchHelp("streaks")[0].topic).toBe("progress")
    expect(searchHelp("how do I")).toEqual([])
    expect(searchHelp("xylophone")).toEqual([])
  })

  it("match up to three letters only at the start of a word", () => {
    const ids = (text: string) => searchHelp(text, 99).map(({ id }) => id)
    expect(ids("sw")).toContain("swap-a-turn")
    expect(ids("swa")).toContain("swap-a-turn")
    expect(ids("sw")).not.toContain("forgot-password")
    expect(ids("password")).toContain("forgot-password")
    expect(ids("ssw")).toEqual([])
    // Longer words are still found inside others.
    expect(ids("assword")).toContain("forgot-password")
  })
})
