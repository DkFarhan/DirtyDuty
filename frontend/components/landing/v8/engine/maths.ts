export const clamp = (value: number, min = 0, max = 1) => Math.min(max, Math.max(min, value))

export const lerp = (from: number, to: number, t: number) => from + (to - from) * t

/** 0 before {@link from}, 1 after {@link to}, eased in between. */
export const smooth = (p: number, from: number, to: number) => {
  const t = clamp((p - from) / (to - from))
  return t * t * (3 - 2 * t)
}

/** Eases out past 1 and settles back. */
export const back = (t: number) =>
  t <= 0 ? 0 : t >= 1 ? 1 : 1 + 2.7 * Math.pow(t - 1, 3) + 1.7 * Math.pow(t - 1, 2)

export const blend = (from: number[], to: number[], t: number) =>
  from.map((value, i) => Math.round(lerp(value, to[i], t)))

export const mix = (from: number[], to: number[], t: number) => `rgb(${blend(from, to, t)})`

export const hex = (color: string) => [1, 3, 5].map((i) => parseInt(color.slice(i, i + 2), 16))
