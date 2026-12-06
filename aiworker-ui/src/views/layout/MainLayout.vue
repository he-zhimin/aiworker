<template>
  <div class="app-layout">
    <!-- 移动端背景遮罩 -->
    <Transition name="fade">
      <div v-if="isMobile && mobileMenuOpen" class="sidebar-backdrop" @click="mobileMenuOpen = false"></div>
    </Transition>

    <!-- 左侧导航栏 -->
    <aside class="sidebar" :class="{ collapsed: sidebarCollapsed && !isMobile, 'mobile-open': mobileMenuOpen }">
      <!-- Logo -->
      <div class="sidebar-logo">
        <div v-if="effectiveCollapsed" class="logo-icon">
          <img class="logo-icon-img" src="/logo/aiworker_icon.png" alt="AIWorker" />
        </div>
        <transition name="fade">
          <div v-if="!effectiveCollapsed" class="logo-text">
            <img class="logo-wordmark" src="/logo/aiworker_wordmark_black.png" alt="AIWorker" />
            <span class="logo-version">v{{ appVersion }}</span>
          </div>
        </transition>
      </div>

      <!-- 工作区切换：已移除。工作区浏览/切换收敛到员工页的工作区筛选下拉。 -->

      <div class="sidebar-nav-pure-wrapper">
        <!-- 导航菜单 -->
        <nav class="sidebar-nav">
          <template v-for="group in navGroups" :key="group.key">
            <div class="nav-group">
              <div v-if="!effectiveCollapsed" class="nav-group-title">{{ group.label }}</div>
              <template v-for="item in group.items" :key="item.path">
                <!-- 父级有子菜单 -->
                <template v-if="item.children && item.children.length">
                  <div
                    class="nav-group-parent"
                    :class="{ 'is-open': !effectiveCollapsed && openMenus[item.path] }"
                    @click="toggleSubmenu(item)"
                  >
                    <span class="nav-icon" v-html="item.icon"></span>
                    <span v-if="!effectiveCollapsed" class="nav-label">{{ item.label }}</span>
                    <svg
                      v-if="!effectiveCollapsed"
                      class="nav-chevron"
                      width="14"
                      height="14"
                      viewBox="0 0 24 24"
                      fill="none"
                      stroke="currentColor"
                      stroke-width="2.5"
                      stroke-linecap="round"
                      stroke-linejoin="round"
                    >
                      <polyline points="9 18 15 12 9 6" />
                    </svg>
                    <McTooltip
                      v-if="effectiveCollapsed"
                      :content="item.tooltip || item.label"
                      placement="right"
                    >
                      <span class="nav-icon" v-html="item.icon"></span>
                    </McTooltip>
                  </div>
                  <!-- 子菜单（展开时渲染） -->
                  <div v-if="!effectiveCollapsed && openMenus[item.path]" class="nav-children">
                    <template v-for="child in item.children" :key="child.path">
                      <div v-if="child.groupLabel" class="nav-sub-group">{{ child.groupLabel }}</div>
                      <McTooltip
                        :content="child.tooltip || child.label"
                        placement="right"
                        :disabled="sidebarCollapsed"
                      >
                        <router-link
                          :to="child.path"
                          class="nav-item nav-item--sub"
                          :class="{ active: isChildActive(child) }"
                          :title="child.tooltip || ''"
                          @click="onNavClick"
                        >
                          <span v-if="child.icon" class="nav-icon" v-html="child.icon"></span>
                          <span class="nav-label">{{ child.label }}</span>
                        </router-link>
                      </McTooltip>
                    </template>
                  </div>
                </template>
                <!-- 普通菜单项（无子菜单） -->
                <template v-else>
                  <McTooltip
                    :content="item.tooltip || item.label"
                    placement="right"
                    :disabled="!effectiveCollapsed"
                  >
                    <router-link
                      :to="item.path"
                      class="nav-item"
                      :class="{ active: isNavItemActive(item) }"
                      :title="effectiveCollapsed ? '' : (item.tooltip || '')"
                      @click="onNavClick"
                    >
                      <span class="nav-icon" v-html="item.icon"></span>
                      <span v-if="!effectiveCollapsed" class="nav-label">{{ item.label }}</span>
                    </router-link>
                  </McTooltip>
                </template>
              </template>
            </div>
          </template>
        </nav>
      </div>

      <!-- 底部 -->
      <div class="sidebar-footer">
        <template v-if="!sidebarCollapsed || isMobile">
          <!--
            Status row: two side-by-side status cards. Doctor health on the left
            stays always visible; the auto-approve chip on the right only renders
            when at least one grant is active. When the chip is hidden, flex
            naturally lets the doctor card expand to full width again — so the
            row never wastes vertical space the way a stacked banner did.
          -->
          <div class="footer-status-row">
            <button
              class="health-indicator"
              :class="[healthStatus, { 'is-half': autoApproveSummary && autoApproveSummary.count > 0 }]"
              @click="showDoctor = true"
              :title="t('doctor.title')"
            >
              <span class="health-dot"></span>
              <span class="health-label">{{ t('doctor.title') }}</span>
            </button>
            <button
              v-if="autoApproveSummary && autoApproveSummary.count > 0"
              class="auto-approve-chip"
              @click="goAutoApproveSettings"
              :title="t('approval.grant.title')"
            >
              <span class="auto-approve-chip__dot"></span>
              <el-icon :size="13"><Unlock /></el-icon>
              <span class="auto-approve-chip__label">{{ t('approval.grant.chipShort', { count: autoApproveSummary.count }) }}</span>
            </button>
          </div>

          </template>

        <template v-else>
          <div class="collapsed-footer-actions">
            <button class="footer-icon-btn" :class="healthStatus" @click="showDoctor = true" :title="t('doctor.title')">
              <span class="health-dot"></span>
            </button>
          </div>
        </template>
      </div>
    </aside>

    <!-- 主区：60px 毛玻璃顶栏 + 内容。
         顶栏横跨主内容与右侧任务轨（对齐参考项目）；小屏隐藏，改由 .mobile-topbar
         承担移动端 chrome。浮层不放进 .app-body，避免被 .main-content 的裁切影响。 -->
    <div class="app-main">
      <header class="app-header">
        <!-- 左：折叠开关 + 面包屑 -->
        <div class="app-header__left">
          <button
            class="header-icon-btn header-sidebar-toggle"
            :class="{ 'is-collapsed': effectiveCollapsed }"
            :title="sidebarToggleLabel"
            :aria-label="sidebarToggleLabel"
            @click="toggleSidebar"
          >
            <!-- Hamburger 折叠按钮：三条水平线 + 左侧折叠箭头（Ant Design menu-unfold/menu-fold），折叠态旋转 180° -->
            <svg
              class="header-sidebar-toggle__icon"
              :class="{ 'is-active': effectiveCollapsed }"
              width="18"
              height="18"
              viewBox="0 0 1024 1024"
              xmlns="http://www.w3.org/2000/svg"
              fill="currentColor"
            >
              <path d="M408 442h480c4.4 0 8-3.6 8-8v-56c0-4.4-3.6-8-8-8H408c-4.4 0-8 3.6-8 8v56c0 4.4 3.6 8 8 8zm-8 204c0 4.4 3.6 8 8 8h480c4.4 0 8-3.6 8-8v-56c0-4.4-3.6-8-8-8H408c-4.4 0-8 3.6-8 8v56zm504-486H120c-4.4 0-8 3.6-8 8v56c0 4.4 3.6 8 8 8h784c4.4 0 8-3.6 8-8v-56c0-4.4-3.6-8-8-8zm0 632H120c-4.4 0-8 3.6-8 8v56c0 4.4 3.6 8 8 8h784c4.4 0 8-3.6 8-8v-56c0-4.4-3.6-8-8-8zM142.4 642.1L298.7 519a8.84 8.84 0 0 0 0-13.9L142.4 381.9c-5.8-4.6-14.4-.5-14.4 6.9v246.3a8.9 8.9 0 0 0 14.4 7z" />
            </svg>
          </button>
          <nav class="header-breadcrumb">
            <template v-if="currentNavLocation.group">
              <span class="header-breadcrumb__group">{{ currentNavLocation.group }}</span>
              <span class="header-breadcrumb__sep">/</span>
            </template>
            <span class="header-breadcrumb__page">{{ currentNavLocation.page }}</span>
          </nav>
        </div>

        <!-- 右：搜索 + 外观 + 语言 + 通知 + 账户。桌面专用 —— 顶栏在 ≤768px 隐藏。
             搜索刻意不展示 Ctrl+K 提示：那个快捷键仍是「跳到员工页」，与此处搜索不同。 -->
        <div class="app-header__right">
          <NavSearch :destinations="navDestinations" @navigate="onNavClick" />

          <!-- 外观 -->
          <button
            ref="themeAnchor"
            class="header-icon-btn"
            :title="t('nav.themeLabel')"
            :aria-label="t('nav.themeLabel')"
            :aria-expanded="themeMenuOpen"
            @click="themeMenuOpen = !themeMenuOpen"
          >
            <svg v-if="themeStore.mode === 'light'" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <circle cx="12" cy="12" r="5" />
              <line x1="12" y1="1" x2="12" y2="3" /><line x1="12" y1="21" x2="12" y2="23" />
              <line x1="4.22" y1="4.22" x2="5.64" y2="5.64" /><line x1="18.36" y1="18.36" x2="19.78" y2="19.78" />
              <line x1="1" y1="12" x2="3" y2="12" /><line x1="21" y1="12" x2="23" y2="12" />
              <line x1="4.22" y1="19.78" x2="5.64" y2="18.36" /><line x1="18.36" y1="5.64" x2="19.78" y2="4.22" />
            </svg>
            <svg v-else-if="themeStore.mode === 'dark'" width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <path d="M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z" />
            </svg>
            <svg v-else width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <rect x="2" y="3" width="20" height="14" rx="2" />
              <line x1="8" y1="21" x2="16" y2="21" /><line x1="12" y1="17" x2="12" y2="21" />
            </svg>
          </button>
          <DropdownMenu
            :open="themeMenuOpen"
            :anchor="themeAnchor"
            :items="themeMenuItems"
            :width="180"
            align="right"
            @select="onThemeSelect"
            @close="themeMenuOpen = false"
          />

          <!-- 语言 -->
          <button
            ref="languageAnchor"
            class="header-lang-btn"
            :title="t('nav.languageLabel')"
            :aria-label="t('nav.languageLabel')"
            :aria-expanded="languageMenuOpen"
            @click="languageMenuOpen = !languageMenuOpen"
          >
            {{ currentLocaleShort }}
          </button>
          <DropdownMenu
            :open="languageMenuOpen"
            :anchor="languageAnchor"
            :items="languageMenuItems"
            :width="180"
            align="right"
            @select="onLanguageSelect"
            @close="languageMenuOpen = false"
          />

          <!-- 通知 -->
          <button
            ref="notificationAnchor"
            class="header-icon-btn header-notification-btn"
            :title="t('nav.notifications')"
            :aria-label="t('nav.notifications')"
            :aria-expanded="notificationMenuOpen"
            @click="notificationMenuOpen = !notificationMenuOpen"
          >
            <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">
              <path d="M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9" />
              <path d="M13.73 21a2 2 0 0 1-3.46 0" />
            </svg>
            <span v-if="notificationTotal > 0" class="header-notification-badge">{{ notificationTotal }}</span>
          </button>
          <DropdownMenu
            :open="notificationMenuOpen"
            :anchor="notificationAnchor"
            :items="notificationItems"
            :width="270"
            align="right"
            @select="onNotificationSelect"
            @close="notificationMenuOpen = false"
          />

          <!-- 账户：直接进账户页，不再用下拉菜单 -->
          <router-link
            to="/account"
            class="header-account-btn"
            :title="t('nav.account')"
            :aria-label="t('nav.account')"
          >
            <img
              v-if="userProfile.avatar"
              class="header-account-btn__img"
              :src="userProfile.avatar"
              :alt="userProfile.displayName"
            />
            <span v-else class="header-account-btn__avatar">{{ userInitial }}</span>
          </router-link>
        </div>
      </header>

      <div class="app-body">
        <!-- 主内容区 -->
        <main class="main-content">
          <!-- 移动端顶部栏 -->
          <div v-if="isMobile" class="mobile-topbar">
            <button class="mobile-menu-btn" @click="mobileMenuOpen = true" :title="t('common.expandSidebar')">
              <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <line x1="3" y1="6" x2="21" y2="6"/>
                <line x1="3" y1="12" x2="21" y2="12"/>
                <line x1="3" y1="18" x2="21" y2="18"/>
              </svg>
            </button>
            <span class="mobile-topbar-title">AI<span class="logo-name-highlight">Worker</span></span>
          </div>
          <!-- RFC-074 PR-1 fix: include route.path in the key so two different
               keepAlive routes (e.g. /channels and /settings/models) don't collide
               on the same vnode slot. Without this, switching between two keep-alive
               routes leaves both component trees mounted because Vue sees identical
               keys and patches in place. The comment must live OUTSIDE <keep-alive>
               — KeepAlive treats comments as children and rejects "more than one". -->
          <router-view v-slot="{ Component, route }">
            <keep-alive>
              <component :is="Component" :key="`${workspaceRouteKey}:${route.path}`" v-if="route.meta?.keepAlive" />
            </keep-alive>
            <component :is="Component" :key="`${workspaceRouteKey}:${route.path}`" v-if="!route.meta?.keepAlive" />
          </router-view>
        </main>

        <!-- 列宽拖拽手柄（中心区 ↔ 任务监视器） -->
        <div
          v-if="taskMonitorActive && !isMobile"
          class="rail-resize-handle"
          :class="{ dragging: railResizing }"
          role="separator"
          aria-orientation="vertical"
          :aria-valuenow="railWidth"
          :title="t('chat.runOverview.resizeRail')"
          @pointerdown="onRailResizeStart"
        ></div>

        <!-- 任务监视器（右侧轨道）：计划 / 子 Agent / 工具 / 人工接管 / 审计 -->
        <aside
          v-if="taskMonitorActive"
          class="task-monitor-rail"
          :class="{ hidden: isMobile }"
          :style="railStyle"
        >
          <RunOverviewPanel
            v-if="taskMonitorContext"
            v-model:collapsed="railCollapsed"
            embedded
            :keep-visible="taskMonitorSticky"
            :messages="taskMonitorMessages"
            :is-generating="taskMonitorGenerating"
            :agent-type="taskMonitorAgentType"
          />
        </aside>
      </div>
    </div>

    <OnboardingWizard v-if="showOnboarding" @close="showOnboarding = false" />
    <DoctorDrawer :visible="showDoctor" @close="showDoctor = false" @status="onHealthStatus" />
</div>
</template>

<script setup lang="ts">
import { STORAGE_KEYS } from '@/utils/storageKeys'
import { ref, computed, watch, watchEffect, shallowRef, provide, onMounted, onBeforeUnmount } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { warmRouteChunks } from '@/router'
import { useIsMobile, useMediaQuery } from '@/composables/useBreakpoint'
import { useI18n } from 'vue-i18n'
import { useThemeStore } from '@/stores/useThemeStore'
import { version as appVersion } from '../../../package.json'
import type { ThemeMode } from '@/stores/useThemeStore'
import { http, settingsApi, setupApi, approvalApi } from '@/api/index'
import type { ActiveGrantsSummary, Message } from '@/types'
import type { ChatSessionState } from '@/composables/chatSession'
import OnboardingWizard from '@/views/Onboarding/OnboardingWizard.vue'
import DoctorDrawer from '@/views/Doctor/DoctorDrawer.vue'
import McTooltip from '@/components/common/McTooltip.vue'
import DropdownMenu, { type DropdownMenuItem } from '@/components/common/DropdownMenu.vue'
import NavSearch, { type NavSearchDestination } from '@/components/common/NavSearch.vue'
import { useNotificationCenter } from '@/composables/useNotificationCenter'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { useUserProfileStore } from '@/stores/useUserProfileStore'
import { useAgentStore } from '@/stores/useAgentStore'
import { useCronJobStore } from '@/stores/useCronJobStore'
import { applyLocale, currentLocale, type AppLocale } from '@/i18n'
import { Unlock } from '@element-plus/icons-vue'
import RunOverviewPanel from '@/components/chat/RunOverviewPanel.vue'
import { CHAT_SESSION_KEY, hasRunOverviewContent, shouldShowTaskMonitor } from '@/composables/chatSession'

const router = useRouter()
const route = useRoute()
const { t } = useI18n()
const themeStore = useThemeStore()
const workspaceStore = useWorkspaceStore()
const userProfile = useUserProfileStore()
const agentStore = useAgentStore()
const cronJobStore = useCronJobStore()
const sidebarCollapsed = ref(localStorage.getItem(STORAGE_KEYS.sidebarCollapsed) === 'true')
// 顶栏下拉菜单的开关与锚点（DropdownMenu 用锚点做定位）。
const themeMenuOpen = ref(false)
const themeAnchor = ref<HTMLElement | null>(null)
const languageMenuOpen = ref(false)
const languageAnchor = ref<HTMLElement | null>(null)

// 顶栏通知铃：侧栏菜单项上的徽标已取消，计数统一在这里呈现。
const notificationMenuOpen = ref(false)
const notificationAnchor = ref<HTMLElement | null>(null)

// ChatConsole 注入此 holder 并写入会话状态（子→父方向故由布局发牌）。
// null 表示当前没有挂载中的聊天会话，任务轨随之隐藏。
const taskMonitorContext = shallowRef<ChatSessionState | null>(null)
provide(CHAT_SESSION_KEY, taskMonitorContext)

// 所有员工生成中时显示；空闲时仅在出现计划 / 委派 / 产物后保持。
// 同时仅在 /chat 路由下显示，避免其他页面挂着上一场会话的运行数据。
//
// 粘性：会话一旦出现过计划 / 委派 / 产物，整条右轨就保持到切换会话为止。
// 否则每轮新消息都会先用一条空的 assistant 占位（content 未到前 hasContent=false），
// 以及轮次结束后 DB 快照覆盖本地消息，都会让右轨反复卸载/重挂 → "一闪一闪"。
const stickyConversationId = ref<string | null>(null)

/** 最后一条 assistant 消息属于哪个会话（用于识别消息尚未切换完的中间态）。 */
function latestAssistantConversationId(list: Message[]): string | null {
  for (let i = list.length - 1; i >= 0; i--) {
    const m = list[i]
    if (m.role === 'assistant') return (m as any).conversationId || null
  }
  return null
}

watchEffect(() => {
  const ctx = taskMonitorContext.value
  const cid = ctx?.conversationId.value || null
  const list = ctx?.messages.value ?? []
  // 没有会话 / 消息仍属于上一个会话：清掉粘性，等新会话的真实消息到达。
  if (!cid || latestAssistantConversationId(list) !== cid) {
    stickyConversationId.value = null
    return
  }
  if (hasRunOverviewContent(list)) stickyConversationId.value = cid
})

const taskMonitorActive = computed(() => {
  if (!route.path.startsWith('/chat')) return false
  const ctx = taskMonitorContext.value
  if (!ctx) return false
  return shouldShowTaskMonitor(
    ctx.messages.value,
    ctx.isGenerating.value,
    stickyConversationId.value,
    ctx.conversationId.value,
  )
})

/** 当前会话已触发过粘性（面板本体也要保持挂载，避免右轨里出现空白列）。 */
const taskMonitorSticky = computed(() => {
  const ctx = taskMonitorContext.value
  return !!ctx && !!stickyConversationId.value && stickyConversationId.value === ctx.conversationId.value
})

// shallowRef 不做深层解包，模板里 taskMonitorContext.messages 拿到的是 Ref 本身，
// 因此在此显式派生出普通值供 RunOverviewPanel 绑定。
const taskMonitorMessages = computed<Message[]>(() => taskMonitorContext.value?.messages.value ?? [])
const taskMonitorGenerating = computed(() => taskMonitorContext.value?.isGenerating.value ?? false)
const taskMonitorAgentType = computed(() => taskMonitorContext.value?.agentType.value)

// ============ 任务监视器列宽拖拽 ============
// 中心区 flex:1 自适应，右轨为固定宽度；手柄的可用范围受视口与最小可读宽度约束。
const RAIL_WIDTH_KEY = 'mc-task-monitor-width'
const RAIL_WIDTH_DEFAULT = 380
const RAIL_WIDTH_MIN = 300
/** 折叠态仅留把手（与 .run-overview.is-collapsed 的宽度保持一致）。 */
const RAIL_COLLAPSED_WIDTH = 44
/** 右轨最大不超过视口 45%，保证中心 chat 区始终占据主导。 */
const railWidthMax = computed(() =>
  Math.round(Math.min(560, Math.max(RAIL_WIDTH_MIN, window.innerWidth * 0.45))),
)

const railWidth = ref(
  (() => {
    const saved = Number(localStorage.getItem(RAIL_WIDTH_KEY))
    return Number.isFinite(saved) && saved > 0 ? saved : RAIL_WIDTH_DEFAULT
  })(),
)

const railResizing = ref(false)

/** 面板折叠时整条轨道收缩为把手宽度（与 .run-overview.is-collapsed 一致）。 */
const railCollapsed = ref(false)
const railStyle = computed(() => ({
  width: (railCollapsed.value ? RAIL_COLLAPSED_WIDTH : railWidth.value) + 'px',
}))

function onRailResizeStart(e: PointerEvent) {
  if (e.button !== 0) return
  e.preventDefault()
  railResizing.value = true
  // 拖拽期间屏蔽文本选中与 iframe 抢占指针，避免中心区内容被"刮擦"选中。
  document.body.classList.add('mc-col-resizing')

  const onMove = (ev: PointerEvent) => {
    // 右轨右缘与视口右缘之间隔着 14px margin，先扣掉再换算宽度。
    const next = window.innerWidth - 14 - ev.clientX
    railWidth.value = Math.min(
      railWidthMax.value,
      Math.max(RAIL_WIDTH_MIN, Math.round(next)),
    )
  }
  const onUp = () => {
    window.removeEventListener('pointermove', onMove)
    window.removeEventListener('pointerup', onUp)
    window.removeEventListener('pointercancel', onUp)
    railResizing.value = false
    document.body.classList.remove('mc-col-resizing')
    localStorage.setItem(RAIL_WIDTH_KEY, String(railWidth.value))
  }
  window.addEventListener('pointermove', onMove)
  window.addEventListener('pointerup', onUp)
  window.addEventListener('pointercancel', onUp)
}

// 视口剧烈变化（如折叠侧栏模式切换）时，已保存宽度可能越界，先夹到合法区间。
watch(
  railWidthMax,
  (max) => {
    if (railWidth.value > max) railWidth.value = max
    if (railWidth.value < RAIL_WIDTH_MIN) railWidth.value = RAIL_WIDTH_MIN
  },
  { immediate: true },
)

// Workspace 切换时通过 key 变化让 router-view 重新挂载，避免 hard reload 破坏运行状态
const workspaceRouteKey = computed(() => `ws-${workspaceStore.currentWorkspaceId ?? 'none'}`)
const showOnboarding = ref(false)
const showDoctor = ref(false)
const healthStatus = ref('unknown')

function onHealthStatus(status: string) {
  healthStatus.value = status
}

async function fetchHealthStatus() {
  try {
    const res: any = await http.get('/system/health')
    const data = res?.data || res
    healthStatus.value = data?.overall || 'healthy'
  } catch {
    healthStatus.value = 'unknown'
  }
}

// Active auto-approve grants summary — drives the red "auto-approve active (N)"
// chip in the sidebar footer. Red (not green) is intentional: this is a
// security-reducing setting and the UI should keep reminding the user it's on.
const autoApproveSummary = ref<ActiveGrantsSummary | null>(null)
async function fetchAutoApproveSummary() {
  try {
    const res: any = await approvalApi.activeSummary()
    autoApproveSummary.value = res?.data || res
  } catch {
    autoApproveSummary.value = null
  }
}
function goAutoApproveSettings() {
  router.push('/security/auto-approve')
}

// Attention signals for the header notification bell. All three come from one
// shared 15s poller so multiple consumers don't multiply HTTP traffic; the
// poller is admin-only, so a non-admin simply sees all-zero counts.
const { stuckAgents, pendingApprovals, failedWikiJobs } = useNotificationCenter()

// 移动端状态
const mobileMenuOpen = ref(false)
const userExplicitCollapse = ref(localStorage.getItem(STORAGE_KEYS.sidebarCollapsed) === 'true')

const isMobile = useIsMobile()
// 中等屏幕自动折叠（≤1024px）
const compactViewport = useMediaQuery('(max-width: 1024px)')

// Mobile breakpoint side effects: close the drawer when the layout flips
// between mobile and desktop.
watch(isMobile, (mobile) => {
  if (!mobile) mobileMenuOpen.value = false
})

// Auto-collapse the sidebar on narrow desktop unless the user set it explicitly.
watch(compactViewport, (compact) => {
  if (!userExplicitCollapse.value) sidebarCollapsed.value = compact
}, { immediate: true })

function openAgentsMenu() {
  if (!workspaceStore.can('manage:agents' as never)) return
  if (route.path !== '/agents') router.push('/agents')
}

function fireNewChatShortcut() {
  if (route.path === '/chat') {
    window.dispatchEvent(new CustomEvent('mc:chat-shortcut', { detail: 'newChat' }))
  } else {
    router.push({ path: '/chat', query: { action: 'newChat' } })
  }
}

function isEditableTarget(el: EventTarget | null): boolean {
  if (!(el instanceof HTMLElement)) return false
  if (el.isContentEditable) return true
  const tag = el.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA' || tag === 'SELECT') return true
  return false
}

function onGlobalKeydown(e: KeyboardEvent) {
  const mod = e.metaKey || e.ctrlKey
  if (!mod || e.altKey) return
  const key = e.key.toLowerCase()
  if (key !== 'k' && key !== 'n') return
  // Ctrl+N within an editable field should keep its native behavior; Ctrl+K
  // is rarely used by browsers (Firefox uses it for search-bar focus), but we
  // still want to let the chat input handle native paste / undo unblocked.
  if (key === 'n' && isEditableTarget(e.target)) return
  e.preventDefault()
  if (key === 'k') {
    openAgentsMenu()
  } else {
    fireNewChatShortcut()
  }
}

onMounted(async () => {
  void userProfile.load()
  window.addEventListener('keydown', onGlobalKeydown)

  // Check onboarding status
  if (!localStorage.getItem(STORAGE_KEYS.onboardingDone)) {
    try {
      const res: any = await setupApi.onboardingStatus()
      if (res?.data && !res.data.hasDefaultModel) {
        showOnboarding.value = true
      }
    } catch {
      // If endpoint doesn't exist yet, skip onboarding
    }
  }

  // Fetch initial health status for sidebar indicator
  fetchHealthStatus()
  // Auto-approve chip count. Cheap query (single SELECT COUNT) so we just
  // fetch on mount and on workspace switch (handled by router-view key change
  // which re-mounts the route subtree).
  fetchAutoApproveSummary()
  // Sidebar attention counts (live / security) are driven by
  // useNotificationCenter — it polls when admins are mounted.

  // 侧栏三块的数据源：员工列表 / 自动触发器（项目分组直接读 workspaceStore）。
  // agent / cron-job 都是 workspace 维度，切换工作区后由下方 watch 重新拉取。
  void agentStore.fetchAgents()
  void cronJobStore.fetchJobs()

  // Warm every lazy route chunk into the browser cache while the tab is
  // idle, so sidebar navigation never depends on a live chunk fetch while an
  // agent run keeps the backend busy (issue #515).
  warmRouteChunks()
})

// 员工 / 触发器随工作区切换重新拉取（accessLoaded 重置说明 refreshAccess 已在进行，
// 两个 list 接口按当前 workspace 鉴权，正好在新上下文就绪后取数）。
watch(
  () => workspaceStore.currentWorkspaceId,
  () => {
    void agentStore.fetchAgents()
    void cronJobStore.fetchJobs()
  },
)

onBeforeUnmount(() => {
  window.removeEventListener('keydown', onGlobalKeydown)
})

function onNavClick() {
  if (isMobile.value) mobileMenuOpen.value = false
}

const userInitial = computed(() => userProfile.initial)
const effectiveCollapsed = computed(() => sidebarCollapsed.value && !isMobile.value)
const sidebarToggleLabel = computed(() => sidebarCollapsed.value ? t('common.expandSidebar') : t('common.collapseSidebar'))
// 顶栏「外观」与「语言」两个小下拉。active 标记当前选中项，
// DropdownMenu 据此画前置对勾。
const themeMenuItems = computed<DropdownMenuItem[]>(() => [
  { key: 'light', label: t('nav.themeLight'), active: themeStore.mode === 'light' },
  { key: 'dark', label: t('nav.themeDark'), active: themeStore.mode === 'dark' },
  { key: 'system', label: t('nav.themeSystem'), active: themeStore.mode === 'system' },
])

const languageMenuItems = computed<DropdownMenuItem[]>(() => [
  { key: 'zh-CN', label: t('settings.languageOptions.zhCN'), active: currentLocale.value === 'zh-CN' },
  { key: 'en-US', label: t('settings.languageOptions.enUS'), active: currentLocale.value === 'en-US' },
])

// 语言按钮上的短标签：英文显示 EN，其余显示中。
const currentLocaleShort = computed(() => (currentLocale.value === 'en-US' ? 'EN' : '中'))

function onThemeSelect(item: DropdownMenuItem) {
  if (item.key) themeStore.setMode(item.key as ThemeMode)
}

function onLanguageSelect(item: DropdownMenuItem) {
  if (item.key) void changeLocale(item.key as AppLocale)
}

// 通知条目只列真正有数的项；全为 0 时给一行禁用提示，避免点开是空面板。
const notificationItems = computed<DropdownMenuItem[]>(() => {
  const items: DropdownMenuItem[] = []
  if (pendingApprovals.value > 0) {
    items.push({ key: 'approvals', label: t('notifications.pendingApprovals', { n: pendingApprovals.value }) })
  }
  if (failedWikiJobs.value > 0) {
    items.push({ key: 'wiki', label: t('notifications.failedWikiJobs', { n: failedWikiJobs.value }) })
  }
  if (stuckAgents.value > 0) {
    items.push({ key: 'live', label: t('nav.stuckAgents', { n: stuckAgents.value }) })
  }
  if (!items.length) items.push({ label: t('nav.noNotifications'), disabled: true })
  items.push({ key: 'all', label: t('notifications.viewAll') })
  return items
})

const notificationTotal = computed(
  () => pendingApprovals.value + failedWikiJobs.value + stuckAgents.value,
)

function onNotificationSelect(item: DropdownMenuItem) {
  // 与侧栏徽标原来的落点保持一致：审批 → 安防，知识库失败 → 知识库，
  // 卡住的员工 → 员工页的实时视图。
  if (item.key === 'approvals') router.push('/security')
  else if (item.key === 'wiki') router.push('/wiki')
  else if (item.key === 'live') router.push({ path: '/agents', query: { view: 'live' } })
  else if (item.key === 'all') router.push('/notifications')
}

// Capability-gated nav. Each item declares a capability or globalAdmin flag;
// useWorkspaceStore.can() decides visibility from the backend access set so
// the sidebar can't drift from the route guard or controller annotations.
type NavItem = {
  path: string
  label: string
  icon: string
  tooltip?: string
  groupLabel?: string
  requiredCapability?:
    | 'chat'
    | 'view:wiki'
    | 'view:memory'
    | 'view:dashboard'
    | 'manage:wiki'
    | 'manage:agents'
    | 'manage:skills'
    | 'manage:channels'
    | 'manage:models'
    | 'manage:security'
    | 'manage:settings'
  globalAdmin?: boolean
  children?: NavItem[]
}

// Track which parent submenus are currently expanded. Key is the parent item's path.
const openMenus = ref<Record<string, boolean>>({})

function toggleSubmenu(item: { path: string; children?: NavItem[] }) {
  if (!item.children || item.children.length === 0) return
  const alreadyOpen = openMenus.value[item.path]
  openMenus.value[item.path] = !alreadyOpen
  // When opening, immediately navigate to the first child so the user sees
  // content without having to click twice.
  if (!alreadyOpen && item.children.length) {
    router.push(item.children[0].path)
  }
}

// Auto-expand a parent if the current route matches one of its children.
function expandIfActive(item: { path: string; children?: { path: string }[] }) {
  if (!item.children || item.children.length === 0) return
  if (openMenus.value[item.path]) return
  const isChildActive = item.children.some((child) => {
    if (!child.path) return false
    if (child.path === route.path) return true
    // Support prefix matching (e.g. /settings/models/x → /settings/models)
    return route.path.startsWith(child.path + '/') || route.path.startsWith(child.path)
  })
  if (isChildActive) openMenus.value[item.path] = true
}

function filterNav(items: NavItem[]): NavItem[] {
  // Default deny while access is still loading — render an empty group rather
  // than flashing the full menu before refreshAccess() returns.
  if (!workspaceStore.accessLoaded) return []
  return items.filter((item) => {
    if (item.globalAdmin) return workspaceStore.isGlobalAdmin
    if (item.requiredCapability && !workspaceStore.can(item.requiredCapability as never)) return false
    return true
  })
}

const navGroups = computed(() => [
  {
    key: 'core',
    label: t('nav.core'),
    items: filterNav([
      {
        path: '/dashboard',
        label: t('nav.dashboard', 'Dashboard'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="3" width="7" height="7"/><rect x="14" y="3" width="7" height="7"/><rect x="14" y="14" width="7" height="7"/><rect x="3" y="14" width="7" height="7"/></svg>`,
        requiredCapability: 'view:dashboard',
      },
      {
        path: '/chat',
        label: t('nav.chat'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z"/></svg>`,
        requiredCapability: 'chat',
      },
      {
        path: '/agents',
        label: t('nav.agents'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="8" r="4"/><path d="M20 21a8 8 0 1 0-16 0"/></svg>`,
        requiredCapability: 'manage:agents',
      },
      {
        path: '/teams',
        label: t('nav.teams'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"/><circle cx="9" cy="7" r="4"/><path d="M23 21v-2a4 4 0 0 0-3-3.87"/><path d="M16 3.13a4 4 0 0 1 0 7.75"/></svg>`,
        requiredCapability: 'manage:agents',
      },
      {
        path: '/wiki',
        label: t('nav.wiki'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 19.5A2.5 2.5 0 0 1 6.5 17H20"/><path d="M6.5 2H20v20H6.5A2.5 2.5 0 0 1 4 19.5v-15A2.5 2.5 0 0 1 6.5 2z"/><line x1="8" y1="7" x2="16" y2="7"/><line x1="8" y1="11" x2="14" y2="11"/></svg>`,
        requiredCapability: 'view:wiki',
      },
      {
        path: '/memory',
        label: t('nav.memory'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M12 2a4 4 0 0 1 4 4v2a4 4 0 0 1-8 0V6a4 4 0 0 1 4-4z"/><path d="M16 14H8a4 4 0 0 0-4 4v2h16v-2a4 4 0 0 0-4-4z"/><line x1="12" y1="11" x2="12" y2="14"/></svg>`,
        requiredCapability: 'view:memory',
      },
      {
        path: '/enterprise',
        label: t('nav.enterprise'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M3 21h18"/><path d="M5 21V7l7-4 7 4v14"/><path d="M9 9h.01"/><path d="M9 12h.01"/><path d="M9 15h.01"/><path d="M9 18h.01"/><path d="M15 9h.01"/><path d="M15 12h.01"/><path d="M15 15h.01"/><path d="M15 18h.01"/></svg>`,
        requiredCapability: 'manage:agents',
      },
      {
        // Requirements are readable by any workspace member; write access is
        // narrowed server-side to the owner / global admin.
        path: '/requirements',
        label: t('nav.requirements'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M9 11l3 3L22 4"/><path d="M21 12v7a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h11"/></svg>`,
      },
    ] as NavItem[]),
  },
  {
    key: 'connect',
    label: t('nav.connect'),
    items: filterNav([
      {
        path: '/channels',
        label: t('nav.channels'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07A19.5 19.5 0 0 1 4.69 12a19.79 19.79 0 0 1-3.07-8.67A2 2 0 0 1 3.6 1.18h3a2 2 0 0 1 2 1.72c.127.96.361 1.903.7 2.81a2 2 0 0 1-.45 2.11L7.91 8.73a16 16 0 0 0 6.29 6.29l1.62-1.62a2 2 0 0 1 2.11-.45c.907.339 1.85.573 2.81.7A2 2 0 0 1 22 16.92z"/></svg>`,
        requiredCapability: 'manage:channels',
      },
      {
        path: '/skills',
        label: t('nav.skills'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polygon points="12 2 15.09 8.26 22 9.27 17 14.14 18.18 21.02 12 17.77 5.82 21.02 7 14.14 2 9.27 8.91 8.26 12 2"/></svg>`,
        requiredCapability: 'manage:skills',
      },
      {
        path: '/sops',
        label: t('nav.sops'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M4 4h16v4H4z"/><path d="M4 12h10v8H4z"/><path d="M18 12h2v8h-2z"/><path d="M9 16h.01"/></svg>`,
        requiredCapability: 'manage:skills',
      },
      {
        path: '/content-calendar',
        label: t('nav.contentCalendar'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="3" y="4" width="18" height="18" rx="2" ry="2"/><line x1="16" y1="2" x2="16" y2="6"/><line x1="8" y1="2" x2="8" y2="6"/><line x1="3" y1="10" x2="21" y2="10"/></svg>`,
        requiredCapability: 'manage:agents',
      },
      {
        path: '/plugins',
        label: t('nav.plugins'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><rect x="2" y="7" width="20" height="14" rx="2" ry="2"/><path d="M16 3h-8v4h8V3z"/></svg>`,
        requiredCapability: 'manage:settings',
      },
      // RFC-090 Phase 4: Activity 提升到顶层
      {
        path: '/activity',
        label: t('nav.activity'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><polyline points="22 12 18 12 15 21 9 3 6 12 2 12"/></svg>`,
        requiredCapability: 'manage:security',
      },
    ] as NavItem[]),
  },
  {
    key: 'system',
    label: t('nav.system'),
    items: filterNav([
      {
        path: '/settings',
        label: t('nav.settingsGroup', '系统设置'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><circle cx="12" cy="12" r="3"/><path d="M19.07 4.93a10 10 0 0 1 0 14.14M4.93 4.93a10 10 0 0 0 0 14.14"/></svg>`,
        requiredCapability: 'manage:settings',
        children: [
          // 通用
          {
            path: '/settings/models',
            label: t('settings.sections.model', '模型管理'),
            icon: '',
            groupLabel: t('nav.settingsSubGroups.general', '通用'),
          },
          {
            path: '/settings/system',
            label: t('settings.sections.system', '系统设置'),
            icon: '',
          },
          // 媒体能力
          {
            path: '/settings/image',
            label: t('settings.sections.image', '图片生成'),
            icon: '',
            groupLabel: t('nav.settingsSubGroups.media', '媒体能力'),
          },
          {
            path: '/settings/tts',
            label: t('settings.sections.tts', '语音合成'),
            icon: '',
          },
          {
            path: '/settings/stt',
            label: t('settings.sections.stt', '语音识别'),
            icon: '',
          },
          {
            path: '/settings/music',
            label: t('settings.sections.music', '音乐生成'),
            icon: '',
          },
          {
            path: '/settings/video',
            label: t('settings.sections.video', '视频生成'),
            icon: '',
          },
          {
            path: '/settings/model3d',
            label: t('settings.sections.model3d', '3D 生成'),
            icon: '',
          },
          // 工作空间
          {
            path: '/settings/workspaces',
            label: t('security.sections.workspaces', '工作空间'),
            icon: '',
            groupLabel: t('nav.settingsSubGroups.workspace', '工作空间'),
          },
          {
            path: '/settings/agent-context',
            label: t('nav.agentContext', '智能体上下文'),
            icon: '',
          },
          {
            path: '/settings/code-projects',
            label: t('settings.sections.codeProjects', '代码项目'),
            icon: '',
          },
          {
            path: '/settings/accounts',
            label: t('security.sections.accounts', '账号与权限'),
            icon: '',
          },
          // 高级功能
          {
            path: '/settings/scheduler',
            label: t('nav.scheduler', '调度中心'),
            icon: '',
            groupLabel: t('nav.settingsSubGroups.advanced', '高级功能'),
          },
          {
            path: '/settings/workflows',
            label: t('nav.workflows', '工作流'),
            icon: '',
          },
          {
            path: '/settings/skill-curator',
            label: t('settings.sections.skillCurator', '技能管家'),
            icon: '',
          },
          {
            path: '/settings/datasources',
            label: t('nav.datasources', '数据源'),
            icon: '',
          },
          {
            path: '/settings/mcp-servers',
            label: t('nav.mcpConnections', 'MCP 连接'),
            icon: '',
          },
          {
            path: '/settings/tools',
            label: t('nav.toolsCatalog', '工具目录'),
            icon: '',
          },
          {
            path: '/settings/proxy',
            label: t('settings.sections.proxy', '网络代理'),
            icon: '',
          },
          {
            path: '/settings/acp',
            label: t('nav.acpEndpoints', 'ACP 端点'),
            icon: '',
          },
          {
            path: '/settings/token-usage',
            label: t('nav.tokenUsage', 'Token 统计'),
            icon: '',
          },
          {
            path: '/settings/feature-flags',
            label: t('settings.sections.featureFlags', '功能开关'),
            icon: '',
          },
          {
            path: '/settings/about',
            label: t('settings.sections.about', '关于'),
            icon: '',
          },
        ],
      },
      {
        path: '/security',
        label: t('nav.systemSecurity', '安防'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2"><path d="M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z"/></svg>`,
        requiredCapability: 'manage:security',
        children: [
          {
            path: '/security/tool-guard',
            label: t('security.sections.toolGuard', '工具防护'),
            icon: '',
          },
          {
            path: '/security/file-guard',
            label: t('security.sections.fileGuard', '文件防护'),
            icon: '',
          },
          {
            path: '/security/audit-logs',
            label: t('security.sections.auditLogs', '审计日志'),
            icon: '',
          },
          {
            path: '/security/auto-approve',
            label: t('approval.grant.menu', '自动授权'),
            icon: '',
          },
        ],
      },
      {
        path: '/docs',
        label: t('nav.docs'),
        icon: `<svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M2 3h6a4 4 0 0 1 4 4v14a3 3 0 0 0-3-3H2z"/><path d="M22 3h-6a4 4 0 0 0-4 4v14a3 3 0 0 1 3-3h7z"/></svg>`,
      },
    ] as NavItem[]),
  },
].filter((group) => group.items.length > 0))

// Initialize openMenus: auto-open any parent whose child path matches the current route.
function expandActiveMenus() {
  for (const group of navGroups.value) {
    for (const item of group.items) {
      if (item.children && item.children.length) {
        expandIfActive(item)
      }
    }
  }
}

// 只在路由/权限变化时自动展开；不要用 watchEffect 监听 openMenus 本身，
// 否则用户手动收起当前菜单后会被立即重新展开。
watch(() => route.path, expandActiveMenus, { immediate: true })
watch(
  () => workspaceStore.accessLoaded,
  (loaded) => {
    if (loaded) expandActiveMenus()
  },
)

// 顶栏标题。优先取导航里的 i18n label —— route.meta.title 是英文硬编码，
// 在中文界面下会和侧栏文案对不上。详情路由（如 /settings/models/<id>）不在
// 导航表里，所以子项按最长前缀匹配兜底。
// 顶栏面包屑：分组名 + 页面名。分组名取导航表里的 group.label；详情路由
// （如 /settings/models/<id>）不在导航表里，按最长前缀匹配兜底。
const currentNavLocation = computed<{ group: string; page: string }>(() => {
  let bestPage = ''
  let bestGroup = ''
  let bestLen = 0
  const consider = (path: string, label: string, group: string): boolean => {
    if (!path) return false
    if (path === route.path) {
      bestPage = label
      bestGroup = group
      bestLen = Number.POSITIVE_INFINITY
      return true
    }
    if (route.path.startsWith(path + '/') && path.length > bestLen) {
      bestPage = label
      bestGroup = group
      bestLen = path.length
    }
    return false
  }
  for (const group of navGroups.value) {
    for (const item of group.items) {
      if (consider(item.path, item.label, group.label)) {
        return { group: bestGroup, page: bestPage }
      }
      for (const child of item.children ?? []) {
        if (consider(child.path, child.label, group.label)) {
          return { group: bestGroup, page: bestPage }
        }
      }
    }
  }
  // 不在导航表里的路由（如 /account）没有 i18n label，优先用 meta.titleKey
  // 取本地化文案，退而求其次才是英文 meta.title。
  const fallback = route.meta?.titleKey
    ? t(String(route.meta.titleKey))
    : String(route.meta?.title ?? '')
  return { group: bestGroup, page: bestPage || fallback }
})

// 顶栏搜索可跳转的目的地。带 children 的父项在侧栏里是折叠开关而不是路由，
// 所以只把叶子放进列表。
const navDestinations = computed<NavSearchDestination[]>(() => {
  const out: NavSearchDestination[] = []
  for (const group of navGroups.value) {
    for (const item of group.items) {
      if (item.children?.length) {
        for (const child of item.children) {
          if (child.path) out.push({ path: child.path, label: child.label, group: group.label })
        }
      } else if (item.path) {
        out.push({ path: item.path, label: item.label, group: group.label })
      }
    }
  }
  return out
})

function toggleSidebar() {
  sidebarCollapsed.value = !sidebarCollapsed.value
  userExplicitCollapse.value = sidebarCollapsed.value
  localStorage.setItem(STORAGE_KEYS.sidebarCollapsed, String(sidebarCollapsed.value))
}

function isNavItemActive(item: { path: string; label: string }) {
  if (item.path.startsWith('/settings')) {
    return route.path.startsWith('/settings')
  }
  if (item.path === '/security') {
    return route.path.startsWith('/security')
  }
  if (item.path === '/docs') {
    return route.path.startsWith('/docs')
  }
  return route.path === item.path
}

function isChildActive(child: { path: string }) {
  return route.path === child.path || route.path.startsWith(child.path + '/')
}

async function changeLocale(locale: AppLocale) {
  await applyLocale(locale)
  try {
    await settingsApi.update({ language: locale })
  } catch {
    // keep local preference even if backend persistence fails
  }
}

watch(() => route.fullPath, () => {
  if (isMobile.value) mobileMenuOpen.value = false
  themeMenuOpen.value = false
  languageMenuOpen.value = false
  notificationMenuOpen.value = false
})
</script>

<style scoped>
.app-layout {
  display: flex;
  height: 100vh;
  /* 刻意不设背景：底色由 body 提供，这样 body::before 的网格底纹才能透出来。
     原来这里是 background: var(--mc-bg)（不透明），会完全盖住底纹。 */
  background: transparent;
  overflow: hidden;
  position: relative;
}

/* ===== 主区（顶栏 + 内容）===== */
.app-main {
  flex: 1 1 auto;
  min-width: 0;
  display: flex;
  flex-direction: column;
}

/* 顶栏横跨主内容与右侧任务轨；浮层不放在 .app-body 内以免被裁 */
.app-header {
  flex: 0 0 auto;
  height: var(--mc-header-h);
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 0 16px;
  /* 与左侧导航同色，让顶栏和侧栏连成一条完整的 chrome 带。
     刻意不用毛玻璃：底色已经是实色，模糊只会白白付出合成开销。 */
  background: var(--mc-sidebar-bg);
  border-bottom: 1px solid var(--mc-border);
  position: relative;
  z-index: 2;
}

.app-header__left {
  flex: 1 1 auto;
  min-width: 0;
  display: flex;
  align-items: center;
  gap: 8px;
}

.app-header__right {
  flex: 0 0 auto;
  display: flex;
  align-items: center;
  gap: 6px;
}

.header-icon-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  padding: 0;
  border: 0;
  border-radius: 8px;
  background: none;
  color: var(--mc-text-secondary);
  cursor: pointer;
  flex-shrink: 0;
  transition: background 0.15s ease, color 0.15s ease;
}

.header-icon-btn:hover {
  background: var(--mc-bg-muted);
  color: var(--mc-text-primary);
}

/* 顶栏侧栏折叠开关：面板 + 指向侧栏的箭头，折叠态反转箭头。 */
.header-sidebar-toggle {
  color: var(--mc-text-secondary);
}

.header-sidebar-toggle:hover {
  background: var(--mc-bg-muted);
  color: var(--mc-text-primary);
}

.header-sidebar-toggle.is-collapsed {
  color: var(--mc-primary);
}

/* Hamburger 图标：折叠态旋转 180°（箭头反向指向展开方向） */
.header-sidebar-toggle__icon {
  display: block;
  transition: transform 0.2s ease;
}

.header-sidebar-toggle__icon.is-active {
  transform: rotate(180deg);
}

.header-lang-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 32px;
  height: 32px;
  padding: 0 6px;
  border: 0;
  border-radius: 8px;
  background: none;
  color: var(--mc-text-secondary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  flex-shrink: 0;
  transition: background 0.15s ease, color 0.15s ease;
}

.header-lang-btn:hover {
  background: var(--mc-bg-muted);
  color: var(--mc-text-primary);
}

.header-notification-badge {
  position: absolute;
  top: 1px;
  right: 1px;
  min-width: 15px;
  height: 15px;
  padding: 0 4px;
  border-radius: 999px;
  background: var(--mc-danger);
  color: var(--main-layout-header-notification-badge-text);
  font-size: 10px;
  font-weight: 700;
  line-height: 15px;
  text-align: center;
}

.header-breadcrumb {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  font-size: 13px;
}

.header-breadcrumb__group {
  color: var(--mc-text-tertiary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  flex-shrink: 0;
}

.header-breadcrumb__sep {
  color: var(--mc-text-tertiary);
  flex-shrink: 0;
}

.header-breadcrumb__page {
  font-size: 14px;
  font-weight: 600;
  color: var(--mc-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.header-account-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 32px;
  height: 32px;
  padding: 0;
  border: 0;
  border-radius: 999px;
  background: var(--mc-primary);
  color: var(--main-layout-header-account-btn-text);
  cursor: pointer;
  transition: box-shadow 0.15s ease;
}

.header-account-btn:hover,
.header-account-btn.active {
  box-shadow: 0 0 0 3px var(--mc-primary-bg);
}

.header-account-btn__avatar {
  font-size: 13px;
  font-weight: 600;
  line-height: 1;
}

.header-account-btn__img {
  width: 100%;
  height: 100%;
  display: block;
  object-fit: cover;
  border-radius: 999px;
}

.app-body {
  flex: 1 1 auto;
  min-height: 0;
  min-width: 0;
  display: flex;
}

/* ===== 侧边栏 ===== */
.sidebar {
  /* 去悬浮：贴边白底 + 硬右边框（参考项目），不再是有外边距的圆角玻璃卡 */
  width: 220px;
  min-width: 220px;
  margin: 0;
  background: var(--mc-sidebar-bg);
  border: 0;
  border-right: 1px solid var(--mc-border);
  border-radius: 0;
  box-shadow: none;
  display: flex;
  flex-direction: column;
  transition: width 0.2s ease, min-width 0.2s ease;
  overflow: hidden;
  position: relative;
  z-index: 1;
}

.sidebar.collapsed {
  width: 64px;
  min-width: 64px;
}

.sidebar-logo {
  display: flex;
  align-items: center;
  padding: 14px 14px 12px;
  border-bottom: 1px solid var(--mc-border-light);
  gap: 12px;
}

.sidebar.collapsed .sidebar-logo {
  flex-direction: column;
  justify-content: center;
  padding: 12px 10px;
  gap: 6px;
}

.logo-icon {
  width: 40px;
  height: 40px;
  border-radius: 12px;
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  overflow: hidden;
  background: linear-gradient(135deg, var(--main-layout-logo-icon-bg), var(--main-layout-logo-icon-bg-2));
  border: 1px solid var(--main-layout-logo-icon-border);
}

.logo-icon-img {
  width: 34px;
  height: 34px;
  display: block;
  object-fit: contain;
}

.logo-img {
  width: 34px;
  height: 34px;
  object-fit: contain;
  filter: drop-shadow(0 8px 18px var(--main-layout-logo-img-filter));
}

.logo-emoji { font-size: 16px; }

.logo-text {
  flex: 1;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  gap: 2px;
}

.logo-wordmark {
  height: 26px;
  width: auto;
  max-width: 100%;
  display: block;
  object-fit: contain;
}

/* The provided wordmark is black; invert it for the dark sidebar. */
html.dark .logo-wordmark { filter: invert(1); }

.logo-name {
  display: block;
  font-size: 16px;
  font-weight: 800;
  color: var(--mc-sidebar-logo-name);
  white-space: nowrap;
  letter-spacing: -0.03em;
}

.logo-name-highlight {
  color: var(--mc-primary);
}

.logo-version {
  display: block;
  font-size: 10px;
  color: var(--mc-text-tertiary);
  letter-spacing: 0.04em;
  text-transform: uppercase;
}

/* 导航 */
.sidebar-nav-pure-wrapper {
  flex: 1;
  overflow-y: auto;
  padding: 8px 0 4px;
  scrollbar-width: none;
}

.sidebar-nav-pure-wrapper::-webkit-scrollbar { width: 4px; }
.sidebar-nav-pure-wrapper::-webkit-scrollbar-thumb { background: var(--mc-border); border-radius: 2px; }
.sidebar-nav-pure-wrapper::-webkit-scrollbar { display: none; }

.nav-group { margin-bottom: 2px; }

.nav-group-title {
  padding: 8px 18px 4px;
  font-size: 10px;
  font-weight: 600;
  color: var(--mc-sidebar-group-title);
  text-transform: uppercase;
  letter-spacing: 0.1em;
  white-space: nowrap;
}

.nav-item {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 9px 12px;
  color: var(--mc-sidebar-text);
  text-decoration: none;
  font-size: 13px;
  border-radius: 10px;
  margin: 2px 10px;
  transition: background 0.15s ease, color 0.15s ease;
  white-space: nowrap;
  overflow: hidden;
  position: relative;
}

.nav-item:hover {
  background: var(--mc-sidebar-hover);
  color: var(--mc-text-primary);
}

/* 激活态用水平渐变（参考项目的 is-active 处理），不再是实底 + inset 描边 */
.nav-item.active {
  background: linear-gradient(90deg, var(--mc-sidebar-active-1), var(--mc-sidebar-active-2));
  color: var(--mc-sidebar-text-active);
  font-weight: 600;
}

/* Active indicator bar removed — active state uses bg color + font weight only */

/* Collapsed rail: the label is hidden, so center the lone icon on the
   sidebar's vertical axis instead of leaving it left-aligned by the
   nav-item's horizontal padding. */
.sidebar.collapsed .nav-item {
  justify-content: center;
  gap: 0;
}

.nav-icon { display: flex; align-items: center; flex-shrink: 0; }
.nav-label { overflow: hidden; text-overflow: ellipsis; }

/* 子菜单（可折叠分组） */
.nav-group-parent {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 10px 12px;
  border-radius: 10px;
  margin: 2px 10px;
  cursor: pointer;
  color: var(--mc-sidebar-text);
  user-select: none;
  transition: all 0.15s ease;
}

.nav-group-parent:hover {
  background: var(--mc-sidebar-hover);
  color: var(--mc-text-primary);
}

.nav-group-parent .nav-label {
  flex: 1;
  font-size: 13px;
  font-weight: 600;
}

.nav-chevron {
  margin-left: auto;
  flex-shrink: 0;
  transition: transform 0.2s ease;
  opacity: 0.65;
}

.nav-group-parent.is-open .nav-chevron {
  transform: rotate(90deg);
  opacity: 1;
}

.nav-children {
  padding-left: 4px;
  animation: submenu-in 0.18s ease;
}

@keyframes submenu-in {
  from { opacity: 0; transform: translateY(-4px); }
  to   { opacity: 1; transform: translateY(0); }
}

.nav-sub-group {
  font-size: 10px;
  font-weight: 700;
  color: var(--mc-text-tertiary);
  letter-spacing: 0.08em;
  padding: 10px 14px 3px;
  text-transform: uppercase;
  white-space: nowrap;
}

.nav-item--sub {
  padding-left: 26px;
  font-size: 13px;
  font-weight: 500;
}

/* Collapsed rail: hide submenus entirely; parent item centers its icon */
.sidebar.collapsed .nav-group-parent {
  justify-content: center;
  padding: 10px;
  margin: 2px 6px;
}

.sidebar.collapsed .nav-group-parent .nav-chevron,
.sidebar.collapsed .nav-group-parent .nav-label {
  display: none;
}

.sidebar.collapsed .nav-children {
  display: none;
}

/* 底部 */
.sidebar-footer {
  border-top: 1px solid var(--mc-border-light);
  padding: 10px 12px 12px;
  background: var(--mc-sidebar-footer-bg);
  position: relative;
}
/* Status row: doctor health + (optional) auto-approve chip side by side, so
   the footer never gives up a whole banner-row for a single state badge. When
   the chip is hidden, .health-indicator naturally expands back to full width. */
.footer-status-row {
  display: flex;
  gap: 8px;
  width: 100%;
  margin-bottom: 8px;
}
.health-indicator {
  display: flex;
  align-items: center;
  gap: 8px;
  flex: 1 1 auto;
  min-width: 0;
  padding: 8px 10px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-muted);
  border-radius: 12px;
  cursor: pointer;
  color: var(--mc-text-secondary);
  font-size: 12px;
}
.health-indicator:hover { background: var(--mc-bg-sunken); }
.health-indicator .health-label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* When the chip is showing, the health card yields half of the row so the
   two states stay visually balanced. */
.health-indicator.is-half { flex: 1 1 50%; }

/*
  Auto-approve chip — persistent indicator that this workspace currently has
  at least one active auto-approve rule. Designed to be informative, not
  alarming: a soft danger-tinted pill with a steady pulse on the dot, sized
  to fit beside the doctor indicator on one row. Colors come from the
  aiworker token system (`var(--mc-danger-*)`), so dark mode picks up the
  appropriate dim variants automatically.
*/
.auto-approve-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  flex: 1 1 50%;
  min-width: 0;
  padding: 8px 10px;
  border: 1px solid var(--mc-danger-border);
  background: var(--mc-danger-bg);
  color: var(--mc-danger);
  border-radius: 12px;
  cursor: pointer;
  font-size: 12px;
  font-weight: 600;
  line-height: 1.2;
  transition: background-color 0.15s, border-color 0.15s;
}
.auto-approve-chip:hover {
  background: var(--mc-danger-bg);
  border-color: var(--mc-danger);
}
.auto-approve-chip__label {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
/* Small live-status dot that gently pulses to suggest "this is active right
   now" without being aggressive about it. The animation pauses when the user
   prefers reduced motion. */
.auto-approve-chip__dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--mc-danger);
  box-shadow: 0 0 0 0 var(--mc-danger);
  animation: auto-approve-pulse 2.4s ease-in-out infinite;
  flex-shrink: 0;
}
@keyframes auto-approve-pulse {
  0%   { box-shadow: 0 0 0 0 var(--mc-danger); opacity: 1; }
  60%  { box-shadow: 0 0 0 6px transparent; opacity: 0.6; }
  100% { box-shadow: 0 0 0 0 transparent; opacity: 1; }
}
@media (prefers-reduced-motion: reduce) {
  .auto-approve-chip__dot { animation: none; }
}
.health-dot { width: 8px; height: 8px; border-radius: 50%; flex-shrink: 0; }
.health-indicator.healthy .health-dot { background: var(--mc-success); }
.health-indicator.warning .health-dot { background: var(--mc-primary); }
.health-indicator.error .health-dot { background: var(--mc-danger); }
.health-indicator.unknown .health-dot { background: var(--mc-text-tertiary); }

.collapsed-footer-actions {
  display: flex;
  flex-direction: column;
  gap: 10px;
  align-items: center;
}

.footer-icon-btn {
  width: 42px;
  height: 42px;
  border-radius: 10px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  cursor: pointer;
  transition: all 0.15s ease;
}

.footer-icon-btn:hover {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
}

.footer-icon-btn.healthy .health-dot { background: var(--mc-success); }
.footer-icon-btn.warning .health-dot { background: var(--mc-primary); }
.footer-icon-btn.error .health-dot { background: var(--mc-danger); }
.footer-icon-btn.unknown .health-dot { background: var(--mc-text-tertiary); }

/* ===== 主内容区 ===== */
.main-content {
  flex: 1;
  overflow: hidden;
  display: flex;
  flex-direction: column;
  min-width: 0;
  position: relative;
  /* 不要加 z-index：它会创建层叠上下文，把页面内的 position:fixed 弹窗
     （.modal-overlay）困在这一层里，被 z-index:2 的顶栏盖住。
     页面内容本身不需要靠 z-index 压过任何兄弟元素。 */
  /* 上下 14px 必须与 --mc-main-pad-y 一致，否则 --mc-viewport-chrome 算错，
     满高容器（chat/dashboard/wiki…）会出现底部裁切。 */
  padding: 14px;
}

/* ===== 任务监视器（右侧轨道）=====
   全局右栏：ChatConsole provide 会话状态后渲染 RunOverviewPanel。
   面板自身含展开/折叠逻辑（折叠态仅留把手），这里只负责占位与边框。 */
.task-monitor-rail {
  flex: 0 0 auto;
  display: flex;
  flex-direction: column;
  margin: 14px 14px 14px 0;
  min-width: 0;
  position: relative;
  z-index: 1;
  border-radius: 14px;
  background: var(--mc-bg-muted);
  border: 1px solid var(--mc-border-light);
  overflow: hidden;
  transition: opacity 0.2s ease;
}

.task-monitor-rail.hidden {
  display: none;
}

/* RunOverviewPanel 内部自带滚动与折叠行为，直接铺满轨道 */
.task-monitor-rail > :deep(*) {
  flex: 1;
  min-height: 0;
}

/* ===== 列宽拖拽手柄（中心区 ↔ 任务监视器）=====
   10px 命中区用负 margin 完全摊还，不侵占中心区与轨道的布局宽度，
   光标落在两者交界 ±5px 内即可抓住。 */
.rail-resize-handle {
  flex: 0 0 auto;
  align-self: stretch;
  width: 10px;
  margin: 14px -5px;
  cursor: col-resize;
  position: relative;
  z-index: 2;
  background: transparent;
  border: 0;
  touch-action: none;
}

.rail-resize-handle::before {
  content: '';
  position: absolute;
  top: 50%;
  left: 50%;
  transform: translate(-50%, -50%);
  width: 3px;
  height: 40px;
  border-radius: 999px;
  background: var(--mc-border);
  opacity: 0;
  transition: opacity 0.15s ease, height 0.15s ease;
}

.rail-resize-handle:hover::before,
.rail-resize-handle:focus-visible::before,
.rail-resize-handle.dragging::before {
  opacity: 1;
  height: 64px;
  background: var(--mc-primary);
}

.rail-resize-handle.dragging {
  cursor: col-resize;
}

/* 拖拽进行中：全局禁止文本选中，避免划过中心区时选中正文 */
body.mc-col-resizing {
  user-select: none;
  -webkit-user-select: none;
  cursor: col-resize;
}

body.mc-col-resizing iframe {
  pointer-events: none;
}

/* ===== 移动端元素（桌面端隐藏） ===== */
.sidebar-backdrop {
  display: none;
}

.mobile-topbar {
  display: none;
}

/* 动画 */
.fade-enter-active,
.fade-leave-active { transition: opacity 0.15s ease; }
.fade-enter-from,
.fade-leave-to { opacity: 0; }

/* ===== 移动端适配 ===== */
@media (max-width: 768px) {
  /* 顶栏在小屏隐藏，由 .mobile-topbar 承担移动端 chrome。
     main.css 里的 --mc-viewport-chrome 也在同一断点回落，两者必须同步。 */
  .app-header {
    display: none;
  }

  .sidebar {
    position: fixed;
    left: 0;
    top: 0;
    bottom: 0;
    z-index: 1000;
    width: 260px;
    min-width: 260px;
    margin: 0;
    border-radius: 0 14px 14px 0;
    transform: translateX(-100%);
    transition: transform 0.25s ease;
    box-shadow: var(--mc-shadow-medium);
  }

  .sidebar.mobile-open {
    transform: translateX(0);
    box-shadow: 4px 0 24px var(--main-layout-sidebar-mobile-open-shadow);
  }

  .sidebar.collapsed {
    width: 260px;
    min-width: 260px;
  }

  .sidebar-backdrop {
    display: block;
    position: fixed;
    inset: 0;
    z-index: 999;
    background: var(--main-layout-sidebar-backdrop-bg);
  }

  .mobile-topbar {
    display: flex;
    align-items: center;
    gap: 10px;
    margin: 0 0 12px;
    padding: 12px 14px;
    background: var(--mc-surface-overlay);
    border: 1px solid var(--mc-border);
    border-radius: 14px;
    box-shadow: var(--mc-shadow-soft);
    flex-shrink: 0;
  }

  .mobile-topbar-title {
    font-size: 16px;
    font-weight: 700;
    color: var(--mc-text-primary);
  }

  .mobile-menu-btn {
    width: 36px;
    height: 36px;
    border: 1px solid var(--mc-border);
    background: var(--mc-bg-elevated);
    border-radius: 8px;
    cursor: pointer;
    display: flex;
    align-items: center;
    justify-content: center;
    color: var(--mc-text-primary);
    flex-shrink: 0;
  }

  .mobile-menu-btn:hover {
    background: var(--mc-bg-sunken);
  }

  .sidebar-footer {
    background: transparent;
  }
}

@media (max-width: 480px) {
  .mobile-topbar {
    padding: 8px 10px;
    margin: 0 0 8px;
    border-radius: 12px;
    gap: 8px;
  }

  .mobile-topbar-title {
    font-size: 14px;
  }

  .mobile-menu-btn {
    width: 32px;
    height: 32px;
  }

  .main-content {
    padding: 8px;
  }
}
</style>
