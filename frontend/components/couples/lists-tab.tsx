import { Check, Ellipsis, List, Plus, ShoppingCart } from "lucide-react"
import type { ListItem, Scene } from "./list-story"
import styles from "./lists-tab.module.css"

/**
 * The Board's Lists tab as the app draws it (components/chore-sync/board/board-lists-view.tsx):
 * the same words, icons and order, in the dark theme. Only a picture: nothing in it works.
 */
export function ListsTab({ scene }: { scene: Scene }) {
  const { lists, at, typed, undo, bought, items, who } = scene
  return (
    <div className={styles.screen}>
      <div className={styles.status}>
        <b>9:41</b>
        <i />
        <span />
      </div>
      <div className={styles.scroll}>
        <div className={styles.tabs}>
          <span>Posts</span>
          <span className={styles.on}>
            Lists <small>{lists.reduce((sum, list) => sum + list.count, 0)}</small>
          </span>
        </div>
        <div className={styles.switcher}>
          {lists.map((list, index) => (
            <span className={styles.chipWrap} key={list.name}>
              <span className={index === at ? `${styles.chip} ${styles.on}` : styles.chip}>
                {index ? <List /> : <ShoppingCart />}
                {list.name}
                <b>{list.count}</b>
              </span>
              {index > 0 && index === at && <Ellipsis />}
            </span>
          ))}
          <span className={`${styles.chip} ${styles.newList}`} data-tap="new list">
            <Plus />
            List
          </span>
        </div>
        <div className={styles.add}>
          <p>
            {typed ? (
              <span className={styles.typed}>
                {typed}
                <i />
              </span>
            ) : (
              `Add to ${lists[at].name}…`
            )}
            <span className={typed ? styles.plus : `${styles.plus} ${styles.off}`} data-tap="add">
              <Plus strokeWidth={2.4} />
            </span>
          </p>
        </div>
        {undo && (
          <div className={styles.undo} key={undo}>
            <Check strokeWidth={2.4} />
            <span>{undo} bought</span>
            <b>Undo</b>
          </div>
        )}
        {items.length > 0 && (
          <ul key={at}>
            {items.map((item) => (
              <Row item={item} key={item.name} mine={item.by === who} />
            ))}
          </ul>
        )}
        {items.length === 0 && (
          <div className={styles.empty}>
            <b>Nothing on {lists[at].name} yet.</b>
            Add what the house needs; anyone can tick it off.
          </div>
        )}
        {bought.length > 0 && (
          <p className={styles.bought}>
            <Check strokeWidth={2.2} />
            {bought.length} bought today · {bought.join(", ")}
          </p>
        )}
      </div>
    </div>
  )
}

function Row({
  item: { name, by, added, ticked, leaving },
  mine,
}: {
  item: ListItem
  mine: boolean
}) {
  return (
    <li className={`${added ? styles.added : ""} ${leaving ? styles.leaving : ""}`}>
      <i
        className={ticked ? `${styles.check} ${styles.ticked}` : styles.check}
        data-tap={`buy ${name}`}
      >
        {ticked && <Check strokeWidth={2.4} />}
      </i>
      <b>{name}</b>
      {by ? (
        <span className={styles.getting}>
          <u>{by[0]}</u>
          {mine ? "You're getting it" : `${by}'s on it`}
        </span>
      ) : (
        <span className={styles.claim} data-tap={`claim ${name}`}>
          I&apos;ll get it
        </span>
      )}
      <Ellipsis />
    </li>
  )
}
