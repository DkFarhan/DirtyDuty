"use client"

import { useId, useState } from "react"
import { BIRTH_MONTH_MESSAGE } from "@/lib/auth/api"
import { formatMonthLong } from "@/lib/datetime"
import type { BirthMonth } from "@/lib/auth/auth-context"

export type BirthMonthChoice = { month: string; year: string }
export const NO_BIRTH_MONTH: BirthMonthChoice = { month: "", year: "" }

const MONTHS = Array.from({ length: 12 }, (_, index) =>
  formatMonthLong(new Date(Date.UTC(2000, index, 1)), "UTC"),
)
/** As far back as the server accepts. */
const OLDEST_AGE = 120

/** What to send, or null while it isn't a month that has already begun (which the server refuses). */
export function toBirthMonth(choice: BirthMonthChoice, now = new Date()): BirthMonth | null {
  const month = Number(choice.month)
  const year = Number(choice.year)
  if (!month || !year) return null
  const inFuture =
    year > now.getUTCFullYear() || (year === now.getUTCFullYear() && month > now.getUTCMonth() + 1)
  return inFuture ? null : { month, year }
}

/** "When were you born?": two selects, styled by the form they are in. Says nothing about why. */
export function BirthMonthFields({
  value,
  onChange,
  error,
  classNames,
}: {
  value: BirthMonthChoice
  onChange: (value: BirthMonthChoice) => void
  error: string | null
  classNames: { group: string; legend: string; select: string; error: string }
}) {
  const id = useId()
  const errorId = `${id}-error`
  const [thisYear] = useState(() => new Date().getUTCFullYear())
  const select = (part: keyof BirthMonthChoice) => ({
    "aria-describedby": error ? errorId : undefined,
    "aria-invalid": error ? true : undefined,
    "aria-required": true,
    // Not offered for the browser to remember.
    autoComplete: "off",
    className: classNames.select,
    onChange: (event: React.ChangeEvent<HTMLSelectElement>) =>
      onChange({ ...value, [part]: event.target.value }),
    required: true,
    value: value[part],
  })
  return (
    <fieldset className={classNames.group}>
      <legend className={classNames.legend}>When were you born?</legend>
      <div className="mt-[7px] grid grid-cols-2 gap-3">
        <select aria-label="Month" {...select("month")}>
          <option value="">Month</option>
          {MONTHS.map((name, index) => (
            <option key={name} value={index + 1}>
              {name}
            </option>
          ))}
        </select>
        <select aria-label="Year" {...select("year")}>
          <option value="">Year</option>
          {Array.from({ length: OLDEST_AGE + 1 }, (_, index) => thisYear - index).map((year) => (
            <option key={year} value={year}>
              {year}
            </option>
          ))}
        </select>
      </div>
      {error && (
        <p className={classNames.error} id={errorId}>
          {error}
        </p>
      )}
    </fieldset>
  )
}

export { BIRTH_MONTH_MESSAGE }
