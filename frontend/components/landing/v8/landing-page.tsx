/* eslint-disable @next/next/no-img-element -- plain images: the scroll engine places and loads them */
/* eslint-disable @next/next/no-html-link-for-pages -- normal page loads on purpose: the server decides what "/" shows */
import { Fragment, type CSSProperties, type ReactNode } from "react"
import { BoardScreen, Medal, MedalGlyph, MedalScreen, StatusBar } from "./app-screens"
import {
  BELT,
  CHAT,
  CLAIMS,
  MEDIA,
  NOTES,
  ORBS,
  orbSentence,
  QUESTIONS,
  RANKING,
  REMINDER_STYLES,
  TURNS,
} from "./content"
import { LandingMotion } from "./landing-motion"
import { LogoMark, LogoWord } from "./logo"

/**
 * The landing page for visitors, ported one to one from the approved design. All its words are in
 * the server's HTML; {@link LandingMotion} starts the scroll engine (engine/) that moves it.
 *
 * Pictures below the first screen carry data-src: the engine loads them as the reader gets near.
 */
export function LandingPage() {
  return (
    <>
      <header className="nav" id="hdr">
        <a aria-label="DirtyDuty, top of page" href="#main">
          <LogoMark className="nm" id="lg2" />
          <LogoWord />
        </a>
        <div>
          <a className="in" href="/login">
            Sign in
          </a>
          <a className="btn" href="/join">
            Get started free
          </a>
        </div>
      </header>
      <main id="main">
        <ChatFilm />
        <VideoFilm />
        <TurnsFilm />
        <BoardFilm />
        <RemindersFilm />
        <DishesFilm />
        <StreaksFilm />
        <RankingFilm />
        <ClaimsFilm />
        <End />
      </main>
      {/* Measures how much taller the largest viewport is than the smallest (mobile toolbars). */}
      <div
        aria-hidden="true"
        id="dv"
        style={{ position: "absolute", visibility: "hidden", width: 0, height: "var(--d)" }}
      />
      {/* And how much of the screen they cover right now. */}
      <div
        aria-hidden="true"
        id="bv"
        style={{ position: "absolute", visibility: "hidden", width: 0, height: "var(--bar)" }}
      />
      {/* The colours of Safari's bars on phones (engine/bars.ts). */}
      <div aria-hidden="true" className="edge" id="etop" />
      <div aria-hidden="true" className="edge" id="ebot" />
      <LandingMotion />
    </>
  )
}

/** A line break on phones only; on wide screens a space. */
function PhoneBreak() {
  return (
    <>
      {" "}
      <br className="mb" />
    </>
  )
}

/**
 * One scroll scene: a tall section with a stage that sticks to the screen. How far it scrolls in,
 * through and out, in hundredths of a screen, is read back by the engine from its CSS variables.
 */
function Film({
  id,
  label,
  scroll: [into, through, out],
  layer,
  first = false,
  children,
}: {
  id: string
  label: string
  scroll: [into: number, through: number, out: number]
  layer: number
  first?: boolean
  children: ReactNode
}) {
  return (
    <section
      aria-label={label}
      className={first ? "film first" : "film"}
      id={id}
      style={{ "--i": into, "--c": through, "--o": out, "--z": layer } as CSSProperties}
    >
      {/* Later stages stay hidden until the engine has laid them out. */}
      <div className={first ? "stage" : "stage off"}>{children}</div>
    </section>
  )
}

function ChatFilm() {
  return (
    <Film first id="chatf" label="From group chat to one reminder" layer={1} scroll={[0, 150, 60]}>
      <div aria-hidden="true" className="abs" id="blob" />
      <div aria-hidden="true" className="abs" id="dawn" />
      <div className="abs" id="one">
        <h1 className="ask">
          Whose turn
          <br />
          is it?
        </h1>
        <p>
          Your group chat is not a chore app. <b>DirtyDuty is.</b>
        </p>
        <a className="btn" href="/join">
          Get started free
        </a>
        <p className="fr">Free. No app store needed.</p>
      </div>
      <div aria-hidden="true" id="chat">
        {CHAT.map((line) => (
          <div className={`abs b ${line.look ?? ""}`} key={line.text}>
            <small>{line.who}</small>
            {line.text}
          </div>
        ))}
      </div>
      <div className="abs" id="two">
        <h2>
          Home,
          <PhoneBreak />
          in sync.
        </h2>
        <p>Every chore, and whose turn it is, in one place.</p>
      </div>
      <div className="abs glass" id="push">
        <img alt="" src={`${MEDIA}/appicon.png`} />
        <b>Chore due now</b>
        <i>now</i>
        <span>Breaking news: Wash the dishes has entered the chat.</span>
      </div>
      <p className="abs cue" id="cue">
        Scroll to read the chat
      </p>
    </Film>
  )
}

function VideoFilm() {
  return (
    <Film id="vid" label="See DirtyDuty in 20 seconds" layer={5} scroll={[60, 50, 60]}>
      <div className="abs" id="fbg" />
      <div className="abs" id="fr">
        <video
          aria-label="Short silent film: a chore is created, a reminder arrives, the chore gets done, and a medal appears"
          id="mv"
          loop
          muted
          playsInline
          preload="auto"
        />
        <div aria-hidden="true" id="gr" />
        <button id="vb" type="button">
          Play
        </button>
      </div>
    </Film>
  )
}

function TurnsFilm() {
  return (
    <Film id="take" label="Fair turns and away mode" layer={4} scroll={[60, 190, 70]}>
      <div
        className="abs"
        id="tbg"
        style={{ width: "100%", height: "100%", background: "#f6fffd" }}
      />
      <div className="abs intro" id="intro">
        <h2>
          Everyone
          <PhoneBreak />
          gets a turn.
        </h2>
        <p>
          Set a chore once: daily, weekly or only when it’s needed. It goes round the house by
          itself.
        </p>
      </div>
      <div id="ps">
        {TURNS.map((turn, index) => (
          <div
            className="abs pn"
            key={turn.note}
            style={{ background: turn.background, color: turn.color, zIndex: index + 1 }}
          >
            <h3>
              {turn.name}
              <br /> {turn.rest}
            </h3>
            <p>{turn.note}</p>
          </div>
        ))}
      </div>
      <div aria-hidden="true" className="abs ob" id="tob" style={{ zIndex: 20 }}>
        {["plates", "trash", "laundry"].map((name) => (
          <img alt="" data-src={`${MEDIA}/${name}.webp`} draggable={false} key={name} />
        ))}
      </div>
      <div aria-hidden="true" className="abs" id="lime">
        <div
          style={{
            position: "absolute",
            left: 0,
            top: 0,
            width: "196px",
            padding: "44px 17px 0",
            transformOrigin: "0 0",
          }}
        >
          Sam’s away till Sunday
        </div>
      </div>
    </Film>
  )
}

const READERS = [
  { name: "Maya", did: "Posted it", color: "#0d8f86" },
  { name: "Sam", did: "Seen 5 min ago", color: "#d9532f" },
  { name: "Leo", did: "Got it", color: "#6a55c9" },
]

function BoardFilm() {
  const top = { top: "max(92px, 13svh)" }
  return (
    <Film id="board" label="The Board" layer={3} scroll={[70, 150, 60]}>
      <div className="abs tx" id="b1" style={top}>
        <h2>
          The fridge door,
          <PhoneBreak />
          minus the fridge.
        </h2>
        <p>Post a heads-up, plan the visit, share the shopping list.</p>
      </div>
      <div className="abs tx" id="b2" style={top}>
        <h2>
          Nobody can say
          <PhoneBreak />
          they didn’t know.
        </h2>
        <p>See who has read it.</p>
      </div>
      <div className="abs" id="who3">
        {READERS.map((reader) => (
          <div key={reader.name}>
            <i style={{ background: reader.color }}>{reader.name[0]}</i>
            <span>
              <b>{reader.name}</b>
              {reader.did}
            </span>
          </div>
        ))}
      </div>
      <div aria-hidden="true" className="abs ph" id="bph">
        <BoardScreen />
      </div>
      <div aria-hidden="true" id="notes">
        {NOTES.map((note) => (
          <div className="abs n" key={note.magnet} style={{ background: note.background }}>
            <img alt="" data-src={`${MEDIA}/${note.magnet}.webp`} />
            <div>
              {note.lines.map((line, index) => (
                <Fragment key={line}>
                  {index > 0 && <br />}
                  {line}
                </Fragment>
              ))}
            </div>
          </div>
        ))}
      </div>
    </Film>
  )
}

function RemindersFilm() {
  const [funny] = REMINDER_STYLES
  return (
    <Film id="remind" label="Reminders" layer={6} scroll={[60, 105, 60]}>
      <div className="abs" id="rbg" />
      <div className="abs tx" id="rt" style={{ top: 0 }}>
        <div style={{ paddingTop: "max(88px, 15svh)" }}>
          <h2>
            Reminders with a
            <PhoneBreak />
            mouth on them.
          </h2>
          <p>
            <span className="long">
              Pick the voice your house listens to. Every line here is a real message from the app.
            </span>
            <span className="short">Everyone picks their own voice and quiet hours.</span>
          </p>
          <div aria-label="Reminder style" className="tones" id="tones" role="group">
            {REMINDER_STYLES.map((style) => (
              <button
                aria-pressed={style === funny}
                className={style.wideOnly ? "wide" : undefined}
                key={style.name}
                type="button"
              >
                {style.name}
              </button>
            ))}
          </div>
          <p className="facts">
            Each person picks their own style, what reaches them, and quiet hours for the night.
          </p>
        </div>
      </div>
      <div className="abs ph" id="rph">
        <div className="scr lk">
          <div id="walls">
            {REMINDER_STYLES.map((style) => (
              <div
                className={style === funny ? "wall on" : "wall"}
                key={style.name}
                style={{ background: style.wallpaper }}
              />
            ))}
          </div>
          <StatusBar time={"\u00a0"} />
          <p className="d">Thursday, 7 January</p>
          <time id="clk">6:00</time>
          <div aria-live="polite" className="stk" id="stack">
            {/* For readers without the engine, which replaces these with its own cards. */}
            {funny.lines.slice(0, 4).map(([title, text]) => (
              <div className="nt" key={text} style={{ opacity: 0 }}>
                <b>{title}</b>
                <span>{text}</span>
              </div>
            ))}
          </div>
          <button id="more" type="button">
            Send another
          </button>
          <div id="blk" />
        </div>
      </div>
    </Film>
  )
}

function DishesFilm() {
  return (
    <Film id="wash" label="Finish a chore, earn a medal" layer={7} scroll={[60, 175, 60]}>
      <div className="abs" id="t1">
        <h2 className="h">
          Your
          <br /> turn.
        </h2>
        <p>Keep scrolling. You’re doing the dishes.</p>
      </div>
      <div className="abs tx" id="t3">
        <h2>
          Turn chores into
          <PhoneBreak />
          core memories.
        </h2>
        <p>
          <span className="long">
            Finish chores, collect thanks, and get the credit even when it wasn’t your job.
          </span>
          <span className="short">
            Collect thanks, and get the credit even when it wasn’t your job.
          </span>
        </p>
      </div>
      <div aria-hidden="true" className="abs ph" id="ph">
        <MedalScreen />
      </div>
      <div aria-hidden="true" className="abs" id="plate">
        <div id="sh" />
        <img alt="" data-src={`${MEDIA}/plate.webp`} />
        <canvas height={1000} id="cv" width={1000} />
      </div>
      <canvas aria-hidden="true" className="abs" id="suds" />
      <img alt="" className="abs" data-src={`${MEDIA}/sponge.webp`} id="spg" />
      <div className="abs glint" />
      <div className="abs glint" />
      <div className="abs glint" />
    </Film>
  )
}

function StreaksFilm() {
  const [first, second] = ORBS
  return (
    <Film id="orbs" label="Streaks" layer={8} scroll={[60, 100, 60]}>
      <div aria-hidden="true" className="abs" id="lit" />
      <div aria-hidden="true" className="abs orb" id="orb">
        <div />
        <i />
      </div>
      <div aria-hidden="true" className="abs" id="md2">
        <Medal icon="thanks" />
      </div>
      <canvas aria-hidden="true" className="abs" id="gold" />
      <div className="abs hd" id="ohd">
        <h2>
          <span>Keep the streak.</span>
          <PhoneBreak />
          <span>It glows.</span>
        </h2>
      </div>
      <div className="abs" id="ob2">
        <p id="oname">{first.name}</p>
        <p id="oweeks">{orbSentence(first.week, second)}</p>
        <input
          aria-label="Weeks in a row"
          defaultValue={1}
          id="weeks"
          max={52}
          min={1}
          type="range"
        />
      </div>
    </Film>
  )
}

function RankingFilm() {
  return (
    <Film id="rank" label="Weekly ranking" layer={9} scroll={[60, 45, 50]}>
      <div className="abs" id="rbk" />
      <div className="abs" id="gb" />
      <div className="abs tx" id="kt">
        <h2>
          Beat Leo.
          <PhoneBreak />
          Then help Leo.
        </h2>
        <p>
          Race for the week’s top spot, take on quests made from your own chores, and protect the
          streak your whole house shares.
        </p>
      </div>
      <div
        aria-label="Example weekly ranking: Leo 340 points, Maya 285, Sam 210"
        id="bars"
        role="img"
      >
        {RANKING.map((person) => (
          <div className="abs bar" key={person.name} style={{ background: person.color }}>
            <b>{person.points}</b>
            {person.name}
          </div>
        ))}
      </div>
      <div aria-hidden="true" className="belt" id="belt">
        {/* Twice, so the belt can loop. */}
        {[...BELT, ...BELT].map((item, index) =>
          item.medal ? (
            <div className="md" key={index}>
              <div>
                <MedalGlyph name={item.medal} />
              </div>
              {item.name}
            </div>
          ) : (
            <div className="tg" key={index}>
              <span>{item.name}</span>
            </div>
          ),
        )}
      </div>
    </Film>
  )
}

function ClaimsFilm() {
  return (
    <Film id="come" label="Who did it" layer={10} scroll={[50, 155, 0]}>
      <div className="abs" id="cbg" />
      <div className="abs whot" id="wt">
        <h2>
          Who did it?
          <PhoneBreak />
          It’s written down.
        </h2>
      </div>
      <div id="z">
        {CLAIMS.map(({ who, claim, fact, when, picture }) => (
          <Fragment key={when}>
            <div className="abs cl">
              <small>{who}</small>
              <span>
                {claim[0]}
                <PhoneBreak />
                {claim[1]}
              </span>
            </div>
            <div className="abs fx">
              <div>
                <img alt="" data-src={`${MEDIA}/${picture}.webp`} draggable={false} />
              </div>
              <p>
                <b>{fact[0]}</b> {fact[1]} <b>{fact[2]}</b>
              </p>
              <em>{when}</em>
            </div>
          </Fragment>
        ))}
      </div>
    </Film>
  )
}

/**
 * Footer links that jump into a scene say how far into it (data-q, a share of its scroll); those
 * to the questions say which one to open (data-open).
 */
const SCENES = [
  { href: "#vid", at: 0, name: "Watch the film" },
  { href: "#take", name: "Fair turns" },
  { href: "#board", name: "Board" },
  { href: "#remind", at: 0.1, name: "Reminders" },
  { href: "#wash", at: 0.96, name: "Medals" },
  { href: "#orbs", at: 0.3, name: "Streaks" },
  { href: "#rank", at: 0.4, name: "Weekly ranking" },
  { href: "#come", at: 0.2, name: "Activity" },
]

function End() {
  return (
    <section className="over" id="end">
      <div id="pit">
        <div className="wrap">
          <h2>Let’s settle this.</h2>
          <p className="sub">Your home could be sorted by tonight.</p>
          <div className="qs" id="qs">
            {QUESTIONS.map(({ question, answer }) => (
              <details key={question}>
                <summary>{question}</summary>
                <p>{answer}</p>
              </details>
            ))}
          </div>
          <a className="btn" href="/join">
            Get started free
          </a>
        </div>
      </div>
      <footer>
        <div className="wrap">
          <div className="ft">
            <nav aria-label="See it">
              <h3>See it</h3>
              {SCENES.map(({ href, at, name }) => (
                <a data-q={at} href={href} key={href}>
                  {name}
                </a>
              ))}
            </nav>
            <nav aria-label="Try it">
              <h3>Try it</h3>
              <a href="/join">Create an account</a>
              <a href="/login">Sign in</a>
              <a href="/join">Join a household</a>
              <a data-open="1" href="#qs">
                Add to your phone
              </a>
            </nav>
            <nav aria-label="Help">
              <h3>Help</h3>
              <a href="/help">Help</a>
              <a data-open="0" href="#qs">
                Questions
              </a>
              <a href="mailto:support@dirtyduty.app">Contact support</a>
            </nav>
            <nav aria-label="DirtyDuty">
              <h3>DirtyDuty</h3>
              <a href="/privacy">Privacy Policy</a>
              <a href="/terms">Terms of Service</a>
            </nav>
            <div className="mk">
              <LogoMark id="lg" partIds={["mD", "mA"]} svgId="mark" />
              <LogoWord />
            </div>
          </div>
          <p className="c">© 2026 DirtyDuty. All rights reserved.</p>
        </div>
      </footer>
    </section>
  )
}
