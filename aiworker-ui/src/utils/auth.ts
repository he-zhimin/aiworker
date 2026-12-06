import { STORAGE_KEYS } from '@/utils/storageKeys'

/**
 * 认证工具函数
 * 统一处理 token 失效跳转和自动续期
 */

let isRedirecting = false

/**
 * 用户主动登出：清除本地会话并回到登录页。
 * 刻意用整页跳转而不是 router.push —— 这样 keepAlive 缓存的 ChatConsole 与
 * 模块级变量（cachedAgents 等）会被真正清空，杜绝跨用户数据泄漏。
 */
export function logout() {
  localStorage.removeItem(STORAGE_KEYS.token)
  localStorage.removeItem(STORAGE_KEYS.username)
  localStorage.removeItem(STORAGE_KEYS.role)
  window.location.href = '/login'
}

/**
 * 处理认证失败：清除 token 并跳转登录页
 * 使用 isRedirecting 标记防止多个并发请求同时触发跳转
 */
export function handleAuthFailure() {
  localStorage.removeItem(STORAGE_KEYS.token)
  localStorage.removeItem(STORAGE_KEYS.username)
  localStorage.removeItem(STORAGE_KEYS.role)
  // 已经在登录页则不再跳转，避免死循环
  if (window.location.pathname === '/login') {
    return
  }
  if (!isRedirecting) {
    isRedirecting = true
    window.location.href = '/login'
  }
}

/**
 * 从响应头中提取新 token 并更新 localStorage
 * 支持 fetch Headers 和 Axios headers（对象格式）
 */
export function updateTokenFromHeader(headers: any) {
  if (!headers) return
  const newToken =
    typeof headers.get === 'function'
      ? headers.get('x-new-token')
      : headers['x-new-token']
  if (newToken && typeof newToken === 'string') {
    localStorage.setItem(STORAGE_KEYS.token, newToken)
  }
}
