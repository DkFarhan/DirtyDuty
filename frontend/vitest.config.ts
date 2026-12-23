import { fileURLToPath, URL } from "node:url"
import { configDefaults, defineConfig } from "vitest/config"

export default defineConfig({
  test: {
    maxWorkers: 4,
    // e2e/ holds the Playwright browser suite (pnpm e2e), not unit tests.
    exclude: [...configDefaults.exclude, "e2e/**"],
    // Progress is off unless a test turns it on, and the launch splash has no minimum (see the files).
    setupFiles: ["./test/progress-off.ts", "./test/fast-launch.ts", "./test/fresh-page.ts"],
  },
  resolve: {
    alias: {
      "@": fileURLToPath(new URL(".", import.meta.url)),
    },
  },
})
