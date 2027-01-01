import { BrandHeader } from "@/components/brand/brand-header"
import { whatToDo } from "@/lib/what-to-do"
import authStyles from "./screens/auth-screens.module.css"
import styles from "./app-shell-status.module.css"

/**
 * The page, brand header and button of the sign-up screens, so the logo stays put when the real
 * screen replaces this one.
 */
function StatusPage({ children }: { children: React.ReactNode }) {
  return (
    <main className={authStyles.page}>
      <div className={`${authStyles.shell} ${styles.shell}`}>
        <BrandHeader />
        <div className={styles.body}>{children}</div>
      </div>
    </main>
  )
}

export function AppShellLoading() {
  return (
    <StatusPage>
      <div className={styles.loading} role="status">
        <span aria-hidden="true" className={styles.spinner} />
        <p className={styles.loadingMessage}>Loading…</p>
      </div>
    </StatusPage>
  )
}

export function AppShellError({
  title,
  message,
  retryLabel = "Try again",
  onRetry,
}: {
  /** A short heading above the message, e.g. "Can't reach DirtyDuty" when offline. */
  title?: string
  message: string
  retryLabel?: string
  onRetry: () => void
}) {
  return (
    <StatusPage>
      <div className={styles.messageGroup} role="alert">
        {title && <h1 className={styles.title}>{title}</h1>}
        <p className={styles.message}>{title ? whatToDo(message) : message}</p>
      </div>
      <button
        className={`${authStyles.primaryButton} ${styles.retry}`}
        onClick={onRetry}
        type="button"
      >
        {retryLabel}
      </button>
    </StatusPage>
  )
}
