// @vitest-environment jsdom

import { readFileSync } from "node:fs"
import path from "node:path"
import { cleanup, render, screen } from "@testing-library/react"
import { afterEach, describe, expect, it } from "vitest"
import PrivacyPage from "./(app)/privacy/page"
import TermsPage from "./(app)/terms/page"

const versions = readFileSync(
  path.join(
    process.cwd(),
    "../backend/src/main/java/com/dirtyduty/app/service/LegalDocumentVersions.java",
  ),
  "utf8",
)

/** The version people accept, e.g. "2026-12-26", as the pages write it: "December 26, 2026". */
function acceptedVersion(constant: string) {
  const version = versions.match(new RegExp(`${constant} = "([\\d-]+)"`))?.[1]
  return new Date(`${version}T00:00:00Z`).toLocaleDateString("en-US", {
    dateStyle: "long",
    timeZone: "UTC",
  })
}

describe("legal document dates", () => {
  afterEach(cleanup)

  it.each([
    ["TERMS", TermsPage],
    ["PRIVACY", PrivacyPage],
  ])("shows the version the backend records as accepted (%s)", (name, Page) => {
    const constant = versions.match(new RegExp(`String (\\w*${name}\\w*) =`))![1]
    render(<Page />)
    expect(screen.getByText(`Effective date: ${acceptedVersion(constant)}`)).toBeTruthy()
  })
})
