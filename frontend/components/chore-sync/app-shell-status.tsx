import styles from "./app-shell-status.module.css"

export function AppShellLoading() {
  return (
    <div className={styles.screen} role="status">
      <span aria-hidden="true" className={styles.spinner} />
      <p className={styles.loadingMessage}>Loading...</p>
    </div>
  )
}

export function AppShellError({
  title,
  message,
  retryLabel = "Try Again",
  onRetry,
}: {
  /** A short heading above the message, e.g. "Can't reach DirtyDuty" when offline. */
  title?: string
  message: string
  retryLabel?: string
  onRetry: () => void
}) {
  return (
    <div className={styles.screen}>
      <div className={styles.messageGroup} role="alert">
        {title && <h1 className={styles.title}>{title}</h1>}
        <p className={styles.message}>{message}</p>
      </div>
      <button className={styles.retry} onClick={onRetry} type="button">
        {retryLabel}
      </button>
    </div>
  )
}
