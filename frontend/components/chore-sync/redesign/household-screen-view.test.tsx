// @vitest-environment jsdom

import { act, cleanup, fireEvent, render, screen, waitFor, within } from "@testing-library/react"
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest"
import { useState } from "react"
import { handleSheetPop, initSheetHistory, resetSheetHistory } from "@/lib/sheet-history"
import { createHouseholdPreviewFixture } from "./household-preview-fixtures"
import { HouseholdScreenView, type HouseholdScreenViewProps } from "./household-screen-view"
import sheetStyles from "../occurrence-action-sheet.module.css"

function renderHouseholdView(
  role: "owner-3" | "admin-3" | "member-3" = "admin-3",
  overrides: Partial<HouseholdScreenViewProps> = {},
) {
  const fixture = createHouseholdPreviewFixture(role)
  const onMemberAction = vi.fn()
  const props: HouseholdScreenViewProps = {
    activeDestination: "household",
    busyMemberId: null,
    confirmText: "",
    leaveBusy: false,
    leaveError: null,
    leaveFlow: "closed",
    memberActionError: null,
    onBackToSuccessorSelection: vi.fn(),
    onChangeConfirmText: vi.fn(),
    onCloseLeave: vi.fn(),
    onCloseMemberAction: vi.fn(),
    onConfirmLeave: vi.fn(),
    onConfirmMemberAction: vi.fn(),
    onContinueOwnerLeave: vi.fn(),
    onHouseholdSettings: vi.fn(),
    onManageChores: vi.fn(),
    onMemberAction,
    onNavigate: vi.fn(),
    onOpenActivity: vi.fn(),
    onOpenInvite: vi.fn(),
    onOpenLeave: vi.fn(),
    onRetry: vi.fn(),
    onSelectSuccessor: vi.fn(),
    onToggleMemberMenu: vi.fn(),
    openMemberMenuId: null,
    pendingMemberAction: null,
    selectedNewOwnerId: "",
    theme: "dark",
    viewModel: fixture.viewModel,
    ...overrides,
  }
  const view = render(<HouseholdScreenView {...props} />)
  return { onMemberAction, props, view }
}

afterEach(() => cleanup())

describe("Household screen presentation", () => {
  it("uses shared primary navigation and maps Home to the dashboard destination", () => {
    const onNavigate = vi.fn()
    renderHouseholdView("admin-3", { onNavigate })

    expect(screen.getByRole("navigation", { name: "Primary navigation" })).toBeTruthy()
    expect(screen.getByRole("button", { name: "Household" }).getAttribute("aria-current")).toBe(
      "page",
    )
    fireEvent.click(screen.getByRole("button", { name: "Home" }))
    expect(onNavigate).toHaveBeenCalledWith("dashboard")
  })

  it("shows owner controls only for other eligible members", () => {
    const ownerFixture = createHouseholdPreviewFixture("owner-menu")
    const { onMemberAction } = renderHouseholdView("owner-3", {
      openMemberMenuId: "preview-member",
      viewModel: ownerFixture.viewModel,
    })

    fireEvent.click(screen.getByRole("button", { name: "Promote to admin" }))

    expect(onMemberAction).toHaveBeenCalledWith(
      "promote",
      expect.objectContaining({ userId: "preview-member", role: "MEMBER" }),
    )
    // No ⋯ for the owner's own row (the open member shares the fixture name).
    expect(
      document.querySelector('[data-member-id="preview-owner"] [data-member-action-trigger]'),
    ).toBeNull()
  })

  it("limits admins to ordinary-member removal and hides all member controls from members", () => {
    const adminFixture = createHouseholdPreviewFixture("admin-3")
    const admin = renderHouseholdView("admin-3", {
      openMemberMenuId: "preview-member",
      viewModel: adminFixture.viewModel,
    })
    expect(screen.getByRole("button", { name: "Remove from household" })).toBeTruthy()
    expect(screen.queryByRole("button", { name: "Promote to admin" })).toBeNull()
    expect(screen.queryByRole("button", { name: "Transfer ownership" })).toBeNull()

    cleanup()
    const memberFixture = createHouseholdPreviewFixture("member-3")
    renderHouseholdView("member-3", { viewModel: memberFixture.viewModel })
    expect(screen.queryByRole("button", { name: /Actions for/ })).toBeNull()
    expect(screen.queryByRole("heading", { name: "Manage household" })).toBeNull()
    expect(screen.getByRole("button", { name: "Leave household" })).toBeTruthy()
    expect(admin.onMemberAction).not.toHaveBeenCalled()
  })

  it("keeps stale members visible alongside refresh errors and exposes retry", () => {
    const fixture = createHouseholdPreviewFixture("refresh-error")
    const onRetry = vi.fn()
    renderHouseholdView("admin-3", {
      onRetry,
      viewModel: fixture.viewModel,
    })

    expect(screen.getAllByRole("heading", { name: "Farhan Habib" })).toHaveLength(2)
    expect(screen.getByRole("alert").textContent).toContain("current list is still available")
    fireEvent.click(screen.getByRole("button", { name: "Retry" }))
    expect(onRetry).toHaveBeenCalledOnce()
  })

  it("renders distinct loading, initial-error, and empty states", () => {
    const loading = createHouseholdPreviewFixture("loading")
    const { props } = renderHouseholdView("admin-3", { viewModel: loading.viewModel })
    expect(screen.getByLabelText("Loading household members")).toBeTruthy()

    cleanup()
    const error = createHouseholdPreviewFixture("error")
    renderHouseholdView("admin-3", { viewModel: error.viewModel })
    expect(screen.getByRole("alert").textContent).toContain("Unable to load household members")

    cleanup()
    const empty = createHouseholdPreviewFixture("owner-0")
    renderHouseholdView("owner-3", { viewModel: empty.viewModel })
    expect(screen.getByText("No household members found.")).toBeTruthy()
    expect(props.onRetry).not.toHaveBeenCalled()
  })

  it("uses the approved successor-selection presentation without submitting", () => {
    const onContinueOwnerLeave = vi.fn()
    const onSelectSuccessor = vi.fn()
    renderHouseholdView("owner-3", {
      leaveFlow: "owner-select",
      onContinueOwnerLeave,
      onSelectSuccessor,
    })

    expect(screen.getByRole("heading", { name: "Pass the keys." })).toBeTruthy()
    expect(
      screen.getByText(
        "Choose another active member to take ownership. You will leave 1501 in the next step.",
      ),
    ).toBeTruthy()
    expect(screen.getByText("New owner")).toBeTruthy()
    const continueButton = screen.getByRole("button", { name: "Continue" })
    expect(continueButton.hasAttribute("disabled")).toBe(true)

    fireEvent.click(screen.getByRole("radio", { name: /Salman/ }))
    expect(onSelectSuccessor).toHaveBeenCalledWith("preview-admin")
    expect(onContinueOwnerLeave).not.toHaveBeenCalled()
  })

  it("contains dialog focus, supports Escape, and restores focus to the leave trigger", async () => {
    const { props, view } = renderHouseholdView("member-3")
    const leaveTrigger = screen.getByRole("button", { name: "Leave household" })

    fireEvent.click(leaveTrigger)
    view.rerender(<HouseholdScreenView {...props} leaveFlow="member-confirm" />)

    const dialog = screen.getByRole("dialog", { name: "Leave 1501?" })
    expect(dialog).toBeTruthy()
    await waitFor(() =>
      expect(document.activeElement).toBe(
        within(dialog).getByRole("button", { name: "Close leave household" }),
      ),
    )

    const closeButton = within(dialog).getByRole("button", { name: "Close leave household" })
    const leaveButton = within(dialog).getByRole("button", { name: "Leave household" })
    fireEvent.keyDown(document, { key: "Tab", shiftKey: true })
    expect(document.activeElement).toBe(leaveButton)
    fireEvent.keyDown(document, { key: "Tab" })
    expect(document.activeElement).toBe(closeButton)

    fireEvent.keyDown(document, { key: "Escape" })
    expect(props.onCloseLeave).toHaveBeenCalledOnce()
    view.rerender(<HouseholdScreenView {...props} leaveFlow="closed" />)
    await waitFor(() => expect(document.activeElement).toBe(leaveTrigger))
  })

  it("returns focus to the member action trigger after dismissing its dialog", async () => {
    const fixture = createHouseholdPreviewFixture("admin-3")
    const member = fixture.viewModel.members.find((item) => item.userId === "preview-member")
    if (!member) throw new Error("Expected fixture member")

    const { props, view } = renderHouseholdView("admin-3", {
      openMemberMenuId: member.userId,
      viewModel: fixture.viewModel,
    })
    const removeButton = screen.getByRole("button", { name: "Remove from household" })
    removeButton.focus()
    fireEvent.click(removeButton)
    view.rerender(
      <HouseholdScreenView
        {...props}
        openMemberMenuId={null}
        pendingMemberAction={{ action: "remove", member }}
      />,
    )

    const dialog = screen.getByRole("dialog", { name: /Remove Farhan Habib from/ })
    await waitFor(() =>
      expect(document.activeElement).toBe(
        within(dialog).getByRole("button", { name: "Close member action" }),
      ),
    )
    fireEvent.keyDown(document, { key: "Escape" })
    view.rerender(<HouseholdScreenView {...props} openMemberMenuId={null} />)

    // Owners and admins have a menu for every other member now (Set … as away), so the trigger
    // is found by member id.
    await waitFor(() =>
      expect(document.activeElement).toBe(
        document.querySelector(`[data-member-action-trigger="${member.userId}"]`),
      ),
    )
  })
})

describe("Member action confirm (F69)", () => {
  it("names the action on the button, and Transfer waits for the typed name", () => {
    const fixture = createHouseholdPreviewFixture("owner-3")
    const member = fixture.viewModel.members.find((item) => item.userId === "preview-member")
    if (!member) throw new Error("Expected fixture member")
    const first = member.displayName.split(" ")[0]

    const { props, view } = renderHouseholdView("owner-3", {
      pendingMemberAction: { action: "remove", member },
      viewModel: fixture.viewModel,
    })
    expect(screen.getByRole("button", { name: `Remove ${first}` })).toBeTruthy()

    const householdName = fixture.viewModel.householdName
    view.rerender(
      <HouseholdScreenView {...props} pendingMemberAction={{ action: "transfer", member }} />,
    )
    const confirm = screen.getByRole("button", { name: `Make ${first} owner` })
    expect((confirm as HTMLButtonElement).disabled).toBe(true)
    expect(screen.getByPlaceholderText(`Type ${householdName}`)).toBeTruthy()

    view.rerender(
      <HouseholdScreenView
        {...props}
        confirmText={householdName}
        pendingMemberAction={{ action: "transfer", member }}
      />,
    )
    expect(
      (screen.getByRole("button", { name: `Make ${first} owner` }) as HTMLButtonElement).disabled,
    ).toBe(false)
  })
})

describe("Member actions sheet (F31, F32)", () => {
  // The store's part of sheet history: it starts the model and hands each popstate to it.
  const onPopState = (event: PopStateEvent) => void handleSheetPop(event.state)
  beforeEach(() => {
    resetSheetHistory()
    initSheetHistory()
    window.addEventListener("popstate", onPopState)
  })
  afterEach(() => {
    window.removeEventListener("popstate", onPopState)
    resetSheetHistory()
  })

  /** The Household view with the ⋯ state kept, as the screen keeps it. */
  function renderWithSheet(onMemberAction = vi.fn()) {
    const fixture = createHouseholdPreviewFixture("owner-3")
    const onToggle = vi.fn()
    function Harness() {
      const [openId, setOpenId] = useState<string | null>(null)
      return (
        <HouseholdScreenView
          activeDestination="household"
          busyMemberId={null}
          confirmText=""
          leaveBusy={false}
          leaveError={null}
          leaveFlow="closed"
          memberActionError={null}
          onBackToSuccessorSelection={vi.fn()}
          onChangeConfirmText={vi.fn()}
          onCloseLeave={vi.fn()}
          onCloseMemberAction={vi.fn()}
          onConfirmLeave={vi.fn()}
          onConfirmMemberAction={vi.fn()}
          onContinueOwnerLeave={vi.fn()}
          onHouseholdSettings={vi.fn()}
          onManageChores={vi.fn()}
          onMemberAction={(action, member) => {
            setOpenId(null)
            onMemberAction(action, member)
          }}
          onNavigate={vi.fn()}
          onOpenActivity={vi.fn()}
          onOpenInvite={vi.fn()}
          onOpenLeave={vi.fn()}
          onRetry={vi.fn()}
          onSelectSuccessor={vi.fn()}
          onToggleMemberMenu={(memberId) => {
            onToggle(memberId)
            setOpenId((current) => (current === memberId ? null : memberId))
          }}
          openMemberMenuId={openId}
          pendingMemberAction={null}
          selectedNewOwnerId=""
          theme="dark"
          viewModel={fixture.viewModel}
        />
      )
    }
    render(<Harness />)
    return { onMemberAction, onToggle }
  }

  function openSheetFor(name: string) {
    const trigger = screen.getByRole("button", { name: `Actions for ${name}` })
    fireEvent.click(trigger)
    return { trigger, sheet: screen.getByRole("dialog", { name }) }
  }

  it("opens as a modal bottom sheet in the chore sheet's shell, outside the list", () => {
    renderWithSheet()
    const { trigger, sheet } = openSheetFor("Salman")

    expect(trigger.getAttribute("aria-expanded")).toBe("true")
    expect(trigger.getAttribute("aria-haspopup")).toBe("dialog")
    expect(sheet.getAttribute("aria-modal")).toBe("true")
    expect(sheet.className).toContain(sheetStyles.sheet)
    // Portalled to the body, so it never opens inline under the bottom nav.
    expect(sheet.closest("main")).toBeNull()
    expect(within(sheet).getByRole("button", { name: "Demote to member" })).toBeTruthy()
    expect(within(sheet).getByRole("button", { name: "Transfer ownership" })).toBeTruthy()
    // Coral only for the destructive action.
    const remove = within(sheet).getByRole("button", { name: "Remove from household" })
    expect(remove.className).toContain(sheetStyles.dangerItem)
    expect(
      within(sheet).getByRole("button", { name: "Transfer ownership" }).className,
    ).not.toContain(sheetStyles.dangerItem)
  })

  it("runs the chosen action and closes", () => {
    const { onMemberAction } = renderWithSheet()
    const { sheet } = openSheetFor("Farhan Habib")

    fireEvent.click(within(sheet).getByRole("button", { name: "Promote to admin" }))

    expect(onMemberAction).toHaveBeenCalledWith(
      "promote",
      expect.objectContaining({ userId: "preview-member" }),
    )
    expect(screen.queryByRole("dialog")).toBeNull()
  })

  it("closes on Escape and returns focus to the member's ⋯ button", async () => {
    renderWithSheet()
    const { trigger } = openSheetFor("Salman")

    fireEvent.keyDown(document, { key: "Escape" })

    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull())
    expect(trigger.getAttribute("aria-expanded")).toBe("false")
    await waitFor(() => expect(document.activeElement).toBe(trigger))
  })

  it("Back closes only the sheet", async () => {
    const { onToggle } = renderWithSheet()
    openSheetFor("Salman")
    await waitFor(() => expect(window.history.state?.ddSheet).toBeDefined())

    await act(async () => {
      window.history.back()
    })

    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull())
    expect(onToggle).toHaveBeenLastCalledWith("preview-admin")
    expect(window.history.state?.ddSheet).toBeUndefined()
    // Still on Household.
    expect(screen.getByRole("heading", { level: 1, name: "1501" })).toBeTruthy()
  })
})
