/** Stands for every list. */
export const ALL_LISTS = "all"

/**
 * My own changes to the lists that are on their way to the server. An answer that was asked for
 * before one of them ended may not know about it, so it must not reach the screen.
 */
export function createOwnChanges() {
  const pending = new Map<string, number>()
  const ended = new Map<string, number>()
  let waiting: (() => void)[] = []
  const add = (counts: Map<string, number>, key: string, by: number) =>
    counts.set(key, (counts.get(key) ?? 0) + by)
  const busy = (listId: string) => (pending.get(listId) ?? 0) > 0

  return {
    /** Runs a change to a list, and what it does to the screen. */
    async during<T>(listId: string, change: () => Promise<T>): Promise<T> {
      const keys = [listId, ALL_LISTS]
      keys.forEach((key) => add(pending, key, 1))
      try {
        return await change()
      } finally {
        keys.forEach((key) => {
          add(pending, key, -1)
          add(ended, key, 1)
        })
        const woken = waiting
        waiting = []
        woken.forEach((wake) => wake())
      }
    },
    /**
     * Asks about a list ({@link ALL_LISTS}: about all) once no change to it is on its way, and
     * again if one was made meanwhile. Null as soon as the answer isn't {@link wanted} any more.
     */
    async ask<T>(listId: string, wanted: () => boolean, question: () => Promise<T>) {
      for (;;) {
        while (busy(listId)) await new Promise<void>((wake) => waiting.push(wake))
        if (!wanted()) return null
        const before = ended.get(listId)
        const undisturbed = () => !busy(listId) && ended.get(listId) === before
        try {
          const answer = await question()
          if (!wanted()) return null
          if (undisturbed()) return answer
        } catch (cause) {
          if (!wanted()) return null
          if (undisturbed()) throw cause
        }
      }
    },
  }
}
