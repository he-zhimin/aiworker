# AIWorker 全站设计统一 Batch 1 实施计划

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** 建立全站共享页面壳、标题、状态、表单分区和卡片契约，并完成 Dashboard、Agents、Wiki 三个样板页迁移。

**Architecture:** 以 `DESIGN.md` 和 `main.css` 为唯一视觉基线，先新增共享 CSS 契约与四个低耦合 Vue 组件，再合并设置/安全布局，最后迁移三个样板页。业务逻辑、API、路由和权限保持不变。

**Tech Stack:** Vue 3、TypeScript、Element Plus、Vue I18n、Vitest、happy-dom、Vite、ESLint、vue-tsc。

**Spec:** `docs/superpowers/specs/2026-12-04-frontend-design-system-rollout-design.md`

## Global Constraints

- 不提交、不推送，保留当前工作区全部未提交改动。
- 不修改后端、API、数据库、业务权限、业务流程和路由结构。
- 不新增 UI 框架，不新增通用 Button、Input、Select 或 DataTable 包装层。
- 颜色、字体、阴影、圆角、控件高度统一使用 `aiworker-ui/src/assets/main.css` token。
- 不向 `.mc-page-inner` 添加 `z-index`、`transform`、`filter` 或 `backdrop-filter`。
- 所有折叠箭头位于标题行最右侧，并维护 `aria-expanded` 与 `aria-controls`。
- 所有交互具备可见焦点，图标按钮具备可读名称。
- 使用前端目录本地二进制执行测试、ESLint、vue-tsc 和 Vite，不使用全局 pnpm。
- 每批结束运行完整测试、ESLint、Snowflake ID 精度检查、TypeScript 检查和生产构建。

## File Structure

| 文件 | 职责 |
| --- | --- |
| `aiworker-ui/DESIGN.md` | 补充页面 archetype、状态与组件使用规则 |
| `aiworker-ui/src/assets/main.css` | 共享页面壳、控件、表单、卡片、表格和状态类 |
| `aiworker-ui/src/components/common/McPageHeader.vue` | 页面标题、说明、元信息和操作区 |
| `aiworker-ui/src/components/common/McStateView.vue` | loading、empty、error 状态 |
| `aiworker-ui/src/components/common/McFormSection.vue` | 表单分区与操作区 |
| `aiworker-ui/src/components/common/McSectionCard.vue` | 卡片标题、工具栏、内容区和折叠语义 |
| `aiworker-ui/src/components/common/__tests__/designSystemContracts.test.ts` | 共享 CSS 与文档契约 |
| `aiworker-ui/src/components/common/__tests__/mcPageHeader.test.ts` | 页面标题组件测试 |
| `aiworker-ui/src/components/common/__tests__/mcStateView.test.ts` | 状态组件测试 |
| `aiworker-ui/src/components/common/__tests__/mcFormSection.test.ts` | 表单分区测试 |
| `aiworker-ui/src/components/common/__tests__/mcSectionCard.test.ts` | 卡片折叠测试 |
| `aiworker-ui/src/views/__tests__/workspaceLayoutContracts.test.ts` | 设置/安全布局契约 |
| `aiworker-ui/src/views/__tests__/designSystemSamplePages.test.ts` | 三个样板页迁移契约 |
| `aiworker-ui/src/views/Settings/Layout.vue` | 复用共享工作区壳 |
| `aiworker-ui/src/views/Security/Layout.vue` | 复用共享工作区壳 |
| `aiworker-ui/src/views/Dashboard.vue` | 迁移页面标题、空状态和卡片外壳 |
| `aiworker-ui/src/views/Agents.vue` | 迁移页面标题与操作区 |
| `aiworker-ui/src/views/Wiki/components/WikiLibrary.vue` | 迁移页面标题、状态和主按钮 |

---

### Task 1: 扩展设计标准与共享 CSS 契约

**Files:**
- Modify: `aiworker-ui/DESIGN.md`
- Modify: `aiworker-ui/src/assets/main.css:14-116`
- Modify: `aiworker-ui/src/assets/main.css:937-1082`
- Create: `aiworker-ui/src/components/common/__tests__/designSystemContracts.test.ts`

**Interfaces:**
- Consumes: 现有 `--mc-content-reading-width`、`--mc-control-height`、`--mc-icon-button-size` 和主题 token。
- Produces: `.mc-workspace-shell`、`.mc-workspace-frame`、`.mc-workspace-content`、`.mc-reading-shell`、`.mc-management-shell`、`.mc-canvas-shell`、`.mc-btn*`、`.mc-form-*`、`.mc-table-*`、`.mc-state-*`、`.mc-section-card*`。

- [ ] **Step 1: 编写失败测试**

```ts
// @vitest-environment happy-dom
import { describe, expect, it } from 'vitest'
import css from '@/assets/main.css?raw'
import design from '../../../../DESIGN.md?raw'

describe('shared design system contracts', () => {
  it('documents page archetypes and state rules', () => {
    expect(design).toContain('页面 archetype')
    expect(design).toContain('loading')
    expect(design).toContain('empty')
    expect(design).toContain('error')
  })

  it('defines workspace, reading, management and canvas shells', () => {
    expect(css).toContain('--mc-form-content-width: 1120px')
    expect(css).toMatch(/\.mc-workspace-shell\s*\{[\s\S]*?min-height: 0/)
    expect(css).toMatch(/\.mc-reading-shell[^{]*\{[\s\S]*?max-width: var\(--mc-content-reading-width\)/)
    expect(css).toMatch(/\.mc-management-shell\s*\{[\s\S]*?min-width: 0/)
    expect(css).toMatch(/\.mc-canvas-shell\s*\{[\s\S]*?overflow: hidden/)
  })

  it('does not create a stacking context on the shared page inner', () => {
    const block = css.match(/\.mc-page-inner\s*\{([\s\S]*?)\}/)?.[1] || ''
    expect(block).not.toMatch(/z-index\s*:/)
    expect(block).not.toMatch(/transform\s*:/)
    expect(block).not.toMatch(/filter\s*:/)
    expect(block).not.toMatch(/backdrop-filter\s*:/)
  })

  it('defines shared controls, form sections, tables and states', () => {
    expect(css).toMatch(/\.mc-btn-primary:focus-visible\s*\{[\s\S]*?var\(--mc-primary\)/)
    expect(css).toMatch(/\.mc-form-section\s*\{[\s\S]*?border: 1px solid var\(--mc-border\)/)
    expect(css).toMatch(/\.mc-table-toolbar\s*\{[\s\S]*?flex-wrap: wrap/)
    expect(css).toMatch(/\.mc-state-view\s*\{[\s\S]*?text-align: center/)
  })

  it('keeps section chevrons at the right edge', () => {
    expect(css).toMatch(/\.mc-section-card__chevron\s*\{[\s\S]*?margin-left: auto/)
  })

  it('uses a solid stat card instead of a gradient', () => {
    const block = css.match(/\.stat-card\s*\{([\s\S]*?)\}/)?.[1] || ''
    expect(block).not.toContain('linear-gradient')
    expect(block).toContain('color-mix')
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/components/common/__tests__/designSystemContracts.test.ts`

Expected: FAIL，缺少 `--mc-form-content-width`、共享壳、控件和状态类，`.stat-card` 仍包含渐变。

- [ ] **Step 3: 更新 DESIGN.md**

在 `DESIGN.md` 第 6 章后新增：

```md
## 7. 页面 archetype 与状态规范

- 列表管理页：页面标题、工具栏、筛选区、列表/表格、分页和空状态。
- 表单配置页：页面标题、表单分区、帮助信息、错误信息和操作区。
- 阅读浏览页：960px 阅读轴、目录或筛选侧栏、长内容响应式。
- 仪表盘页：关键指标、状态分区和运营操作，卡片使用边框和实色层次。
- 画布运行页：保留全屏画布，只统一外围工具栏、状态和浮层。
- 入口工具页：统一品牌、标题、表单、错误和窄屏布局。

所有页面必须实现 loading、empty、error 和 disabled 状态；状态反馈使用文字、图标或形状，不能只依赖颜色。
```

将原第 7–9 章顺延为第 8–10 章。

- [ ] **Step 4: 扩展 main.css token 与共享类**

在 token 区加入：

```css
--mc-form-content-width: 1120px;
```

在 Shared page shell 区加入：

```css
.mc-workspace-shell {
  height: 100%;
  min-height: 0;
  overflow: hidden;
}

.mc-workspace-frame {
  height: min(calc(100vh - var(--mc-viewport-chrome)), 100%);
  min-height: 0;
  overflow: hidden;
}

.mc-workspace-content {
  height: 100%;
  min-width: 0;
  min-height: 0;
  overflow: hidden;
  padding: 22px;
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-lg);
  background: var(--mc-card-bg);
}

.mc-workspace-content__inner {
  height: 100%;
  min-height: 0;
  overflow-y: auto;
  overflow-x: hidden;
  padding-right: 4px;
}

.mc-reading-shell {
  width: 100%;
  max-width: var(--mc-content-reading-width);
  margin: 0 auto;
}

.mc-management-shell {
  width: 100%;
  min-width: 0;
}

.mc-canvas-shell {
  width: 100%;
  height: 100%;
  min-height: 0;
  overflow: hidden;
}

.mc-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  min-height: var(--mc-control-height);
  padding: 0 16px;
  border: 1px solid transparent;
  border-radius: var(--mc-radius-sm);
  font: inherit;
  font-size: 14px;
  font-weight: 600;
  cursor: pointer;
  transition: background 0.15s ease, border-color 0.15s ease, color 0.15s ease;
}

.mc-btn:focus-visible,
.mc-btn-icon:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}

.mc-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}

.mc-btn--primary {
  background: var(--mc-primary);
  color: var(--mc-text-inverse);
}

.mc-btn--primary:hover:not(:disabled) {
  background: var(--mc-primary-hover);
}

.mc-btn--secondary {
  border-color: var(--mc-border);
  background: var(--mc-card-bg);
  color: var(--mc-text-primary);
}

.mc-btn--secondary:hover:not(:disabled) {
  border-color: var(--mc-primary);
  color: var(--mc-primary);
}

.mc-btn--danger {
  background: var(--mc-danger);
  color: var(--mc-text-inverse);
}

.mc-btn-icon {
  width: var(--mc-icon-button-size);
  height: var(--mc-icon-button-size);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border: 0;
  border-radius: var(--mc-radius-sm);
  background: transparent;
  color: var(--mc-text-secondary);
  cursor: pointer;
}

.mc-form-section {
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-lg);
  background: var(--mc-card-bg);
  padding: 20px;
}

.mc-form-section + .mc-form-section {
  margin-top: 16px;
}

.mc-form-section__header {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 16px;
  margin-bottom: 16px;
}

.mc-form-section__title {
  margin: 0;
  color: var(--mc-text-primary);
  font-size: 16px;
  font-weight: 600;
}

.mc-form-section__desc {
  margin: 4px 0 0;
  color: var(--mc-text-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.mc-table-toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  margin-bottom: 14px;
}

.mc-table-container {
  width: 100%;
  min-width: 0;
  overflow-x: auto;
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-lg);
  background: var(--mc-card-bg);
}

.mc-state-view {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  min-height: 180px;
  padding: 32px 24px;
  color: var(--mc-text-secondary);
  text-align: center;
}

.mc-state-view__title {
  margin: 0;
  color: var(--mc-text-primary);
  font-size: 15px;
  font-weight: 600;
}

.mc-state-view__desc {
  max-width: 520px;
  margin: 0;
  font-size: 13px;
  line-height: 1.6;
}

.mc-state-view--error .mc-state-view__icon {
  color: var(--mc-danger);
}

.mc-section-card {
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-lg);
  background: var(--mc-card-bg);
  box-shadow: var(--mc-shadow-soft);
}

.mc-section-card__header {
  display: flex;
  align-items: center;
  gap: 12px;
  width: 100%;
  padding: 16px 18px;
  border: 0;
  background: transparent;
  color: inherit;
  text-align: left;
}

.mc-section-card__heading {
  min-width: 0;
}

.mc-section-card__title {
  margin: 0;
  color: var(--mc-text-primary);
  font-size: 16px;
  font-weight: 600;
}

.mc-section-card__subtitle {
  margin: 4px 0 0;
  color: var(--mc-text-secondary);
  font-size: 13px;
  line-height: 1.5;
}

.mc-section-card__chevron {
  margin-left: auto;
  flex-shrink: 0;
  transition: transform 0.18s ease;
}

.mc-section-card__chevron--open {
  transform: rotate(90deg);
}

.mc-section-card__toolbar {
  display: flex;
  align-items: center;
  gap: 12px;
  flex-wrap: wrap;
  padding: 0 18px 14px;
}

.mc-section-card__body {
  padding: 0 18px 18px;
}

.mc-section-card__footer {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 12px;
  padding: 14px 18px;
  border-top: 1px solid var(--mc-border);
}
```

在响应式区加入：

```css
@media (max-width: 900px) {
  .mc-workspace-frame {
    height: auto;
    min-height: calc(100vh - var(--mc-viewport-chrome));
    overflow: visible;
  }

  .mc-workspace-content,
  .mc-workspace-content__inner {
    height: auto;
    min-height: 0;
    overflow: visible;
  }

  .mc-workspace-content__inner {
    padding-right: 0;
  }
}
```

将 `.stat-card` 的 `background: linear-gradient(...)` 替换为：

```css
background: color-mix(in srgb, var(--mc-primary) 7%, var(--mc-card-bg));
```

- [ ] **Step 5: 运行测试确认通过**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/components/common/__tests__/designSystemContracts.test.ts`

Expected: PASS，6 项测试通过。

---

### Task 2: 新增 McPageHeader

**Files:**
- Create: `aiworker-ui/src/components/common/McPageHeader.vue`
- Create: `aiworker-ui/src/components/common/__tests__/mcPageHeader.test.ts`

**Interfaces:**
- Consumes: 现有主题 token。
- Produces: `McPageHeader`，props 为 `kicker?: string`、`title: string`、`description?: string`；插槽为 `meta`、`actions`。

- [ ] **Step 1: 编写失败测试**

```ts
// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest'
import { createApp, h } from 'vue'
import McPageHeader from '../McPageHeader.vue'

let app: ReturnType<typeof createApp> | undefined

afterEach(() => {
  app?.unmount()
  document.body.innerHTML = ''
})

describe('McPageHeader', () => {
  it('renders title, description, kicker and slots', () => {
    app = createApp({
      setup: () => () => h(McPageHeader, {
        kicker: 'Workspace',
        title: 'Employees',
        description: 'Manage your team',
      }, {
        meta: () => h('span', { class: 'meta' }, 'Meta'),
        actions: () => h('button', { class: 'action' }, 'Create'),
      }),
    })
    app.mount(document.body)

    expect(document.querySelector('.mc-page-header--shared h1')?.textContent).toBe('Employees')
    expect(document.querySelector('.mc-page-kicker')?.textContent).toBe('Workspace')
    expect(document.querySelector('.mc-page-desc')?.textContent).toBe('Manage your team')
    expect(document.querySelector('.meta')?.textContent).toBe('Meta')
    expect(document.querySelector('.action')?.textContent).toBe('Create')
  })

  it('omits optional kicker and description', () => {
    app = createApp({
      setup: () => () => h(McPageHeader, { title: 'Simple' }),
    })
    app.mount(document.body)

    expect(document.querySelector('.mc-page-kicker')).toBeNull()
    expect(document.querySelector('.mc-page-desc')).toBeNull()
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/components/common/__tests__/mcPageHeader.test.ts`

Expected: FAIL，组件文件不存在。

- [ ] **Step 3: 实现组件**

```vue
<template>
  <header class="mc-page-header mc-page-header--shared">
    <div class="mc-page-header__main">
      <div v-if="kicker" class="mc-page-kicker">{{ kicker }}</div>
      <h1 class="mc-page-title">{{ title }}</h1>
      <p v-if="description" class="mc-page-desc">{{ description }}</p>
      <div v-if="$slots.meta" class="mc-page-header__meta">
        <slot name="meta" />
      </div>
    </div>
    <div v-if="$slots.actions" class="mc-page-header__actions">
      <slot name="actions" />
    </div>
  </header>
</template>

<script setup lang="ts">
defineProps<{
  kicker?: string
  title: string
  description?: string
}>()
</script>

<style scoped>
.mc-page-header--shared {
  align-items: flex-start;
}

.mc-page-header__main,
.mc-page-header__actions {
  min-width: 0;
}

.mc-page-header__actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
}

.mc-page-header__meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 10px;
}

@media (max-width: 900px) {
  .mc-page-header__actions {
    justify-content: flex-start;
  }
}
</style>
```

- [ ] **Step 4: 运行测试确认通过**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/components/common/__tests__/mcPageHeader.test.ts`

Expected: PASS，2 项测试通过。

---

### Task 3: 新增 McStateView

**Files:**
- Create: `aiworker-ui/src/components/common/McStateView.vue`
- Create: `aiworker-ui/src/components/common/__tests__/mcStateView.test.ts`

**Interfaces:**
- Consumes: 现有主题 token。
- Produces: `McStateView`，props 为 `state: 'loading' | 'empty' | 'error'`、`title?: string`、`description?: string`、`retryText?: string`；emit `retry`；插槽 `action`、`icon`。

- [ ] **Step 1: 编写失败测试**

```ts
// @vitest-environment happy-dom
import { afterEach, describe, expect, it, vi } from 'vitest'
import { createApp, h } from 'vue'
import McStateView from '../McStateView.vue'

let app: ReturnType<typeof createApp> | undefined

afterEach(() => {
  app?.unmount()
  document.body.innerHTML = ''
})

describe('McStateView', () => {
  it('renders loading as a status region', () => {
    app = createApp({
      setup: () => () => h(McStateView, { state: 'loading', title: 'Loading' }),
    })
    app.mount(document.body)

    expect(document.querySelector('.mc-state-view')?.getAttribute('role')).toBe('status')
    expect(document.querySelector('.mc-state-view__title')?.textContent).toBe('Loading')
  })

  it('renders empty action slot', () => {
    app = createApp({
      setup: () => () => h(McStateView, { state: 'empty', title: 'No items' }, {
        action: () => h('button', { class: 'create' }, 'Create'),
      }),
    })
    app.mount(document.body)

    expect(document.querySelector('.create')?.textContent).toBe('Create')
  })

  it('emits retry from the error action', async () => {
    const retry = vi.fn()
    app = createApp({
      setup: () => () => h(McStateView, {
        state: 'error',
        title: 'Failed',
        retryText: 'Retry',
        onRetry: retry,
      }),
    })
    app.mount(document.body)

    const button = document.querySelector<HTMLButtonElement>('.mc-state-view__retry')
    expect(button).not.toBeNull()
    button?.click()
    await Promise.resolve()
    expect(retry).toHaveBeenCalledOnce()
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/components/common/__tests__/mcStateView.test.ts`

Expected: FAIL，组件文件不存在。

- [ ] **Step 3: 实现组件**

```vue
<template>
  <div
    class="mc-state-view"
    :class="`mc-state-view--${state}`"
    :role="state === 'error' ? 'alert' : 'status'"
  >
    <div class="mc-state-view__icon">
      <slot name="icon">
        <span v-if="state === 'loading'" class="mc-state-view__spinner" aria-hidden="true"></span>
        <span v-else aria-hidden="true">{{ state === 'error' ? '!' : '—' }}</span>
      </slot>
    </div>
    <h3 v-if="title" class="mc-state-view__title">{{ title }}</h3>
    <p v-if="description" class="mc-state-view__desc">{{ description }}</p>
    <div v-if="$slots.action || (state === 'error' && retryText)" class="mc-state-view__action">
      <slot name="action">
        <button type="button" class="mc-btn mc-btn--secondary mc-state-view__retry" @click="emit('retry')">
          {{ retryText }}
        </button>
      </slot>
    </div>
  </div>
</template>

<script setup lang="ts">
withDefaults(defineProps<{
  state: 'loading' | 'empty' | 'error'
  title?: string
  description?: string
  retryText?: string
}>(), {
  title: '',
  description: '',
  retryText: '',
})

const emit = defineEmits<{
  retry: []
}>()
</script>

<style scoped>
.mc-state-view__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border-radius: var(--mc-radius-full);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  font-size: 18px;
  font-weight: 700;
}

.mc-state-view__spinner {
  width: 18px;
  height: 18px;
  border: 2px solid var(--mc-border);
  border-top-color: var(--mc-primary);
  border-radius: 50%;
  animation: mc-state-spin 0.8s linear infinite;
}

.mc-state-view__action {
  margin-top: 8px;
}

@keyframes mc-state-spin {
  to { transform: rotate(360deg); }
}

@media (prefers-reduced-motion: reduce) {
  .mc-state-view__spinner {
    animation: none;
  }
}
</style>
```

- [ ] **Step 4: 运行测试确认通过**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/components/common/__tests__/mcStateView.test.ts`

Expected: PASS，3 项测试通过。

---

### Task 4: 新增 McFormSection 与 McSectionCard

**Files:**
- Create: `aiworker-ui/src/components/common/McFormSection.vue`
- Create: `aiworker-ui/src/components/common/McSectionCard.vue`
- Create: `aiworker-ui/src/components/common/__tests__/mcFormSection.test.ts`
- Create: `aiworker-ui/src/components/common/__tests__/mcSectionCard.test.ts`

**Interfaces:**
- Consumes: Task 1 的 `.mc-form-section*` 与 `.mc-section-card*`。
- Produces:
  - `McFormSection`，props 为 `title?: string`、`description?: string`；插槽为 `default`、`actions`。
  - `McSectionCard`，props 为 `title?: string`、`subtitle?: string`、`collapsible?: boolean`、`defaultOpen?: boolean`；插槽为 `default`、`toolbar`、`footer`；emit `toggle`。

- [ ] **Step 1: 编写失败测试**

```ts
// @vitest-environment happy-dom
import { afterEach, describe, expect, it } from 'vitest'
import { createApp, h } from 'vue'
import McFormSection from '../McFormSection.vue'
import McSectionCard from '../McSectionCard.vue'

let app: ReturnType<typeof createApp> | undefined

afterEach(() => {
  app?.unmount()
  document.body.innerHTML = ''
})

describe('McFormSection', () => {
  it('renders title, description, body and actions', () => {
    app = createApp({
      setup: () => () => h(McFormSection, {
        title: 'General',
        description: 'Basic settings',
      }, {
        default: () => h('input', { class: 'field' }),
        actions: () => h('button', { class: 'save' }, 'Save'),
      }),
    })
    app.mount(document.body)

    expect(document.querySelector('.mc-form-section__title')?.textContent).toBe('General')
    expect(document.querySelector('.mc-form-section__desc')?.textContent).toBe('Basic settings')
    expect(document.querySelector('.field')).not.toBeNull()
    expect(document.querySelector('.save')?.textContent).toBe('Save')
  })
})

describe('McSectionCard', () => {
  it('collapses content and keeps aria state in sync', async () => {
    app = createApp({
      setup: () => () => h(McSectionCard, {
        title: 'Details',
        collapsible: true,
        defaultOpen: true,
      }, { default: () => h('p', { class: 'content' }, 'Body') }),
    })
    app.mount(document.body)

    const toggle = document.querySelector<HTMLButtonElement>('.mc-section-card__header')
    const panel = document.querySelector<HTMLElement>('.mc-section-card__body')
    expect(toggle?.getAttribute('aria-expanded')).toBe('true')
    expect(panel?.hidden).toBe(false)

    toggle?.click()
    await Promise.resolve()
    expect(toggle?.getAttribute('aria-expanded')).toBe('false')
    expect(panel?.hidden).toBe(true)
  })

  it('renders toolbar and footer slots', () => {
    app = createApp({
      setup: () => () => h(McSectionCard, { title: 'Runs' }, {
        toolbar: () => h('span', { class: 'toolbar' }, 'Filter'),
        default: () => h('p', 'Body'),
        footer: () => h('span', { class: 'footer' }, 'Done'),
      }),
    })
    app.mount(document.body)

    expect(document.querySelector('.toolbar')?.textContent).toBe('Filter')
    expect(document.querySelector('.footer')?.textContent).toBe('Done')
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/components/common/__tests__/mcFormSection.test.ts src/components/common/__tests__/mcSectionCard.test.ts`

Expected: FAIL，两个组件文件不存在。

- [ ] **Step 3: 实现 McFormSection**

```vue
<template>
  <section class="mc-form-section">
    <header v-if="title || description || $slots.actions" class="mc-form-section__header">
      <div>
        <h2 v-if="title" class="mc-form-section__title">{{ title }}</h2>
        <p v-if="description" class="mc-form-section__desc">{{ description }}</p>
      </div>
      <div v-if="$slots.actions" class="mc-form-section__actions">
        <slot name="actions" />
      </div>
    </header>
    <slot />
  </section>
</template>

<script setup lang="ts">
defineProps<{
  title?: string
  description?: string
}>()
</script>

<style scoped>
.mc-form-section__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
```

- [ ] **Step 4: 实现 McSectionCard**

```vue
<template>
  <section class="mc-section-card">
    <button
      v-if="collapsible"
      type="button"
      class="mc-section-card__header"
      :aria-expanded="open"
      :aria-controls="panelId"
      @click="toggle"
    >
      <span class="mc-section-card__heading">
        <span class="mc-section-card__title">{{ title }}</span>
        <span v-if="subtitle" class="mc-section-card__subtitle">{{ subtitle }}</span>
      </span>
      <svg
        class="mc-section-card__chevron"
        :class="{ 'mc-section-card__chevron--open': open }"
        width="16"
        height="16"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        stroke-width="2"
        aria-hidden="true"
      >
        <polyline points="9 18 15 12 9 6" />
      </svg>
    </button>

    <div v-else class="mc-section-card__header">
      <div class="mc-section-card__heading">
        <h2 class="mc-section-card__title">{{ title }}</h2>
        <p v-if="subtitle" class="mc-section-card__subtitle">{{ subtitle }}</p>
      </div>
    </div>

    <div v-if="$slots.toolbar" class="mc-section-card__toolbar">
      <slot name="toolbar" />
    </div>

    <div :id="panelId" class="mc-section-card__body" :hidden="!open">
      <slot />
    </div>

    <div v-if="$slots.footer" class="mc-section-card__footer">
      <slot name="footer" />
    </div>
  </section>
</template>

<script setup lang="ts">
import { ref, useId } from 'vue'

const props = withDefaults(defineProps<{
  title?: string
  subtitle?: string
  collapsible?: boolean
  defaultOpen?: boolean
}>(), {
  title: '',
  subtitle: '',
  collapsible: false,
  defaultOpen: true,
})

const emit = defineEmits<{
  toggle: [open: boolean]
}>()

const panelId = useId()
const open = ref(props.defaultOpen)

function toggle() {
  open.value = !open.value
  emit('toggle', open.value)
}
</script>
```

- [ ] **Step 5: 运行测试确认通过**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/components/common/__tests__/mcFormSection.test.ts src/components/common/__tests__/mcSectionCard.test.ts`

Expected: PASS，3 项测试通过。

---

### Task 5: 合并设置与安全工作区壳

**Files:**
- Modify: `aiworker-ui/src/views/Settings/Layout.vue`
- Modify: `aiworker-ui/src/views/Security/Layout.vue`
- Create: `aiworker-ui/src/views/__tests__/workspaceLayoutContracts.test.ts`

**Interfaces:**
- Consumes: Task 1 的 `.mc-workspace-*`。
- Produces: 设置与安全页面统一使用 `mc-workspace-shell/mc-workspace-frame/mc-workspace-content`。

- [ ] **Step 1: 编写失败测试**

```ts
import { describe, expect, it } from 'vitest'
import settingsLayout from '@/views/Settings/Layout.vue?raw'
import securityLayout from '@/views/Security/Layout.vue?raw'

describe('workspace layout contracts', () => {
  it.each([
    ['settings', settingsLayout],
    ['security', securityLayout],
  ])('%s layout uses the shared workspace shell', (_name, source) => {
    expect(source).toContain('mc-workspace-shell')
    expect(source).toContain('mc-workspace-frame')
    expect(source).toContain('mc-workspace-content')
    expect(source).not.toContain('<style scoped>')
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/views/__tests__/workspaceLayoutContracts.test.ts`

Expected: FAIL，两个布局仍使用 `settings-shell`、`security-shell` 和 scoped 样式。

- [ ] **Step 3: 替换两个布局模板并删除 scoped 样式**

`Settings/Layout.vue` 与 `Security/Layout.vue` 都改为：

```vue
<template>
  <div class="mc-page-shell mc-workspace-shell">
    <div class="mc-page-frame mc-workspace-frame">
      <div class="mc-workspace-content">
        <div class="mc-workspace-content__inner">
          <router-view />
        </div>
      </div>
    </div>
  </div>
</template>
```

删除原 `.settings-*`、`.security-*` scoped 样式和未使用的 `useRoute`、`useI18n` 脚本。

- [ ] **Step 4: 运行测试确认通过**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/views/__tests__/workspaceLayoutContracts.test.ts`

Expected: PASS，2 项测试通过。

---

### Task 6: 迁移 Dashboard、Agents、Wiki 样板页

**Files:**
- Modify: `aiworker-ui/src/views/Dashboard.vue:1-197`
- Modify: `aiworker-ui/src/views/Agents.vue:1-52`
- Modify: `aiworker-ui/src/views/Wiki/components/WikiLibrary.vue:1-84`
- Create: `aiworker-ui/src/views/__tests__/designSystemSamplePages.test.ts`

**Interfaces:**
- Consumes: `McPageHeader`、`McStateView`、`McSectionCard` 和 Task 1 的 `.mc-btn*`。
- Produces: 三个样板页使用共享标题、状态和卡片契约。

- [ ] **Step 1: 编写失败测试**

```ts
import { describe, expect, it } from 'vitest'
import dashboard from '@/views/Dashboard.vue?raw'
import agents from '@/views/Agents.vue?raw'
import wikiLibrary from '@/views/Wiki/components/WikiLibrary.vue?raw'

describe('design system sample pages', () => {
  it('uses McPageHeader on all sample pages', () => {
    expect(dashboard).toContain('<McPageHeader')
    expect(agents).toContain('<McPageHeader')
    expect(wikiLibrary).toContain('<McPageHeader')
  })

  it('uses shared empty states on Dashboard and Wiki', () => {
    expect(dashboard).toContain('<McStateView')
    expect(wikiLibrary).toContain('<McStateView')
  })

  it('uses shared card shell on Dashboard runs', () => {
    expect(dashboard).toContain('<McSectionCard')
    expect(dashboard).toContain('#footer')
  })

  it('removes the Wiki local gradient button', () => {
    expect(wikiLibrary).not.toContain('linear-gradient')
    expect(wikiLibrary).toContain('mc-btn--primary')
  })
})
```

- [ ] **Step 2: 运行测试确认失败**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/views/__tests__/designSystemSamplePages.test.ts`

Expected: FAIL，样板页尚未使用共享组件，Wiki 仍有渐变按钮。

- [ ] **Step 3: 迁移 Dashboard**

在 script 中加入：

```ts
import McPageHeader from '@/components/common/McPageHeader.vue'
import McStateView from '@/components/common/McStateView.vue'
import McSectionCard from '@/components/common/McSectionCard.vue'
```

将原 `.mc-page-header` 区块替换为：

```vue
<McPageHeader
  :kicker="t('dashboard.kicker')"
  :title="t('dashboard.title')"
  :description="t('dashboard.desc')"
>
  <template #meta>
    <div v-if="dbLabel" class="db-chip" :title="t('doctor.database')">
      <svg class="db-chip__icon" width="13" height="13" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><ellipse cx="12" cy="5" rx="9" ry="3"/><path d="M3 5v14a9 3 0 0 0 18 0V5"/><path d="M3 12a9 3 0 0 0 18 0"/></svg>
      <span class="db-chip__label">{{ t('doctor.database') }}</span>
      <span class="db-chip__value">{{ dbLabel }}</span>
    </div>
    <OperationalExport />
  </template>
  <template #actions>
    <div class="hero-note mc-surface-card">
      <div class="hero-note__label">{{ t('dashboard.periods.today') }}</div>
      <div class="hero-note__value">{{ todayStats.conversations }}</div>
      <div class="hero-note__meta">{{ t('dashboard.conversations') }} · {{ todayStats.messages }} {{ t('dashboard.messages') }}</div>
    </div>
  </template>
</McPageHeader>
```

将最近运行表格外壳替换为：

```vue
<McSectionCard :title="t('dashboard.recentRuns')" :subtitle="t('dashboard.runsDesc')">
  <table v-if="recentRuns.length" class="runs-table">
    <thead>
      <tr>
        <th>{{ t('dashboard.runColumns.time') }}</th>
        <th>{{ t('dashboard.runColumns.job') }}</th>
        <th>{{ t('dashboard.runColumns.status') }}</th>
        <th>{{ t('dashboard.runColumns.trigger') }}</th>
        <th>{{ t('dashboard.runColumns.duration') }}</th>
        <th>{{ t('dashboard.runColumns.tokens') }}</th>
      </tr>
    </thead>
    <tbody>
      <tr v-for="run in recentRuns" :key="run.id">
        <td class="cell-time">{{ formatTime(run.startedAt) }}</td>
        <td class="cell-job">#{{ run.cronJobId }}</td>
        <td>
          <span class="status-badge" :class="'status-' + run.status">{{ run.status }}</span>
        </td>
        <td class="cell-trigger">{{ run.triggerType }}</td>
        <td class="cell-duration">{{ calcDuration(run) }}</td>
        <td class="cell-tokens">{{ run.tokenUsage || '-' }}</td>
      </tr>
    </tbody>
  </table>
  <McStateView v-else state="empty" :title="t('dashboard.noRuns')" />
  <template #footer>
    <span class="runs-count">{{ recentRuns.length }} {{ t('dashboard.recentRuns') }}</span>
  </template>
</McSectionCard>
```

删除原 `.runs-section` 中重复的 `.section-head`，保留业务数据与事件不变。

- [ ] **Step 4: 迁移 Agents**

在 script 中加入：

```ts
import McPageHeader from '@/components/common/McPageHeader.vue'
```

将原 `.mc-page-header` 区块替换为：

```vue
<McPageHeader
  :kicker="t('agents.kicker')"
  :title="t('agents.title')"
  :description="t('agents.desc')"
>
  <template #actions>
    <div v-if="isAdminRole" class="view-switch">
      <button
        class="view-seg"
        :class="{ 'is-active': view === 'roster' }"
        @click="setView('roster')"
      >{{ t('agents.views.roster') }}</button>
      <button
        class="view-seg"
        :class="{ 'is-active': view === 'live' }"
        @click="setView('live')"
      >
        <span v-if="liveRunning > 0" class="seg-pulse"></span>
        {{ t('agents.views.live') }}
        <span
          v-if="liveRunning > 0"
          class="seg-count"
          :class="{ warn: liveStuck > 0 }"
        >{{ liveRunning }}</span>
      </button>
      <button
        class="view-seg"
        :class="{ 'is-active': view === 'plans' }"
        @click="setView('plans')"
      >{{ t('agents.views.plans') }}</button>
    </div>
    <button v-if="isAdminRole" class="mc-btn mc-btn--secondary" @click="goCreateWizard">
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
        <path d="M12 3l1.9 4.6L18.5 9.5l-4.6 1.9L12 16l-1.9-4.6L5.5 9.5l4.6-1.9z"/>
      </svg>
      {{ t('agents.wizard.entry') }}
    </button>
    <button v-if="isAdminRole" class="mc-btn mc-btn--primary" @click="openCreateModal">
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
        <line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>
      </svg>
      {{ t('agents.newAgent') }}
    </button>
  </template>
</McPageHeader>
```

- [ ] **Step 5: 迁移 WikiLibrary**

在 script 中加入：

```ts
import McPageHeader from '@/components/common/McPageHeader.vue'
import McStateView from '@/components/common/McStateView.vue'
```

将原 `.mc-page-header` 区块替换为：

```vue
<McPageHeader
  :kicker="t('wiki.kicker')"
  :title="t('nav.wiki')"
  :description="t('wiki.desc')"
>
  <template #actions>
    <button v-if="canCreateKB" class="mc-btn mc-btn--primary page-cta" @click="$emit('create')">
      <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
        <line x1="12" y1="5" x2="12" y2="19"/><line x1="5" y1="12" x2="19" y2="12"/>
      </svg>
      {{ t('wiki.createKB') }}
    </button>
  </template>
</McPageHeader>
```

将 loading、empty、noMatch 三个区块替换为：

```vue
<McStateView v-if="loading" state="loading" :title="t('common.loading')" />

<McStateView v-else-if="kbs.length === 0" state="empty" :title="t('wiki.library.empty')" :description="t('wiki.library.emptyHint')">
  <template #action>
    <button v-if="canCreateKB" class="mc-btn mc-btn--primary" @click="$emit('create')">
      {{ t('wiki.createKB') }}
    </button>
  </template>
</McStateView>

<McStateView v-else-if="filtered.length === 0" state="empty" :title="t('wiki.library.noMatch')" />
```

删除 `.btn-primary` 局部渐变样式，并将剩余主按钮改为 `mc-btn mc-btn--primary`。

- [ ] **Step 6: 运行样板页契约测试**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/views/__tests__/designSystemSamplePages.test.ts`

Expected: PASS，4 项测试通过。

- [ ] **Step 7: 运行相关测试集合**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run src/components/common/__tests__ src/views/__tests__`

Expected: PASS，Batch 1 新增测试全部通过。

---

### Task 7: 浏览器验收与全量质量门禁

**Files:**
- Verify only: `aiworker-ui/src/assets/main.css`
- Verify only: `aiworker-ui/src/components/common/McPageHeader.vue`
- Verify only: `aiworker-ui/src/components/common/McStateView.vue`
- Verify only: `aiworker-ui/src/components/common/McFormSection.vue`
- Verify only: `aiworker-ui/src/components/common/McSectionCard.vue`
- Verify only: `aiworker-ui/src/views/Settings/Layout.vue`
- Verify only: `aiworker-ui/src/views/Security/Layout.vue`
- Verify only: `aiworker-ui/src/views/Dashboard.vue`
- Verify only: `aiworker-ui/src/views/Agents.vue`
- Verify only: `aiworker-ui/src/views/Wiki/components/WikiLibrary.vue`

**Interfaces:**
- Consumes: Task 1–6 的完整实现。
- Produces: Batch 1 验收证据与剩余限制清单。

- [ ] **Step 1: 运行全量 Vitest**

Run: `cd aiworker-ui && ./node_modules/.bin/vitest run`

Expected: 全部测试通过，0 failures。

- [ ] **Step 2: 运行 ESLint**

Run: `cd aiworker-ui && ./node_modules/.bin/eslint src`

Expected: 0 errors；记录既有 warnings，不自动修复无关文件。

- [ ] **Step 3: 运行 Snowflake ID 精度检查**

Run: `cd aiworker-ui && node scripts/check-snowflake-precision.mjs`

Expected: 退出码 0，输出 clean。

- [ ] **Step 4: 运行 TypeScript 检查**

Run: `cd aiworker-ui && node --max-old-space-size=6144 ./node_modules/vue-tsc/bin/vue-tsc.js --noEmit`

Expected: 退出码 0。

- [ ] **Step 5: 运行生产构建**

Run: `cd aiworker-ui && node --max-old-space-size=6144 ./node_modules/vite/bin/vite.js build`

Expected: 退出码 0，Vite 报告构建成功。

- [ ] **Step 6: 启动本地页面**

Run: `cd aiworker-ui && ./node_modules/.bin/vite --host 127.0.0.1`

使用 in-app browser 打开实际服务地址，依次检查 `/dashboard`、`/agents`、`/wiki`。

- [ ] **Step 7: 完成视觉与交互检查**

逐页检查：

1. 浅色与深色。
2. 1440、1024、390 三种宽度。
3. loading、empty、error、disabled 状态。
4. Tab 焦点顺序和焦点环。
5. Dashboard 空运行状态、Agents 头部操作换行、Wiki 空知识库与搜索无结果。
6. 设置与安全页面局部滚动，无双重滚动。
7. 工作流全屏画布仍为视口 fixed，无页面壳裁剪。

若真实页面需要登录且当前浏览器无法完成登录，则使用真实组件搭建临时验收页，验证共享组件与三个样板布局，并记录“真实登录态整页验收待完成”。

- [ ] **Step 8: 记录交付证据**

记录：

1. 修改文件清单。
2. 测试数量、退出码和构建结果。
3. 浏览器截图或结构检查结果。
4. 未验证项和环境限制。
5. `git diff --check` 结果。

不提交、不推送。

## Self-Review

- Spec coverage：Task 1 覆盖设计 token、页面壳、控件和状态；Task 2–4 覆盖四个共享组件；Task 5 覆盖设置/安全布局；Task 6 覆盖三个样板页；Task 7 覆盖测试、构建和浏览器验收。
- Placeholder scan：计划不包含 TBD、TODO 或“稍后实现”。
- Type consistency：组件 props、events 和插槽名称在测试与实现中保持一致。
- Scope check：Batch 1 只产生可独立验收的设计基础与样板页，不扩展到设置/安全业务页面和核心管理页面。
- Risk check：不修改 `.mc-page-inner` 层叠语义，不改变业务事件和路由，不提交当前工作区。
