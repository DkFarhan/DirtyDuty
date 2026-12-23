import { URL } from "node:url"
import js from "@eslint/js"
import nextPlugin from "@next/eslint-plugin-next"
import reactHooks from "eslint-plugin-react-hooks"
import { defineConfig } from "eslint/config"
import tseslint from "typescript-eslint"
import globals from "globals"

// React Compiler-style rules from eslint-plugin-react-hooks 7 report as warnings for now; rules-of-
// hooks stays an error. package.json's lint script caps the total warning count at today's 91 (a
// ratchet on the total, not a per-warning baseline: fixing one frees a slot for another).
const reactHooksRules = Object.fromEntries(
  Object.keys(reactHooks.configs["recommended-latest"].rules).map((rule) => [rule, "warn"]),
)

export default defineConfig(
  {
    ignores: [".next/**", "node_modules/**", "public/service-worker.js"],
  },
  js.configs.recommended,
  ...tseslint.configs.recommended,
  {
    files: ["**/*.{ts,tsx}"],
    languageOptions: {
      parserOptions: {
        projectService: true,
        tsconfigRootDir: new URL(".", import.meta.url).pathname,
      },
      globals: {
        ...globals.browser,
        ...globals.node,
        URL: "readonly",
      },
    },
    plugins: {
      "@next/next": nextPlugin,
      "react-hooks": reactHooks,
    },
    rules: {
      ...nextPlugin.configs.recommended.rules,
      ...nextPlugin.configs["core-web-vitals"].rules,
      ...reactHooksRules,
      "react-hooks/rules-of-hooks": "error",
      // Warns for now: the 8 existing reports each need a change to when an effect or memo runs.
      "react-hooks/exhaustive-deps": "warn",
    },
  },
  {
    // Dates and times are formatted in one place, so every screen shows them the same way.
    files: ["components/**/*.{ts,tsx}", "lib/**/*.{ts,tsx}", "app/**/*.{ts,tsx}"],
    ignores: [
      "lib/datetime.ts",
      "**/*.test.{ts,tsx}",
      "**/*design-preview*",
      "**/*design-preview*/**",
    ],
    rules: {
      "no-restricted-syntax": [
        "error",
        {
          selector:
            "NewExpression[callee.object.name='Intl'][callee.property.name=/^(DateTimeFormat|RelativeTimeFormat)$/]",
          message: "Use helpers from @/lib/datetime",
        },
        {
          selector:
            "CallExpression[callee.object.name='Intl'][callee.property.name=/^(DateTimeFormat|RelativeTimeFormat)$/]",
          message: "Use helpers from @/lib/datetime",
        },
        {
          selector: "CallExpression[callee.property.name=/^toLocale(Date|Time)?String$/]",
          message: "Use helpers from @/lib/datetime",
        },
      ],
    },
  },
  {
    files: ["public/**/*.js"],
    languageOptions: {
      globals: {
        self: "readonly",
        URL: "readonly",
        console: "readonly",
      },
    },
  },
)
