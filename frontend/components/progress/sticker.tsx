"use client"

import { useId } from "react"
import { cn } from "@/lib/utils"
import styles from "./sticker.module.css"

export type StickerKind = "sparkling" | "lifesaver" | "squeaky-clean" | "appreciated"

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
}

const LABELS: Record<StickerKind, string> = {
  sparkling: "Sparkling sticker",
  lifesaver: "Lifesaver sticker",
  "squeaky-clean": "Squeaky clean sticker",
  appreciated: "Appreciated sticker",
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
