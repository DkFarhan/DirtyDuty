import { ProductLogo } from "@/components/brand/product-logo"
import { LegalDocumentBackLink } from "@/components/chore-sync/legal-document-back-link"
import { ThemeProvider } from "@/components/theme/theme-provider"
import styles from "./legal-document-layout.module.css"

export type LegalDocumentSectionLink = {
  id: string
  label: string
}

type LegalDocumentLayoutProps = {
  title: "DirtyDuty Terms of Service" | "DirtyDuty Privacy Policy"
  eyebrow: "LEGAL DOCUMENTS" | "PRIVACY"
  effectiveDate: string
  children: React.ReactNode
}

export function LegalDocumentLayout({
  title,
  eyebrow,
  effectiveDate,
  children,
}: LegalDocumentLayoutProps) {
  // Follows the system light/dark setting live, like the app, unless a theme was saved.
  return (
    <ThemeProvider>
      <div className={styles.page}>
        <header className={styles.siteHeader}>
          <div className={styles.headerInner}>
            <div className={styles.headerNav}>
              <LegalDocumentBackLink />
              <ProductLogo className={styles.logo} themeAware />
            </div>
            <div className={styles.headerCopy}>
              <p className={styles.eyebrow}>{eyebrow}</p>
              <h1 className={styles.title}>{title}</h1>
              <p className={styles.effectiveDate}>Effective date: {effectiveDate}</p>
            </div>
          </div>
        </header>
        {children}
      </div>
    </ThemeProvider>
  )
}

export function LegalDocumentContents({ sections }: { sections: LegalDocumentSectionLink[] }) {
  return (
    <nav aria-label="On this page" className={styles.contents}>
      <details>
        <summary>On this page</summary>
        <ul>
          {sections.map(({ id, label }) => (
            <li key={id}>
              <a href={`#${id}`}>{label}</a>
            </li>
          ))}
        </ul>
      </details>
    </nav>
  )
}

export function LegalSection({
  id,
  title,
  children,
}: {
  id: string
  title: string
  children: React.ReactNode
}) {
  return (
    <section aria-labelledby={id} className={styles.section}>
      <h2 id={id}>{title}</h2>
      <div className={styles.sectionBody}>{children}</div>
    </section>
  )
}

/**
 * A normal table from 600px up. On smaller screens each row is a block with its column labels; the
 * roles keep it a table for screen readers there, which the changed display would otherwise undo.
 */
export function LegalTable({ columns, rows }: { columns: string[]; rows: string[][] }) {
  return (
    <table className={styles.table} role="table">
      <thead role="rowgroup">
        <tr role="row">
          {columns.map((column) => (
            <th key={column} role="columnheader" scope="col">
              {column}
            </th>
          ))}
        </tr>
      </thead>
      <tbody role="rowgroup">
        {rows.map(([heading, ...cells]) => (
          <tr key={heading} role="row">
            <th data-label={columns[0]} role="rowheader" scope="row">
              {heading}
            </th>
            {cells.map((cell, index) => (
              <td data-label={columns[index + 1]} key={columns[index + 1]} role="cell">
                {cell}
              </td>
            ))}
          </tr>
        ))}
      </tbody>
    </table>
  )
}
