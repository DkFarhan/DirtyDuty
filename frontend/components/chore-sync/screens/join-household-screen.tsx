"use client"

import { useState } from "react"
import { useChoreSync } from "@/lib/chore-sync/store"
import { useOptionalJoinLink } from "@/lib/household/join-link-context"
import { parseJoinInput, savePendingLink } from "@/lib/household/pending-link"
import { cn } from "@/lib/utils"
import { ProductLogo } from "@/components/brand/product-logo"
import { ChevronLeftIcon } from "../icons"
import { Info, Link2 } from "lucide-react"
import styles from "./setup-screens.module.css"

const INVALID_LINK_MESSAGE =
  "That doesn’t look like an invite link. Ask a housemate to send you the link."

export function JoinHouseholdScreen() {
  const { navigate } = useChoreSync()
  const joinLink = useOptionalJoinLink()
  const [link, setLink] = useState("")
  const [error, setError] = useState<string | null>(null)

  const handleJoin = () => {
    const input = parseJoinInput(link)
    if (!input) return
    if (input.kind === "invalid") {
      setError(INVALID_LINK_MESSAGE)
      return
    }
    // The link flow shows the household; they confirm on the next screen.
    savePendingLink(input.token, false)
    joinLink?.reload()
    navigate("join-link")
  }

  return (
    <main className={styles.page}>
      <div className={styles.shell}>
        <header className={styles.topBar}>
          <button className={styles.backButton} onClick={() => navigate("welcome")} type="button">
            <ChevronLeftIcon className="h-5 w-5" />
            <span>Back</span>
          </button>
        </header>
        <section className={styles.formContent}>
          <div className={styles.formHeading}>
            <ProductLogo className={styles.logo} themeAware />
            <p className={styles.eyebrow}>Find your people</p>
            <h1 className={styles.title}>Join with an invite link</h1>
            <p className={styles.description}>
              Paste the link a housemate sent you to see the household before you join.
            </p>
          </div>
          <form
            className={styles.formCard}
            noValidate
            onSubmit={(event) => {
              event.preventDefault()
              handleJoin()
            }}
          >
            <label className={styles.field} htmlFor="invite-link">
              Invite link
              <input
                aria-describedby={error ? "invite-link-error" : undefined}
                aria-invalid={error ? true : undefined}
                autoCapitalize="off"
                autoComplete="off"
                autoCorrect="off"
                className={cn(styles.input, styles.linkOrCodeInput)}
                id="invite-link"
                inputMode="url"
                onChange={(event) => {
                  setLink(event.target.value)
                  setError(null)
                }}
                placeholder="Paste the link a housemate sent you"
                spellCheck={false}
                value={link}
              />
            </label>
            {error && (
              <p className={styles.error} id="invite-link-error" role="alert">
                {error}
              </p>
            )}
            <div className={styles.infoNote}>
              <Info aria-hidden="true" size={18} />
              <p>Anyone in the household can share the invite link with you.</p>
            </div>
            <button className={styles.primaryButton} disabled={!link.trim()} type="submit">
              Join Household
              <Link2 aria-hidden="true" size={17} />
            </button>
          </form>
        </section>
      </div>
    </main>
  )
}
