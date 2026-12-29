import { NextResponse, type NextRequest } from "next/server"
import { LANDING_ROUTE } from "@/components/landing/v8/content"
import { APP_PAGE_HEADER, APP_PAGES } from "@/lib/app-address"
import { helpAnswer } from "@/lib/help/answers"
import { homePageFor } from "@/lib/home-page"

/**
 * Content-Security-Policy, in Report-Only mode for now: browsers report what the policy would block
 * (to POST /api/csp-report, counted in Insights → Security) without blocking anything. Once the
 * reports are quiet, switch the response header to Content-Security-Policy (see
 * docs/security/security-review.md, "Enforcing the CSP").
 *
 * Each request gets a fresh nonce. Next.js reads it from the request's CSP header and puts it on
 * its own scripts; app/(app)/layout.tsx puts it on the inline theme script.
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

/** An address part as the page will read it; one that can't be decoded stays as it is. */
function decoded(part: string) {
  try {
    return decodeURIComponent(part)
  } catch {
    return part
  }
}

export async function proxy(request: NextRequest) {
  const { pathname, searchParams } = request.nextUrl
  // The landing page's only address is "/".
  if (pathname === LANDING_ROUTE) return NextResponse.redirect(new URL("/", request.url))

  // An answer that doesn't exist gets the app's own "Page not found" (app/(app)/[...missing]).
  const answer = /^\/help\/([^/]+)$/.exec(pathname)?.[1]
  const missing = answer !== undefined && !helpAnswer(decoded(answer))

  const nonce = Buffer.from(crypto.randomUUID()).toString("base64")
  const policy = contentSecurityPolicy(nonce)

  const requestHeaders = new Headers(request.headers)
  requestHeaders.set("x-nonce", nonce)
  // Request side only: how Next.js finds the nonce. The browser sees just the Report-Only header.
  requestHeaders.set("Content-Security-Policy", policy)

  // Which of the addresses that share app/(app)/page.tsx this is.
  if (APP_PAGES.has(pathname)) requestHeaders.set(APP_PAGE_HEADER, pathname)

  const home =
    pathname === "/" ? await homePageFor(searchParams, request.headers.get("cookie")) : null
  const init = { request: { headers: requestHeaders } }
  const response =
    home?.page === "landing"
      ? NextResponse.rewrite(new URL(LANDING_ROUTE, request.url), init)
      : APP_PAGES.has(pathname)
        ? NextResponse.rewrite(new URL("/", request.url), init)
        : missing
          ? NextResponse.rewrite(new URL("/not-found", request.url), init)
          : NextResponse.next(init)
  if (home) {
    // One address, two pages: no shared cache may keep either.
    response.headers.set("Cache-Control", "private, no-store")
    for (const cookie of home.setCookies) response.headers.append("Set-Cookie", cookie)
  }
  response.headers.set("Content-Security-Policy-Report-Only", policy)
  response.headers.set("Reporting-Endpoints", 'csp="/api/csp-report"')
  return response
}

export const config = {
  matcher: [
    // Always, prefetches included: which page these are is decided here.
    { source: "/" },
    { source: "/login" },
    { source: "/join" },
    {
      // Pages only: not static files, images, the service worker or the API (Caddy sends /api/*
      // to the backend before it reaches Next.js anyway).
      source:
        "/((?!api/|_next/static|_next/image|favicon.ico|service-worker.js|manifest|robots.txt|sitemap.xml|.well-known/|brand/|help/.*\\.webp$|landing/|progress/|profile-redesign/|.*\\.(?:png|jpg|jpeg|svg|webp|ico|txt|webmanifest)$).*)",
      missing: [
        { type: "header", key: "next-router-prefetch" },
        { type: "header", key: "purpose", value: "prefetch" },
      ],
    },
  ],
}
