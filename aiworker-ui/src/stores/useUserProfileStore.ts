import { computed, ref } from 'vue'
import { defineStore } from 'pinia'
import { authApi } from '@/api/index'
import { STORAGE_KEYS } from '@/utils/storageKeys'

/**
 * 当前登录账号的资料（昵称 / 头像）。
 *
 * 头像来源：账号页上传的 `/user-avatars/...`；为空时各界面继续显示首字母。
 * 登录后由 MainLayout 调用 `load()` 从 `/auth/me` 拉取，上传/清除后直接
 * 更新这里的 ref，MainLayout、对话页消息头像会同步变化。
 */
export const useUserProfileStore = defineStore('userProfile', () => {
  const username = ref(localStorage.getItem(STORAGE_KEYS.username) || 'User')
  const nickname = ref(localStorage.getItem(STORAGE_KEYS.nickname) || '')
  const role = ref(localStorage.getItem(STORAGE_KEYS.role) || 'user')
  const avatar = ref(localStorage.getItem(STORAGE_KEYS.avatar) || '')
  const loaded = ref(false)

  let inflight: Promise<void> | null = null

  const displayName = computed(() => nickname.value || username.value || 'User')
  const initial = computed(() => displayName.value.charAt(0).toUpperCase())

  function persist() {
    localStorage.setItem(STORAGE_KEYS.username, username.value)
    localStorage.setItem(STORAGE_KEYS.nickname, nickname.value)
    localStorage.setItem(STORAGE_KEYS.role, role.value)
    localStorage.setItem(STORAGE_KEYS.avatar, avatar.value)
  }

  function setAvatar(url: string | null | undefined) {
    avatar.value = url || ''
    localStorage.setItem(STORAGE_KEYS.avatar, avatar.value)
  }

  async function load(force = false) {
    if (loaded.value && !force) return
    if (inflight) return inflight
    inflight = (async () => {
      try {
        const res: any = await authApi.me()
        const me = res?.data
        if (me) {
          username.value = me.username || username.value
          nickname.value = me.nickname || ''
          role.value = me.role || role.value
          avatar.value = me.avatar || ''
          persist()
        }
      } catch {
        // 保持 localStorage 中的旧值，避免网络抖动把界面清空
      } finally {
        loaded.value = true
        inflight = null
      }
    })()
    return inflight
  }

  return {
    username,
    nickname,
    role,
    avatar,
    loaded,
    displayName,
    initial,
    setAvatar,
    load,
  }
})