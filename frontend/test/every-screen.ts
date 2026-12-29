import { beforeAll } from "vitest"
import { appScreens } from "@/components/chore-sync/screen-files"

/** For tests of the whole app: every screen's file is there, as a moment after a real start. */
beforeAll(() => Promise.all(appScreens.map((screen) => screen.load())))
