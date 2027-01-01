/**
 * The one time zone a whole run lives in: households, chores and browsers all use it. It is picked
 * so the local time is between 10:00 and 10:59 when the run starts, whatever the real time is. That
 * keeps every run hours away from midnight and from a chore's due time (23:30), and out of the
 * app's own noon, evening and night rules.
 *
 * Plain Node loads this file too (e2e/zap/active-scan.mjs), so it only uses types Node can strip.
 */
const START_HOUR = 10

/** The fixed-offset zone (no daylight saving) where it is 10-something at `now`. */
export function steadyTimeZone(now: Date): string {
  let offset = START_HOUR - now.getUTCHours()
  // Zones only reach back to UTC-12; the same wall time a day later is UTC+11.
  if (offset < -12) offset += 24
  if (offset === 0) return "UTC"
  // Etc zones count the other way round: Etc/GMT+5 is UTC-5.
  return offset < 0 ? `Etc/GMT+${-offset}` : `Etc/GMT-${offset}`
}

/** The calendar day (YYYY-MM-DD) in `timeZone` at `now`. */
export function dayIn(timeZone: string, now = new Date()): string {
  return new Intl.DateTimeFormat("en-CA", { timeZone }).format(now)
}

/**
 * This run's zone. playwright.config.ts asks first, before any worker starts; the workers inherit
 * the answer through the environment, so they all agree even if the hour changes meanwhile.
 */
export function runTimeZone(): string {
  return (process.env.E2E_TIME_ZONE ??= steadyTimeZone(new Date()))
}

/** How far this run's zone is ahead of UTC, in ms (Etc zones have whole hours and no summer time). */
export function zoneOffset(): number {
  const sign = /^Etc\/GMT([+-]\d+)$/.exec(runTimeZone())
  return sign ? -Number(sign[1]) * 3_600_000 : 0
}
