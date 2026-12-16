import { launchTiming } from "@/components/chore-sync/launch-timing"

/**
 * No minimum splash in tests: every render of the app shell otherwise waits about a second of real
 * time before the app shows, which made the long app-shell files slow enough to time out when the
 * whole suite runs. launch-experience.test.tsx restores the real timing to test it.
 */
launchTiming.minimumSplashMs = 0
launchTiming.splashExitMs = 0
