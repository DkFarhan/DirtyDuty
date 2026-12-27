import { notFound } from "next/navigation"
import { isDesignPreviewEnabled } from "../preview-access"
import { ProgressKit } from "./progress-kit"

export const dynamic = "force-dynamic"

export default function ProgressKitPreviewPage() {
  if (!isDesignPreviewEnabled()) notFound()

  return <ProgressKit />
}
