import { api } from "@/lib/auth/api"
import type { NotificationStyle } from "@/lib/notifications/api"
import type { ReminderMode } from "./chores"

export type Household = {
  id: string
  name: string
  timezone: string
  currentUserRole: string
  createdAt: string
}

export type HouseholdSettings = Household & {
  description: string | null
  notificationStyle: NotificationStyle
  /** The reminder level new chores get (E13). Absent from older responses. */
  defaultReminderMode?: ReminderMode
  /** Whether Progress is on here (the Wall of Shame card only shows then). Absent from older responses. */
  progressEnabled?: boolean
  /** The Wall of Shame (off by default; owners and admins change it). Absent from older responses. */
  wallOfShameEnabled?: boolean
}

export type CreateHouseholdInput = {
  name: string
  timezone: string
  description?: string | null
}

export type HouseholdInvitation = {
  inviteCode: string
  expiresAt: string
}

export type HouseholdInvitationSummary = {
  id: string
  createdAt: string
  expiresAt: string | null
  status: "ACTIVE" | "USED" | "REVOKED" | "EXPIRED"
  createdByDisplayName: string | null
  roleToAssign: "OWNER" | "ADMIN" | "MEMBER"
}

export type DeleteHouseholdRequest = {
  householdName: string
  password: string
}

export type HouseholdMemberDTO = {
  userId: string
  displayName: string
  role: string
  joinedAt: string
  assignedThisWeek: number
  completedThisWeek: number
  /** Their current or upcoming away period (Away mode), inclusive household dates. */
  awayStartsOn?: string | null
  awayEndsOn?: string | null
}

/** The household's reusable invite link; every active member gets the same one. */
export type HouseholdInviteLink = {
  url: string
  token: string
}

/** What a household link shows before joining: only the name and the active member count. */
export type HouseholdLinkPreview = {
  householdName: string
  activeMemberCount: number
  /** Signed in only: whether you're already an active member. */
  alreadyMember?: boolean
  /** Only when {@link alreadyMember}: the household to open. */
  householdId?: string
}

export type HouseholdLinkJoinResult = {
  household: Household
  alreadyMember: boolean
}

export type HouseholdMemberRemovalResponse = {
  message: string
  pausedScheduleCount: number
}

export const householdApi = {
  list: () => api.get<Household[]>("/api/households"),
  create: (input: CreateHouseholdInput) => api.post<Household>("/api/households", input),
  join: (inviteCode: string) => api.post<Household>("/api/households/join", { inviteCode }),
  inviteLink: (householdId: string) =>
    api.get<HouseholdInviteLink>(`/api/households/${encodeURIComponent(householdId)}/invite-link`),
  /** Owners and admins: the old link stops working at once. Nobody is removed. */
  resetInviteLink: (householdId: string) =>
    api.post<HouseholdInviteLink>(
      `/api/households/${encodeURIComponent(householdId)}/invite-link/reset`,
    ),
  /** Public. The token goes in the body so it stays out of request logs. */
  previewLink: (token: string) =>
    api.post<HouseholdLinkPreview>("/api/household-links/preview", { token }),
  joinByLink: (token: string) =>
    api.post<HouseholdLinkJoinResult>("/api/household-links/join", { token }),
  createInvitation: (householdId: string) =>
    api.post<HouseholdInvitation>(`/api/households/${encodeURIComponent(householdId)}/invitations`),
  listInvitations: (householdId: string) =>
    api.get<HouseholdInvitationSummary[]>(
      `/api/households/${encodeURIComponent(householdId)}/invitations`,
    ),
  revokeInvitation: (householdId: string, invitationId: string) =>
    api.delete<void>(
      `/api/households/${encodeURIComponent(householdId)}/invitations/${encodeURIComponent(invitationId)}`,
    ),
  deleteHousehold: (householdId: string, input: DeleteHouseholdRequest) =>
    api.delete<void>(`/api/households/${encodeURIComponent(householdId)}`, input),
  members: (householdId: string) =>
    api.get<HouseholdMemberDTO[]>(`/api/households/${encodeURIComponent(householdId)}/members`),
  updateMemberRole: (householdId: string, userId: string, role: "OWNER" | "ADMIN" | "MEMBER") =>
    api.put<void>(
      `/api/households/${encodeURIComponent(householdId)}/members/${encodeURIComponent(userId)}/role`,
      { role },
    ),
  removeMember: (householdId: string, userId: string) =>
    api.delete<HouseholdMemberRemovalResponse>(
      `/api/households/${encodeURIComponent(householdId)}/members/${encodeURIComponent(userId)}`,
    ),
  transferOwnership: (householdId: string, userId: string) =>
    api.post<void>(
      `/api/households/${encodeURIComponent(householdId)}/members/${encodeURIComponent(userId)}/transfer-ownership`,
    ),
  settings: (householdId: string) =>
    api.get<HouseholdSettings>(`/api/households/${encodeURIComponent(householdId)}/settings`),
  updateSettings: (
    householdId: string,
    input: Pick<HouseholdSettings, "name" | "description" | "timezone">,
  ) =>
    api.put<HouseholdSettings>(
      `/api/households/${encodeURIComponent(householdId)}/settings`,
      input,
    ),
  /** Owners and admins: the reminder level new chores get (E13). Existing chores keep theirs. */
  updateReminders: (householdId: string, defaultReminderMode: ReminderMode) =>
    api.put<HouseholdSettings>(
      `/api/households/${encodeURIComponent(householdId)}/settings/reminders`,
      { defaultReminderMode },
    ),
  /** Owners and admins: switches the Wall of Shame on or off (404 while Progress is off). */
  updateWallOfShame: (householdId: string, enabled: boolean) =>
    api.put<HouseholdSettings>(
      `/api/households/${encodeURIComponent(householdId)}/settings/wall-of-shame`,
      { enabled },
    ),
  leave: (householdId: string, newOwnerUserId?: string) =>
    api.post<void>(
      `/api/households/${encodeURIComponent(householdId)}/leave`,
      newOwnerUserId ? { newOwnerUserId } : undefined,
    ),
}
