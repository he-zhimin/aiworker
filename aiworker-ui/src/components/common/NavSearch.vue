<script setup lang="ts">
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useAgentStore } from '@/stores/useAgentStore'

/** A navigable destination, already capability-filtered by the layout. */
export interface NavSearchDestination {
  path: string
  label: string
  /** Owning nav group, shown as the secondary line. */
  group: string
}

const props = defineProps<{ destinations: NavSearchDestination[] }>()
const emit = defineEmits<{ (e: 'navigate'): void }>()

const { t } = useI18n()
const router = useRouter()
const agentStore = useAgentStore()

const query = ref('')
const open = ref(false)
const activeIndex = ref(0)
const rootEl = ref<HTMLElement | null>(null)
const inputEl = ref<HTMLInputElement | null>(null)

type Result =
  | { kind: 'page'; key: string; label: string; sub: string; path: string }
  | { kind: 'agent'; key: string; label: string; sub: string; agentId: string | number }

// 空查询时列出全部页面（等于一份「跳转」清单），输入后再叠加匹配到的员工。
// 员工只在输入时才出现 —— 否则一聚焦就把整份名单倒出来，喧宾夺主。
const pageMatches = computed(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return props.destinations
  return props.destinations.filter(
    (d) =>
      d.label.toLowerCase().includes(q) ||
      d.group.toLowerCase().includes(q) ||
      d.path.toLowerCase().includes(q),
  )
})

const agentMatches = computed(() => {
  const q = query.value.trim().toLowerCase()
  if (!q) return []
  return agentStore.agents
    .filter((a) => a.enabled !== false && a.name.toLowerCase().includes(q))
    .slice(0, 6)
})

const results = computed<Result[]>(() => [
  ...pageMatches.value.map((d) => ({
    kind: 'page' as const,
    key: `p:${d.path}`,
    label: d.label,
    sub: d.group,
    path: d.path,
  })),
  ...agentMatches.value.map((a) => ({
    kind: 'agent' as const,
    key: `a:${a.id}`,
    label: a.name,
    // 员工用描述做副行；没有描述就退化成「员工」这一层级标签
    sub: a.description || t('nav.agents'),
    agentId: a.id,
  })),
])

watch(results, () => {
  activeIndex.value = 0
})

function closePanel() {
  open.value = false
  query.value = ''
  activeIndex.value = 0
}

function select(result: Result | undefined) {
  if (!result) return
  if (result.kind === 'page') {
    router.push(result.path)
  } else {
    // 与侧栏原「数字员工」快捷入口一致：ChatConsole 通过 route.query.agentId 选中员工。
    router.push({ path: '/chat', query: { agentId: String(result.agentId) } })
  }
  emit('navigate')
  inputEl.value?.blur()
  closePanel()
}

function onKeydown(e: KeyboardEvent) {
  if (e.key === 'ArrowDown') {
    e.preventDefault()
    activeIndex.value = Math.min(activeIndex.value + 1, results.value.length - 1)
  } else if (e.key === 'ArrowUp') {
    e.preventDefault()
    activeIndex.value = Math.max(activeIndex.value - 1, 0)
  } else if (e.key === 'Enter') {
    e.preventDefault()
    select(results.value[activeIndex.value])
  } else if (e.key === 'Escape') {
    e.preventDefault()
    inputEl.value?.blur()
    closePanel()
  }
}

// 输入框失焦不立刻收起：点击结果项会先触发 mousedown，靠 document 级
// 判断点击是否落在组件内，避免「点不到」。
function onDocumentMouseDown(e: MouseEvent) {
  if (!rootEl.value?.contains(e.target as Node)) closePanel()
}

onMounted(() => document.addEventListener('mousedown', onDocumentMouseDown))
onBeforeUnmount(() => document.removeEventListener('mousedown', onDocumentMouseDown))
</script>

<template>
  <div ref="rootEl" class="nav-search" :class="{ 'is-open': open }">
    <div class="nav-search__field">
      <svg
        class="nav-search__icon"
        width="14" height="14" viewBox="0 0 24 24" fill="none"
        stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"
      >
        <circle cx="11" cy="11" r="7" />
        <line x1="21" y1="21" x2="16.65" y2="16.65" />
      </svg>
      <input
        ref="inputEl"
        v-model="query"
        class="nav-search__input"
        type="text"
        :placeholder="t('nav.searchPlaceholder')"
        @focus="open = true"
        @keydown="onKeydown"
      />
    </div>

    <Transition name="nav-search-fade">
      <div v-if="open && results.length" class="nav-search__panel">
        <button
          v-for="(result, i) in results"
          :key="result.key"
          type="button"
          class="nav-search__item"
          :class="{ 'is-active': i === activeIndex }"
          @mouseenter="activeIndex = i"
          @click="select(result)"
        >
          <span class="nav-search__item-label">{{ result.label }}</span>
          <span class="nav-search__item-sub">{{ result.sub }}</span>
        </button>
      </div>
    </Transition>
  </div>
</template>

<style scoped>
.nav-search {
  position: relative;
  flex: 0 0 auto;
  /* 现在和外观/语言/通知/账户挤在同一组里，收窄一些免得挤压其他控件 */
  width: min(280px, 24vw);
}

.nav-search__field {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 32px;
  padding: 0 10px;
  border: 1px solid var(--mc-border-light);
  border-radius: 8px;
  background: var(--mc-bg-muted);
  transition: border-color 0.15s ease, background 0.15s ease;
}

.nav-search.is-open .nav-search__field,
.nav-search__field:focus-within {
  border-color: var(--mc-primary);
  background: var(--mc-card-bg);
}

.nav-search__icon {
  flex-shrink: 0;
  color: var(--mc-text-tertiary);
}

.nav-search__input {
  flex: 1;
  min-width: 0;
  border: 0;
  outline: none;
  background: transparent;
  font: inherit;
  font-size: 13px;
  color: var(--mc-text-primary);
}

.nav-search__input::placeholder {
  color: var(--mc-text-tertiary);
}

.nav-search__panel {
  position: absolute;
  top: calc(100% + 6px);
  left: 0;
  right: 0;
  z-index: 3;
  max-height: 320px;
  overflow-y: auto;
  padding: 4px;
  border: 1px solid var(--mc-border);
  border-radius: 12px;
  background: var(--mc-card-bg);
  box-shadow: var(--mc-shadow-strong);
}

.nav-search__item {
  display: flex;
  align-items: baseline;
  gap: 8px;
  width: 100%;
  padding: 8px 10px;
  border: 0;
  border-radius: 8px;
  background: none;
  text-align: left;
  cursor: pointer;
  transition: background 0.12s ease;
}

.nav-search__item.is-active {
  background: var(--mc-primary-bg);
}

.nav-search__item-label {
  flex: 0 1 auto;
  font-size: 13px;
  font-weight: 500;
  color: var(--mc-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.nav-search__item.is-active .nav-search__item-label {
  color: var(--mc-primary);
}

.nav-search__item-sub {
  flex: 1 1 auto;
  min-width: 0;
  font-size: 11px;
  color: var(--mc-text-tertiary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  text-align: right;
}

.nav-search-fade-enter-active,
.nav-search-fade-leave-active {
  transition: opacity 0.12s ease, transform 0.12s ease;
}

.nav-search-fade-enter-from,
.nav-search-fade-leave-to {
  opacity: 0;
  transform: translateY(-4px);
}
</style>