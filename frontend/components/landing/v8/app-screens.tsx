/* eslint-disable @next/next/no-img-element -- the picture loads when the scroll engine gets near it */
import { MEDIA, type MedalIcon } from "./content"

/** An outline icon: paths, and circles as [cx, cy, r]. Same drawings as the app's own icons. */
type Shape = string | [cx: number, cy: number, r: number]

function Shapes({ shapes }: { shapes: Shape[] }) {
  return shapes.map((shape, index) =>
    typeof shape === "string" ? (
      <path d={shape} key={index} />
    ) : (
      <circle cx={shape[0]} cy={shape[1]} key={index} r={shape[2]} />
    ),
  )
}

const ICONS = {
  check: ["M20 6 9 17l-5-5"],
  plus: ["M5 12h14", "M12 5v14"],
  mega: ["m3 11 18-5v12L3 14v-3z", "M11.6 16.8a3 3 0 1 1-5.8-1.6"],
  list: ["m3 17 2 2 4-4", "m3 7 2 2 4-4", "M13 6h8", "M13 12h8", "M13 18h8"],
  dots: [
    [12, 12, 1],
    [19, 12, 1],
    [5, 12, 1],
  ],
  x: ["M18 6 6 18", "m6 6 12 12"],
} satisfies Record<string, Shape[]>

export function Icon({ name, size = 18 }: { name: keyof typeof ICONS; size?: number }) {
  return (
    <svg height={size} viewBox="0 0 24 24" width={size}>
      <Shapes shapes={ICONS[name]} />
    </svg>
  )
}

const MEDALS: Record<MedalIcon, Shape[]> = {
  flawless: [
    "M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z",
  ],
  thanks: [
    "M19 14c1.49-1.46 3-3.21 3-5.5A5.5 5.5 0 0 0 16.5 3c-1.76 0-3 .5-4.5 2-1.5-1.5-2.74-2-4.5-2A5.5 5.5 0 0 0 2 8.5c0 2.3 1.5 4.05 3 5.5l7 7Z",
  ],
  early: [
    "M12 2v8",
    "m4.93 10.93 1.41 1.41",
    "M2 18h2",
    "M20 18h2",
    "m19.07 10.93-1.41 1.41",
    "M22 22H2",
    "m8 6 4-4 4 4",
    "M16 18a4 4 0 0 0-8 0",
  ],
  comeback: ["M22 7 13.5 15.5l-5-5L2 17", "M16 7h6v6"],
  clutch: [
    "M5 22h14",
    "M5 2h14",
    "M17 22v-4.172a2 2 0 0 0-.586-1.414L12 12l-4.414 4.414A2 2 0 0 0 7 17.828V22",
    "M7 2v4.172a2 2 0 0 0 .586 1.414L12 12l4.414-4.414A2 2 0 0 0 17 6.172V2",
  ],
  mvp: [
    "M11.562 3.266a.5.5 0 0 1 .876 0L15.39 8.87a1 1 0 0 0 1.516.294L21.183 5.5a.5.5 0 0 1 .798.519l-2.834 10.246a1 1 0 0 1-.956.734H5.81a1 1 0 0 1-.957-.734L2.02 6.02a.5.5 0 0 1 .798-.519l4.276 3.664a1 1 0 0 0 1.516-.294z",
    "M5 21h14",
  ],
  mate: [
    "M19 14c1.49-1.46 3-3.21 3-5.5A5.5 5.5 0 0 0 16.5 3c-1.76 0-3 .5-4.5 2-1.5-1.5-2.74-2-4.5-2A5.5 5.5 0 0 0 2 8.5c0 2.3 1.5 4.05 3 5.5l7 7Z",
    "M12 5 9.04 7.96a2.17 2.17 0 0 0 0 3.08c.82.82 2.13.85 3 .07l2.07-1.9a2.82 2.82 0 0 1 3.79 0l2.96 2.66",
  ],
  quests: ["M4 15s1-1 4-1 5 2 8 2 4-1 4-1V3s-1 1-4 1-5-2-8-2-4 1-4 1z", "M4 22v-7"],
}

export function MedalGlyph({ name }: { name: MedalIcon }) {
  return (
    <svg viewBox="0 0 24 24">
      <Shapes shapes={MEDALS[name]} />
    </svg>
  )
}

const TABS: { name: string; box: number; shapes: Shape[] }[] = [
  {
    name: "Home",
    box: 23,
    shapes: [
      "M3.35417 9.87083L11.5 3.35417L19.6458 9.87083V19.6458H3.35417V9.87083Z",
      "M8.625 19.6458V12.9375H14.375V19.6458",
    ],
  },
  {
    name: "My Chores",
    box: 23,
    shapes: [
      "M3.35417 5.55833L4.98333 7.1875L7.475 4.3125",
      "M10.8292 6.22917H19.7417",
      "M3.35417 11.5L4.98333 13.1292L7.475 10.2542",
      "M10.8292 12.1708H19.7417",
      "M3.83333 18.2083H7.1875M10.8292 18.2083H19.7417",
    ],
  },
  {
    name: "Board",
    box: 24,
    shapes: [
      "M21 9a2.4 2.4 0 0 0-.706-1.706l-3.588-3.588A2.4 2.4 0 0 0 15 3H5a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2z",
      "M15 3v5a1 1 0 0 0 1 1h5",
    ],
  },
  {
    name: "Household",
    box: 23,
    shapes: [
      "M11.6917 7.66667C11.6917 9.36034 10.3187 10.7333 8.625 10.7333C6.93133 10.7333 5.55833 9.36034 5.55833 7.66667C5.55833 5.97299 6.93133 4.6 8.625 4.6C10.3187 4.6 11.6917 5.97299 11.6917 7.66667Z",
      "M2.68333 19.1667V17.4417C2.68333 14.375 5.07917 12.65 8.625 12.65C12.1708 12.65 14.5667 14.375 14.5667 17.4417V19.1667",
      "M16.2917 5.175C16.8379 5.37375 17.3111 5.73343 17.6488 6.2066C17.9865 6.67977 18.1729 7.24419 18.1832 7.82541C18.1936 8.40663 18.0276 8.97735 17.707 9.46227C17.3864 9.94719 16.9263 10.3235 16.3875 10.5417",
      "M16.3875 12.9375C18.975 13.1292 20.3167 14.4708 20.3167 17.0583V19.1667",
    ],
  },
  {
    name: "Progress",
    box: 24,
    shapes: [
      "M10 14.66v1.626a2 2 0 0 1-.976 1.696A5 5 0 0 0 7 21.978",
      "M14 14.66v1.626a2 2 0 0 0 .976 1.696A5 5 0 0 1 17 21.978",
      "M18 9h1.5a1 1 0 0 0 0-5H18",
      "M4 22h16",
      "M6 9a6 6 0 0 0 12 0V3a1 1 0 0 0-1-1H7a1 1 0 0 0-1 1z",
      "M6 9H4.5a1 1 0 0 1 0-5H6",
    ],
  },
]

/** The app's bottom navigation, with {@link active} lit. */
function BottomNav({ active }: { active: string }) {
  return (
    <div className="nv">
      {TABS.map((tab) => (
        <div className={tab.name === active ? "on" : undefined} key={tab.name}>
          <svg height={23} viewBox={`0 0 ${tab.box} ${tab.box}`} width={23}>
            <Shapes shapes={tab.shapes} />
          </svg>
          {tab.name}
        </div>
      ))}
    </div>
  )
}

export function StatusBar({ time }: { time: string }) {
  return (
    <>
      <div className="sb">
        <span>{time}</span>
        <i />
      </div>
      <div className="isl" />
    </>
  )
}

export function Medal({ icon }: { icon: MedalIcon }) {
  return (
    <div className="mdl">
      <MedalGlyph name={icon} />
    </div>
  )
}

/** The Board, as it is in the app at 390 x 844. The scroll engine fills in its counts. */
export function BoardScreen() {
  return (
    <div className="scr bd">
      <div className="mv">
        <div className="hd">
          <p className="ey">Your house / Maple Street</p>
          <div className="h3 ser">Board.</div>
          <p className="sub">What the house needs to know.</p>
          <div className="cnt">
            <div>
              <b data-new="">0</b>New for you
            </div>
            <div>
              <b data-buy="">0</b>To buy
            </div>
          </div>
        </div>
        <div className="tb">
          <div className="on">Posts</div>
          <div>
            Lists <em data-buy2="">0</em>
          </div>
        </div>
        <div className="bb">
          <div className="cmp">
            Tell the house something…
            <i>
              <Icon name="plus" size={20} />
            </i>
          </div>
          <div className="sh">
            <div className="h4">Coming up</div>
            <span data-ev="">{"\u00a0"}</span>
          </div>
          <div className="slot">
            <div className="cd ev">
              <div className="row" style={{ gap: "14px", alignItems: "flex-start" }}>
                <div className="dt">
                  THU<b>14</b>
                </div>
                <div className="grow">
                  <div className="row">
                    <span className="ee grow">10:00 AM – 12 PM</span>
                    <Icon name="dots" size={18} />
                  </div>
                  <div className="h4">Plumber visit</div>
                  <p style={{ marginTop: "6px" }}>Please clear under the kitchen sink.</p>
                </div>
              </div>
              <div className="mt">
                <span className="avs">
                  <i>M</i>
                  <i data-s="">S</i>
                  <i data-l="">L</i>
                </span>
                <span data-seen="">Seen by 1 of 3</span>
                <span className="grow"></span>
                <span style={{ color: "#6e939b", fontSize: "12px" }}>by Maya</span>
              </div>
              <div className="bt">
                <div>
                  <Icon name="check" size={16} />
                  Got it
                </div>
                <div>
                  <Icon name="list" size={16} />
                  Make it a chore
                </div>
              </div>
            </div>
          </div>
          <div className="sh">
            <div className="h4">Heads-ups</div>
          </div>
          <div className="slot">
            <div className="cd">
              <div className="row">
                <span className="chp">
                  <Icon name="mega" size={13} />
                  Heads-up
                </span>
                <span className="grow"></span>
                <span style={{ color: "#6e939b", fontSize: "12px" }}>2 min ago</span>
              </div>
              <div className="h4" style={{ marginTop: "10px" }}>
                Sam’s away until Sunday
              </div>
              <p style={{ marginTop: "6px" }}>Leo has his turns.</p>
              <div className="mt">
                <span className="avs">
                  <i>S</i>
                  <i>M</i>
                  <i>L</i>
                </span>
                Seen by 3 of 3
              </div>
            </div>
          </div>
        </div>
      </div>
      <StatusBar time="9:41" />
      <BottomNav active="Board" />
    </div>
  )
}

/** The app's "New medal" screen. */
export function MedalScreen() {
  return (
    <div className="scr md1">
      <div className="gl" />
      <u style={{ width: "340px", height: "340px" }} />
      <u style={{ width: "460px", height: "460px" }} />
      <u style={{ width: "600px", height: "600px" }} />
      <img alt="" className="sun" data-src={`${MEDIA}/sunburst.svg`} />
      <StatusBar time="9:41" />
      <div className="x">
        <Icon name="x" />
      </div>
      <p className="ey">New medal</p>
      <Medal icon="thanks" />
      <div className="h4">House Favorite</div>
      <p className="ln">Your housemates sent you 100 thanks.</p>
      <p className="tr">Tier 3 of 3</p>
      <div className="g">Keep it going</div>
    </div>
  )
}
