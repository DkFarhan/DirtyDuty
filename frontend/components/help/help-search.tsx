"use client"

import { useEffect, useRef, useState, type KeyboardEvent } from "react"
import { helpTopic, type HelpAnswer } from "@/lib/help/answers"
import styles from "./help.module.css"

type Search = (text: string) => HelpAnswer[]

/** Searches the answers in the browser as you type. What is typed is never sent anywhere. */
export function HelpSearch({ hint, email }: { hint: string; email: string | null }) {
  const [text, setText] = useState("")
  const [open, setOpen] = useState(false)
  const [search, setSearch] = useState<Search | null>(null)
  const form = useRef<HTMLFormElement>(null)
  const input = useRef<HTMLInputElement>(null)

  // The answers come along when someone is about to search, not with every page.
  const load = () => {
    if (!search) void import("@/lib/help/search").then((m) => setSearch(() => m.searchHelp))
  }

  useEffect(() => {
    // Typed before the page was ready.
    if (input.current?.value) {
      setText(input.current.value)
      void import("@/lib/help/search").then((m) => setSearch(() => m.searchHelp))
    }
    const outside = (event: Event) => {
      if (!form.current?.contains(event.target as Node)) setOpen(false)
    }
    document.addEventListener("pointerdown", outside)
    document.addEventListener("focusin", outside)
    return () => {
      document.removeEventListener("pointerdown", outside)
      document.removeEventListener("focusin", outside)
    }
  }, [])

  const asked = text.trim().length > 1
  const hits = asked && search ? search(text) : []
  const shown = open && asked && search !== null

  const type = (value: string) => {
    load()
    setText(value)
    setOpen(true)
  }

  const onKeyDown = (event: KeyboardEvent) => {
    if (event.key === "Escape" && shown) {
      event.preventDefault()
      // Closed after the focus, which opens it.
      input.current?.focus()
      setOpen(false)
    }
    if (!shown || (event.key !== "ArrowDown" && event.key !== "ArrowUp")) return
    const rows = [...form.current!.querySelectorAll<HTMLElement>("[data-hit]")]
    if (rows.length === 0) return
    event.preventDefault()
    const at = rows.indexOf(document.activeElement as HTMLElement)
    ;(rows[at + (event.key === "ArrowDown" ? 1 : -1)] ?? input.current)?.focus()
  }

  return (
    <form
      className={styles.search}
      onKeyDown={onKeyDown}
      onSubmit={(event) => {
        event.preventDefault()
        form.current?.querySelector<HTMLElement>("[data-hit]")?.click()
      }}
      ref={form}
      role="search"
    >
      <div className={styles.field}>
        <svg aria-hidden="true" className={styles.lens} viewBox="0 0 24 24">
          <circle cx="10.5" cy="10.5" r="6.5" />
          <path d="m15.5 15.5 5 5" />
        </svg>
        <input
          aria-label="Search help"
          autoComplete="off"
          enterKeyHint="search"
          onChange={(event) => type(event.target.value)}
          onFocus={() => {
            load()
            setOpen(true)
          }}
          placeholder={hint}
          ref={input}
          type="search"
          value={text}
        />
      </div>
      <p aria-live="polite" className={styles.srOnly}>
        {shown && (hits.length === 1 ? "1 answer" : `${hits.length || "No"} answers`)}
      </p>
      {shown && (
        // Built new when the answers change: Safari on the iPhone leaves moved rows on the screen.
        <div className={styles.found} key={hits.map((hit) => hit.id).join()}>
          {hits.map((hit) => (
            <a className={styles.hit} data-hit href={`/help/${hit.id}`} key={hit.id}>
              <b>{hit.question}</b>
              <span>{helpTopic(hit.topic).name}</span>
            </a>
          ))}
          {hits.length === 0 && (
            <p>
              Nothing on that yet. Try one word, like{" "}
              {["swap", "streak"].map((word, index) => (
                <span key={word}>
                  {index > 0 && " or "}
                  <button
                    onClick={() => {
                      type(word)
                      input.current?.focus()
                    }}
                    type="button"
                  >
                    {word}
                  </button>
                </span>
              ))}
              {email && (
                <>
                  , or write to <a href={`mailto:${email}`}>{email}</a>
                </>
              )}
              .
            </p>
          )}
        </div>
      )}
    </form>
  )
}
