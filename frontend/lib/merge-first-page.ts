type Page<T> = { items: T[]; nextCursor: string | null }

/**
 * The list after reading its first page again: what was loaded before stays below it, unless so
 * much arrived meanwhile that the two no longer meet, in which case it starts again from the page.
 */
export function mergeFirstPage<T extends { id: string }>(current: Page<T>, page: Page<T>): Page<T> {
  const last = page.items.at(-1)
  const meets = last ? current.items.findIndex((item) => item.id === last.id) : -1
  if (!page.nextCursor || meets < 0) return { items: page.items, nextCursor: page.nextCursor }
  // One delivered again (its group came apart) moves to the top: its old place goes.
  const moved = new Set(page.items.map((item) => item.id))
  return {
    items: [...page.items, ...current.items.slice(meets + 1).filter((item) => !moved.has(item.id))],
    nextCursor: current.items.length > meets + 1 ? current.nextCursor : page.nextCursor,
  }
}
