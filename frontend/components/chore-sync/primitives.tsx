import type { ReactNode } from "react"

export function SettingsRow({
  label,
  description,
  children,
}: {
  label: string
  description: string
  children: ReactNode
}) {
  return (
    // Colours come from the settings tokens (--ui-*, profile-screen-view.module.css).
    <label className="flex min-h-14 items-center justify-between gap-4 border-b border-[var(--ui-line)] py-3 last:border-b-0">
      <span className="min-w-0">
        <span className="block text-sm font-semibold text-[var(--ui-ink)]">{label}</span>
        <span className="mt-0.5 block text-xs leading-relaxed text-[var(--ui-muted)]">
          {description}
        </span>
      </span>
      {children}
    </label>
  )
}
