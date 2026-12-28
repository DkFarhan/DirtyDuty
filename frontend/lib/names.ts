/**
 * How the app names people in its copy: by first name ("Maya", not "Maya Member"). The full
 * display name is kept for places that must identify someone, such as the member list.
 */

/** The backend's label for someone who has left: kept whole, never shortened to "Former". */
const FORMER_MEMBER = "Former member"

/** Whether this is that label, which needs room for two lines where names get only one. */
export function isFormerMember(name: string) {
  return name.trim() === FORMER_MEMBER
}

/** "Maya" from "Maya Member"; the trimmed name when it has one word; "Someone" when blank. */
export function firstName(name: string | null | undefined) {
  const trimmed = (name ?? "").trim()
  if (trimmed === FORMER_MEMBER) return FORMER_MEMBER
  return trimmed.split(/\s+/)[0] || "Someone"
}

/** "Maya", "Maya and Ben", "Maya, Ben and Adam": first names in a sentence. */
export function joinFirstNames(names: ReadonlyArray<string | null | undefined>) {
  const first = names.map(firstName)
  if (first.length <= 1) return first[0] ?? ""
  return `${first.slice(0, -1).join(", ")} and ${first[first.length - 1]}`
}

/**
 * Each member's avatar letters (F63): one initial ("M"), or two when someone else in the household
 * starts with the same letter: first and last name ("MS", "MK"), else, when those clash too or
 * there's no last name, the first two letters of the first name ("Ma", "Mi").
 */
export function memberInitials(
  members: readonly { userId: string; displayName: string }[],
): Map<string, string> {
  // By code point, not UTF-16 unit, so a letter outside the BMP ("𠮷") isn't split in half.
  const chars = (text: string) => Array.from(text)
  const single = (name: string) => (chars(name.trim())[0] ?? "?").toUpperCase()
  const words = (name: string) => name.trim().split(/\s+/)
  const firstLast = (name: string) => {
    const parts = words(name)
    const last = parts.length > 1 ? parts[parts.length - 1] : ""
    return /^\p{L}/u.test(last) ? `${single(name)}${chars(last)[0].toUpperCase()}` : null
  }
  const firstTwo = (name: string) =>
    `${single(name)}${(chars(words(name)[0])[1] ?? "").toLowerCase()}`
  const counts = <T>(values: T[]) => {
    const map = new Map<T, number>()
    for (const value of values) map.set(value, (map.get(value) ?? 0) + 1)
    return map
  }
  const letters = counts(members.map((member) => single(member.displayName)))
  const result = new Map<string, string>()
  const sharing = members.filter((member) => (letters.get(single(member.displayName)) ?? 0) > 1)
  const pairs = counts(sharing.map((member) => firstLast(member.displayName)))
  for (const member of members) {
    const name = member.displayName
    if ((letters.get(single(name)) ?? 0) < 2) {
      result.set(member.userId, single(name))
      continue
    }
    const pair = firstLast(name)
    result.set(member.userId, pair && (pairs.get(pair) ?? 0) < 2 ? pair : firstTwo(name))
  }
  return result
}
