import type { Metadata, Viewport } from "next"
import localFont from "next/font/local"
import { headers } from "next/headers"
import { metadata as appMetadata } from "../metadata"
import "./landing.css"

/**
 * The landing page's and the help center's own root layout: none of the app's fonts, theme or base
 * styles reach these pages, and none of their styles reach the app.
 */

// Only the first screen's fonts load ahead; the others when their scene is near.
const big = localFont({
  src: "../../public/landing/v8/BigShoulders-Bold.woff",
  weight: "700",
  variable: "--lp-big",
})

const instrument = localFont({
  src: [
    { path: "../../public/landing/v8/InstrumentSans-Regular.woff", weight: "400" },
    { path: "../../public/landing/v8/InstrumentSans-Bold.woff", weight: "700" },
  ],
  variable: "--lp-ins",
})

const hand = localFont({
  src: "../../public/landing/v8/NothingYouCouldDo-Regular.woff",
  preload: false,
  adjustFontFallback: false,
  variable: "--lp-hand",
})

const appSans = localFont({
  src: [
    { path: "../../public/landing/v8/InterR.woff", weight: "400" },
    { path: "../../public/landing/v8/InterS.woff", weight: "600" },
    { path: "../../public/landing/v8/InterB.woff", weight: "700" },
  ],
  preload: false,
  variable: "--lp-ai",
})

const appSerif = localFont({
  src: "../../public/landing/v8/baskerville.woff",
  preload: false,
  adjustFontFallback: "Times New Roman",
  variable: "--lp-ser",
})

const fonts = [big, instrument, hand, appSans, appSerif].map((font) => font.variable).join(" ")

export const metadata: Metadata = {
  applicationName: appMetadata.applicationName,
  manifest: appMetadata.manifest,
  icons: appMetadata.icons,
  appleWebApp: appMetadata.appleWebApp,
}

export const viewport: Viewport = {
  width: "device-width",
  initialScale: 1,
  // A phone on its side: colours reach behind its camera (landing.css keeps the content clear of it).
  viewportFit: "cover",
  colorScheme: "light",
}

export default async function LandingLayout({ children }: { children: React.ReactNode }) {
  // Per-request CSP nonce from proxy.ts.
  const nonce = (await headers()).get("x-nonce") ?? undefined
  return (
    <html className={fonts} lang="en" suppressHydrationWarning>
      <head>
        {/* An icon added to a home screen before the app had its own address still opens "/":
            go on to sign-in before anything shows. The app links to /help, so that stays, and only
            says that there is no browser around it (help.module.css). */}
        <script
          dangerouslySetInnerHTML={{
            __html: `if(navigator.standalone===true||matchMedia("(display-mode: standalone)").matches){var d=document.documentElement;if(/^\\/help(\\/|$)/.test(location.pathname))d.dataset.standalone="";else{d.hidden=true;location.replace("/login")}}`,
          }}
          nonce={nonce}
        />
      </head>
      <body className="lp">{children}</body>
    </html>
  )
}
