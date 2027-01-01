"use client"

import { createContext, useCallback, useContext, useEffect, useMemo, useRef, useState } from "react"
import { ApiError } from "@/lib/auth/api"
import { useAuth } from "@/lib/auth/auth-context"
import { useRetryOnReturn } from "@/lib/use-retry-on-return"
import { householdApi, type CreateHouseholdInput, type Household } from "./api"

export type HouseholdStatus = "loading" | "empty" | "has-households" | "error"

type HouseholdContextValue = {
  households: Household[]
  activeHousehold: Household | null
  status: HouseholdStatus
  error: string | null
  isRefreshing: boolean
  createdHouseholdInvite: Household | null
  refresh: () => Promise<Household[]>
  selectHousehold: (householdId: string) => void
  updateHousehold: (household: Household) => void
  removeHousehold: (householdId: string) => Household[]
  create: (input: CreateHouseholdInput) => Promise<Household>
  queueCreatedHouseholdInvite: (household: Household | null) => void
}

const HouseholdContext = createContext<HouseholdContextValue | null>(null)

function messageFor(error: unknown) {
  return error instanceof ApiError
    ? error.message
    : "Unable to load your households. Please try again."
}

export function HouseholdProvider({ children }: { children: React.ReactNode }) {
  const { user, isAuthenticated, isLoading: isAuthLoading, features } = useAuth()
  const userId = user?.userId ?? null
  const isVerified = features.emailVerification === false || user?.emailVerified === true
  // Every household API is refused until the terms and age check are done, so nothing is asked and
  // it stays "loading": accepting then loads them, and nobody is sent away from where they were.
  const reviewDue = user?.legalAcceptanceRequired === true
  const [households, setHouseholds] = useState<Household[]>([])
  const [selectedHouseholdId, setSelectedHouseholdId] = useState<string | null>(null)
  const [status, setStatus] = useState<HouseholdStatus>("loading")
  const [error, setError] = useState<string | null>(null)
  const [isRefreshing, setIsRefreshing] = useState(false)
  const [loadedUserId, setLoadedUserId] = useState<string | null>(null)
  const [statusUserId, setStatusUserId] = useState<string | null>(null)
  const householdsRef = useRef<Household[]>([])
  const loadedUserIdRef = useRef<string | null>(null)
  const requestSequence = useRef(0)
  const [createdHouseholdInvite, setCreatedHouseholdInvite] = useState<Household | null>(null)

  const refresh = useCallback(async () => {
    if (!isAuthenticated || !isVerified) {
      requestSequence.current += 1
      householdsRef.current = []
      loadedUserIdRef.current = null
      setHouseholds([])
      setSelectedHouseholdId(null)
      setLoadedUserId(null)
      setStatusUserId(userId)
      setStatus("empty")
      setError(null)
      setIsRefreshing(false)
      return []
    }

    const requestId = ++requestSequence.current
    const requestUserId = userId
    const hasCurrentData = requestUserId !== null && loadedUserIdRef.current === requestUserId
    setStatusUserId(requestUserId)
    setError(null)
    if (!hasCurrentData) {
      setStatus("loading")
    }
    setIsRefreshing(true)
    try {
      const result = await householdApi.list()
      if (requestId !== requestSequence.current || requestUserId !== userId) return result
      householdsRef.current = result
      setHouseholds(result)
      setSelectedHouseholdId((selectedId) =>
        result.some((household) => household.id === selectedId)
          ? selectedId
          : (result[0]?.id ?? null),
      )
      setStatus(result.length === 0 ? "empty" : "has-households")
      loadedUserIdRef.current = requestUserId
      setLoadedUserId(requestUserId)
      setError(null)
      return result
    } catch (cause) {
      if (requestId === requestSequence.current && requestUserId === userId) {
        setError(messageFor(cause))
        if (!hasCurrentData) setStatus("error")
      }
      throw cause
    } finally {
      if (requestId === requestSequence.current) setIsRefreshing(false)
    }
  }, [isAuthenticated, isVerified, userId])

  useEffect(() => {
    if (isAuthLoading) return
    requestSequence.current += 1
    householdsRef.current = []
    loadedUserIdRef.current = null
    setHouseholds([])
    setSelectedHouseholdId(null)
    setLoadedUserId(null)
    setCreatedHouseholdInvite(null)
    setStatusUserId(userId)
    setIsRefreshing(false)
    setError(null)
    if (!isAuthenticated || !isVerified) {
      setStatus("empty")
      return
    }
    setStatus("loading")
    if (reviewDue) return
    void refresh().catch(() => undefined)
  }, [isAuthenticated, isAuthLoading, isVerified, refresh, reviewDue, userId])

  useRetryOnReturn(error !== null, refresh)

  const create = useCallback(
    async (input: CreateHouseholdInput) => {
      const created = await householdApi.create(input)
      await refresh().catch(() => undefined)
      return created
    },
    [refresh],
  )

  const queueCreatedHouseholdInvite = useCallback((household: Household | null) => {
    setCreatedHouseholdInvite(household)
  }, [])

  // Checks the list as last committed (by refresh, update or remove), not this render's copy: a
  // caller that just awaited refresh() can select a household that list has only now added.
  const selectHousehold = useCallback((householdId: string) => {
    if (householdsRef.current.some((household) => household.id === householdId)) {
      setSelectedHouseholdId(householdId)
    }
  }, [])

  const updateHousehold = useCallback((updatedHousehold: Household) => {
    const nextHouseholds = householdsRef.current.map((household) =>
      household.id === updatedHousehold.id ? updatedHousehold : household,
    )
    householdsRef.current = nextHouseholds
    setHouseholds(nextHouseholds)
  }, [])

  const removeHousehold = useCallback((householdId: string) => {
    const nextHouseholds = householdsRef.current.filter((household) => household.id !== householdId)
    householdsRef.current = nextHouseholds
    setHouseholds(nextHouseholds)
    setSelectedHouseholdId((selectedId) =>
      selectedId === householdId ? (nextHouseholds[0]?.id ?? null) : selectedId,
    )
    setStatus(nextHouseholds.length === 0 ? "empty" : "has-households")
    setError(null)
    return nextHouseholds
  }, [])

  const visibleHouseholds =
    isAuthenticated && isVerified && loadedUserId === userId ? households : []
  const activeHousehold =
    visibleHouseholds.find((household) => household.id === selectedHouseholdId) ??
    visibleHouseholds[0] ??
    null

  const visibleStatus =
    isAuthenticated && isVerified && statusUserId !== userId ? "loading" : status
  const value = useMemo(
    () => ({
      households: visibleHouseholds,
      activeHousehold,
      status: visibleStatus,
      error,
      isRefreshing,
      createdHouseholdInvite,
      refresh,
      selectHousehold,
      updateHousehold,
      removeHousehold,
      create,
      queueCreatedHouseholdInvite,
    }),
    [
      visibleHouseholds,
      activeHousehold,
      visibleStatus,
      error,
      isRefreshing,
      createdHouseholdInvite,
      refresh,
      selectHousehold,
      updateHousehold,
      removeHousehold,
      create,
      queueCreatedHouseholdInvite,
    ],
  )

  return <HouseholdContext.Provider value={value}>{children}</HouseholdContext.Provider>
}

/** The households context, or null outside a provider (for screens that only read from it). */
export function useOptionalHouseholds() {
  return useContext(HouseholdContext)
}

export function useHouseholds() {
  const context = useContext(HouseholdContext)
  if (!context) throw new Error("useHouseholds must be used within a HouseholdProvider")
  return context
}
