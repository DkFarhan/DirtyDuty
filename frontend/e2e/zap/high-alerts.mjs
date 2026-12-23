/* global console, process */
// Fails (exit 1) when the ZAP JSON report has a High-risk alert (riskcode 3).
// Usage: node frontend/e2e/zap/high-alerts.mjs <zap-report.json>
import { readFileSync } from "node:fs"

const report = JSON.parse(readFileSync(process.argv[2], "utf8"))
const alerts = (report.site ?? []).flatMap((site) => site.alerts ?? [])
const counts = { 3: 0, 2: 0, 1: 0, 0: 0 }
for (const alert of alerts) counts[alert.riskcode] = (counts[alert.riskcode] ?? 0) + 1
console.log(
  `ZAP alerts: high ${counts[3]}, medium ${counts[2]}, low ${counts[1]}, info ${counts[0]}`,
)
for (const alert of alerts.filter((a) => a.riskcode === "3")) {
  console.log(
    `::error::ZAP high: ${alert.name} (${alert.pluginid}) on ${alert.instances?.[0]?.uri}`,
  )
}
process.exit(counts[3] > 0 ? 1 : 0)
