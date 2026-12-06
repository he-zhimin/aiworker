import { acceptHMRUpdate, defineStore } from 'pinia'
import { ref, computed } from 'vue'
import { workspaceTeamApi } from '@/api/index'
import type { Capability, WorkspaceRole } from '@/composables/capabilities'
import { ROLE_LEVEL } from '@/composables/capabilities'
import { STORAGE_KEYS } from '@/utils/storageKeys'

export interface Workspace {
  // Backend-issued Snowflake id — kept as a string for its whole lifecycle so a
  // Number() round-trip never truncates the 19-digit value (see CLAUDE.md).
  id: string
  name: string
  slug: string
  description?: string
  basePath?: string
  ownerId?: string
  settingsJson?: string
  createTime?: string
  updateTime?: string
  /** Real membership role; null for global admins viewing a workspace they have not joined. */
  memberRole?: WorkspaceRole | null
  roleLevel?: number
  isGlobalAdmin?: boolean
  /** Equals memberRole for normal users; 'owner' for global admins. */
  effectiveRole?: WorkspaceRole | null
}

export const useWorkspaceStore = defineStore('workspace', () => {
  const workspaces = ref<Workspace[]>([])
  // Stored as a string: the workspace id is a 19-digit Snowflake, so a Number()
  // coercion here would corrupt every non-default workspace id and the reloaded
  // value would match no workspace, silently snapping back to Default.
  const currentWorkspaceId = ref<string | null>(
    localStorage.getItem(STORAGE_KEYS.workspaceId) || null
  )
  const loading = ref(false)

  // RBAC: capabilities for the current workspace, sourced from the backend.
  // accessLoaded gates router guards so we never render a protected route on a
  // half-initialized store.
  const currentCapabilities = ref<Set<Capability>>(new Set())
  const accessLoaded = ref(false)
  let accessInFlight: Promise<void> | null = null
  // 在途请求对应的工作区 id：仅当在途请求目标同一工作区时才复用，避免切工作区后
  // 复用旧 Promise（见下方 refreshAccess 注释）。
  let accessInFlightWs: string | null = null
  // 单调序号：每次发起刷新自增，只有「最新」一次的结果才允许写入能力集合。
  // 否则旧工作区延迟返回的响应可能覆盖新工作区的能力，造成能力与工作区错位的竞态。
  let accessReqSeq = 0

  const currentWorkspace = computed(() =>
    workspaces.value.find((ws) => ws.id === currentWorkspaceId.value) || workspaces.value[0] || null
  )

  const currentRole = computed<WorkspaceRole | null>(() => {
    const ws = currentWorkspace.value
    return (ws?.effectiveRole as WorkspaceRole) || null
  })

  const isGlobalAdmin = computed(() => Boolean(currentWorkspace.value?.isGlobalAdmin))

  function can(cap: Capability): boolean {
    return accessLoaded.value && currentCapabilities.value.has(cap)
  }

  function isAtLeast(role: WorkspaceRole): boolean {
    if (!currentRole.value) return false
    return ROLE_LEVEL[currentRole.value] >= ROLE_LEVEL[role]
  }

  async function refreshAccess() {
    const id = currentWorkspaceId.value
    if (id == null) {
      currentCapabilities.value = new Set()
      accessLoaded.value = true
      return
    }
    // 仅当在途请求目标同一工作区时才复用；目标不同（刚切工作区）则发起新请求。
    // 否则 switchWorkspace 后再 await refreshAccess，会复用旧工作区的在途 Promise，
    // 把旧能力写回 currentCapabilities —— currentWorkspaceId 已变、能力却是旧的错位：
    // 路由守卫据此可能误判，把 /settings/agent-context 重定向到 /chat（点「上下文」
    // 却进了对话）；或上下文文件接口因 X-Workspace-Id 与能力不匹配而 403，页面空白
    // （点「上下文」没反应）。
    if (accessInFlight && accessInFlightWs === id) return accessInFlight
    accessInFlightWs = id
    const seq = ++accessReqSeq
    accessInFlight = (async () => {
      try {
        const res: any = await workspaceTeamApi.getAccess(id)
        const caps: string[] = res?.data?.capabilities || []
        // 仅当本次仍是「最新」请求时才写入，避免旧工作区延迟响应覆盖新工作区能力。
        if (seq === accessReqSeq) {
          currentCapabilities.value = new Set(caps as Capability[])
        }
      } catch (e) {
        console.warn('Failed to fetch workspace access:', e)
        if (seq === accessReqSeq) currentCapabilities.value = new Set()
      } finally {
        // accessLoaded 只允许由「最新」请求点亮，确保守卫在能力真正就绪前不会用旧集合判定。
        if (seq === accessReqSeq) {
          accessLoaded.value = true
          accessInFlight = null
          accessInFlightWs = null
        }
      }
    })()
    return accessInFlight
  }

  async function fetchWorkspaces() {
    loading.value = true
    try {
      const res: any = await workspaceTeamApi.list()
      workspaces.value = res.data || []
      if (
        !currentWorkspaceId.value ||
        !workspaces.value.find((ws) => ws.id === currentWorkspaceId.value)
      ) {
        if (workspaces.value.length > 0) {
          await switchWorkspace(workspaces.value[0].id)
          return
        }
      }
      await refreshAccess()
    } catch (e) {
      console.warn('Failed to fetch workspaces:', e)
    } finally {
      loading.value = false
    }
  }

  async function switchWorkspace(id: string) {
    currentWorkspaceId.value = id
    localStorage.setItem(STORAGE_KEYS.workspaceId, id)
    accessLoaded.value = false
    currentCapabilities.value = new Set()
    await refreshAccess()
  }

  return {
    workspaces,
    currentWorkspaceId,
    currentWorkspace,
    currentRole,
    isGlobalAdmin,
    currentCapabilities,
    accessLoaded,
    loading,
    can,
    isAtLeast,
    fetchWorkspaces,
    switchWorkspace,
    refreshAccess,
  }
})

// Enable HMR for this store: editing it during `pnpm dev` patches the live
// store instead of requiring a full page reload. Stripped from prod builds.
if (import.meta.hot) {
  import.meta.hot.accept(acceptHMRUpdate(useWorkspaceStore, import.meta.hot))
}
