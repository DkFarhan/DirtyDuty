import { useId } from "react"

/**
 * The Wall of Shame's dust bunny (Figma 470:2): a soft grey fluff ball with a sleepy smile and a
 * few motion ticks. Decorative; static, so reduced motion needs nothing.
 */
export function DustBunny({ className, size = 116 }: { className?: string; size?: number }) {
  const id = useId().replace(/:/g, "")
  const fluff = `${id}-fluff`
  const shade = `${id}-shade`
  return (
    <svg
      aria-hidden="true"
      className={className}
      height={size * 0.8}
      viewBox="0 0 130 104"
      width={size}
    >
      <defs>
        <radialGradient cx="38%" cy="30%" id={fluff} r="75%">
          <stop offset="0%" stopColor="#F2F7F7" />
          <stop offset="55%" stopColor="#B9CACC" />
          <stop offset="100%" stopColor="#7E9497" />
        </radialGradient>
        <radialGradient cx="50%" cy="50%" id={shade} r="50%">
          <stop offset="0%" stopColor="#0B2A33" stopOpacity="0.35" />
          <stop offset="100%" stopColor="#0B2A33" stopOpacity="0" />
        </radialGradient>
      </defs>
      {/* Motion ticks */}
      <g
        fill="none"
        stroke="currentColor"
        strokeLinecap="round"
        strokeOpacity="0.55"
        strokeWidth="2"
      >
        <path d="M8 34l8 4" />
        <path d="M10 60l5-3" />
        <path d="M112 30l8-5" />
        <path d="M116 50l7-1" />
        <path d="M78 10l6-3" />
        <path d="M90 14l3-6" />
      </g>
      <ellipse cx="66" cy="94" fill={`url(#${shade})`} rx="40" ry="7" />
      {/* Fluff: overlapping puffs */}
      <g fill={`url(#${fluff})`}>
        <circle cx="40" cy="54" r="20" />
        <circle cx="58" cy="36" r="20" />
        <circle cx="82" cy="38" r="19" />
        <circle cx="96" cy="58" r="18" />
        <circle cx="80" cy="74" r="18" />
        <circle cx="54" cy="74" r="19" />
        <circle cx="66" cy="56" r="24" />
        <circle cx="34" cy="74" r="10" />
        <circle cx="100" cy="76" r="9" />
      </g>
      {/* Face */}
      <circle cx="56" cy="56" fill="#17262A" r="4.6" />
      <circle cx="76" cy="56" fill="#17262A" r="4.6" />
      <circle cx="57.5" cy="54.5" fill="#FFFFFF" r="1.4" />
      <circle cx="77.5" cy="54.5" fill="#FFFFFF" r="1.4" />
      <path
        d="M60 66q6 5 12 0"
        fill="none"
        stroke="#17262A"
        strokeLinecap="round"
        strokeWidth="2.2"
      />
      <ellipse cx="48" cy="64" fill="#E8A9A0" opacity="0.45" rx="4" ry="2.5" />
      <ellipse cx="84" cy="64" fill="#E8A9A0" opacity="0.45" rx="4" ry="2.5" />
    </svg>
  )
}
