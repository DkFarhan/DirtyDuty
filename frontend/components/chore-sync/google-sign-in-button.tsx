"use client"

import { apiUrl } from "@/lib/auth/api"

/** Styled by the auth screen that shows it (auth-screens.module.css .googleButton). */
export function GoogleSignInButton({ className }: { className: string }) {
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
    </button>
  )
}
