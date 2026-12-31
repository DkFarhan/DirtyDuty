/**
 * The help center's words: every topic, question and answer, for the public pages at /help and for
 * Help & support in the app. Pictures and rings come from guide-pictures.json by file name.
 *
 * "{email}" stands for the support address (see helpText).
 */

export type HelpTopicId =
  "start" | "chores" | "away" | "progress" | "board" | "alerts" | "home" | "account"

export type HelpTopic = { id: HelpTopicId; name: string }

export type HelpStep = {
  text: string
  /** The picture's file in public/help, without its ending. */
  picture?: string
}

export type HelpAnswer = {
  id: string
  topic: HelpTopicId
  question: string
  answer: string
  steps?: HelpStep[]
  list?: { term: string; text: string }[]
  /** One picture next to an answer that has no steps. */
  picture?: string
  goodToKnow?: string[]
  /** Extra words the search finds it by. */
  searchWords: string
}

export const helpTopics: HelpTopic[] = [
  { id: "start", name: "Getting started" },
  { id: "chores", name: "Chores and turns" },
  { id: "away", name: "Swaps and away days" },
  { id: "progress", name: "Progress and points" },
  { id: "board", name: "The Board" },
  { id: "alerts", name: "Notifications" },
  { id: "home", name: "Your home and people" },
  { id: "account", name: "Account and privacy" },
]

/** The four messages on the front page, and the answer each one opens. */
export const helpMessages: { name: string; text: string; answer: string }[] = [
  { name: "Maya", text: "how do I swap a turn?", answer: "swap-a-turn" },
  { name: "Leo", text: "why am I not getting notifications?", answer: "no-notifications" },
  { name: "Sam", text: "I’m away next week. what about my chores?", answer: "going-away" },
  { name: "Leo", text: "I tapped “I did it” by mistake", answer: "undo-a-chore" },
]

export const helpAnswers: HelpAnswer[] = [
  {
    id: "what-is-dirtyduty",
    topic: "start",
    question: "What is DirtyDuty?",
    answer:
      "An app for people who share a home. It keeps track of the chores, whose turn it is, and reminds the right person.",
    searchWords: "about app",
  },
  {
    id: "start-a-home",
    topic: "start",
    question: "How do I set up my home?",
    answer:
      "Create an account, name your home, and add your first chore. One person can do it for everyone.",
    steps: [
      { text: "Tap Get started free.", picture: "start-a-home-1" },
      { text: "Type your name, email and a password.", picture: "start-a-home-2" },
      {
        text: "Add when you were born, tick the box, and tap Create account.",
        picture: "start-a-home-3",
      },
      { text: "Type the code from the email.", picture: "start-a-home-4" },
      { text: "Tap Verify email.", picture: "start-a-home-5" },
      { text: "Tap Create a household.", picture: "start-a-home-6" },
      { text: "Name your home.", picture: "start-a-home-7" },
      { text: "Tap Create household.", picture: "start-a-home-8" },
    ],
    goodToKnow: ["Whoever creates the home is its Owner. You can hand that over later."],
    searchWords: "create household begin sign up register new",
  },
  {
    id: "first-chores",
    topic: "start",
    question: "What should I add first?",
    answer:
      "Three or four things you already argue about, like the trash, the dishes and the bathroom. Add the rest when you miss them.",
    searchWords: "begin ideas examples start",
  },
  {
    id: "on-my-phone",
    topic: "start",
    question: "How do I get DirtyDuty on my phone?",
    answer:
      "Add it to your home screen from your browser. There is nothing to download from an app store.",
    steps: [
      { text: "Open dirtyduty.app in Safari and tap the three dots.", picture: "ios-safari" },
      { text: "Tap Share.", picture: "ios-menu" },
      { text: "Tap View More.", picture: "ios-share" },
      { text: "Tap Add to Home Screen.", picture: "ios-more" },
      { text: "Leave Open as Web App on, and tap Add.", picture: "ios-add" },
    ],
    list: [
      {
        term: "On Android",
        text: "Open dirtyduty.app in Chrome, tap the three dots, then Add to Home screen.",
      },
    ],
    goodToKnow: [
      "These steps are for iPhone. If you see the Share button right away, tap that instead of the three dots. Then open DirtyDuty from its new icon and sign in. On iPhone, notifications only work from there.",
    ],
    searchWords: "install app store ios android iphone download pwa icon",
  },
  {
    id: "on-a-computer",
    topic: "start",
    question: "Can I use it on a computer?",
    answer:
      "Yes. Open dirtyduty.app in any browser and sign in. It’s the same home, on every device.",
    searchWords: "laptop desktop pc mac windows tablet ipad website browser",
  },
  {
    id: "is-it-free",
    topic: "start",
    question: "Is DirtyDuty free?",
    answer: "Yes. DirtyDuty is free right now, for everyone in your home.",
    searchWords: "price cost pay subscription money",
  },
  {
    id: "living-alone",
    topic: "start",
    question: "I live alone. Is it useful for me?",
    answer:
      "Yes. You get the reminders, the calendar, your streak and the quests. Turns and rankings start when someone joins you.",
    searchWords: "single solo one person",
  },
  {
    id: "add-a-chore",
    topic: "chores",
    question: "How do I add a chore?",
    answer:
      "Type what needs doing, choose how often and who, and you’re done. DirtyDuty plans the turns from there.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "add-a-chore-1" },
      { text: "Tap Manage chores.", picture: "add-a-chore-2" },
      { text: "Tap the plus.", picture: "add-a-chore-3" },
      { text: "Type the chore.", picture: "add-a-chore-4" },
      { text: "Tap How often.", picture: "add-a-chore-5" },
      { text: "Pick how often it comes up.", picture: "add-a-chore-6" },
      { text: "Tap Done.", picture: "add-a-chore-7" },
      { text: "Tap Who.", picture: "add-a-chore-8" },
      { text: "Pick who does it.", picture: "add-a-chore-9" },
      { text: "Tap Done.", picture: "add-a-chore-10" },
      { text: "Read what will happen.", picture: "add-a-chore-11" },
      { text: "Tap Create chore.", picture: "add-a-chore-12" },
    ],
    goodToKnow: ["Owners and admins add chores. If you don’t see Manage chores, ask one of them."],
    searchWords: "create new task make schedule recurring repeat weekly daily",
  },
  {
    id: "whose-turn",
    topic: "chores",
    question: "How does it decide whose turn it is?",
    answer: "You choose for each chore. The usual choice is Take turns: everyone goes in order.",
    list: [
      { term: "Take turns", text: "Everyone gets a fair turn, in order" },
      { term: "Week by week", text: "One person has it for a week or more, then the next" },
      { term: "Balanced", text: "It goes to whoever has done the least work lately" },
      { term: "Mix it up", text: "Picked at random each time" },
      { term: "Specific people", text: "The people you tick do it together, every time" },
      { term: "Just me", text: "It’s always yours" },
    ],
    picture: "whose-turn-1",
    searchWords: "rotation round robin fair order assign random balanced",
  },
  {
    id: "no-fixed-day",
    topic: "chores",
    question: "What about chores with no fixed day?",
    answer:
      "Choose When it’s needed. The chore waits quietly until someone taps Needs doing. Then the person whose turn it is hears about it.",
    steps: [
      { text: "In a new chore, tap How often.", picture: "no-fixed-day-1" },
      { text: "Tap When it’s needed.", picture: "no-fixed-day-2" },
      { text: "Tap Done.", picture: "no-fixed-day-3" },
      { text: "Tap Create chore.", picture: "no-fixed-day-4" },
      { text: "Later, tap Household jobs on Home.", picture: "no-fixed-day-5" },
      { text: "Tap the chore.", picture: "no-fixed-day-6" },
      { text: "Tap Needs doing.", picture: "no-fixed-day-7" },
    ],
    goodToKnow: [
      "The person has 12 hours, or less if the chore’s own deadline comes sooner. After that it shows as overdue. Tapping again doesn’t give more time.",
      "On your turn it’s in Yours today only once someone asks, on the day it’s due, or when it’s late. Until then it’s under Household jobs.",
    ],
    searchWords: "when needed flag ask on demand irregular bin full",
  },
  {
    id: "after-its-done",
    topic: "chores",
    question: "What if a chore depends on when it was last done?",
    answer:
      "Choose Every few days, after it’s done. If you clean the filter two days late, the next one moves too.",
    steps: [
      { text: "In a new chore, tap How often.", picture: "after-its-done-1" },
      { text: "Tap Every few days, after it’s done.", picture: "after-its-done-2" },
      { text: "Tap Done.", picture: "after-its-done-3" },
    ],
    searchWords: "every few days last time filter interval",
  },
  {
    id: "undo-a-chore",
    topic: "chores",
    question: "I tapped “I did it” by mistake. Can I undo it?",
    answer: "Yes, until midnight on the day you tapped it.",
    steps: [
      { text: "You tapped I did it.", picture: "undo-a-chore-1" },
      { text: "Tap Undo in the message.", picture: "undo-a-chore-2" },
      { text: "Later that day, tap Undo on the chore on Home.", picture: "undo-a-chore-3" },
    ],
    goodToKnow: [
      "Only the person who tapped it can undo it.",
      "The points, quests and medals from that tap go away too.",
      "Once the week has closed on Monday at noon, it can’t be undone.",
    ],
    searchWords: "accident wrong revert mistake done completed",
  },
  {
    id: "did-someone-elses",
    topic: "chores",
    question: "Can I do someone else’s chore?",
    answer:
      "Yes, once it’s yours. They hand it to you, you accept, and you get the points. A chore done when needed is easier: anyone in its turns can tap I did it.",
    steps: [
      {
        text: "For a chore done when needed, tap Household jobs on Home.",
        picture: "did-someone-elses-1",
      },
      { text: "Tap the chore you did.", picture: "did-someone-elses-2" },
      { text: "Tap I did it.", picture: "did-someone-elses-3" },
    ],
    list: [
      {
        term: "A chore with a day",
        text: "Ask them to tap Ask someone to take it, and accept the request. An owner or admin can also give you the turn.",
      },
    ],
    searchWords: "credit help housemate roommate favour cover",
  },
  {
    id: "did-it-together",
    topic: "chores",
    question: "We did it together. Who gets the points?",
    answer: "Everyone you include. When a chore is shared, DirtyDuty asks who did it.",
    steps: [
      { text: "Tap I did it on the shared chore.", picture: "did-someone-elses-4" },
      { text: "Say who did it.", picture: "did-someone-elses-5" },
    ],
    searchWords: "shared both helped credit points together",
  },
  {
    id: "move-a-chore",
    topic: "chores",
    question: "Can I move a chore to another day?",
    answer:
      "Yes. You can move your own turn up to 7 days earlier or later, but never into the past. Owners and admins can move any turn.",
    steps: [
      { text: "Tap the three dots on your chore.", picture: "move-a-chore-1" },
      { text: "Tap Move to another day.", picture: "move-a-chore-2" },
      { text: "Pick the day.", picture: "move-a-chore-3" },
      { text: "Tap Move.", picture: "move-a-chore-4" },
    ],
    goodToKnow: [
      "A chore that was already overdue stays late when you move it. It earns half points and still counts in its old week.",
    ],
    searchWords: "reschedule postpone later earlier date change",
  },
  {
    id: "skip-a-chore",
    topic: "chores",
    question: "Can we skip a chore this time?",
    answer:
      "Yes. An owner or admin can skip one day. Nobody loses points or a streak. If a chore on set days takes turns, it still counts as that person’s turn.",
    steps: [
      { text: "Tap the three dots on your chore.", picture: "skip-a-chore-1" },
      { text: "Tap Skip this day.", picture: "skip-a-chore-2" },
      { text: "Tap Skip this day again.", picture: "skip-a-chore-3" },
    ],
    searchWords: "cancel miss this week",
  },
  {
    id: "change-a-chore",
    topic: "chores",
    question: "How do I change, pause or stop a chore?",
    answer:
      "In Manage chores, open the chore’s menu. Pause it for a while, or archive it when you don’t need it anymore.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "change-a-chore-1" },
      { text: "Tap Manage chores.", picture: "change-a-chore-2" },
      { text: "Tap the three dots on the chore.", picture: "change-a-chore-3" },
      { text: "Tap Pause.", picture: "change-a-chore-4" },
    ],
    goodToKnow: ["What was already done stays in the history."],
    searchWords: "edit delete remove archive pause stop",
  },
  {
    id: "checklist",
    topic: "chores",
    question: "Can a chore have a checklist?",
    answer: "Yes, up to 15 steps. Add them under More options when you create or edit the chore.",
    steps: [
      { text: "In a new chore, tap More options.", picture: "checklist-1" },
      { text: "Type a step.", picture: "checklist-2" },
      { text: "Tap Add.", picture: "checklist-3" },
    ],
    searchWords: "steps list tasks sub",
  },
  {
    id: "coming-up",
    topic: "chores",
    question: "Where can I see what’s coming up?",
    answer:
      "In the calendar. Open My Chores and tap the calendar icon to see the whole home by week or month.",
    steps: [
      { text: "Tap My Chores at the bottom.", picture: "coming-up-1" },
      { text: "Tap the calendar icon.", picture: "coming-up-2" },
    ],
    searchWords: "calendar schedule month week future plan",
  },
  {
    id: "chore-history",
    topic: "chores",
    question: "Who did this chore last time?",
    answer: "The chore’s history shows who did it, when, and who swapped.",
    steps: [
      { text: "Tap the three dots on your chore.", picture: "chore-history-1" },
      { text: "Tap History.", picture: "chore-history-2" },
    ],
    searchWords: "log past last who",
  },
  {
    id: "swap-a-turn",
    topic: "away",
    question: "How do I swap a turn with someone?",
    answer:
      "Open the chore, choose Swap with someone and pick one of their chores. If they say yes, you trade.",
    steps: [
      { text: "Tap the three dots on your chore.", picture: "swap-a-turn-1" },
      { text: "Tap Swap with someone.", picture: "swap-a-turn-2" },
      { text: "Pick one of their chores.", picture: "swap-a-turn-3" },
      { text: "Tap Ask to swap.", picture: "swap-a-turn-4" },
      { text: "Sam sees this, and taps Swap.", picture: "swap-a-turn-5" },
    ],
    goodToKnow: [
      "Until they accept, the chore is still yours.",
      "You don’t need an admin for this.",
    ],
    searchWords: "trade exchange switch change turn",
  },
  {
    id: "give-a-turn-away",
    topic: "away",
    question: "Can someone just take my turn?",
    answer: "Yes. Ask one person, or everyone. The first to accept takes it.",
    steps: [
      { text: "Tap the three dots on your chore.", picture: "give-a-turn-away-1" },
      { text: "Tap Ask someone to take it.", picture: "give-a-turn-away-2" },
      { text: "Pick Anyone in the house, or one person.", picture: "give-a-turn-away-3" },
      { text: "Tap Send request.", picture: "give-a-turn-away-4" },
    ],
    goodToKnow: ["If nobody accepts before it’s due, it stays yours."],
    searchWords: "hand off handoff give cover take",
  },
  {
    id: "going-away",
    topic: "away",
    question: "I’m going away. What happens to my chores?",
    answer:
      "Turn on Away mode. Your turns go to the others, chores only you do are paused, and you get no chore reminders. Nothing piles up for when you’re back.",
    steps: [
      { text: "Tap your picture at the top.", picture: "going-away-1" },
      { text: "Tap Away mode.", picture: "going-away-2" },
      { text: "Pick your dates, or a quick pick.", picture: "going-away-3" },
      { text: "See what happens to your chores.", picture: "going-away-4" },
      { text: "Tap Set away.", picture: "going-away-5" },
    ],
    goodToKnow: [
      "Turns before your first day away stay yours.",
      "Whoever covers one of your turns keeps it while you’re away. If you’re back early, that’s only so for the first three days, or when they had already started.",
      "Away mode can last up to 90 days.",
      "Board posts still reach you.",
    ],
    searchWords: "vacation holiday trip travel pause absent leave",
  },
  {
    id: "back-early",
    topic: "away",
    question: "I came back early. What now?",
    answer:
      "Open Away mode and end it. Turns someone covers for you today and in the next two days stay with them. After that, everyone has the turns they had before you set your dates.",
    steps: [
      { text: "Tap your picture at the top.", picture: "back-early-1" },
      { text: "Tap Away mode.", picture: "back-early-2" },
      { text: "Tap I’m back now.", picture: "back-early-3" },
    ],
    goodToKnow: [
      "You don’t have to catch up on the turns you missed.",
      "Chores only you do start again the same day, and in a chore you always do together you’re back at once.",
      "Turns of someone else who is still away stay covered.",
      "When you make your away days shorter, the same happens with the days you’re home again.",
      "Turns you swapped or changed by hand stay as they are.",
    ],
    searchWords: "return home end stop",
  },
  {
    id: "set-someone-away",
    topic: "away",
    question: "Someone forgot to say they’re away. Can I set it for them?",
    answer:
      "Yes, if you’re an owner or admin. Open Household and tap the three dots next to their name.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "set-someone-away-1" },
      { text: "Tap the three dots next to their name.", picture: "set-someone-away-2" },
      { text: "Tap Set as away.", picture: "set-someone-away-3" },
      { text: "Pick the dates, or a quick pick.", picture: "set-someone-away-4" },
      { text: "Tap Set away.", picture: "set-someone-away-5" },
    ],
    searchWords: "admin for other vacation",
  },
  {
    id: "how-points-work",
    topic: "progress",
    question: "How do points work?",
    answer:
      "Every chore you finish earns points. Bigger chores earn more, and a late one earns half.",
    list: [
      { term: "A chore on time", text: "10 for each step of effort, 1 to 5" },
      { term: "A chore done late", text: "5 for each step of effort" },
      { term: "A clean week", text: "25 extra" },
      { term: "A quest", text: "10 to 30" },
    ],
    picture: "how-points-work-1",
    goodToKnow: [
      "Whoever does the chore gets the points, not whoever it was first given to.",
      "The points count in the week the chore is due, also when you do it early. A When needed chore counts in the week you do it.",
      "A week closes on Monday at noon. A chore you finish after that stays unfinished in its old week, and its points go to the week you do it.",
    ],
    searchWords: "score level ranking earn difficulty effort late",
  },
  {
    id: "how-streaks-work",
    topic: "progress",
    question: "How do I keep my streak?",
    answer:
      "Finish everything that’s yours before the week closes, Monday at noon. Each clean week adds one to your streak.",
    picture: "how-streaks-work-1",
    goodToKnow: [
      "A week with no chores for you doesn’t break it.",
      "In the notification settings you can turn on a Saturday evening reminder for when your streak could break.",
    ],
    searchWords: "shield lost broke week clean orb",
  },
  {
    id: "shields",
    topic: "progress",
    question: "What is a shield?",
    answer:
      "It saves your streak when you miss something. You earn one for every 4 clean weeks and can hold two. It works by itself.",
    picture: "shields-1",
    searchWords: "protect save streak",
  },
  {
    id: "what-are-quests",
    topic: "progress",
    question: "What are quests?",
    answer:
      "Small weekly goals picked to fit your home, like doing one more bathroom chore. Finish one and you get extra points.",
    picture: "what-are-quests-1",
    goodToKnow: ["You get one to three new quests every Monday at noon."],
    searchWords: "goal challenge weekly bonus",
  },
  {
    id: "levels",
    topic: "progress",
    question: "What are levels and ranks?",
    answer:
      "Your points add up to a level, from 1 to 50. Every five levels you get a new rank, from Rookie to Mythic.",
    picture: "levels-1",
    searchWords: "rank medal title",
  },
  {
    id: "house-streak",
    topic: "progress",
    question: "What is the house streak?",
    answer:
      "A streak you build together. It grows every week the home finishes at least 90% of its chores.",
    picture: "house-streak-1",
    searchWords: "home together goal",
  },
  {
    id: "wall-of-fame",
    topic: "progress",
    question: "How does someone get on the Wall of Fame?",
    answer:
      "Every month has three winners: MVP for the most points, Most Reliable for being on time, and Best Teammate for helping others.",
    goodToKnow: [
      "Winners are announced on the 1st at noon.",
      "At least two people need 3 or more chores that month.",
    ],
    picture: "wall-of-fame-1",
    searchWords: "mvp award winner month best hall",
  },
  {
    id: "wall-of-shame",
    topic: "progress",
    question: "What is the Wall of Shame?",
    answer:
      "A monthly joke award for whoever left the most chores unfinished. It’s only for fun, and an owner or admin can turn it on or off.",
    searchWords: "joke worst lazy",
  },
  {
    id: "say-thanks",
    topic: "progress",
    question: "Can I thank someone?",
    answer:
      "Yes. When a housemate finishes a chore, tap Thank and pick a sticker. You can do it until the end of the next day.",
    steps: [
      { text: "Tap Thank on the finished chore.", picture: "say-thanks-1" },
      { text: "Pick a sticker.", picture: "say-thanks-2" },
      { text: "Tap Send.", picture: "say-thanks-3" },
    ],
    searchWords: "thank sticker appreciate",
  },
  {
    id: "what-is-the-board",
    topic: "board",
    question: "What is the Board for?",
    answer: "It’s the fridge door of your home. Post something once and everyone sees it.",
    list: [
      { term: "Event", text: "A visit or a dinner, with reminders. Stays: until it’s over." },
      { term: "Problem", text: "Something broken. Stays: on top until someone marks it fixed." },
      { term: "Heads-up", text: "Anything the house should know. Stays: 7 days." },
    ],
    picture: "what-is-the-board-1",
    searchWords: "post event heads up message announcement plumber visit",
  },
  {
    id: "shopping-list",
    topic: "board",
    question: "How do we share a shopping list?",
    answer:
      "Open the Board, tap Lists and type what you need. Whoever is at the store taps I’ll get it.",
    steps: [
      { text: "Tap Board at the bottom.", picture: "shopping-list-1" },
      { text: "Tap Lists.", picture: "shopping-list-2" },
      { text: "Type what you need.", picture: "shopping-list-3" },
      { text: "Tap the plus.", picture: "shopping-list-4" },
      { text: "Going to the store? Tap I’ll get it.", picture: "shopping-list-5" },
      { text: "Bought it? Tick it off.", picture: "shopping-list-6" },
    ],
    goodToKnow: ["You can add other lists too, like Party or Camping."],
    searchWords: "groceries buy store milk items",
  },
  {
    id: "repeat-a-post",
    topic: "board",
    question: "Can an event repeat, like rent day?",
    answer:
      "Yes. When you write the event, choose how it repeats. It comes back by itself, with its reminders.",
    steps: [
      { text: "Tap Board at the bottom.", picture: "repeat-a-post-1" },
      { text: "Tap Tell the house something.", picture: "repeat-a-post-2" },
      { text: "Type what’s happening.", picture: "repeat-a-post-3" },
      { text: "Tap Type.", picture: "repeat-a-post-4" },
      { text: "Tap Event.", picture: "repeat-a-post-5" },
      { text: "Tap When.", picture: "repeat-a-post-6" },
      { text: "Pick how it repeats.", picture: "repeat-a-post-7" },
      { text: "Tap Done.", picture: "repeat-a-post-8" },
      { text: "Tap Post.", picture: "repeat-a-post-9" },
    ],
    goodToKnow: ["You can change one date, or all the dates to come."],
    searchWords: "recurring rent monthly bill repeat",
  },
  {
    id: "seen-by",
    topic: "board",
    question: "Who has seen my post?",
    answer: "The post shows it, for example Seen by 2 of 3. Open the post to see the names.",
    picture: "seen-by-1",
    searchWords: "read viewed",
  },
  {
    id: "notify-some",
    topic: "board",
    question: "Can I tell only some people?",
    answer:
      "Yes. Under Notify, pick who gets a notification, or No one. Everyone in the home can still read the post.",
    steps: [
      { text: "In a new post, tap Notify.", picture: "notify-some-1" },
      { text: "Tap Pick people.", picture: "notify-some-2" },
      { text: "Pick who gets a notification.", picture: "notify-some-3" },
      { text: "Tap Done.", picture: "notify-some-4" },
    ],
    searchWords: "private only some choose people",
  },
  {
    id: "urgent",
    topic: "board",
    question: "When should I use Urgent?",
    answer:
      "When it can’t wait, like a burst pipe. Urgent posts notify everyone, even during quiet hours. You can send one an hour.",
    steps: [
      { text: "In a new post, turn on Urgent.", picture: "urgent-1" },
      { text: "Tap Post.", picture: "urgent-2" },
    ],
    searchWords: "emergency important night",
  },
  {
    id: "no-notifications",
    topic: "alerts",
    question: "I’m not getting notifications. What now?",
    answer:
      "Usually the phone is blocking them, or DirtyDuty isn’t on the home screen yet. Both take a minute to fix.",
    steps: [
      { text: "Tap the bell at the top.", picture: "no-notifications-1" },
      { text: "Tap the settings icon.", picture: "no-notifications-2" },
      { text: "Turn on Push notifications.", picture: "no-notifications-3" },
      {
        text: "Tap Save preferences, and tap Allow when your phone asks.",
        picture: "no-notifications-4",
      },
      {
        text: "Still nothing? In your iPhone’s settings, open Notifications, then DirtyDuty, and turn on Allow Notifications.",
        picture: "ios-allow",
      },
    ],
    goodToKnow: [
      "On iPhone, open DirtyDuty from its icon on the home screen, not from Safari.",
      "During quiet hours, pushes wait until they’re over.",
      "While you’re away, chore reminders are off.",
    ],
    searchWords: "push alerts silent missing blocked permission not working phone",
  },
  {
    id: "fewer-reminders",
    topic: "alerts",
    question: "How do I get fewer reminders?",
    answer:
      "Each chore has its own reminder level, from Off to Intense. Set the noisy one to Light and leave the rest.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "fewer-reminders-1" },
      { text: "Tap Manage chores.", picture: "fewer-reminders-2" },
      { text: "Tap the three dots on a chore.", picture: "fewer-reminders-3" },
      { text: "Tap Edit.", picture: "fewer-reminders-4" },
      { text: "Tap More options.", picture: "fewer-reminders-5" },
      { text: "Tap Reminders.", picture: "fewer-reminders-6" },
      { text: "Tap Light.", picture: "fewer-reminders-7" },
      { text: "Tap Done.", picture: "fewer-reminders-8" },
      { text: "Tap Save changes.", picture: "fewer-reminders-9" },
    ],
    list: [
      { term: "Off", text: "No reminders. You still hear when it’s given to you" },
      { term: "Light", text: "At the due time, and once 12 hours later if it’s still not done" },
      { term: "Standard", text: "A few hours before, at the due time, and once if it’s late" },
      { term: "Full", text: "From a day before, and twice if it’s late" },
      { term: "Intense", text: "From two days before, and four times if it’s late" },
    ],
    goodToKnow: [
      "The level is for the whole chore, so everyone doing it gets the same. Owners and admins can change it.",
    ],
    searchWords: "too many annoying stop mute level",
  },
  {
    id: "quiet-hours",
    topic: "alerts",
    question: "Can I turn off notifications at night?",
    answer: "Yes. Set quiet hours, and pushes wait until they’re over.",
    steps: [
      { text: "Tap the bell at the top.", picture: "quiet-hours-1" },
      { text: "Tap the settings icon.", picture: "quiet-hours-2" },
      { text: "Turn on Quiet hours.", picture: "quiet-hours-3" },
      { text: "Pick when they start.", picture: "quiet-hours-4" },
      { text: "Pick when they end.", picture: "quiet-hours-5" },
      { text: "Tap Save preferences.", picture: "quiet-hours-6" },
    ],
    goodToKnow: ["Urgent Board posts still come through."],
    searchWords: "sleep night do not disturb silent",
  },
  {
    id: "change-the-tone",
    topic: "alerts",
    question: "Can the reminders be less… polite?",
    answer: "They can. Choose Normal, Funny, Motivational, Competitive or Minimal.",
    steps: [
      { text: "Tap the bell at the top.", picture: "change-the-tone-1" },
      { text: "Tap the settings icon.", picture: "change-the-tone-2" },
      { text: "Tap Notification style.", picture: "change-the-tone-3" },
      { text: "Tap Funny.", picture: "change-the-tone-4" },
      { text: "Tap Save preferences.", picture: "change-the-tone-5" },
    ],
    goodToKnow: ["This only changes your own notifications."],
    searchWords: "funny style tone voice rude jokes",
  },
  {
    id: "choose-notifications",
    topic: "alerts",
    question: "Can I choose what I hear about?",
    answer:
      "Yes. In the notification settings you can turn off chore reminders, overdue reminders, updates from the home, thanks and your weekly summary, each by itself.",
    steps: [
      { text: "Tap the bell at the top.", picture: "choose-notifications-1" },
      { text: "Tap the settings icon.", picture: "choose-notifications-2" },
      { text: "Turn off what you don’t want to hear about.", picture: "choose-notifications-3" },
      { text: "Tap Save preferences.", picture: "choose-notifications-4" },
    ],
    searchWords: "turn off weekly summary recap settings",
  },
  {
    id: "remind-a-housemate",
    topic: "alerts",
    question: "Can I remind a housemate?",
    answer:
      "Yes, once their chore is late. Tap it on Home, under The house today, and send a reminder. You can send one every 2 hours.",
    steps: [
      { text: "On Home, tap their overdue chore.", picture: "remind-a-housemate-1" },
      { text: "Tap Needs doing to remind them.", picture: "remind-a-housemate-2" },
    ],
    searchWords: "nudge late overdue lazy",
  },
  {
    id: "old-notifications",
    topic: "alerts",
    question: "Where did my old notifications go?",
    answer: "They’re deleted after 30 days. The chore’s history still shows what happened.",
    searchWords: "deleted gone history",
  },
  {
    id: "invite-housemates",
    topic: "home",
    question: "How do my housemates join?",
    answer: "Share your household link. They open it, sign up, and they’re in.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "invite-housemates-1" },
      { text: "Tap Invite housemates.", picture: "invite-housemates-2" },
      { text: "Copy the link, or tap Share link.", picture: "invite-housemates-3" },
      {
        text: "Your housemate opens it and taps Create account to join.",
        picture: "invite-housemates-4",
      },
    ],
    goodToKnow: [
      "Everyone in the home can share the link.",
      "It works until an owner or admin resets it.",
    ],
    searchWords: "invite link add member roommate partner join code",
  },
  {
    id: "join-a-home",
    topic: "home",
    question: "I got an invite link. What do I do?",
    answer:
      "Open the link and tap Create account to join. Once you’ve signed up, you’re in the home.",
    steps: [
      { text: "Open the link and tap Create account to join.", picture: "invite-housemates-4" },
    ],
    goodToKnow: [
      "Already have an account? Tap I already have an account and sign in.",
      "Joining a home takes its link. Nobody can search for it.",
    ],
    searchWords: "invited accept code sign up member new",
  },
  {
    id: "link-not-working",
    topic: "home",
    question: "The invite link doesn’t work. Why?",
    answer:
      "It was probably reset, which stops the old link. Ask someone in the home for the current one.",
    steps: [
      { text: "To reset it as an owner or admin, tap Household.", picture: "link-not-working-1" },
      { text: "Tap Invite housemates.", picture: "link-not-working-2" },
      { text: "Tap Reset link.", picture: "link-not-working-3" },
      {
        text: "Tap Reset link again. The new link is ready to share.",
        picture: "link-not-working-4",
      },
    ],
    searchWords: "invite broken expired",
  },
  {
    id: "roles",
    topic: "home",
    question: "Who can change what?",
    answer: "Everyone can do chores, swap and post. Owners and admins also set things up.",
    list: [
      { term: "Member", text: "Do chores, swap, use the Board, invite people" },
      {
        term: "Admin",
        text: "Also add and edit chores, move or skip turns, remove members, see Activity",
      },
      {
        term: "Owner",
        text: "Also choose admins, change the home’s name, hand it over or delete it",
      },
    ],
    picture: "roles-1",
    searchWords: "owner admin member permission rights",
  },
  {
    id: "make-someone-admin",
    topic: "home",
    question: "How do I make someone an admin?",
    answer:
      "Only the owner can do it. Open Household, tap the three dots next to their name and choose Promote to admin.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "make-someone-admin-1" },
      { text: "Tap the three dots next to their name.", picture: "make-someone-admin-2" },
      { text: "Tap Promote to admin.", picture: "make-someone-admin-3" },
      { text: "Tap Make admin.", picture: "make-someone-admin-4" },
    ],
    goodToKnow: ["The same menu makes them a member again."],
    searchWords: "promote demote rights role change",
  },
  {
    id: "someone-moves-out",
    topic: "home",
    question: "Someone is moving out. What do I do?",
    answer:
      "They can leave by themselves, or an owner or admin can remove them, like this. Their coming turns go to the people who stay.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "remove-a-member-1" },
      { text: "Tap the three dots next to them.", picture: "remove-a-member-2" },
      { text: "Tap Remove from household.", picture: "remove-a-member-3" },
      { text: "Tap Remove.", picture: "remove-a-member-4" },
    ],
    goodToKnow: ["An owner has to hand over the home first."],
    searchWords: "leave remove kick roommate move out transfer ownership",
  },
  {
    id: "leave-a-home",
    topic: "home",
    question: "How do I leave a home?",
    answer: "Open Household and leave at the bottom. Your coming turns go to the people who stay.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "leave-a-home-1" },
      { text: "Tap Leave household.", picture: "leave-a-home-2" },
      { text: "Tap Leave household again.", picture: "leave-a-home-3" },
    ],
    goodToKnow: [
      "An owner has to hand over the home first.",
      "What you did stays in the home’s history.",
    ],
    searchWords: "quit exit move out go",
  },
  {
    id: "hand-over",
    topic: "home",
    question: "How do I hand over the home to someone else?",
    answer:
      "Only the owner can do it. Open Household, tap the three dots next to their name and choose Transfer ownership.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "hand-over-1" },
      { text: "Tap the three dots next to their name.", picture: "hand-over-2" },
      { text: "Tap Transfer ownership.", picture: "hand-over-3" },
      {
        text: "Type your home’s name. The button under it hands the home over.",
        picture: "hand-over-4",
      },
    ],
    searchWords: "transfer ownership owner new",
  },
  {
    id: "come-back",
    topic: "home",
    question: "Can someone come back after leaving?",
    answer:
      "Yes, with the current invite link. Someone who was removed needs a new link, so an owner or admin has to reset it first.",
    searchWords: "rejoin return removed",
  },
  {
    id: "activity",
    topic: "home",
    question: "Where can I see everything that happened?",
    answer:
      "In Activity, under Household. It shows who did, moved, swapped or changed what, for the last 12 months. Nobody can edit it.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "activity-1" },
      { text: "Tap Activity.", picture: "activity-2" },
    ],
    goodToKnow: [
      "Only owners and admins see Activity. Everyone can see the history of a single chore.",
    ],
    searchWords: "log history record",
  },
  {
    id: "who-can-see",
    topic: "account",
    question: "Who can see my home?",
    answer:
      "Only the people in it. Nobody can search for your home, and joining takes your household link. We don’t sell your data.",
    goodToKnow: ["If the link ended up in the wrong hands, an owner or admin can reset it."],
    searchWords: "privacy private safe data security public",
  },
  {
    id: "change-my-name",
    topic: "account",
    question: "How do I change my name?",
    answer:
      "Tap your picture, then the pencil. Type the name your housemates should see and save it.",
    steps: [
      { text: "Tap your picture at the top.", picture: "change-my-name-1" },
      { text: "Tap the pencil.", picture: "change-my-name-2" },
      { text: "Type the name.", picture: "change-my-name-3" },
      { text: "Tap Save profile.", picture: "change-my-name-4" },
    ],
    goodToKnow: ["Your email can’t be changed in the app yet. Write to us if you need that."],
    searchWords: "display name edit profile email nickname",
  },
  {
    id: "change-password",
    topic: "account",
    question: "How do I change my password?",
    answer: "In Privacy & security. You need your current password.",
    steps: [
      { text: "Tap your picture at the top.", picture: "change-password-1" },
      { text: "Tap Privacy & security.", picture: "change-password-2" },
      { text: "Type your current password.", picture: "change-password-3" },
      { text: "Type the new one.", picture: "change-password-4" },
      { text: "Type the new one again.", picture: "change-password-5" },
      { text: "Tap Change password.", picture: "change-password-6" },
    ],
    goodToKnow: ["Changing it signs you out everywhere."],
    searchWords: "reset forgot login sign in",
  },
  {
    id: "forgot-password",
    topic: "account",
    question: "I forgot my password.",
    answer:
      "Tap Forgot password on the sign-in page and enter your email. We send you a link to set a new one.",
    steps: [
      { text: "Tap Sign in.", picture: "forgot-password-1" },
      { text: "Tap Forgot password.", picture: "forgot-password-2" },
      { text: "Type your email.", picture: "forgot-password-3" },
      {
        text: "Tap Send reset instructions, and open the link in the email.",
        picture: "forgot-password-4",
      },
    ],
    goodToKnow: ["If you signed up with Google, just tap the Google button."],
    searchWords: "reset email link login",
  },
  {
    id: "lost-phone",
    topic: "account",
    question: "I lost my phone. How do I sign it out?",
    answer: "Sign in on another device, open Privacy & security and tap Sign out other devices.",
    steps: [
      { text: "Tap your picture at the top.", picture: "lost-phone-1" },
      { text: "Tap Privacy & security.", picture: "lost-phone-2" },
      { text: "Tap Sign out other devices.", picture: "lost-phone-3" },
      { text: "Tap Sign out others.", picture: "lost-phone-4" },
    ],
    searchWords: "stolen device sign out logout",
  },
  {
    id: "dark-mode",
    topic: "account",
    question: "Is there a dark mode?",
    answer:
      "Yes. Tap your picture, then Appearance, and choose light, dark, or the same as your phone.",
    steps: [
      { text: "Tap your picture at the top.", picture: "dark-mode-1" },
      { text: "Tap Appearance.", picture: "dark-mode-2" },
      { text: "Pick Light, Dark or System.", picture: "dark-mode-3" },
    ],
    searchWords: "light theme appearance night colour color",
  },
  {
    id: "delete-account",
    topic: "account",
    question: "How do I delete my account?",
    answer: "In Privacy & security. Deleting is permanent.",
    steps: [
      { text: "Tap your picture at the top.", picture: "delete-account-1" },
      { text: "Tap Privacy & security.", picture: "delete-account-2" },
      { text: "Tap Delete account.", picture: "delete-account-3" },
      { text: "Tick that you understand it’s permanent.", picture: "delete-account-4" },
      { text: "Tap Continue.", picture: "delete-account-5" },
      { text: "Type your email.", picture: "delete-account-6" },
      { text: "Type your password.", picture: "delete-account-7" },
      { text: "Tap Review account deletion.", picture: "delete-account-8" },
    ],
    goodToKnow: ["The home keeps its history, but shows Former member instead of your name."],
    searchWords: "remove close erase data leave",
  },
  {
    id: "delete-a-home",
    topic: "account",
    question: "How do I delete a home?",
    answer:
      "Only the owner can, in Household settings. It removes the home and everything in it, for everyone, and can’t be undone.",
    steps: [
      { text: "Tap Household at the bottom.", picture: "delete-a-home-1" },
      { text: "Tap Household settings.", picture: "delete-a-home-2" },
      { text: "Tap Review deletion steps.", picture: "delete-a-home-3" },
      { text: "Tap Continue to deletion.", picture: "delete-a-home-4" },
      { text: "Tick all three boxes.", picture: "delete-a-home-5" },
      {
        text: "Tap Continue. Last, it asks for the home’s name and your password.",
        picture: "delete-a-home-6",
      },
    ],
    searchWords: "remove household close",
  },
  {
    id: "age",
    topic: "account",
    question: "How old do I have to be?",
    answer: "13 or older.",
    searchWords: "old kids child minimum",
  },
  {
    id: "contact",
    topic: "account",
    question: "How do I reach you?",
    answer:
      "Write to {email}. In the app, open your profile and tap Help & support to report a problem or share an idea.",
    searchWords: "email support help person bug idea report",
  },
]

const byId = new Map(helpAnswers.map((answer) => [answer.id, answer]))

export function helpAnswer(id: string): HelpAnswer | undefined {
  return byId.get(id)
}

export function helpTopic(id: HelpTopicId): HelpTopic {
  return helpTopics.find((topic) => topic.id === id)!
}

/** All or nothing: an answer lights up only if every step has a picture (help.test.ts). */
export function lightsUp(answer: HelpAnswer): boolean {
  return Boolean(answer.steps?.every((step) => step.picture))
}

/** The text with the support address in it; without one, the app's own form is the way. */
export function helpText(text: string, email: string | null): string {
  return email
    ? text.replace("{email}", email)
    : text.replace("Write to {email}. In the app, open", "In the app, open")
}
