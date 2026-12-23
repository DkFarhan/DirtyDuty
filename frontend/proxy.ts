import { NextResponse, type NextRequest } from "next/server"

/**
 * Content-Security-Policy, in Report-Only mode for now: browsers report what the policy would block
 * (to POST /api/csp-report, counted in Insights → Security) without blocking anything. Once the
 * reports are quiet, switch the response header to Content-Security-Policy (see
 * docs/security/security-review.md, "Enforcing the CSP").
 *
 * Each request gets a fresh nonce. Next.js reads it from the request's CSP header and puts it on
 * its own scripts; app/layout.tsx puts it on the inline theme script.
 */
const API_ORIGIN = (() => {
  try {
    return new URL(process.env.NEXT_PUBLIC_API_BASE_URL ?? "").origin
  } catch {
    return ""
  }
})()

export function contentSecurityPolicy(nonce: string, dev = process.env.NODE_ENV === "development") {
  const connect = ["'self'", API_ORIGIN].filter(Boolean).join(" ")
  return [
    "default-src 'self'",
    `script-src 'self' 'nonce-${nonce}' 'strict-dynamic'${dev ? " 'unsafe-eval'" : ""}`,
    `style-src 'self' 'nonce-${nonce}'`,
    // React style={{…}} props are style attributes; they can't carry a nonce.
    "style-src-attr 'unsafe-inline'",
    "img-src 'self' data: blob:",
    "font-src 'self'",
    `connect-src ${connect}`,
    "worker-src 'self'",
    "manifest-src 'self'",
    "object-src 'none'",
    "base-uri 'self'",
    "form-action 'self'",
    "frame-ancestors 'none'",
    "report-uri /api/csp-report",
    "report-to csp",
  ].join("; ")
}

export function proxy(request: NextRequest) {
  const nonce = Buffer.from(crypto.randomUUID()).toString("base64")
  const policy = contentSecurityPolicy(nonce)

  const requestHeaders = new Headers(request.headers)
  requestHeaders.set("x-nonce", nonce)
  // Request side only: how Next.js finds the nonce. The browser sees just the Report-Only header.
  requestHeaders.set("Content-Security-Policy", policy)

  const response = NextResponse.next({ request: { headers: requestHeaders } })
  response.headers.set("Content-Security-Policy-Report-Only", policy)
  response.headers.set("Reporting-Endpoints", 'csp="/api/csp-report"')
  return response
}

export const config = {
  matcher: [
    {
      // Pages only: not static files, images, the service worker or the API (Caddy sends /api/*
      // to the backend before it reaches Next.js anyway).
      source:
        "/((?!api/|_next/static|_next/image|favicon.ico|service-worker.js|manifest|robots.txt|.well-known/|brand/|landing/|progress/|profile-redesign/|.*\\.(?:png|jpg|jpeg|svg|webp|ico|txt|webmanifest)$).*)",
      missing: [
        { type: "header", key: "next-router-prefetch" },
        { type: "header", key: "purpose", value: "prefetch" },
      ],
    },
  ],
}
