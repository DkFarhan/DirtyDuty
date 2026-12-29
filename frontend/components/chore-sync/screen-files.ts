"use client"

import { lazyScreen, type LazyScreen } from "./lazy-screen"

/**
 * Every screen but Home, each in a file of its own. Home is what most starts open, so it comes with
 * the start itself.
 */
export const LoginScreen = lazyScreen(() =>
  import("./screens/login-screen").then((file) => file.LoginScreen),
)
export const RegisterScreen = lazyScreen(() =>
  import("./screens/register-screen").then((file) => file.RegisterScreen),
)
export const WelcomeScreen = lazyScreen(() =>
  import("./screens/welcome-screen").then((file) => file.WelcomeScreen),
)
export const CreateHouseholdScreen = lazyScreen(() =>
  import("./screens/create-household-screen").then((file) => file.CreateHouseholdScreen),
)
export const JoinHouseholdScreen = lazyScreen(() =>
  import("./screens/join-household-screen").then((file) => file.JoinHouseholdScreen),
)
export const JoinLinkScreen = lazyScreen(() =>
  import("./screens/join-link-screen").then((file) => file.JoinLinkScreen),
)
export const MyChoresScreen = lazyScreen(() =>
  import("./screens/my-chores-screen").then((file) => file.MyChoresScreen),
)
export const HouseholdScreen = lazyScreen(() =>
  import("./screens/household-screen").then((file) => file.HouseholdScreen),
)
export const ActivityScreen = lazyScreen(() =>
  import("./screens/activity-screen").then((file) => file.ActivityScreen),
)
export const ChoreHistoryScreen = lazyScreen(() =>
  import("./screens/chore-history-screen").then((file) => file.ChoreHistoryScreen),
)
export const AdminScreen = lazyScreen(() =>
  import("./screens/admin-screen").then((file) => file.AdminScreen),
)
export const ChoreFormScreen = lazyScreen(() =>
  import("./screens/chore-form-screen").then((file) => file.ChoreFormScreen),
)
export const ProfileScreen = lazyScreen(() =>
  import("./screens/profile-screen").then((file) => file.ProfileScreen),
)
export const HouseholdSettingsScreen = lazyScreen(() =>
  import("./screens/household-settings-screen").then((file) => file.HouseholdSettingsScreen),
)
export const NotificationsScreen = lazyScreen(() =>
  import("./screens/notifications-screen").then((file) => file.NotificationsScreen),
)
export const NotificationPreferencesScreen = lazyScreen(() =>
  import("./screens/notification-preferences-screen").then(
    (file) => file.NotificationPreferencesScreen,
  ),
)
export const EditProfileScreen = lazyScreen(() =>
  import("./screens/edit-profile-screen").then((file) => file.EditProfileScreen),
)
export const PrivacySecurityScreen = lazyScreen(() =>
  import("./screens/privacy-security-screen").then((file) => file.PrivacySecurityScreen),
)
export const HelpSupportScreen = lazyScreen(() =>
  import("./screens/help-support-screen").then((file) => file.HelpSupportScreen),
)
export const ForgotPasswordScreen = lazyScreen(() =>
  import("./screens/forgot-password-screen").then((file) => file.ForgotPasswordScreen),
)
export const ResetPasswordScreen = lazyScreen(() =>
  import("./screens/reset-password-screen").then((file) => file.ResetPasswordScreen),
)
export const LegalAcceptanceScreen = lazyScreen(() =>
  import("./screens/legal-acceptance-screen").then((file) => file.LegalAcceptanceScreen),
)
export const AppearanceScreen = lazyScreen(() =>
  import("./screens/appearance-screen").then((file) => file.AppearanceScreen),
)
export const InsightsScreen = lazyScreen(() =>
  import("./screens/insights-screen").then((file) => file.InsightsScreen),
)
export const EmailVerificationScreen = lazyScreen(() =>
  import("./screens/email-verification-screen").then((file) => file.EmailVerificationScreen),
)
export const DisplayNamePersonalizationScreen = lazyScreen(() =>
  import("./screens/display-name-personalization-screen").then(
    (file) => file.DisplayNamePersonalizationScreen,
  ),
)
export const BoardScreen = lazyScreen(() =>
  import("./screens/board-screen").then((file) => file.BoardScreen),
)
export const BoardPostScreen = lazyScreen(() =>
  import("./screens/board-post-screen").then((file) => file.BoardPostScreen),
)
export const BoardPostFormScreen = lazyScreen(() =>
  import("./screens/board-post-form-screen").then((file) => file.BoardPostFormScreen),
)
export const BoardPastScreen = lazyScreen(() =>
  import("./screens/board-past-screen").then((file) => file.BoardPastScreen),
)
export const AwayModeScreen = lazyScreen(() =>
  import("./screens/away-mode-screen").then((file) => file.AwayModeScreen),
)
export const CalendarScreen = lazyScreen(() =>
  import("./screens/calendar-screen").then((file) => file.CalendarScreen),
)
export const ProgressScreen = lazyScreen(() =>
  import("./screens/progress-screen").then((file) => file.ProgressScreen),
)
export const HallOfFameScreen = lazyScreen(() =>
  import("./screens/hall-of-fame-screen").then((file) => file.HallOfFameScreen),
)
export const TrophyCaseScreen = lazyScreen(() =>
  import("./screens/trophy-case-screen").then((file) => file.TrophyCaseScreen),
)

/** For someone signed out: what comes before the app itself, in the order it is likely needed. */
export const entryScreens: LazyScreen[] = [
  LoginScreen,
  RegisterScreen,
  ForgotPasswordScreen,
  EmailVerificationScreen,
  LegalAcceptanceScreen,
  DisplayNamePersonalizationScreen,
  WelcomeScreen,
  CreateHouseholdScreen,
  JoinHouseholdScreen,
  JoinLinkScreen,
  ResetPasswordScreen,
]

/** For someone signed in: the other main tabs, then what opens from them, then everything else. */
export const appScreens: LazyScreen<never>[] = [
  MyChoresScreen,
  BoardScreen,
  HouseholdScreen,
  ProgressScreen,
  NotificationsScreen,
  ProfileScreen,
  ChoreFormScreen,
  BoardPostScreen,
  BoardPostFormScreen,
  CalendarScreen,
  AdminScreen,
  ActivityScreen,
  ChoreHistoryScreen,
  HouseholdSettingsScreen,
  NotificationPreferencesScreen,
  EditProfileScreen,
  PrivacySecurityScreen,
  HelpSupportScreen,
  AppearanceScreen,
  InsightsScreen,
  BoardPastScreen,
  AwayModeScreen,
  HallOfFameScreen,
  TrophyCaseScreen,
  ...entryScreens,
]
