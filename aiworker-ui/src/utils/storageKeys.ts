/**
 * Shared localStorage keys.
 *
 * Any key read or written by more than one module lives here so auth,
 * API headers, stores and views can never drift on spelling. Keys that
 * only one module owns may stay as a local constant next to its reader.
 */
export const STORAGE_KEYS = {
  token: 'token',
  userId: 'userId',
  username: 'username',
  nickname: 'nickname',
  role: 'role',
  avatar: 'avatar',
  workspaceId: 'mc-workspace-id',
  locale: 'aiworker_locale',
  thinkingEnabled: 'aiworker_thinking',
  convCollapsed: 'mc-conv-collapsed',
  sidebarCollapsed: 'mc-sidebar-collapsed',
  onboardingDone: 'mc-onboarding-done',
} as const
