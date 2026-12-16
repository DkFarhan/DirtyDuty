/**
 * How long the launch splash stays at least, and how long it takes to fade out, in ms. Tests set
 * both to 0 (test/fast-launch.ts) so each full-app test does not wait out a second of splash. A
 * module of its own, with no imports, so the test setup can change it without loading the app.
 */
export const launchTiming = { minimumSplashMs: 900, splashExitMs: 180 }
