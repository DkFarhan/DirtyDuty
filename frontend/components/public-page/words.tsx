export type Said = { title: string; lead: string }

/**
 * A headline and its sentence that change once: the pair that doesn't show ({@link other}) keeps the
 * room for the longer of the two, so nothing below moves.
 */
export function Words({
  now,
  other,
  styles,
}: {
  now: Said
  other: Said
  /** The page's own: `words` (the place both lie in), `title` (as the h1) and `lead`. */
  styles: Readonly<Record<string, string>>
}) {
  return (
    <div className={styles.words}>
      <div>
        <h1>{now.title}</h1>
        <p className={styles.lead}>{now.lead}</p>
      </div>
      <div aria-hidden="true">
        <p className={styles.title}>{other.title}</p>
        <p className={styles.lead}>{other.lead}</p>
      </div>
    </div>
  )
}
