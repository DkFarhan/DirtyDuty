"use client"

import { useCallback, useEffect, useRef, useState } from "react"
import { createPortal } from "react-dom"
import { Check, Copy, Link2, QrCode, RotateCcw, Share, X } from "lucide-react"
import { QRCodeSVG } from "qrcode.react"
import { householdApi, type Household, type HouseholdInviteLink } from "@/lib/household/api"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { useDialogFocus } from "./use-dialog-focus"
import householdStyles from "./redesign/household-screen-view.module.css"

type InviteHousemateDialogProps = {
  household: Household
  open: boolean
  onOpenChange: (open: boolean) => void
  theme?: "dark" | "light"
  /** Where the link comes from. The real API unless a design preview passes fixtures. */
  linkSource?: InviteLinkSource
}

export type InviteLinkSource = {
  inviteLink: (householdId: string) => Promise<HouseholdInviteLink>
  resetInviteLink: (householdId: string) => Promise<HouseholdInviteLink>
}

type LinkState =
  { status: "loading" } | { status: "error" } | { status: "ready"; url: string; token: string }

type View = "link" | "qr" | "reset-confirm"

const COPIED_MS = 1800

/** The link as people should see and share it: on this app's own origin. */
function shareableUrl(token: string) {
  return `${window.location.origin}/join/${token}`
}

function displayUrl(url: string) {
  return url.replace(/^https?:\/\//, "")
}

/**
 * The household's one reusable invite link (Figma "Invite sheet"). Every member can copy, share
 * or show it as a QR code; owners and admins can also reset it (after confirming). The QR code is
 * drawn on the device: the link never goes to a third-party service.
 */
export function InviteHousemateDialog({
  household,
  open,
  onOpenChange,
  theme = "light",
  linkSource = householdApi,
}: InviteHousemateDialogProps) {
  const [link, setLink] = useState<LinkState>({ status: "loading" })
  const [view, setView] = useState<View>("link")
  const [copied, setCopied] = useState(false)
  const [resetDone, setResetDone] = useState(false)
  const [resetting, setResetting] = useState(false)
  const [notice, setNotice] = useState<string | null>(null)
  // Copying failed: show the whole link so it can be selected by hand.
  const [manualCopy, setManualCopy] = useState(false)
  const dialogRef = useRef<HTMLElement>(null)
  // Link GETs: only the latest one may set the link.
  const requestSequence = useRef(0)
  // Resets are tracked on their own, so a reload never makes a reset look stale. Each opening
  // (and each household shown) gets a new id; each reset gets a new id; and a reset that
  // settles for an earlier opening or after a newer reset started is counted, so the reset in
  // progress knows the server's link may have moved under it.
  const opening = useRef(0)
  const latestReset = useRef(0)
  const staleResetsSettled = useRef(0)
  // Where the dialog is now, for a reset that settles after it was closed or reopened.
  const current = useRef({ open, householdId: household.id })
  useEffect(() => {
    current.current = { open, householdId: household.id }
  })
  const canReset = household.currentUserRole === "OWNER" || household.currentUserRole === "ADMIN"
  const close = useCallback(() => onOpenChange(false), [onOpenChange])

  const loadLink = useCallback(async () => {
    const requestId = ++requestSequence.current
    setLink({ status: "loading" })
    try {
      const result = await linkSource.inviteLink(household.id)
      if (requestId !== requestSequence.current) return
      setLink({ status: "ready", url: shareableUrl(result.token), token: result.token })
    } catch {
      if (requestId === requestSequence.current) setLink({ status: "error" })
    }
  }, [household.id, linkSource])

  useRetryOnReturn(open && link.status === "error", loadLink)

  useEffect(() => {
    if (!open) return
    opening.current += 1
    setView("link")
    setCopied(false)
    setResetDone(false)
    setResetting(false)
    setNotice(null)
    setManualCopy(false)
    void loadLink()
    return () => {
      requestSequence.current += 1
    }
  }, [loadLink, open])

  useEffect(() => {
    if (!open) return
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = "hidden"
    return () => {
      document.body.style.overflow = previousOverflow
    }
  }, [open])

  useDialogFocus(dialogRef, open, () => {
    if (view === "reset-confirm") setView("link")
    else close()
  })

  useEffect(() => {
    if (!copied) return
    const timeout = window.setTimeout(() => setCopied(false), COPIED_MS)
    return () => window.clearTimeout(timeout)
  }, [copied])

  const url = link.status === "ready" ? link.url : null

  const copyLink = async () => {
    if (!url) return
    setNotice(null)
    try {
      await navigator.clipboard.writeText(url)
      setResetDone(false)
      setManualCopy(false)
      setCopied(true)
    } catch {
      // Show the full link (from the QR view too) so it can be selected and copied by hand.
      setCopied(false)
      setManualCopy(true)
      setView("link")
      setNotice("Copy isn’t available here. Select the link to copy it.")
    }
  }

  const shareLink = async () => {
    if (!url) return
    if (typeof navigator.share === "function") {
      try {
        await navigator.share({
          title: `Join ${household.name} on DirtyDuty`,
          text: `Join ${household.name} on DirtyDuty`,
          url,
        })
        return
      } catch (cause) {
        // Closing the share sheet is not an error; anything else falls back to copying.
        if (cause instanceof DOMException && cause.name === "AbortError") return
      }
    }
    await copyLink()
  }

  const resetLink = async () => {
    if (resetting) return
    const resetId = ++latestReset.current
    const openingId = opening.current
    const staleBefore = staleResetsSettled.current
    const householdId = household.id
    setResetting(true)
    setNotice(null)
    let token: string | null
    try {
      const result = await linkSource.resetInviteLink(householdId)
      token = typeof result?.token === "string" && result.token ? result.token : null
    } catch {
      token = null
    }
    const showingThisHousehold = current.current.open && current.current.householdId === householdId
    const latest = resetId === latestReset.current
    if (!latest || openingId !== opening.current) {
      // An earlier reset: its answer belongs to an opening (or a reset) that has moved on. It
      // may still have committed after the link shown now was loaded, so ask the server for the
      // current link rather than trusting either. It never clears a newer reset's pending state.
      staleResetsSettled.current += 1
      if (latest) setResetting(false)
      if (showingThisHousehold) void loadLink()
      return
    }
    setResetting(false)
    setCopied(false)
    setManualCopy(false)
    setView("link")
    if (token && staleResetsSettled.current === staleBefore) {
      requestSequence.current += 1
      setLink({ status: "ready", url: shareableUrl(token), token })
      setResetDone(true)
      return
    }
    if (token) {
      // An earlier reset settled while this one ran; whichever committed last is the link now.
      setResetDone(true)
      void loadLink()
      return
    }
    // The server may have reset the link even though the answer didn't arrive: fetch the link
    // that works now, with Copy and Share disabled until it's here.
    setResetDone(false)
    setNotice("Couldn’t confirm the reset. Showing the household’s current link.")
    void loadLink()
  }

  if (!open) return null

  const themeClass = theme === "dark" ? householdStyles.darkTheme : householdStyles.lightTheme
  const loading = link.status === "loading"

  return createPortal(
    <div className={householdStyles.dialogBackdrop} onClick={close}>
      <section
        aria-describedby="invite-housemate-description"
        aria-labelledby="invite-housemate-title"
        aria-modal="true"
        className={`${householdStyles.dialogSheet} ${householdStyles.inviteLinkSheet} ${themeClass}`}
        data-invite-view={link.status === "ready" ? view : link.status}
        onClick={(event) => event.stopPropagation()}
        ref={dialogRef}
        role="dialog"
      >
        <span aria-hidden="true" className={householdStyles.sheetHandle} />
        <button
          aria-label="Close invite sheet"
          className={householdStyles.sheetClose}
          onClick={close}
          type="button"
        >
          <X aria-hidden="true" size={20} />
        </button>
        <div className={householdStyles.inviteHeading}>
          <p className={householdStyles.sheetEyebrow}>Invite link</p>
          <h2 className={householdStyles.sheetTitle} id="invite-housemate-title">
            {view === "reset-confirm" ? "Reset the invite link?" : "Invite a housemate."}
          </h2>
        </div>
        <p className={householdStyles.inviteDescription} id="invite-housemate-description">
          {view === "reset-confirm"
            ? `The current link stops working right away. Everyone already in ${household.name} stays, and you’ll get a new link to share.`
            : view === "qr" && url
              ? "Point a phone camera at the code to open the invite."
              : `Anyone with this link can join ${household.name}.`}
        </p>

        {link.status === "error" ? (
          <>
            <div
              className={`${householdStyles.inviteErrorNotice} ${householdStyles.inviteLinkError}`}
              role="alert"
            >
              <strong>Couldn’t load the invite link.</strong>
              Check your connection and try again.
            </div>
            <button
              className={`${householdStyles.primaryButton} ${householdStyles.inviteAction}`}
              onClick={() => void loadLink()}
              type="button"
            >
              Try again
            </button>
          </>
        ) : view === "reset-confirm" ? (
          <div className={householdStyles.inviteConfirmButtons}>
            <button
              className={householdStyles.secondaryButton}
              disabled={resetting}
              onClick={() => setView("link")}
              type="button"
            >
              Cancel
            </button>
            <button
              className={householdStyles.dangerButton}
              disabled={resetting}
              onClick={() => void resetLink()}
              type="button"
            >
              {resetting ? "Resetting…" : "Reset link"}
            </button>
          </div>
        ) : view === "qr" && url ? (
          <>
            <div className={householdStyles.inviteQrWrap}>
              <div className={householdStyles.inviteQrCard}>
                <QRCodeSVG
                  aria-label={`QR code for the ${household.name} invite link`}
                  bgColor="#ffffff"
                  fgColor="#061923"
                  level="M"
                  role="img"
                  size={184}
                  value={url}
                />
              </div>
              <p className={householdStyles.inviteQrName}>{household.name}</p>
            </div>
            {copied && (
              <p className={householdStyles.inviteHint} role="status">
                Link copied. Paste it anywhere to share.
              </p>
            )}
            <div className={householdStyles.inviteActions}>
              <button
                className={`${householdStyles.primaryButton} ${householdStyles.inviteAction}`}
                onClick={() => void shareLink()}
                type="button"
              >
                <Share aria-hidden="true" size={16} />
                Share link
              </button>
              <button
                className={`${householdStyles.secondaryFullButton} ${householdStyles.inviteAction}`}
                onClick={() => setView("link")}
                type="button"
              >
                <Link2 aria-hidden="true" size={16} />
                Show link
              </button>
            </div>
          </>
        ) : (
          <>
            <div
              className={householdStyles.inviteLinkPanel}
              data-manual-copy={manualCopy ? "true" : undefined}
            >
              <span className={householdStyles.inviteLinkText}>
                <Link2 aria-hidden="true" size={15} />
                {url ? (
                  <code title={url}>{displayUrl(url)}</code>
                ) : (
                  <span aria-hidden="true" className={householdStyles.inviteLinkSkeleton} />
                )}
              </span>
              <button
                aria-label={copied ? "Invite link copied" : "Copy invite link"}
                data-copied={copied ? "true" : undefined}
                disabled={!url}
                onClick={() => void copyLink()}
                type="button"
              >
                {copied ? (
                  <Check aria-hidden="true" size={16} />
                ) : (
                  <Copy aria-hidden="true" size={16} />
                )}
                {copied ? "Copied" : "Copy"}
              </button>
            </div>
            {notice ? (
              <p className={householdStyles.dialogError} role="alert">
                {notice}
              </p>
            ) : resetDone ? (
              <p className={householdStyles.inviteSuccess} role="status">
                <Check aria-hidden="true" size={14} />
                New link ready. The old link no longer works.
              </p>
            ) : (
              <p className={householdStyles.inviteHint} role={copied ? "status" : undefined}>
                {loading
                  ? "Getting the household link…"
                  : copied
                    ? "Link copied. Paste it anywhere to share."
                    : "Works until an owner or admin resets it."}
              </p>
            )}
            <div className={householdStyles.inviteActions}>
              <button
                className={`${householdStyles.primaryButton} ${householdStyles.inviteAction}`}
                disabled={!url}
                onClick={() => void shareLink()}
                type="button"
              >
                <Share aria-hidden="true" size={16} />
                Share link
              </button>
              <button
                className={`${householdStyles.secondaryFullButton} ${householdStyles.inviteAction}`}
                disabled={!url}
                onClick={() => setView("qr")}
                type="button"
              >
                <QrCode aria-hidden="true" size={16} />
                Show QR code
              </button>
              {canReset && (
                <button
                  className={`${householdStyles.textButton} ${householdStyles.inviteResetButton}`}
                  disabled={!url}
                  onClick={() => setView("reset-confirm")}
                  type="button"
                >
                  <RotateCcw aria-hidden="true" size={15} />
                  Reset link
                </button>
              )}
            </div>
          </>
        )}
      </section>
    </div>,
    document.body,
  )
}
