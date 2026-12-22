import type { HouseholdMemberDTO } from "@/lib/household/api"
import { firstName } from "@/lib/names"

export type MemberAction = "away" | "promote" | "demote" | "remove" | "transfer"

export function getMemberActionOptions({
  member,
  currentUserRole,
  isCurrentUser,
}: {
  member: HouseholdMemberDTO
  currentUserRole: "OWNER" | "ADMIN" | "MEMBER"
  isCurrentUser: boolean
}) {
  const actions: { label: string; action: MemberAction }[] = []
  const isOwner = currentUserRole === "OWNER"
  const isAdmin = currentUserRole === "ADMIN"

  // Away mode: owners and admins can set it for any member (yours is on Profile).
  if ((isOwner || isAdmin) && !isCurrentUser) {
    actions.push({ label: `Set ${member.displayName} as away`, action: "away" })
  }

  if (isOwner && !isCurrentUser) {
    if (member.role === "MEMBER") {
      actions.push({ label: "Promote to admin", action: "promote" })
      actions.push({ label: "Transfer ownership", action: "transfer" })
      actions.push({ label: "Remove from household", action: "remove" })
    }
    if (member.role === "ADMIN") {
      actions.push({ label: "Demote to member", action: "demote" })
      actions.push({ label: "Transfer ownership", action: "transfer" })
      actions.push({ label: "Remove from household", action: "remove" })
    }
  }

  if (isAdmin && !isCurrentUser && member.role === "MEMBER") {
    actions.push({ label: "Remove from household", action: "remove" })
  }

  return actions
}

/** Transfer is confirmed by typing the household's name or the new owner's name (F69). */
export function transferConfirmed(typed: string, householdName: string, memberName: string) {
  const value = typed.trim()
  return value !== "" && (value === householdName.trim() || value === memberName.trim())
}

export function getMemberActionCopy(
  action: MemberAction,
  member: HouseholdMemberDTO,
  householdName: string,
) {
  switch (action) {
    case "promote":
      return {
        title: `Promote ${member.displayName} to admin?`,
        description: `${firstName(member.displayName)} will be able to manage household members and chores.`,
        confirm: `Make ${firstName(member.displayName)} admin`,
      }
    case "demote":
      return {
        title: `Remove admin access from ${member.displayName}?`,
        description: `${firstName(member.displayName)} will lose admin access.`,
        confirm: "Remove admin access",
      }
    case "remove":
      return {
        title: `Remove ${member.displayName} from ${householdName}?`,
        description: `${firstName(member.displayName)} will lose access to future chores and assignments. Their history will remain.`,
        confirm: `Remove ${firstName(member.displayName)}`,
      }
    case "transfer":
      return {
        title: `Transfer ownership to ${member.displayName}?`,
        description: `${firstName(member.displayName)} will become the new owner. This is permanent and requires confirmation.`,
        confirm: `Make ${firstName(member.displayName)} owner`,
      }
    default:
      return null
  }
}
