import path from "node:path"
import { defineConfig, devices } from "@playwright/test"
import { STORY_ZONE } from "./story"

// The households and browsers of this run all use the story's zone (see ../support/time-zone.ts).
process.env.E2E_TIME_ZONE = STORY_ZONE

const US_ENGLISH = path.join(__dirname, "us-english.sh")

/** `pnpm help:pictures`: takes the help center's pictures. Not part of the browser tests. */
export default defineConfig({
  testDir: ".",
  testMatch: "pictures.ts",
  outputDir: "../.stack/help-results",
  // One guide at a time: they share the stack's clock and database.
  workers: 1,
  timeout: 90_000,
  expect: { timeout: 7_000 },
  reporter: [["list"]],
  use: {
    ...devices["Desktop Chrome"],
    baseURL: process.env.E2E_BASE_URL ?? "http://localhost:3002",
    viewport: { width: 393, height: 852 },
    deviceScaleFactor: 2,
    timezoneId: STORY_ZONE,
    locale: "en-US",
    colorScheme: "dark",
    trace: "off",
    launchOptions: {
      args: process.platform === "darwin" ? [`--renderer-cmd-prefix=${US_ENGLISH}`] : [],
    },
  },
})
