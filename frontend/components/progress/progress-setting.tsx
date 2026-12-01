"use client"

import { useId } from "react"
import { cn } from "@/lib/utils"
import styles from "./wall-of-shame-setting.module.css"

export type ProgressSettingProps = {
  enabled: boolean
  /** Saving the toggle. */
  busy: boolean
  error: string
  onChange: (enabled: boolean) => void
}

/**
 * The Progress card in Household settings, for owners and admins only. It uses the Wall of Shame
 * card's look. Turning Progress off hides it for everyone; the history is kept for when it's back.
 */
export function ProgressSetting({ enabled, busy, error, onChange }: ProgressSettingProps) {
  const labelId = useId()
  return (
    <section aria-labelledby={`${labelId}-title`} className={styles.card}>
      <h2 className={styles.title} id={`${labelId}-title`}>
        Progress
      </h2>
      <p className={styles.lede}>
        Turning it off hides Progress for everyone in the house. The history is kept for when it’s
        back on.
      </p>

      <div className={styles.toggleRow}>
        <div>
          <p className={styles.toggleLabel} id={`${labelId}-label`}>
            Show Progress
          </p>
          <p className={styles.toggleHint}>
            {enabled ? "On. Everyone sees Progress." : "Off. Progress is hidden for everyone."}
          </p>
        </div>
        <button
          aria-checked={enabled}
          aria-labelledby={`${labelId}-label`}
          className={cn(styles.switch, enabled && styles.switchOn)}
          data-pg-motion=""
          disabled={busy}
          onClick={() => onChange(!enabled)}
          role="switch"
          type="button"
        >
          <span className={styles.knob} />
        </button>
      </div>
      {error && (
        <p className={styles.error} role="alert">
          {error}
        </p>
      )}
      <p className={styles.note}>Only owners and admins can change this.</p>
    </section>
  )
}
