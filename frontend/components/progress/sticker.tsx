"use client"

import { type CSSProperties, useId } from "react"
import { cn } from "@/lib/utils"
import styles from "./sticker.module.css"

export const STICKER_KINDS = [
  "sparkling",
  "lifesaver",
  "squeaky-clean",
  "appreciated",
  "chefs-kiss",
  "spotless",
  "fresh",
  "folded-to-perfection",
  "hero-of-the-cold",
  "strong-work",
] as const

export type StickerKind = (typeof STICKER_KINDS)[number]

export type StickerProps = {
  kind: StickerKind
  /** Width and height in px (drawn on a 64-unit grid). */
  size?: number
  className?: string
  /** Accessible label; defaults to the sticker's name. Pass "" to hide it from AT. */
  label?: string
}

const OUTLINE = "#F7F7F0"

const FILLS: Record<StickerKind, readonly [string, string]> = {
  sparkling: ["#B6FFF5", "#3FB8C0"],
  lifesaver: ["#FFD1C2", "#FF8E76"],
  "squeaky-clean": ["#CFE6FF", "#6FA8F0"],
  appreciated: ["#FFC2CF", "#E8718C"],
  // Phase 7: not drawn in Figma; same disc, one white glyph, colours from the app palette.
  "chefs-kiss": ["#FFDDB8", "#F09A5C"],
  spotless: ["#DCE3FF", "#8A9BEE"],
  fresh: ["#CDF5D9", "#4FB985"],
  "folded-to-perfection": ["#E6DBFF", "#9F86E4"],
  "hero-of-the-cold": ["#DDF4FF", "#58ADE3"],
  "strong-work": ["#FFD4C4", "#EC7F67"],
}

const LABELS: Record<StickerKind, string> = {
  sparkling: "Sparkling sticker",
  lifesaver: "Lifesaver sticker",
  "squeaky-clean": "Squeaky clean sticker",
  appreciated: "Appreciated sticker",
  "chefs-kiss": "Chef's kiss sticker",
  spotless: "Spotless sticker",
  fresh: "Fresh sticker",
  "folded-to-perfection": "Folded to perfection sticker",
  "hero-of-the-cold": "Hero of the cold sticker",
  "strong-work": "Strong work sticker",
}

const HEART =
  "M32 55C14 43 5.5 33 5.5 21.5 5.5 13.5 11.5 7.5 19.5 7.5c5.5 0 9.8 3 12.5 7.5 2.7-4.5 7-7.5 12.5-7.5 8 0 14 6 14 14C58.5 33 50 43 32 55Z"

/** A 4-point star centred on (cx, cy) with radius r. */
function star(cx: number, cy: number, r: number) {
  return `M${cx} ${cy - r}Q${cx} ${cy} ${cx + r} ${cy}Q${cx} ${cy} ${cx} ${cy + r}Q${cx} ${cy} ${cx - r} ${cy}Q${cx} ${cy} ${cx} ${cy - r}Z`
}

function Glyph({ kind }: { kind: StickerKind }) {
  switch (kind) {
    case "sparkling":
      return (
        <g fill="#FFFFFF">
          <path d={star(27, 34, 13)} />
          <path d={star(43, 20, 7)} />
          <path d={star(44, 44, 5)} />
        </g>
      )
    case "lifesaver": {
      // Four red segments on a white buoy; each is an eighth of the circumference.
      const circumference = 2 * Math.PI * 14
      const segment = circumference / 8
      return (
        <g fill="none">
          <circle cx="32" cy="32" r="14" stroke="#FFFFFF" strokeWidth="9" />
          <circle
            cx="32"
            cy="32"
            r="14"
            stroke="#FF6F5A"
            strokeWidth="9"
            strokeDasharray={`${segment} ${segment}`}
            strokeDashoffset={segment / 2}
          />
        </g>
      )
    }
    case "squeaky-clean":
      return (
        <g>
          {(
            [
              [26, 36, 11],
              [42, 25, 7],
              [41, 43, 5],
            ] as const
          ).map(([cx, cy, r]) => (
            <g key={`${cx}-${cy}`}>
              <circle
                cx={cx}
                cy={cy}
                r={r}
                fill="rgba(255,255,255,0.28)"
                stroke="#FFFFFF"
                strokeWidth="2"
              />
              <ellipse
                cx={cx - r * 0.38}
                cy={cy - r * 0.4}
                rx={r * 0.3}
                ry={r * 0.18}
                fill="#FFFFFF"
                transform={`rotate(-35 ${cx - r * 0.38} ${cy - r * 0.4})`}
              />
            </g>
          ))}
        </g>
      )
    case "appreciated":
      return (
        <g fill="#FFFFFF">
          <path d={star(24, 24, 6)} />
          <path d={star(39, 33, 4)} />
        </g>
      )
    case "chefs-kiss":
      // A chef's toque: three puffs over a band.
      return (
        <g fill="#FFFFFF">
          <circle cx="23" cy="28" r="8" />
          <circle cx="32" cy="23" r="9.5" />
          <circle cx="41" cy="28" r="8" />
          <rect x="22" y="28" width="20" height="12" />
          <rect x="22" y="41.5" width="20" height="5" rx="1.5" />
        </g>
      )
    case "spotless":
      // A clean plate with a glint.
      return (
        <g>
          <circle cx="31" cy="34" r="14" fill="none" stroke="#FFFFFF" strokeWidth="3.5" />
          <circle cx="31" cy="34" r="7.5" fill="rgba(255,255,255,0.32)" />
          <path d={star(44, 20, 7)} fill="#FFFFFF" />
        </g>
      )
    case "fresh":
      // A leaf with its vein.
      return (
        <g>
          <path d="M19 45C19 28 30 18 47 17C47 34 37 45 19 45Z" fill="#FFFFFF" />
          <path
            d="M21 43L40 24"
            fill="none"
            stroke={FILLS.fresh[1]}
            strokeLinecap="round"
            strokeWidth="2.5"
          />
        </g>
      )
    case "folded-to-perfection":
      // Two folded shirts, stacked.
      return (
        <g fill="#FFFFFF">
          <rect x="17" y="35" width="30" height="10" rx="3" />
          <rect x="20" y="22" width="24" height="10" rx="3" opacity="0.85" />
          <path d="M28 22L32 26L36 22Z" fill={FILLS["folded-to-perfection"][1]} />
        </g>
      )
    case "hero-of-the-cold":
      // A snowflake: three bars and their tips.
      return (
        <g stroke="#FFFFFF" strokeLinecap="round" strokeWidth="3.5" fill="none">
          {[0, 60, 120].map((angle) => (
            <g key={angle} transform={`rotate(${angle} 32 32)`}>
              <path d="M32 17V47" />
              <path d="M27 20L32 24L37 20" strokeWidth="2.5" />
              <path d="M27 44L32 40L37 44" strokeWidth="2.5" />
            </g>
          ))}
        </g>
      )
    case "strong-work":
      // A lightning bolt.
      return <path d="M35 14L20 36H31L28 50L44 27H33L35 14Z" fill="#FFFFFF" />
  }
}

export function Sticker({ kind, size = 64, className, label }: StickerProps) {
  const gradientId = `pg-sticker-${useId().replace(/:/g, "")}`
  const [from, to] = FILLS[kind]
  const accessibleLabel = label ?? LABELS[kind]

  return (
    <svg
      className={cn(styles.sticker, className)}
      width={size}
      height={size}
      viewBox="0 0 64 64"
      role={accessibleLabel ? "img" : undefined}
      aria-label={accessibleLabel || undefined}
      aria-hidden={accessibleLabel ? undefined : true}
      data-sticker={kind}
      style={{ "--pg-sticker-glow": `${to}99` } as CSSProperties}
    >
      <defs>
        <linearGradient id={gradientId} x1="0" y1="0" x2="1" y2="1">
          <stop offset="0" stopColor={from} />
          <stop offset="1" stopColor={to} />
        </linearGradient>
      </defs>
      {kind === "appreciated" ? (
        <path
          d={HEART}
          fill={`url(#${gradientId})`}
          stroke={OUTLINE}
          strokeWidth="6"
          strokeLinejoin="round"
          paintOrder="stroke"
        />
      ) : (
        <circle
          cx="32"
          cy="32"
          r="28"
          fill={`url(#${gradientId})`}
          stroke={OUTLINE}
          strokeWidth="6"
          paintOrder="stroke"
        />
      )}
      <Glyph kind={kind} />
    </svg>
  )
}
