"use client"

import { useEffect, useRef } from "react"
import { openSheetEntry } from "@/lib/sheet-history"

/**
 * While {@link open}, Back (Android or the browser) closes this sheet instead of leaving the
 * screen (F56). Every sheet uses this one mechanism; see lib/sheet-history.ts.
 */
export function useBackCloses(open: boolean, onClose: () => void) {
  const onCloseRef = useRef(onClose)
  onCloseRef.current = onClose
  useEffect(() => {
    if (!open) return
    return openSheetEntry(() => onCloseRef.current())
  }, [open])
}
