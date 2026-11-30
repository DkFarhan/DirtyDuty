import { notFound } from "next/navigation"
import { ProgressDesignPreview } from "@/components/progress/progress-design-preview"
import { isDesignPreviewEnabled } from "../preview-access"

export const dynamic = "force-dynamic"

export default function ProgressDesignPreviewPage() {
  if (!isDesignPreviewEnabled()) notFound()

  return <ProgressDesignPreview />
}
