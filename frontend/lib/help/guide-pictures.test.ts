import { existsSync, readdirSync } from "node:fs"
import path from "node:path"
import { describe, expect, it } from "vitest"
import guides from "./guide-pictures.json"

const PICTURES = path.join(process.cwd(), "public", "help")
const steps = Object.entries(guides).flatMap(([guide, list]) =>
  list.map((step, index) => ({ name: `${guide}-${index + 1}`, ...step })),
)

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
