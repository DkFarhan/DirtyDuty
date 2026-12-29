import { getSupportEmail } from "./support-message"

/** The support address inside a sentence; still reads properly when none is set. */
export function LegalContact() {
  const email = getSupportEmail()
  return email ? <a href={`mailto:${email}`}>{email}</a> : "our support address"
}

/** Who to contact, with the address on a line of its own (left out when none is set). */
export function LegalContactBlock({ name }: { name: string }) {
  return (
    <p>
      <span data-nosnippet>{name}</span>
      {getSupportEmail() && (
        <>
          <br />
          <LegalContact />
        </>
      )}
    </p>
  )
}
