import type { Locator, Page } from "@playwright/test"
import { API_URL, newPassword, verificationCode } from "../support/api"
import { emailOf, type Home, type Person } from "./home"
import type { Snapshot } from "./story"

/**
 * The help center's guides: what each step says, and the button its ring goes around. Each guide
 * starts from the same sample home (home.ts), whatever the others did.
 *
 * To add one, add an entry here and run `pnpm help:pictures <id>`. For every step the script:
 *   1. runs `go`, if the step starts somewhere else than where the last tap led,
 *   2. finds `tap` (by role and name, as a person would), scrolls to it and takes the picture,
 *   3. taps it for real, or runs `act` (typing), or does nothing (`look`), and goes on.
 * A step without `tap` is a picture without a ring.
 */
export type Step = {
  text: string
  go?: (walk: Walk) => Promise<unknown>
  tap?: (page: Page) => Locator
  /** For a picture without a ring: the part of the screen it is about. */
  show?: (page: Page) => Locator
  /** Instead of a tap: what the person does with it. */
  act?: (target: Locator, walk: Walk) => Promise<unknown>
  /** The ring shows where to look; nothing is tapped. */
  look?: true
  /** The step is about a message that leaves by itself, so don't wait for it to go. */
  toast?: true
}
export type Guide = {
  id: string
  /** "empty" is the app before anyone signed up. */
  home?: Snapshot
  steps: Step[]
}
export type Walk = {
  /** The phone in use now. */
  readonly page: Page
  readonly home: Home
  /** Opens the app at `address` as this person; theirs is the phone in use from here on. */
  open(person: Person | "someone new", address: string): Promise<Page>
}

// ---- Finding things -------------------------------------------------------------------------

const button = (name: string | RegExp) => (page: Page) =>
  page.getByRole("button", { name, exact: true })
/** The first of several, for a chore that comes up again on later days. */
const firstOf = (find: (page: Page) => Locator) => (page: Page) => find(page).first()
const radio = (name: RegExp) => (page: Page) => page.getByRole("radio", { name })
const field = (name: string) => (page: Page) => page.getByRole("textbox", { name, exact: true })
const inSheet = (name: string | RegExp) => (page: Page) =>
  page.getByRole("dialog").getByRole("button", { name, exact: true })
const inPart = (part: string, name: string | RegExp) => (page: Page) =>
  page.getByRole("region", { name: part }).getByRole("button", { name, exact: true })

const type = (text: string) => (target: Locator) => target.fill(text)
/** Typing a name offers suggestions; Enter puts them away and keeps what was typed. */
const typeName = (text: string) => async (target: Locator) => {
  await target.fill(text)
  await target.press("Enter")
}

// ---- Steps that many guides share -----------------------------------------------------------

const openAt = (person: Person, screen: string) => (walk: Walk) =>
  walk.open(person, `/?screen=${screen}`)
const home = (person: Person = "Maya") => openAt(person, "dashboard")

const tab = (name: string, person?: Person): Step => ({
  text: `Tap ${name} at the bottom.`,
  go: home(person),
  tap: (page) => page.getByRole("navigation").getByRole("button", { name: new RegExp(`^${name}`) }),
})
const manageChores: Step[] = [
  tab("Household"),
  { text: "Tap Manage chores.", tap: button(/^Manage chores/) },
]
const notificationSettings: Step[] = [
  { text: "Tap the bell at the top.", go: home(), tap: button(/^Notifications/) },
  { text: "Tap the settings icon.", tap: button("Notification preferences") },
]
const profile = (person?: Person): Step => ({
  text: "Tap your picture at the top.",
  go: home(person),
  tap: button(/^Open profile/),
})
const privacy = (person?: Person): Step[] => [
  profile(person),
  { text: "Tap Privacy & security.", tap: button("Privacy & security") },
]
const savePreferences: Step = {
  text: "Tap Save preferences.",
  tap: button("Save preferences"),
}
const newChore = (title: string) => async (walk: Walk) => {
  const page = await walk.open("Maya", "/?screen=admin")
  await button("Create chore")(page).tap()
  await typeName(title)(field("What needs doing?")(page))
}
const choreMenu = (title: string): Step => ({
  text: "Tap the three dots on your chore.",
  go: home(),
  tap: inPart("Yours today", `More actions for ${title}`),
})
/** The real link is new on every run and names this computer, so the picture shows an example. */
const showExampleLink = async ({ page, home }: Walk) => {
  const link = page.getByRole("dialog").getByText(home.inviteToken)
  await link.evaluate((element, token) => {
    const walker = document.createTreeWalker(element, NodeFilter.SHOW_TEXT)
    while (walker.nextNode()) {
      const { nodeValue } = walker.currentNode
      if (nodeValue?.includes(token)) walker.currentNode.nodeValue = "example.com/join/maple-street"
    }
  }, home.inviteToken)
}
const picture = (id: string, text: string, go: Step["go"], show?: Step["show"]): Guide => ({
  id,
  steps: [{ text, go, show }],
})
const part = (name: string) => (page: Page) => page.getByRole("region", { name, exact: true })

/** Only its dots show, and every made-up password has as many. */
const password = newPassword()

// ---- The guides -----------------------------------------------------------------------------

export const guides: Guide[] = [
  {
    id: "start-a-home",
    home: "empty",
    steps: [
      {
        text: "Tap Get started free.",
        go: (walk) => walk.open("someone new", "/"),
        tap: (page) => page.getByRole("link", { name: "Get started free" }).first(),
      },
      {
        text: "Type your name, email and a password.",
        tap: (page) => page.getByLabel("What should housemates call you?"),
        act: async (name, { page }) => {
          await name.fill("Maya")
          await page.getByLabel("Email").fill(emailOf("Maya"))
          await page.getByLabel("Password", { exact: true }).fill(password)
          await page.getByLabel("Confirm password").fill(password)
          await page.getByLabel("Month").selectOption({ label: "June" })
          await page.getByLabel("Year").selectOption("1995")
          await page.getByRole("checkbox").check()
        },
      },
      { text: "Tap Create account.", tap: button("Create account") },
      {
        text: "Type the code from the email.",
        // The countdown starts when the server says so: show it at its first second.
        go: async ({ page }) => {
          await page.getByLabel("Six-digit code").waitFor()
          const status = await page.request.get(`${API_URL}/api/auth/email-verification/status`)
          const { codeExpiresAt } = await status.json()
          await page.clock.setFixedTime(new Date(codeExpiresAt).getTime() - 10 * 60 * 1000)
        },
        tap: (page) => page.getByLabel("Six-digit code"),
        // The real code is new every time; the picture gets one that isn't.
        act: type("123456"),
      },
      {
        text: "Tap Verify email.",
        tap: button("Verify email"),
        act: async (verify, { page }) => {
          await page.getByLabel("Six-digit code").fill(await verificationCode(emailOf("Maya")))
          await verify.tap()
        },
      },
      { text: "Tap Create a household.", tap: button(/^Create a household/) },
      {
        text: "Name your home.",
        tap: (page) => page.getByRole("textbox").first(),
        act: type("Maple Street"),
      },
      { text: "Tap Create household.", tap: button(/^Create household/) },
    ],
  },
  {
    id: "add-a-chore",
    steps: [
      ...manageChores,
      { text: "Tap the plus.", tap: button("Create chore") },
      {
        text: "Type the chore.",
        tap: field("What needs doing?"),
        act: typeName("Clean the fridge"),
      },
      { text: "Tap How often.", tap: button(/^How often/) },
      { text: "Pick how often it comes up.", tap: inSheet(/^Every 2 weeks/) },
      { text: "Tap Done.", tap: inSheet("Done") },
      { text: "Tap Who.", tap: button(/^Who/) },
      { text: "Pick who does it.", tap: inSheet(/^Take turns/) },
      { text: "Tap Done.", tap: inSheet("Done") },
      {
        text: "Read what will happen.",
        tap: (page) => page.getByTestId("chore-summary"),
        look: true,
      },
      { text: "Tap Create chore.", tap: button("Create chore") },
    ],
  },
  {
    id: "no-fixed-day",
    steps: [
      {
        text: "In a new chore, tap How often.",
        go: newChore("Empty the dishwasher"),
        tap: button(/^How often/),
      },
      { text: "Tap When it's needed.", tap: inSheet(/^When it.s needed/) },
      { text: "Tap Done.", tap: inSheet("Done") },
      { text: "Tap Create chore.", tap: button("Create chore") },
      {
        // As Sam: the first turn is Maya's, and nobody gets Needs doing on their own turn.
        text: "Later, tap Household jobs on Home.",
        go: home("Sam"),
        tap: button(/^Household jobs/),
      },
      { text: "Tap the chore.", tap: button(/^Empty the dishwasher,/) },
      { text: "Tap Needs doing.", tap: inSheet("Needs doing") },
    ],
  },
  {
    id: "undo-a-chore",
    steps: [
      {
        text: "You tapped I did it.",
        go: openAt("Maya", "my-chores"),
        tap: firstOf(button("I did it: Wash dishes")),
      },
      {
        text: "Tap Undo in the message.",
        tap: (page) => page.getByRole("status").getByRole("button", { name: "Undo" }),
        toast: true,
      },
      {
        text: "Later that day, tap Undo on the chore on Home.",
        go: async (walk) => {
          const page = await home()(walk)
          await inPart("Yours today", "I did it: Wash dishes")(page).tap()
        },
        tap: button("Undo Wash dishes"),
      },
    ],
  },
  {
    id: "did-someone-elses",
    steps: [
      { text: "On Home, tap Household jobs.", go: home(), tap: button(/^Household jobs/) },
      { text: "Tap the chore you did.", tap: button(/^Take out garbage,/) },
      { text: "Tap I did it.", tap: inSheet("I did it") },
      {
        text: "For a shared chore, tap I did it too.",
        go: home(),
        tap: button("I did it: Tidy the kitchen"),
      },
      { text: "Say who did it.", tap: inSheet("We did it together") },
    ],
  },
  {
    id: "swap-a-turn",
    steps: [
      choreMenu("Wash dishes"),
      { text: "Tap Swap with someone.", tap: inSheet(/^Swap with someone/) },
      { text: "Pick one of their chores.", tap: radio(/^Clean bathroom, Wed, Apr 21.*Sam$/) },
      { text: "Tap Ask to swap.", tap: inSheet(/^Ask.*swap/) },
      {
        text: "Sam sees this, and taps Swap.",
        go: home("Sam"),
        tap: (page) => page.getByRole("button", { name: /^Swap/ }),
      },
    ],
  },
  {
    id: "give-a-turn-away",
    steps: [
      choreMenu("Wash dishes"),
      { text: "Tap Ask someone to take it.", tap: inSheet(/^Ask someone to take it/) },
      { text: "Pick Anyone in the house, or one person.", tap: radio(/^Anyone in the house/) },
      { text: "Tap Send request.", tap: inSheet("Send request") },
    ],
  },
  {
    id: "going-away",
    steps: [
      profile(),
      { text: "Tap Away mode.", tap: button(/^Away mode/) },
      { text: "Pick your dates, or a quick pick.", tap: button("1 week") },
      {
        text: "See what happens to your chores.",
        tap: (page) => page.getByRole("region", { name: "What happens to your chores" }),
        look: true,
      },
      { text: "Tap Set away.", tap: button("Set away") },
    ],
  },
  {
    id: "shopping-list",
    steps: [
      tab("Board"),
      { text: "Tap Lists.", tap: (page) => page.getByRole("tab", { name: /^Lists/ }) },
      { text: "Type what you need.", tap: field("Add to Shopping"), act: type("Tomatoes") },
      { text: "Tap the plus.", tap: button("Add item") },
      { text: "Going to the store? Tap I'll get it.", tap: button("I'll get it: Dish soap") },
      { text: "Bought it? Tick it off.", tap: button("Mark bought: Dish soap") },
    ],
  },
  {
    id: "repeat-a-post",
    steps: [
      tab("Board"),
      { text: "Tap Tell the house something.", tap: button(/^Tell the house something/) },
      {
        text: "Type what's happening.",
        tap: field("What's happening?"),
        act: typeName("Movie night"),
      },
      { text: "Tap Type.", tap: button(/^Type/) },
      { text: "Tap Event.", tap: radio(/^Event/) },
      { text: "Tap When.", tap: button(/^When/) },
      { text: "Pick how it repeats.", tap: radio(/^Every week/) },
      { text: "Tap Done.", tap: inSheet("Done") },
      { text: "Tap Post.", tap: button("Post") },
    ],
  },
  {
    id: "no-notifications",
    steps: [
      ...notificationSettings,
      {
        text: "Turn on Push notifications.",
        tap: (page) => page.getByRole("switch", { name: "Push notifications" }),
        look: true,
      },
      // The guide ends here: a headless browser can't really turn push on, so there is no true
      // picture of saving it.
    ],
  },
  {
    id: "fewer-reminders",
    steps: [
      ...manageChores,
      { text: "Tap the three dots on a chore.", tap: button("Actions for Vacuum") },
      { text: "Tap Edit.", tap: button("Edit") },
      { text: "Tap More options.", tap: button(/^More options/) },
      { text: "Tap Reminders.", tap: button(/^Reminders/) },
      { text: "Tap Light.", tap: radio(/^Light/) },
      { text: "Tap Done.", tap: inSheet("Done") },
      { text: "Tap Save changes.", tap: button("Save changes") },
    ],
  },
  {
    id: "quiet-hours",
    steps: [
      ...notificationSettings,
      {
        text: "Turn on Quiet hours.",
        tap: (page) => page.getByRole("switch", { name: "Quiet hours" }),
      },
      {
        text: "Pick when they start.",
        tap: (page) => page.getByLabel("Quiet hours from"),
        act: type("23:00"),
      },
      {
        text: "Pick when they end.",
        tap: (page) => page.getByLabel("Quiet hours to"),
        act: type("07:00"),
      },
      savePreferences,
    ],
  },
  {
    id: "change-the-tone",
    steps: [
      ...notificationSettings,
      { text: "Tap Notification style.", tap: button(/^Notification style/) },
      { text: "Tap Funny.", tap: radio(/^Funny/) },
      savePreferences,
    ],
  },
  {
    id: "invite-housemates",
    steps: [
      tab("Household"),
      { text: "Tap Invite housemates.", tap: button(/^Invite housemates/) },
      {
        text: "Copy the link, or tap Share link.",
        go: showExampleLink,
        tap: button("Copy invite link"),
      },
      {
        text: "Your housemate opens it and taps Create account to join.",
        go: (walk) => walk.open("someone new", `/join/${walk.home.inviteToken}`),
        tap: button("Create account to join"),
      },
    ],
  },
  {
    id: "leave-a-home",
    steps: [
      tab("Household", "Leo"),
      { text: "Tap Leave household.", tap: button("Leave household") },
      { text: "Tap Leave household again.", tap: inSheet("Leave household") },
    ],
  },
  {
    id: "remove-a-member",
    steps: [
      tab("Household"),
      { text: "Tap the three dots next to them.", tap: button("Actions for Leo") },
      { text: "Tap Remove from household.", tap: inSheet("Remove from household") },
      { text: "Tap Remove.", tap: inSheet("Remove Leo") },
    ],
  },
  {
    id: "change-password",
    steps: [
      ...privacy(),
      {
        text: "Type your current password.",
        tap: (page) => page.getByRole("textbox", { name: /^Current password/ }),
        act: (target, { home }) => target.fill(home.people.Maya.password),
      },
      {
        text: "Type the new one.",
        tap: (page) => page.getByRole("textbox", { name: /^New password/ }),
        act: type(password),
      },
      {
        text: "Type the new one again.",
        tap: (page) => page.getByRole("textbox", { name: /^Confirm new password/ }),
        act: type(password),
      },
      { text: "Tap Change password.", tap: button("Change password") },
    ],
  },
  {
    // As Leo: an owner first has to pass the home on or delete it.
    id: "delete-account",
    steps: [
      ...privacy("Leo"),
      { text: "Tap Delete account.", tap: button(/^Delete account/) },
      {
        text: "Tick that you understand it's permanent.",
        tap: (page) => page.getByRole("checkbox", { name: /^I understand/ }),
      },
      { text: "Tap Continue.", tap: button("Continue") },
      {
        text: "Type your email.",
        tap: (page) => page.getByRole("textbox", { name: "Account email" }),
        act: type(emailOf("Leo")),
      },
      {
        text: "Type your password.",
        tap: (page) => page.locator("#delete-account-password"),
        act: (target, { home }) => target.fill(home.people.Leo.password),
      },
      // The dialog this opens holds the last confirmation: the guide stops here.
      { text: "Tap Review account deletion.", tap: button("Review account deletion") },
    ],
  },

  // One picture each, for answers that only explain.
  picture("how-points-work", "Points on Progress.", openAt("Maya", "progress"), part("This week")),
  picture("how-streaks-work", "Your streak on Progress.", openAt("Maya", "progress")),
  picture(
    "what-are-quests",
    "Quests on Progress.",
    openAt("Maya", "progress"),
    part("Your quests"),
  ),
  picture("what-is-the-board", "The Board.", openAt("Maya", "board")),
  picture("whose-turn", "The choices under Who.", async (walk) => {
    await newChore("Clean the fridge")(walk)
    await button(/^Who/)(walk.page).tap()
  }),
  picture("roles", "Everyone's role on Household.", openAt("Maya", "household")),
]
