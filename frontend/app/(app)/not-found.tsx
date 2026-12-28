import { BrandHeader } from "@/components/brand/brand-header"
import statusStyles from "@/components/chore-sync/app-shell-status.module.css"
import authStyles from "@/components/chore-sync/screens/auth-screens.module.css"
import { ApplySavedTheme } from "@/components/theme/theme-provider"

/** An address that doesn't exist, signed in or not: "/" opens Home or the landing page. */
export default function NotFound() {
  return (
    <main className={authStyles.page}>
      <ApplySavedTheme />
      <div className={`${authStyles.shell} ${statusStyles.shell}`}>
        <BrandHeader />
        <div className={statusStyles.body}>
          <div className={statusStyles.messageGroup}>
            <h1 className={statusStyles.title}>Page not found</h1>
            <p className={statusStyles.message}>This page doesn’t exist or has moved.</p>
          </div>
          {/* A plain link: "/" may be the landing page, which has a root layout of its own. */}
          {/* eslint-disable-next-line @next/next/no-html-link-for-pages */}
          <a className={`${authStyles.primaryButton} ${statusStyles.retry}`} href="/">
            Go to DirtyDuty
          </a>
        </div>
      </div>
    </main>
  )
}
