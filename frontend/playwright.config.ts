import { defineConfig, devices } from "@playwright/test"
import { runTimeZone } from "./e2e/support/time-zone"

/**
 * Browser tests (e2e/). They expect a running stack: `pnpm e2e:local` starts a throwaway one, and
 * CI's "E2E + accessibility" job starts its own. E2E_BASE_URL is the frontend, E2E_API_URL the
 * backend, E2E_MAILPIT_URL the Mailpit web API that receives the verification emails.
 */
const ci = Boolean(process.env.CI)

export default defineConfig({
  testDir: "./e2e",
  // Every test makes its own users and household through the API, so test files run side by side.
  // More than two workers overload a laptop running the whole stack and make timings flaky.
  fullyParallel: false,
  workers: 2,
  retries: ci ? 1 : 0,
  timeout: 60_000,
  expect: { timeout: 10_000 },
  forbidOnly: ci,
  reporter: [["list"], ["html", { open: "never" }]],
  use: {
    baseURL: process.env.E2E_BASE_URL ?? "http://localhost:3002",
    viewport: { width: 390, height: 844 },
    timezoneId: runTimeZone(),
    trace: "retain-on-failure",
    screenshot: "only-on-failure",
    video: "off",
  },
  projects: [
    {
      name: "chromium",
      use: { ...devices["Desktop Chrome"], viewport: { width: 390, height: 844 } },
    },
  ],
})
