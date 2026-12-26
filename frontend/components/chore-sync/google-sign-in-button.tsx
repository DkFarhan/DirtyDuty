"use client"

import { apiUrl } from "@/lib/auth/api"

/** Styled by the auth screen that shows it (auth-screens.module.css .googleButton). */
export function GoogleSignInButton({
  className,
  badge,
}: {
  className: string
  /** A short note on the button's top edge, read out after its label. */
  badge?: { text: string; className: string }
}) {
  return (
    <button
      type="button"
      onClick={() => window.location.assign(apiUrl("/api/auth/oauth2/authorization/google"))}
      className={className}
    >
      <span aria-hidden="true" className="google-sign-in-icon">
        G
      </span>
      <span className="google-sign-in-label">Continue with Google</span>
      {badge && (
        <span className={badge.className}>
          <span className="sr-only">, </span>
          {badge.text}
        </span>
      )}
    </button>
  )
}
