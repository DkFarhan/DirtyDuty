import { fileURLToPath, URL } from "node:url"
import { defineConfig } from "vitest/config"

export default defineConfig({
  test: {
    maxWorkers: 4,
    // Progress is off unless a test turns it on, and the launch splash has no minimum (see the files).
    setupFiles: ["./test/progress-off.ts", "./test/fast-launch.ts", "./test/fresh-page.ts"],
  },
  resolve: {
    alias: {
      "@": fileURLToPath(new URL(".", import.meta.url)),
    },
  },
})
