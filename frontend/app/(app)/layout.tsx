import { headers } from "next/headers"
import type { Viewport } from "next"
import { Inter, Libre_Baskerville } from "next/font/google"
import "../globals.css"
import { metadata } from "../metadata"

const inter = Inter({
  subsets: ["latin"],
  weight: ["300", "400", "500", "600", "800"],
  variable: "--font-inter",
})

const householdSerif = Libre_Baskerville({
  subsets: ["latin"],
  weight: "400",
  variable: "--font-household-serif",
})

export { metadata }

export const viewport: Viewport = {
  colorScheme: "light dark",
  themeColor: [
    { media: "(prefers-color-scheme: light)", color: "#edf8f4" },
    { media: "(prefers-color-scheme: dark)", color: "#061923" },
  ],
  width: "device-width",
  initialScale: 1,
  // Draw under the iPhone status bar and home indicator; screens add env(safe-area-inset-*).
  viewportFit: "cover",
}

export default async function RootLayout({
  children,
}: Readonly<{
  children: React.ReactNode
}>) {
  // Per-request CSP nonce from proxy.ts (also what makes every page render per request).
  const nonce = (await headers()).get("x-nonce") ?? undefined
  return (
    <html
      lang="en"
      className={`${inter.variable} ${householdSerif.variable}`}
      suppressHydrationWarning
    >
      <head>
        <script
          nonce={nonce}
          dangerouslySetInnerHTML={{
            __html: `(function(){var t;try{t=localStorage.getItem("dirtyduty-theme")}catch{}var d=t==="dark"||(t!=="light"&&window.matchMedia&&window.matchMedia("(prefers-color-scheme: dark)").matches);var r=document.documentElement;r.classList.toggle("dark",d);r.classList.toggle("light",!d);r.dataset.theme=d?"dark":"light";r.style.colorScheme=d?"dark":"light";var c=d?"#061923":"#edf8f4";document.querySelectorAll('meta[name="theme-color"]').forEach(function(m){m.content=c})})()`,
          }}
        />
      </head>
      <body className="antialiased">{children}</body>
    </html>
  )
}
