import { api } from "@/lib/auth/api"

export type Notification = {
  id: string
  type: string
  category: string
  priority: string
  title: string
  message: string
  referenceType: string | null
  referenceId: string | null
  status: string
  scheduledAt: string | null
  sentAt: string | null
  deliveredAt: string | null
  readAt: string | null
  createdAt: string
}

/** An open request that needs this person's answer, worded as its notification is. */
export type WaitingRequest = {
  id: string
  householdId: string
  title: string
  message: string
  createdAt: string
}

/** One page of the list, newest first. The last three describe the list; first page only. */
export type NotificationPage = {
  items: Notification[]
  nextCursor: string | null
  /** The newest notification there was: pass it to {@link notificationApi.readUpTo}. */
  readUpTo: string | null
  newCount: number | null
  waiting: WaitingRequest[] | null
}

export type NotificationPreferences = {
  choreAssignedEnabled: boolean
  choreRemindersEnabled: boolean
  overdueEnabled: boolean
  choreCompletionEnabled: boolean
  householdUpdatesEnabled: boolean
  quietHoursStart: string | null
  quietHoursEnd: string | null
  /** Pushes wait until the end of quiet hours (in-app rows still appear right away). */
  quietHoursEnabled: boolean
  notificationStyleOverride: NotificationStyle | null
  householdNotificationStyle: NotificationStyle
  funnyNotificationsEnabled: boolean
  competitiveNotificationsEnabled: boolean
  pushEnabled: boolean
  /** The daily grouped Thanks push and its in-app entry (Progress phase 7). */
  thanksEnabled: boolean
  /** Opt-in: a short summary of your week after it closes, Monday after noon. Off by default. */
  weeklyRecapPushEnabled: boolean
  /** Opt-in: Saturday evening, when your streak could break at the close. Off by default. */
  streakRiskPushEnabled: boolean
}

export type NotificationStyle = "NORMAL" | "FUNNY" | "MOTIVATIONAL" | "COMPETITIVE" | "MINIMAL"

export type PushPublicKey = {
  publicKey: string | null
  available: boolean
}

export type PushSubscriptionHealth = {
  status: "CONFIRMED" | "SYNC_REQUIRED" | "DISABLED"
  lastClientConfirmedAt: string | null
}

export type PushTestNotificationResult = {
  status: "ACCEPTED" | "FAILED" | "UNAVAILABLE" | "DISABLED"
  category:
    | "PUSH_SERVICE_ACCEPTED"
    | "SUBSCRIPTION_EXPIRED"
    | "PROVIDER_REJECTED"
    | "PROVIDER_ERROR"
    | "PUSH_NOT_CONFIGURED"
    | "PREFERENCE_DISABLED"
}

export const notificationApi = {
  page: (cursor?: string | null) =>
    api.get<NotificationPage>(
      `/api/notifications/page${cursor ? `?cursor=${encodeURIComponent(cursor)}` : ""}`,
    ),
  /** Marks everything delivered up to {@link upTo} as read; later arrivals stay new. */
  readUpTo: (upTo: string) =>
    api.patch<{ readAt: string }>("/api/notifications/read-up-to", { upTo }),
  /** Whether what a notification opens is still there. */
  target: (id: string) =>
    api.get<{ available: boolean }>(`/api/notifications/${encodeURIComponent(id)}/target`),
  unreadCount: () => api.get<{ count: number }>("/api/notifications/unread-count"),
  markRead: (id: string) => api.patch<void>(`/api/notifications/${encodeURIComponent(id)}/read`),
  pushPublicKey: () => api.get<PushPublicKey>("/api/notifications/push/public-key"),
  subscribePush: (subscription: { endpoint: string; publicKey: string; authSecret: string }) =>
    api.put<void>("/api/notifications/push-subscriptions", subscription),
  confirmPushSubscription: (subscription: {
    endpoint: string
    publicKey: string
    authSecret: string
  }) =>
    api.post<PushSubscriptionHealth>("/api/notifications/push-subscriptions/confirm", subscription),
  unsubscribePush: (endpoint: string) =>
    api.post<void>("/api/notifications/push-subscriptions/unsubscribe", { endpoint }),
  testPushNotification: (endpointFingerprint: string) =>
    api.post<PushTestNotificationResult>("/api/notifications/push-subscriptions/test", {
      endpointFingerprint,
    }),
  setHouseholdStyle: (householdId: string, style: NotificationStyle) =>
    api.put<void>(`/api/notifications/households/${encodeURIComponent(householdId)}/style`, {
      style,
    }),
  preferences: async () =>
    normalizePreferences(await api.get<NotificationPreferences>("/api/notifications/preferences")),
  updatePreferences: async (preferences: NotificationPreferences) =>
    normalizePreferences(
      await api.put<NotificationPreferences>(
        "/api/notifications/preferences",
        serializePreferences(preferences),
      ),
    ),
}

function normalizePreferences(preferences: NotificationPreferences): NotificationPreferences {
  return {
    ...preferences,
    choreAssignedEnabled: preferences.choreAssignedEnabled ?? true,
    choreRemindersEnabled: preferences.choreRemindersEnabled ?? true,
    overdueEnabled: preferences.overdueEnabled ?? true,
    choreCompletionEnabled: preferences.choreCompletionEnabled ?? true,
    householdUpdatesEnabled: preferences.householdUpdatesEnabled ?? true,
    notificationStyleOverride: preferences.notificationStyleOverride ?? null,
    householdNotificationStyle: preferences.householdNotificationStyle ?? "NORMAL",
    funnyNotificationsEnabled: preferences.funnyNotificationsEnabled ?? false,
    competitiveNotificationsEnabled: preferences.competitiveNotificationsEnabled ?? true,
    pushEnabled: preferences.pushEnabled ?? false,
    thanksEnabled: preferences.thanksEnabled ?? true,
    weeklyRecapPushEnabled: preferences.weeklyRecapPushEnabled ?? false,
    streakRiskPushEnabled: preferences.streakRiskPushEnabled ?? false,
    quietHoursStart: preferences.quietHoursStart?.slice(0, 5) ?? null,
    quietHoursEnd: preferences.quietHoursEnd?.slice(0, 5) ?? null,
    quietHoursEnabled: preferences.quietHoursEnabled ?? false,
  }
}

function serializePreferences(
  preferences: NotificationPreferences,
): Omit<NotificationPreferences, "householdNotificationStyle"> {
  return {
    choreAssignedEnabled: preferences.choreAssignedEnabled,
    choreRemindersEnabled: preferences.choreRemindersEnabled,
    overdueEnabled: preferences.overdueEnabled,
    choreCompletionEnabled: preferences.choreCompletionEnabled,
    householdUpdatesEnabled: preferences.householdUpdatesEnabled,
    quietHoursStart:
      preferences.quietHoursStart && preferences.quietHoursStart.length === 5
        ? `${preferences.quietHoursStart}:00`
        : preferences.quietHoursStart,
    quietHoursEnd:
      preferences.quietHoursEnd && preferences.quietHoursEnd.length === 5
        ? `${preferences.quietHoursEnd}:00`
        : preferences.quietHoursEnd,
    quietHoursEnabled: preferences.quietHoursEnabled,
    notificationStyleOverride: preferences.notificationStyleOverride,
    funnyNotificationsEnabled: preferences.funnyNotificationsEnabled,
    competitiveNotificationsEnabled: preferences.competitiveNotificationsEnabled,
    pushEnabled: preferences.pushEnabled,
    thanksEnabled: preferences.thanksEnabled,
    weeklyRecapPushEnabled: preferences.weeklyRecapPushEnabled,
    streakRiskPushEnabled: preferences.streakRiskPushEnabled,
  }
}
