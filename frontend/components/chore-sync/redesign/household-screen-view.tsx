"use client"

import { memberInitials } from "@/lib/names"
import { useId, useRef, type CSSProperties } from "react"
import { createPortal } from "react-dom"
import {
  ChevronRight,
  Crown,
  History,
  Plane,
  ShieldCheck,
  ShieldMinus,
  UserMinus,
  X,
  type LucideIcon,
} from "lucide-react"
import type { HouseholdMemberDTO } from "@/lib/household/api"
import { useBackCloses } from "../use-back-closes"
import { useDialogFocus } from "../use-dialog-focus"
import sheetStyles from "../occurrence-action-sheet.module.css"
import {
  getMemberActionCopy,
  getMemberActionOptions,
  transferConfirmed,
  type MemberAction,
} from "../member-card"
import { BottomNav } from "../bottom-nav"
import { HeaderProgressRing } from "@/components/progress/header-ring"
import { joinOrderColors } from "@/lib/household/calendar"
import { faceFor } from "@/lib/progress/view-model"
import { whatToDo } from "@/lib/what-to-do"
import styles from "./household-screen-view.module.css"

export type HouseholdVisualTheme = "dark" | "light"
export type HouseholdNavigationDestination =
  "dashboard" | "my-chores" | "board" | "household" | "profile" | "progress"
export type HouseholdViewStatus = "loading" | "loaded" | "error"
export type HouseholdLeaveFlow = "closed" | "member-confirm" | "owner-select" | "owner-confirm"

export interface HouseholdMemberViewModel extends HouseholdMemberDTO {
  isCurrentUser: boolean
  joinedLabel: string
  progressPercent: number
  /** "Away until Sun" while away (or "Away from Fri" before), else null. */
  awayTag?: string | null
}

export interface HouseholdScreenViewModel {
  householdName: string
  currentUserRole: string
  currentUserId: string
  canManage: boolean
  status: HouseholdViewStatus
  errorMessage?: string
  refreshError?: string
  members: HouseholdMemberViewModel[]
}

export interface HouseholdScreenViewProps {
  theme: HouseholdVisualTheme
  phonePreview?: boolean
  viewModel: HouseholdScreenViewModel
  activeDestination: HouseholdNavigationDestination
  openMemberMenuId: string | null
  pendingMemberAction: { action: MemberAction; member: HouseholdMemberDTO } | null
  confirmText: string
  memberActionError: string | null
  busyMemberId: string | null
  leaveFlow: HouseholdLeaveFlow
  selectedNewOwnerId: string
  leaveError: string | null
  leaveBusy: boolean
  onNavigate: (destination: HouseholdNavigationDestination) => void
  onOpenInvite: () => void
  onManageChores: () => void
  onOpenActivity: () => void
  /** The Activity tile's line: the latest event, or undefined while it loads. */
  latestActivity?: string
  onHouseholdSettings: () => void
  onRetry: () => void
  onToggleMemberMenu: (memberId: string) => void
  onMemberAction: (action: MemberAction, member: HouseholdMemberDTO) => void
  onOpenLeave: () => void
  onCloseLeave: () => void
  onBackToSuccessorSelection: () => void
  onSelectSuccessor: (memberId: string) => void
  onContinueOwnerLeave: () => void
  onConfirmLeave: () => void
  onCloseMemberAction: () => void
  onChangeConfirmText: (value: string) => void
  onConfirmMemberAction: () => void
}

/** A home's name longer than this is set smaller, so it doesn't fill the screen. */
const LONG_NAME = 24

function roleTitle(role: string) {
  return role
    .replaceAll("_", " ")
    .toLowerCase()
    .replace(/\b\w/g, (letter) => letter.toUpperCase())
}

function actionRole(role: string): "OWNER" | "ADMIN" | "MEMBER" {
  if (role === "OWNER" || role === "ADMIN") return role
  return "MEMBER"
}

const MEMBER_ACTION_ICONS: Record<MemberAction, LucideIcon> = {
  away: Plane,
  promote: ShieldCheck,
  demote: ShieldMinus,
  transfer: Crown,
  remove: UserMinus,
}

/**
 * A member's actions (F31, F32): a bottom sheet in the chore "⋯" sheet's shell, so it never opens
 * under the bottom nav. Escape and the close button close it, Back closes only the sheet, and focus
 * returns to the member's ⋯ button.
 */
function MemberActionsSheet({
  member,
  currentUserRole,
  theme,
  onAction,
  onClose,
}: {
  member: HouseholdMemberViewModel
  currentUserRole: string
  theme: HouseholdVisualTheme
  onAction: (action: MemberAction, member: HouseholdMemberDTO) => void
  onClose: () => void
}) {
  const dialogRef = useRef<HTMLElement | null>(null)
  const titleId = `${useId()}-member-actions`
  const actions = getMemberActionOptions({
    member,
    currentUserRole: actionRole(currentUserRole),
    isCurrentUser: member.isCurrentUser,
  })
  const open = actions.length > 0

  useBackCloses(open, onClose)
  useDialogFocus(dialogRef, open, onClose, () =>
    document.querySelector<HTMLElement>(`[data-member-action-trigger="${member.userId}"]`),
  )

  if (!open) return null

  const sheet = (
    <div
      className={`${sheetStyles.backdrop} ${theme === "dark" ? sheetStyles.darkTheme : sheetStyles.lightTheme}`}
      onClick={(event) => {
        if (event.target === event.currentTarget) onClose()
      }}
      role="presentation"
    >
      <section
        aria-labelledby={titleId}
        aria-modal="true"
        className={sheetStyles.sheet}
        data-member-sheet={member.userId}
        ref={dialogRef}
        role="dialog"
        tabIndex={-1}
      >
        <span aria-hidden="true" className={sheetStyles.handle} />
        <button aria-label="Close" className={sheetStyles.close} onClick={onClose} type="button">
          <X aria-hidden="true" size={20} />
        </button>
        <p className={sheetStyles.eyebrow}>{roleTitle(member.role)}</p>
        <h2 className={sheetStyles.title} id={titleId}>
          {member.displayName}
        </h2>
        <ul className={sheetStyles.menu}>
          {actions.map((item) => {
            const Icon = MEMBER_ACTION_ICONS[item.action]
            return (
              <li key={item.action}>
                <button
                  className={`${sheetStyles.menuItem} ${item.action === "remove" ? sheetStyles.dangerItem : ""}`}
                  onClick={() => onAction(item.action, member)}
                  type="button"
                >
                  <Icon aria-hidden="true" size={20} />
                  <span className={sheetStyles.menuCopy}>
                    <span>{item.label}</span>
                  </span>
                </button>
              </li>
            )
          })}
        </ul>
      </section>
    </div>
  )
  return typeof document === "undefined" ? sheet : createPortal(sheet, document.body)
}

function MemberRow({
  initials,
  member,
  colorToken,
  viewModel,
  openMemberMenuId,
  onToggleMemberMenu,
}: {
  member: HouseholdMemberViewModel
  /** The member's colour token (lib/household/calendar.ts MEMBER_COLORS). */
  colorToken: string
  /** Avatar letters, two when housemates share an initial (F63). */
  initials?: string
  viewModel: HouseholdScreenViewModel
  openMemberMenuId: string | null
  onToggleMemberMenu: (memberId: string) => void
}) {
  // The member's identity colour (as on Home, Progress and the calendar); their numbers and bar
  // are mint for you and neutral for everyone else (F26).
  const [faceFrom, faceTo] = faceFor(colorToken)
  const hasActions =
    getMemberActionOptions({
      member,
      currentUserRole: actionRole(viewModel.currentUserRole),
      isCurrentUser: member.isCurrentUser,
    }).length > 0

  return (
    <article
      className={`${styles.memberRow} ${member.isCurrentUser ? styles.currentMember : ""}`}
      data-current-user={member.isCurrentUser ? "true" : "false"}
      data-member-id={member.userId}
      data-color={colorToken}
    >
      <div
        aria-hidden="true"
        className={styles.avatarHalo}
        style={{ "--face": faceFrom } as CSSProperties}
      />
      <span
        className={styles.avatarDisc}
        style={{ backgroundImage: `linear-gradient(135deg, ${faceFrom}, ${faceTo})` }}
      >
        {initials ?? (member.displayName.trim().slice(0, 1).toUpperCase() || "?")}
      </span>
      <div className={styles.memberIdentity}>
        <div className={styles.memberNameLine}>
          <h3 className={styles.memberName}>{member.displayName}</h3>
          <span className={styles.roleChip} data-role={member.role}>
            {roleTitle(member.role)}
          </span>
          {member.isCurrentUser && <span className={styles.youChip}>You</span>}
          {member.awayTag && (
            <span className={styles.awayChip} data-testid="member-away-tag">
              <Plane aria-hidden="true" size={12} />
              {member.awayTag}
            </span>
          )}
        </div>
        <p className={styles.joinedLabel}>{member.joinedLabel}</p>
      </div>
      <div className={styles.memberMetric}>
        <p className={styles.memberCount}>
          {member.completedThisWeek} / {member.assignedThisWeek}
        </p>
        <p className={styles.memberPercent}>{member.progressPercent}% this week</p>
      </div>
      {hasActions && (
        <div className={styles.memberActionSlot}>
          <button
            aria-expanded={openMemberMenuId === member.userId}
            aria-haspopup="dialog"
            aria-label={`Actions for ${member.displayName}`}
            className={styles.memberMenuButton}
            data-member-action-trigger={member.userId}
            onClick={() => onToggleMemberMenu(member.userId)}
            type="button"
          >
            <span aria-hidden="true" className={styles.memberMenuGlyph} />
          </button>
        </div>
      )}
      <div
        aria-label={`${member.progressPercent}% of assigned chores completed this week`}
        className={styles.progressRail}
        role="progressbar"
        aria-valuemax={100}
        aria-valuemin={0}
        aria-valuenow={member.progressPercent}
      >
        <span className={styles.progressFill} style={{ width: `${member.progressPercent}%` }} />
      </div>
    </article>
  )
}

function MemberActionSheet({
  memberAction,
  confirmText,
  error,
  busy,
  householdName,
  onCancel,
  onChangeConfirmText,
  onConfirm,
}: {
  memberAction: HouseholdScreenViewProps["pendingMemberAction"]
  confirmText: string
  error: string | null
  busy: boolean
  householdName: string
  onCancel: () => void
  onChangeConfirmText: (value: string) => void
  onConfirm: () => void
}) {
  const dialogRef = useRef<HTMLElement | null>(null)
  useDialogFocus(dialogRef, memberAction !== null, onCancel, () => {
    if (!memberAction) return null
    return (
      Array.from(document.querySelectorAll<HTMLButtonElement>("[data-member-action-trigger]")).find(
        (button) => button.dataset.memberActionTrigger === memberAction.member.userId,
      ) ?? null
    )
  })

  if (!memberAction) return null
  const copy = getMemberActionCopy(memberAction.action, memberAction.member, householdName)
  if (!copy) return null
  const isTransfer = memberAction.action === "transfer"
  const confirmed =
    !isTransfer || transferConfirmed(confirmText, householdName, memberAction.member.displayName)

  return (
    <div className={styles.dialogBackdrop}>
      <section
        aria-labelledby="household-member-action-title"
        aria-modal="true"
        className={styles.dialogSheet}
        role="dialog"
        ref={dialogRef}
        tabIndex={-1}
      >
        <span aria-hidden="true" className={styles.sheetHandle} />
        <button
          aria-label="Close member action"
          className={styles.sheetClose}
          disabled={busy}
          onClick={onCancel}
          type="button"
        >
          <X aria-hidden="true" size={20} />
        </button>
        <p className={styles.sheetEyebrow}>Household access</p>
        <h2 className={styles.sheetTitle} id="household-member-action-title">
          {copy.title}
        </h2>
        <p className={styles.sheetDescription}>{copy.description}</p>
        {isTransfer && (
          <label className={styles.confirmLabel}>
            Type “{householdName}” or “{memberAction.member.displayName}” to confirm
            <input
              autoFocus
              className={styles.confirmInput}
              onChange={(event) => onChangeConfirmText(event.currentTarget.value)}
              placeholder={`Type ${householdName}`}
              type="text"
              value={confirmText}
            />
          </label>
        )}
        {error && (
          <p className={styles.dialogError} role="alert">
            {error}
          </p>
        )}
        <div className={styles.dialogButtons}>
          <button className={styles.secondaryButton} onClick={onCancel} type="button">
            Cancel
          </button>
          <button
            className={
              memberAction.action === "remove" ? styles.dangerButton : styles.primaryButton
            }
            disabled={busy || !confirmed}
            onClick={onConfirm}
            type="button"
          >
            {busy ? "Working…" : copy.confirm}
          </button>
        </div>
      </section>
    </div>
  )
}

function LeaveSheet({ props }: { props: HouseholdScreenViewProps }) {
  const { viewModel } = props
  const dialogRef = useRef<HTMLElement | null>(null)
  useDialogFocus(
    dialogRef,
    props.leaveFlow !== "closed",
    () => {
      if (!props.leaveBusy) props.onCloseLeave()
    },
    () => document.querySelector<HTMLElement>("[data-leave-household-trigger]"),
  )
  if (props.leaveFlow === "closed") return null

  const eligibleMembers = viewModel.members.filter(
    (member) => !member.isCurrentUser && (member.role === "MEMBER" || member.role === "ADMIN"),
  )
  const selectedSuccessor = eligibleMembers.find(
    (member) => member.userId === props.selectedNewOwnerId,
  )

  return (
    <div className={styles.dialogBackdrop}>
      <section
        aria-labelledby="household-leave-title"
        aria-modal="true"
        className={`${styles.dialogSheet} ${
          props.leaveFlow === "owner-select" &&
          viewModel.status === "loaded" &&
          eligibleMembers.length > 0
            ? styles.ownerSelectionSheet
            : ""
        }`}
        role="dialog"
        ref={dialogRef}
        tabIndex={-1}
      >
        <span aria-hidden="true" className={styles.sheetHandle} />
        <button
          aria-label="Close leave household"
          className={styles.sheetClose}
          disabled={props.leaveBusy}
          onClick={props.onCloseLeave}
          type="button"
        >
          <X aria-hidden="true" size={20} />
        </button>
        {props.leaveFlow === "member-confirm" && (
          <>
            <p className={styles.sheetEyebrow}>Leave household</p>
            <h2 className={styles.sheetTitle} id="household-leave-title">
              Leave {viewModel.householdName}?
            </h2>
            <p className={styles.sheetDescription}>
              Your active membership ends. You can rejoin with the household’s invite link. Past
              household activity remains.
            </p>
            {props.leaveError && (
              <p className={styles.dialogError} role="alert">
                {props.leaveError}
              </p>
            )}
            <div className={styles.dialogButtons}>
              <button className={styles.secondaryButton} onClick={props.onCloseLeave} type="button">
                Cancel
              </button>
              <button
                className={styles.dangerButton}
                disabled={props.leaveBusy}
                onClick={props.onConfirmLeave}
                type="button"
              >
                {props.leaveBusy ? "Leaving…" : "Leave household"}
              </button>
            </div>
          </>
        )}
        {props.leaveFlow === "owner-select" && viewModel.status === "loading" && (
          <>
            <p className={styles.sheetEyebrow}>Ownership</p>
            <h2 className={styles.sheetTitle} id="household-leave-title">
              Checking household members
            </h2>
            <p className={styles.sheetDescription}>
              Loading active members who can take ownership…
            </p>
            <button
              className={styles.secondaryFullButton}
              onClick={props.onCloseLeave}
              type="button"
            >
              Cancel
            </button>
          </>
        )}
        {props.leaveFlow === "owner-select" && viewModel.status === "error" && (
          <>
            <p className={styles.sheetEyebrow}>Ownership</p>
            <h2 className={styles.sheetTitle} id="household-leave-title">
              Unable to load household members
            </h2>
            <p className={styles.dialogError} role="alert">
              {viewModel.errorMessage && whatToDo(viewModel.errorMessage)}
            </p>
            <div className={styles.dialogButtons}>
              <button className={styles.secondaryButton} onClick={props.onCloseLeave} type="button">
                Cancel
              </button>
              <button className={styles.primaryButton} onClick={props.onRetry} type="button">
                Try again
              </button>
            </div>
          </>
        )}
        {props.leaveFlow === "owner-select" &&
          viewModel.status === "loaded" &&
          eligibleMembers.length > 0 && (
            <>
              <p className={styles.sheetEyebrow}>Owner · required step</p>
              <h2 className={styles.sheetTitle} id="household-leave-title">
                Pass the keys.
              </h2>
              <p className={styles.sheetDescription}>
                Choose another active member to take ownership. You will leave{" "}
                {viewModel.householdName} in the next step.
              </p>
              <p className={styles.successorLabel}>New owner</p>
              <div className={styles.successorList}>
                {eligibleMembers.map((member) => (
                  <label className={styles.successorOption} key={member.userId}>
                    <input
                      checked={props.selectedNewOwnerId === member.userId}
                      name="new-household-owner"
                      onChange={() => props.onSelectSuccessor(member.userId)}
                      type="radio"
                      value={member.userId}
                    />
                    <span className={styles.successorDetails}>
                      <span className={styles.successorName}>{member.displayName}</span>
                      <span className={styles.successorRole}>{roleTitle(member.role)}</span>
                    </span>
                  </label>
                ))}
              </div>
              <p className={styles.successorHint}>Choose who takes care of this household next.</p>
              {props.leaveError && (
                <p className={styles.dialogError} role="alert">
                  {props.leaveError}
                </p>
              )}
              <div className={styles.dialogButtons}>
                <button
                  className={styles.secondaryButton}
                  onClick={props.onCloseLeave}
                  type="button"
                >
                  Cancel
                </button>
                <button
                  className={styles.primaryButton}
                  disabled={!props.selectedNewOwnerId || props.leaveBusy}
                  onClick={props.onContinueOwnerLeave}
                  type="button"
                >
                  Continue
                </button>
              </div>
            </>
          )}
        {props.leaveFlow === "owner-select" &&
          viewModel.status === "loaded" &&
          eligibleMembers.length === 0 && (
            <>
              <p className={styles.sheetEyebrow}>Ownership</p>
              <h2 className={styles.sheetTitle} id="household-leave-title">
                You’re the only active member
              </h2>
              <p className={styles.sheetDescription}>
                Invite someone to join before leaving, or manage this household in settings.
              </p>
              <div className={styles.dialogStack}>
                <button
                  className={styles.primaryButton}
                  onClick={() => {
                    props.onCloseLeave()
                    props.onOpenInvite()
                  }}
                  type="button"
                >
                  Invite member
                </button>
                <button
                  className={styles.secondaryFullButton}
                  onClick={() => {
                    props.onCloseLeave()
                    props.onHouseholdSettings()
                  }}
                  type="button"
                >
                  Household settings
                </button>
                <button className={styles.textButton} onClick={props.onCloseLeave} type="button">
                  Cancel
                </button>
              </div>
            </>
          )}
        {props.leaveFlow === "owner-confirm" && (
          <>
            <p className={styles.sheetEyebrow}>Confirm ownership change</p>
            <h2 className={styles.sheetTitle} id="household-leave-title">
              Transfer ownership to {selectedSuccessor?.displayName} and leave?
            </h2>
            <p className={styles.sheetDescription}>
              {selectedSuccessor?.displayName} becomes Owner. You leave the household in the same
              action.
            </p>
            {props.leaveError && (
              <p className={styles.dialogError} role="alert">
                {props.leaveError}
              </p>
            )}
            <div className={styles.dialogButtons}>
              <button
                className={styles.secondaryButton}
                disabled={props.leaveBusy}
                onClick={props.onBackToSuccessorSelection}
                type="button"
              >
                Back
              </button>
              <button
                className={styles.dangerButton}
                disabled={props.leaveBusy || !selectedSuccessor}
                onClick={props.onConfirmLeave}
                type="button"
              >
                {props.leaveBusy ? "Leaving…" : "Transfer and leave"}
              </button>
            </div>
          </>
        )}
      </section>
    </div>
  )
}

export function HouseholdScreenView(props: HouseholdScreenViewProps) {
  const { theme, phonePreview = false, viewModel } = props
  const memberColors = joinOrderColors(viewModel.members)
  const initials = memberInitials(viewModel.members)
  return (
    <div
      className={`${styles.screen} ${phonePreview ? styles.phonePreview : ""} ${
        theme === "light" ? styles.lightTheme : styles.darkTheme
      }`}
    >
      <main aria-label="Household" className={styles.scrollContent}>
        <div aria-hidden="true" className={styles.safeAreaSpacer} />
        <header className={styles.householdHeader}>
          <span aria-hidden="true" className={styles.headerReflection} />
          <HeaderProgressRing />
          <p className={styles.householdEyebrow}>Household</p>
          <h1
            className={styles.householdTitle}
            data-long={viewModel.householdName.length > LONG_NAME || undefined}
          >
            {viewModel.householdName}
          </h1>
          <div className={styles.householdMeta}>
            <span>
              {viewModel.status === "loaded"
                ? `${viewModel.members.length} ${
                    viewModel.members.length === 1 ? "member" : "members"
                  }`
                : "Members"}
            </span>
            <span aria-hidden="true" className={styles.metaDivider} />
            <span>{roleTitle(viewModel.currentUserRole)}</span>
          </div>
        </header>

        <section aria-labelledby="household-week-title" className={styles.weekSection}>
          <p className={styles.sectionEyebrow}>This week / your people</p>
          <h2 className={styles.weekTitle} id="household-week-title">
            Everyone’s week.
          </h2>
          <div className={styles.progressLegend}>
            <span>Completed</span>
            <span aria-hidden="true">/</span>
            <span>Assigned</span>
          </div>
          <div className={styles.memberList}>
            {viewModel.status === "loading" && (
              <div
                aria-label="Loading household members"
                className={styles.loadingState}
                role="status"
              >
                {[0, 1, 2].map((item) => (
                  <div className={styles.memberSkeleton} key={item} />
                ))}
              </div>
            )}
            {viewModel.status === "error" && (
              <div className={styles.errorState}>
                <p role="alert">{viewModel.errorMessage ?? "Unable to load household members."}</p>
                <button
                  className={styles.secondaryFullButton}
                  onClick={props.onRetry}
                  type="button"
                >
                  Try again
                </button>
              </div>
            )}
            {viewModel.status === "loaded" && viewModel.refreshError && (
              <div className={styles.refreshNotice} role="alert">
                <p>{viewModel.refreshError}</p>
                <button onClick={props.onRetry} type="button">
                  Retry
                </button>
              </div>
            )}
            {viewModel.status === "loaded" && viewModel.members.length === 0 && (
              <div className={styles.emptyState}>No household members found.</div>
            )}
            {viewModel.status === "loaded" &&
              viewModel.members.map((member) => (
                <MemberRow
                  colorToken={memberColors.get(member.userId) ?? "neutral"}
                  initials={initials.get(member.userId)}
                  key={member.userId}
                  member={member}
                  onToggleMemberMenu={props.onToggleMemberMenu}
                  openMemberMenuId={props.openMemberMenuId}
                  viewModel={viewModel}
                />
              ))}
          </div>
          <p className={styles.progressFootnote}>Each person’s progress on assigned chores.</p>
        </section>

        <section aria-label="Invite housemates" className={styles.inviteSection}>
          <button className={styles.inviteTile} onClick={props.onOpenInvite} type="button">
            <span aria-hidden="true" className={styles.inviteHalo} />
            <span aria-hidden="true" className={styles.invitePlus} />
            <span className={styles.inviteCopy}>
              <strong>Invite housemates</strong>
              <small>Share the household link</small>
            </span>
            <span aria-hidden="true" className={styles.inviteChevron} />
          </button>
        </section>

        {viewModel.canManage && (
          <section
            aria-labelledby="household-management-title"
            className={styles.managementSection}
          >
            <div className={styles.managementHeading}>
              <h2 id="household-management-title">Manage household</h2>
              <span>Admin tools</span>
            </div>
            <div className={styles.managementTiles}>
              <button
                className={styles.managementTile}
                onClick={props.onManageChores}
                type="button"
              >
                <span aria-hidden="true" className={styles.choresIcon} />
                <span aria-hidden="true" className={styles.tileChevron} />
                <strong>Manage chores</strong>
                <small>Create, edit, assign</small>
              </button>
              <button
                className={styles.managementTile}
                onClick={props.onHouseholdSettings}
                type="button"
              >
                <span aria-hidden="true" className={styles.settingsIcon} />
                <span aria-hidden="true" className={styles.tileChevron} />
                <strong>Household settings</strong>
                <small>Home details</small>
              </button>
            </div>
            <button className={styles.activityTile} onClick={props.onOpenActivity} type="button">
              <span aria-hidden="true" className={styles.activityIcon}>
                <History size={19} strokeWidth={2} />
              </span>
              <span className={styles.activityText}>
                <strong>Activity</strong>
                {props.latestActivity === undefined ? (
                  <span aria-hidden="true" className={styles.activityLoading} />
                ) : (
                  <small>{props.latestActivity}</small>
                )}
              </span>
              <ChevronRight aria-hidden="true" size={14} strokeWidth={2.6} />
            </button>
          </section>
        )}

        <section aria-labelledby="household-leave-section-title" className={styles.leaveSection}>
          <div className={styles.leaveHeading}>
            <span aria-hidden="true" className={styles.leaveSymbol} />
            <h2 id="household-leave-section-title">Leave household</h2>
          </div>
          <p className={styles.leaveDescription}>
            {viewModel.currentUserRole === "OWNER"
              ? "Transfer ownership before leaving. Past activity stays."
              : "You’ll lose access to future chores. Past activity stays."}
          </p>
          <button
            className={styles.leaveButton}
            data-leave-household-trigger
            onClick={props.onOpenLeave}
            type="button"
          >
            Leave household
          </button>
          {props.leaveError && props.leaveFlow === "closed" && (
            <p className={styles.dialogError} role="alert">
              {props.leaveError}
            </p>
          )}
        </section>
        <div aria-hidden="true" className={styles.scrollEndPadding} />
      </main>
      <BottomNav
        active={props.activeDestination}
        ariaLabel="Primary navigation"
        navigate={props.onNavigate}
        theme={theme}
      />
      {(() => {
        const sheetMember =
          viewModel.status === "loaded" && props.openMemberMenuId
            ? viewModel.members.find((member) => member.userId === props.openMemberMenuId)
            : undefined
        return sheetMember ? (
          <MemberActionsSheet
            currentUserRole={viewModel.currentUserRole}
            key={sheetMember.userId}
            member={sheetMember}
            onAction={props.onMemberAction}
            onClose={() => props.onToggleMemberMenu(sheetMember.userId)}
            theme={theme}
          />
        ) : null
      })()}
      {props.pendingMemberAction && (
        <MemberActionSheet
          busy={props.busyMemberId === props.pendingMemberAction.member.userId}
          confirmText={props.confirmText}
          error={props.memberActionError}
          householdName={viewModel.householdName}
          memberAction={props.pendingMemberAction}
          onCancel={props.onCloseMemberAction}
          onChangeConfirmText={props.onChangeConfirmText}
          onConfirm={props.onConfirmMemberAction}
        />
      )}
      <LeaveSheet props={props} />
    </div>
  )
}
