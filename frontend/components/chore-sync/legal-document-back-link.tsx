"use client"

import { useEffect, useState } from "react"
import { getLegalReturnContext, getLegalReturnUrl } from "@/lib/chore-sync/legal-navigation"

const backActionClassName =
  // Colours from the legal page's tokens (legal-document-layout.module.css .page).
  "flex min-h-11 items-center rounded-lg text-sm font-semibold text-[var(--text-body)] transition-colors hover:text-[var(--accent)] focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-[var(--accent)]"

export function LegalDocumentBackLink() {
  const [href, setHref] = useState<string | null>(null)
  const [signupReturn, setSignupReturn] = useState(false)

  useEffect(() => {
    const returnTo = new URLSearchParams(window.location.search).get("returnTo")
    const returnContext = getLegalReturnContext(returnTo)
    if (returnContext === "register") {
      setSignupReturn(true)
      return
    }
    setHref(getLegalReturnUrl(returnTo))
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
    <a aria-label="Back to DirtyDuty" className={backActionClassName} href={href}>
      <span aria-hidden="true" className="mr-1 text-lg">
        ‹
      </span>
      Back
    </a>
  )
}
