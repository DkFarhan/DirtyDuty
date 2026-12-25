"use client"

import { useEffect, useState } from "react"
import { getLegalReturnContext, getLegalReturnUrl } from "@/lib/chore-sync/legal-navigation"

const backActionClassName =
  // Colours from the legal page's tokens (legal-document-layout.module.css .page).
  "flex min-h-11 items-center rounded-lg text-sm font-semibold text-[var(--text-body)] transition-colors hover:text-[var(--accent)] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--accent)]"

/** The entry before this one is the app, not the other document or another site. */
function openedFromTheApp() {
  if (!document.referrer || window.history.length < 2) return false
  const from = new URL(document.referrer)
  return (
    from.origin === window.location.origin &&
    from.pathname !== "/terms" &&
    from.pathname !== "/privacy"
  )
}

/** Back past the entries that section links added: each of those only fires popstate here. */
function leaveThisPage() {
  const goOn = () => window.history.back()
  window.addEventListener("popstate", goOn)
  window.addEventListener("pagehide", () => window.removeEventListener("popstate", goOn), {
    once: true,
  })
  window.history.back()
}

export function LegalDocumentBackLink() {
  const [href, setHref] = useState<string | null>(null)
  const [signupReturn, setSignupReturn] = useState(false)
  const [cameFromReview, setCameFromReview] = useState(false)

  useEffect(() => {
    const returnTo = new URLSearchParams(window.location.search).get("returnTo")
    const returnContext = getLegalReturnContext(returnTo)
    if (returnContext === "register") {
      setSignupReturn(true)
      return
    }
    setHref(getLegalReturnUrl(returnTo))
    setCameFromReview(returnContext === "legal-acceptance" && openedFromTheApp())
  }, [])

  if (signupReturn) {
    return (
      <div>
        <button className={backActionClassName} onClick={() => window.close()} type="button">
          <span aria-hidden="true" className="mr-1 text-lg">
            ‹
          </span>
          Back
        </button>
      </div>
    )
  }

  if (href === null) {
    return (
      <span aria-hidden="true" className={backActionClassName}>
        <span className="mr-1 text-lg">‹</span>
        Back
      </span>
    )
  }

  return (
    <a
      aria-label="Back to DirtyDuty"
      className={backActionClassName}
      href={href}
      onClick={(event) => {
        // Really back, so accepting still leads to the page or invite link they had opened.
        if (!cameFromReview || event.metaKey || event.ctrlKey || event.shiftKey) return
        event.preventDefault()
        leaveThisPage()
      }}
    >
      <span aria-hidden="true" className="mr-1 text-lg">
        ‹
      </span>
      Back
    </a>
  )
}
