import { fileURLToPath, URL } from "node:url"
import { defineConfig } from "vitest/config"

export default defineConfig({
  test: {
    maxWorkers: 4,
    // Progress is off unless a test turns it on (see the file).
    setupFiles: ["./test/progress-off.ts"],
  },
  resolve: {
    alias: {
      "@": fileURLToPath(new URL(".", import.meta.url)),
    },
  },
})
