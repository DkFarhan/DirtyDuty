"use client"

import {
  createElement,
  useSyncExternalStore,
  type ComponentType,
  type FunctionComponent,
  type ReactElement,
} from "react"
import { AppShellLoading } from "./app-shell-status"

/**
 * A screen in a file of its own. Once the file is loaded it renders at once, like any component;
 * until then it is the app's loading page. Nothing loads by rendering it: the screen slot and the
 * quiet loader (screen-slot.tsx, use-load-screens-quietly.ts) call {@link LazyScreen.load}.
 */
export type LazyScreen<Props = object> = FunctionComponent<Props> & {
  isLoaded: () => boolean
  /** Fetches the file, or joins a fetch under way. After a failure the next call tries again. */
  load: () => Promise<void>
}

const listeners = new Set<() => void>()

/** Tells {@link listener} whenever a screen's file has loaded. */
export function onScreenLoaded(listener: () => void) {
  listeners.add(listener)
  return () => void listeners.delete(listener)
}

export function lazyScreen<Props extends object>(
  importScreen: () => Promise<ComponentType<Props>>,
): LazyScreen<Props> {
  let Loaded: ComponentType<Props> | null = null
  let loading: Promise<void> | null = null

  const Screen: FunctionComponent<Props> = (props) => {
    // It listens itself: at a start nothing around it may be drawn again when the file arrives.
    const Component = useSyncExternalStore(
      onScreenLoaded,
      () => Loaded,
      () => null,
    )
    return Component ? createElement(Component, props) : <AppShellLoading />
  }

  return Object.assign(Screen, {
    isLoaded: () => Loaded !== null,
    load: () => {
      if (Loaded) return Promise.resolve()
      loading ??= importScreen()
        .then((component) => {
          Loaded = component
          for (const listener of [...listeners]) listener()
        })
        .finally(() => {
          loading = null
        })
      return loading
    },
  })
}

/** The lazy screen {@link element} shows, if it is one. */
export function lazyScreenOf(element: ReactElement): LazyScreen | null {
  const { type } = element
  return typeof type === "function" && "load" in type ? (type as LazyScreen) : null
}
