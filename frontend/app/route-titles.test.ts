// @vitest-environment jsdom

import { describe, expect, it } from "vitest"
import { metadata as rootMetadata } from "./metadata"
import { metadata as joinMetadata } from "./(app)/join/[token]/page"
import { metadata as privacyMetadata } from "./(app)/privacy/page"
import { metadata as resetMetadata } from "./(app)/reset-password/page"
import { metadata as termsMetadata } from "./(app)/terms/page"

describe("route tab titles", () => {
  it("leave the brand suffix to the root template, so it appears once", () => {
    expect(rootMetadata.title).toMatchObject({ template: "%s | DirtyDuty" })
    for (const [route, title] of [
      ["/join/<token>", joinMetadata.title],
      ["/reset-password", resetMetadata.title],
      ["/terms", termsMetadata.title],
      ["/privacy", privacyMetadata.title],
    ] as const) {
      expect(title, route).toEqual(expect.any(String))
      expect(String(title), route).not.toMatch(/DirtyDuty/)
    }
  })
})
